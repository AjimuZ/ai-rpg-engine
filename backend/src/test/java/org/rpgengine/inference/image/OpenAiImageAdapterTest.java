package org.rpgengine.inference.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.inference.BackendCheck;
import org.rpgengine.inference.HostedDestinations;
import org.rpgengine.inference.ImageHandle;
import org.rpgengine.inference.ImageRequest;
import org.rpgengine.inference.ImageResult;
import org.rpgengine.inference.ImageResult.Status;
import tools.jackson.databind.json.JsonMapper;

/** The hosted images adapter against a scripted gateway, which shows nothing about how a real provider answers. */
class OpenAiImageAdapterTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PRIVATE = "private-provider-text";
    private static final String MODEL = "gpt-image-a";
    private static final int WIDTH = 1216;
    private static final int HEIGHT = 832;

    private ScriptedImageApi api;
    private OpenAiImageAdapter adapter;
    private volatile Optional<List<HostedDestinations.Destination>> configured = Optional.of(List.of(
            new HostedDestinations.Destination(OpenAiImageAdapter.BACKEND, OpenAiImageAdapter.BACKEND,
                    HostedDestinations.Key.READY, null, null)));

    @BeforeEach
    void start() throws Exception {
        api = new ScriptedImageApi();
        adapter = new OpenAiImageAdapter(OpenAiImageSettings.of(api.url(), "medium"), () -> configured);
    }

    @AfterEach
    void stop() {
        adapter.close();
        api.close();
    }

    private static ImageRequest request(String model, String negative) {
        return new ImageRequest("a lantern in fog", negative, model, WIDTH, HEIGHT, 28, 6.0, 1234, null);
    }

    private static String picture(int width, int height) {
        return PngFixtures.base64(PngFixtures.valid(width, height));
    }

    private static ImageResult await(ImageHandle handle) throws Exception {
        return handle.result().toCompletableFuture().get(20, TimeUnit.SECONDS);
    }

    private ImageResult run() throws Exception {
        return await(adapter.submit(request(MODEL, "text, frame")));
    }

    private static void assertFailed(ImageResult result, String code) {
        assertThat(result.status()).as(code).isEqualTo(Status.FAILED);
        assertThat(result.errorCode()).isEqualTo(code);
        assertThat(result.png()).isNull();
    }

    @Test
    void oneJobIsOneCallWithTheModelOfTheSlotAndTheOwnersQuality() throws Exception {
        api.answers(picture(WIDTH, HEIGHT)).answers(picture(WIDTH, HEIGHT));
        assertThat(run().status()).isEqualTo(Status.COMPLETED);
        assertThat(await(adapter.submit(request(MODEL, ""))).status()).isEqualTo(Status.COMPLETED);

        assertThat(api.generations()).hasSize(2);
        assertThat(JSON.readTree(api.generations().getFirst())).isEqualTo(JSON.readTree("""
                {"model":"gpt-image-a","prompt":"a lantern in fog\\nDo not include: text, frame","size":"1216x832",
                 "quality":"medium","output_format":"png","background":"opaque"}"""));
        assertThat(JSON.readTree(api.generations().getLast()).path("prompt").stringValue()).isEqualTo("a lantern in fog");
        assertThat(adapter.leased()).as("nothing runs on this machine").isFalse();
    }

    @Test
    void theProvenanceRepeatsTheRequestAndTheFileKeepsNoMetadata() throws Exception {
        api.answers(picture(WIDTH, HEIGHT));
        ImageResult result = run();
        byte[] png = result.png();
        assertThat(PngCheck.validate(png, WIDTH, HEIGHT)).isEqualTo(png);
        assertThat(new String(png, StandardCharsets.ISO_8859_1)).doesNotContain("private prompt");
        var provenance = result.provenance();
        assertThat(provenance.backend()).isEqualTo("openai-images");
        assertThat(provenance.model()).isEqualTo(MODEL);
        assertThat(provenance.serverModelHash()).isNull();
        assertThat(provenance.seed()).isEqualTo(1234);
        assertThat(provenance.steps()).isEqualTo(28);
        assertThat(provenance.guidance()).isEqualTo(6.0);
        assertThat(provenance.negativePromptSha256())
                .isEqualTo(A1111ImageAdapter.sha256("text, frame".getBytes(StandardCharsets.UTF_8)));
        assertThat(provenance.outputSha256()).isEqualTo(A1111ImageAdapter.sha256(png));
        assertThat(provenance.outputBytes()).isEqualTo(png.length);

        api.answers(picture(WIDTH, HEIGHT));
        var open = await(adapter.submit(new ImageRequest("a lantern in fog", "", MODEL, WIDTH, HEIGHT, null, null, 1234, null)));
        assertThat(open.provenance().steps()).as("this API has no such setting, so nothing is invented").isNull();
        assertThat(open.provenance().guidance()).isNull();
    }

    @Test
    void aRequestWithoutAModelIsNeverSent() throws Exception {
        assertFailed(await(adapter.submit(request(null, ""))), "image-model-required");
        assertThat(api.generations()).isEmpty();
    }

    @Test
    void everyRefusalAndErrorIsAFixedCodeAndNothingIsSentTwice() throws Exception {
        record Case(int status, String gatewayCode, String code) {
        }
        List<Case> cases = List.of(new Case(400, "upstream-status", "image-request-refused"),
                new Case(401, "upstream-status", "image-key-rejected"), new Case(403, "upstream-status", "image-key-rejected"),
                new Case(402, "upstream-status", "image-provider-limited"),
                new Case(429, "upstream-status", "image-provider-limited"),
                new Case(404, "upstream-status", "image-model-unknown"), new Case(500, "upstream-status", "image-status"),
                new Case(403, "destination-not-allowed", "image-destination-not-allowed"),
                new Case(404, "not-found", "image-destination-not-allowed"),
                new Case(503, "key-unavailable", "image-key-missing"),
                new Case(429, "budget-exhausted-daily", "image-budget-exhausted"),
                new Case(429, "budget-exhausted-monthly", "image-budget-exhausted"),
                new Case(503, "budget-unavailable", "image-budget-unavailable"),
                new Case(504, "upstream-timeout", "image-timeout"), new Case(502, "upstream-tls", "image-unreachable"),
                new Case(502, "response-refused", "image-malformed"), new Case(400, PRIVATE, "image-status"));
        for (Case refusal : cases) {
            int before = api.generations().size();
            api.replies(refusal.status(), "{\"code\":\"" + refusal.gatewayCode() + "\",\"detail\":\"" + PRIVATE + "\"}");
            ImageResult result = run();
            assertFailed(result, refusal.code());
            assertThat(result.toString()).doesNotContain(PRIVATE);
            assertThat(api.generations()).hasSize(before + 1);
        }
    }

    @Test
    void aPictureThatBreaksARuleIsRefused() throws Exception {
        String[][] cases = {{picture(HEIGHT, WIDTH), "image-wrong-size"}, {"not base64 " + PRIVATE, "image-bad-encoding"},
                {PngFixtures.base64(PRIVATE.getBytes(StandardCharsets.UTF_8)), "image-bad-png"}};
        for (String[] broken : cases) {
            api.answers(broken[0]);
            assertFailed(run(), broken[1]);
        }
        for (String malformed : List.of("[]", PRIVATE, "{\"data\":[]}", "{\"data\":[{\"url\":\"http://elsewhere\"}]}",
                "{\"data\":[{\"b64_json\":\"YQ==\"},{\"b64_json\":\"YQ==\"}]}")) {
            api.replies(200, malformed);
            assertFailed(run(), "image-malformed");
        }
    }

    @Test
    void aCancelAbortsTheCallAndDropsAQueuedJobUnsent() throws Exception {
        api.holds();
        ImageHandle running = adapter.submit(request(MODEL, ""));
        assertThat(api.awaitGeneration()).isTrue();
        ImageHandle queued = adapter.submit(request(MODEL, ""));
        assertThat(queued.cancel()).isTrue();
        assertThat(await(queued).status()).isEqualTo(Status.CANCELLED);
        assertThat(running.cancel()).isTrue();
        assertThat(await(running).status()).isEqualTo(Status.CANCELLED);
        assertThat(running.cancel()).isFalse();
        api.answers(picture(WIDTH, HEIGHT));
        assertThat(run().status()).as("the next job is not held up").isEqualTo(Status.COMPLETED);
        assertThat(api.generations()).hasSize(2);
    }

    @Test
    void aFullQueueASlowProviderAndAClosedAdapterEndJobsWithFixedCodes() throws Exception {
        adapter.close();
        adapter = new OpenAiImageAdapter(new OpenAiImageSettings(api.url(), "low", Duration.ofMillis(600),
                Duration.ofSeconds(5), 1), () -> configured);
        api.holds().holds();
        ImageHandle slow = adapter.submit(request(MODEL, ""));
        assertThat(api.awaitGeneration()).isTrue();
        ImageHandle queued = adapter.submit(request(MODEL, ""));
        assertFailed(await(adapter.submit(request(MODEL, ""))), "image-queue-full");
        assertFailed(await(slow), "image-timeout");
        assertThat(api.awaitGeneration()).isTrue();
        assertThat(queued.cancel()).isTrue();
        adapter.close();
        assertFailed(await(adapter.submit(request(MODEL, ""))), "image-shutdown");
    }

    @Test
    void aCheckReadsTheListAndNeverPaysForAPicture() {
        assertThat(adapter.check(MODEL)).contains(BackendCheck.ready());
        assertThat(adapter.check("gpt-image-z")).contains(BackendCheck.failed("model-not-listed"));
        api.listAnswers(404, "{\"code\":\"upstream-status\",\"status\":404}");
        assertThat(adapter.check(MODEL)).as("a server without a list").contains(BackendCheck.ready());
        api.listAnswers(401, "{\"code\":\"upstream-status\",\"status\":401}");
        assertThat(adapter.check(MODEL)).contains(BackendCheck.failed("key-rejected"));
        api.listAnswers(429, "{\"code\":\"upstream-status\",\"status\":429}");
        assertThat(adapter.check(MODEL)).contains(BackendCheck.unreachable("provider-rate-limited"));
        api.listAnswers(503, "{\"code\":\"upstream-status\",\"status\":503}");
        assertThat(adapter.check(MODEL)).contains(BackendCheck.unreachable("provider-error"));
        api.listAnswers(504, "{\"code\":\"upstream-timeout\"}");
        assertThat(adapter.check(MODEL)).contains(BackendCheck.unreachable("provider-unreachable"));
        api.listAnswers(200, "{\"data\":{}}");
        assertThat(adapter.check(MODEL)).contains(BackendCheck.failed("catalog-malformed"));
        configured = Optional.of(List.of());
        assertThat(adapter.check(MODEL)).contains(BackendCheck.unreachable("destination-not-configured"));
        configured = Optional.empty();
        assertThat(adapter.check(MODEL)).contains(BackendCheck.unreachable("gateway-unreachable"));
        assertThat(api.generations()).isEmpty();
    }

    @Test
    void theOfferedModelsAreReadBesideTheCallerAndKeptWhenALaterReadFails() throws Exception {
        assertThat(adapter.models()).as("the first call only starts the reading").isEmpty();
        assertThat(api.awaitList()).isTrue();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (adapter.models().isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertThat(adapter.models()).hasValue(List.of(MODEL));

        api.listAnswers(200, "{\"data\":[{\"id\":\"flux-b\"},{\"id\":\"flux-a\"},{\"id\":\"flux-a\"},{\"id\":7},{\"id\":\"no:tag\"}]}");
        assertThat(adapter.check("flux-a")).contains(BackendCheck.ready());
        assertThat(adapter.models()).as("no name says image").hasValue(List.of("flux-a", "flux-b"));
        api.listAnswers(503, "{\"code\":\"upstream-status\",\"status\":503}");
        adapter.check("flux-a");
        assertThat(adapter.models()).hasValue(List.of("flux-a", "flux-b"));
        assertThat(api.generations()).isEmpty();
    }

    @Test
    void invalidSettingsNameTheFieldAndNotTheValue() {
        assertThatThrownBy(() -> OpenAiImageSettings.of("ftp://private-host", "medium"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("gatewayUrl")
                .hasMessageNotContaining("private-host");
        assertThatThrownBy(() -> OpenAiImageSettings.of("http://gateway:8080", "private-value"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("quality")
                .hasMessageNotContaining("private-value");
        assertThat(OpenAiImageSettings.of("http://gateway:8080/", "high").uri(OpenAiImageAdapter.GENERATE_PATH))
                .hasToString("http://gateway:8080/upstream/openai-images/v1/images/generations");
    }
}
