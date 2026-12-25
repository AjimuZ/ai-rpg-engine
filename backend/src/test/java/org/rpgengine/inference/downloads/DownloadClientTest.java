package org.rpgengine.inference.downloads;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.rpgengine.inference.ModelDownloads;
import org.rpgengine.inference.ModelDownloads.Job;
import org.rpgengine.inference.ModelDownloads.JobState;
import org.rpgengine.inference.ModelDownloads.ModelState;
import org.rpgengine.inference.ModelDownloads.Outcome;
import org.rpgengine.inference.ModelDownloads.Refusal;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The client of the download service against a scripted loopback server, never the real service and never a download: the
 * requests it sends, the answers it accepts, and one refusal for everything else.
 */
class DownloadClientTest {
    private static final String RUNNING = "{\"id\":\"job-1\",\"model\":\"model-a\",\"state\":\"running\","
            + "\"receivedBytes\":10,\"totalBytes\":40,\"error\":null}";
    private static final String STATUS = "{\"models\":[{\"id\":\"model-a\",\"state\":\"incomplete\"},"
            + "{\"id\":\"model-b\",\"state\":\"installed\"},{\"id\":\"model-c\",\"state\":\"missing\"},"
            + "{\"id\":\"model-d\",\"state\":\"conflict\"}],\"freeBytes\":123456789012,\"job\":" + RUNNING + "}";

    /** One request as the server saw it. */
    private record Seen(String method, String path, String contentType, String body) { }

    /** Writes one answer. */
    private interface Reply {
        void to(HttpExchange exchange) throws IOException;
    }

    private final JsonMapper json = JsonMapper.builder().build();
    private final List<Seen> seen = Collections.synchronizedList(new ArrayList<>());
    private final CountDownLatch closing = new CountDownLatch(1);
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private volatile Reply reply = answer(200, STATUS);
    private HttpServer server;
    private DownloadClient client;

    @BeforeEach
    void startTheServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            seen.add(new Seen(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                    exchange.getRequestHeaders().getFirst("Content-Type"), body));
            try (exchange) {
                reply.to(exchange);
            }
        });
        server.start();
        client = client(Duration.ofSeconds(5));
    }

    @AfterEach
    void stopTheServer() {
        closing.countDown();
        client.close();
        server.stop(0);
        executor.shutdownNow();
    }

    private String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private DownloadClient client(Duration timeout) {
        return new DownloadClient(new DownloadSettings(url(), timeout));
    }

    private static Reply answer(int status, String body) {
        return exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        };
    }

    /** An answer that never comes. */
    private Reply silence() {
        return exchange -> {
            try {
                closing.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        };
    }

    @Test
    void theStatusNamesEveryModelTheFreeSpaceAndTheJob() {
        ModelDownloads.Status status = client.read().orElseThrow();

        assertThat(status.models()).isEqualTo(Map.of("model-a", ModelState.INCOMPLETE, "model-b", ModelState.INSTALLED,
                "model-c", ModelState.MISSING, "model-d", ModelState.CONFLICT));
        assertThat(status.freeBytes()).isEqualTo(123_456_789_012L);
        assertThat(status.job()).isEqualTo(new Job("job-1", "model-a", JobState.RUNNING, 10, 40, null));
        assertThat(seen).containsExactly(new Seen("GET", "/v1/downloads", null, ""));
    }

    @Test
    void unknownFreeSpaceAndNoJobAreNotErrors() {
        reply = answer(200, "{\"models\":[],\"freeBytes\":null,\"job\":null}");
        assertThat(client.read()).contains(new ModelDownloads.Status(Map.of(), null, null));
    }

    @Test
    void aFailedJobKeepsItsCode() {
        reply = answer(200, "{\"models\":[],\"freeBytes\":0,\"job\":{\"id\":\"job-2\",\"model\":\"model-a\","
                + "\"state\":\"failed\",\"receivedBytes\":0,\"totalBytes\":40,\"error\":\"no-space\"}}");
        assertThat(client.read().orElseThrow().job())
                .isEqualTo(new Job("job-2", "model-a", JobState.FAILED, 0, 40, "no-space"));
    }

    @Test
    void aStartSendsTheModelAndTheConfirmedLicenseAndNothingElse() {
        reply = answer(202, "{\"job\":" + RUNNING + "}");

        assertThat(client.start("model-a", "apache-2.0"))
                .isEqualTo(Outcome.accepted(new Job("job-1", "model-a", JobState.RUNNING, 10, 40, null)));

        assertThat(seen).hasSize(1);
        assertThat(seen.getFirst().method()).isEqualTo("POST");
        assertThat(seen.getFirst().path()).isEqualTo("/v1/downloads");
        assertThat(seen.getFirst().contentType()).isEqualTo("application/json");
        JsonNode sent = json.readTree(seen.getFirst().body());
        assertThat(sent).isEqualTo(json.readTree("{\"model\":\"model-a\",\"license\":\"apache-2.0\"}"));
    }

    @Test
    void aCancelSendsAnEmptyObject() {
        reply = answer(202, "{\"job\":" + RUNNING + "}");
        assertThat(client.cancel().job().model()).isEqualTo("model-a");
        assertThat(seen).containsExactly(new Seen("POST", "/v1/cancel", "application/json", "{}"));
    }

    @ParameterizedTest
    @CsvSource({"404, unknown-model, UNKNOWN_MODEL", "409, license-mismatch, LICENSE_CHANGED", "409, busy, BUSY",
            "409, already-installed, INSTALLED", "409, file-conflict, FILE_CONFLICT", "409, no-job, NOT_RUNNING",
            "400, invalid-request, UNAVAILABLE", "500, something-new, UNAVAILABLE"})
    void everyRefusalOfTheServiceHasOneMeaning(int status, String code, Refusal refusal) {
        reply = answer(status, "{\"error\":\"" + code + "\"}");
        assertThat(client.start("model-a", "mit")).isEqualTo(Outcome.refused(refusal));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "[]", "not json", "{\"models\":{},\"freeBytes\":1,\"job\":null}",
            "{\"models\":[],\"job\":null}", "{\"models\":[],\"freeBytes\":-1,\"job\":null}",
            "{\"models\":[],\"freeBytes\":\"1\",\"job\":null}", "{\"models\":[],\"freeBytes\":1.5,\"job\":null}",
            "{\"models\":[],\"freeBytes\":1}", "{\"models\":[],\"models\":[],\"freeBytes\":1,\"job\":null}",
            "{\"models\":[{\"id\":\"a\"}],\"freeBytes\":1,\"job\":null}",
            "{\"models\":[{\"id\":\"a\",\"state\":\"INSTALLED\"}],\"freeBytes\":1,\"job\":null}",
            "{\"models\":[{\"id\":\"a\",\"state\":\"missing\"},{\"id\":\"a\",\"state\":\"missing\"}],\"freeBytes\":1,"
                    + "\"job\":null}"})
    void aStatusOutsideTheDocumentedShapeCountsAsNoAnswer(String body) {
        reply = answer(200, body);
        assertThat(client.read()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"job\":null}",
            "{\"job\":{\"id\":\"../x\",\"model\":\"m\",\"state\":\"running\",\"receivedBytes\":0,\"totalBytes\":1,\"error\":null}}",
            "{\"job\":{\"id\":\"j\",\"model\":\"m\",\"state\":\"running\",\"receivedBytes\":2,\"totalBytes\":1,\"error\":null}}",
            "{\"job\":{\"id\":\"j\",\"model\":\"m\",\"state\":\"running\",\"receivedBytes\":0,\"totalBytes\":1,\"error\":\"busy\"}}",
            "{\"job\":{\"id\":\"j\",\"model\":\"m\",\"state\":\"failed\",\"receivedBytes\":0,\"totalBytes\":1,\"error\":null}}",
            "{\"job\":{\"id\":\"j\",\"model\":\"m\",\"state\":\"failed\",\"receivedBytes\":0,\"totalBytes\":1,"
                    + "\"error\":\"/models/private name\"}}"})
    void anAcceptedRequestWithAnInconsistentJobIsUnavailable(String body) {
        reply = answer(202, body);
        assertThat(client.start("model-a", "mit")).isEqualTo(Outcome.refused(Refusal.UNAVAILABLE));
    }

    @Test
    void aBodyThatIsTooLongOrHasNoDeclaredLengthIsNotRead() {
        reply = answer(200, STATUS + " ".repeat(DownloadClient.MAX_BYTES));
        assertThat(client.read()).as("too long").isEmpty();

        // Length 0 selects a chunked body in this server, so no length is declared.
        reply = exchange -> {
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(STATUS.getBytes(StandardCharsets.UTF_8));
        };
        assertThat(client.read()).as("no declared length").isEmpty();

        reply = answer(200, STATUS + " ".repeat(DownloadClient.MAX_BYTES - STATUS.length()));
        assertThat(client.read()).as("exactly at the limit").isPresent();
    }

    @Test
    void aRedirectIsNotFollowed() {
        reply = exchange -> {
            exchange.getResponseHeaders().add("Location", url() + "/elsewhere");
            exchange.sendResponseHeaders(302, -1);
        };
        assertThat(client.read()).isEmpty();
        assertThat(client.start("model-a", "mit")).isEqualTo(Outcome.refused(Refusal.UNAVAILABLE));
        assertThat(seen).extracting(Seen::path).containsExactly("/v1/downloads", "/v1/downloads");
    }

    @Test
    void anotherStatusThanTheDocumentedOneIsNoAnswer() {
        reply = answer(202, STATUS);
        assertThat(client.read()).isEmpty();
        reply = answer(200, "{\"job\":" + RUNNING + "}");
        assertThat(client.start("model-a", "mit")).isEqualTo(Outcome.refused(Refusal.UNAVAILABLE));
    }

    @Test
    void aSilentServiceEndsTheCallAtTheTimeLimit() {
        reply = silence();
        try (DownloadClient impatient = client(Duration.ofMillis(200))) {
            long begun = System.nanoTime();
            assertThat(impatient.read()).isEmpty();
            assertThat(impatient.cancel()).isEqualTo(Outcome.refused(Refusal.UNAVAILABLE));
            assertThat(Duration.ofNanos(System.nanoTime() - begun)).isLessThan(Duration.ofSeconds(5));
        }
    }

    @Test
    void anInterruptedCallIsNoAnswerAndKeepsTheInterrupt() {
        reply = silence();
        Thread.currentThread().interrupt();
        try {
            assertThat(client.read()).isEmpty();
        } finally {
            assertThat(Thread.interrupted()).isTrue();
        }
    }

    @Test
    void aServiceThatIsAwayIsNoAnswer() throws IOException {
        int free;
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            free = socket.getLocalPort();
        }
        try (var away = new DownloadClient(new DownloadSettings("http://127.0.0.1:" + free, Duration.ofSeconds(5)))) {
            assertThat(away.read()).isEmpty();
            assertThat(away.start("model-a", "mit")).isEqualTo(Outcome.refused(Refusal.UNAVAILABLE));
        }
    }

    @Test
    void theAddressIsAnOriginAndIsNeverQuoted() {
        assertThat(DownloadSettings.from(address("http://models-download:8080/")).baseUrl())
                .isEqualTo("http://models-download:8080");
        for (String wrong : List.of("models-download:8080", "ftp://private-host", "http://private-host/models",
                "http://user:word@private-host", "http://private-host?x=1", "http://private host")) {
            assertThatThrownBy(() -> DownloadSettings.from(address(wrong))).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining(DownloadSettings.URL).hasMessageNotContaining("private").hasNoCause();
        }
    }

    @Test
    void theClientExistsOnlyWithAnAddress() {
        assertThat(installed(new MockEnvironment())).isFalse();
        assertThat(installed(address("  "))).isFalse();
        assertThat(installed(address(url()))).isTrue();
        assertThat(seen).as("a start contacts nothing").isEmpty();
    }

    private static MockEnvironment address(String url) {
        return new MockEnvironment().withProperty(DownloadSettings.URL, url);
    }

    private static boolean installed(MockEnvironment environment) {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.setEnvironment(environment);
            context.register(DownloadConfiguration.class);
            context.refresh();
            return context.getBeanProvider(ModelDownloads.class).getIfAvailable() != null;
        }
    }
}
