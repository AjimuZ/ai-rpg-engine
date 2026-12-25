package org.rpgengine.intent;

import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.commands.CommandRuleCatalogs;
import org.rpgengine.commands.RulePackFixture;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.identity.LocalHttpAdmission;
import org.rpgengine.inference.contract.ContractRunner;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.rpgengine.inference.scheduling.SchedulerSettings;
import org.rpgengine.inference.scheduling.TaskLedger;
import org.rpgengine.inference.session.ScopedSessions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The interpretation routes over the real servlet stack and PostgreSQL (P08.8-E): the exact shape of a reply, and the refusals of a
 * scope, an identity or a body, none of which repeats the words. The context has no runtime, so the replies of a working one come
 * from a controller over a scripted runtime. What becomes of words is proven by {@link FreeTextActionsTest}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "engine.http.owner-id=00000000-0000-0000-0000-000000001808")
class InterpretationHttpTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000001808");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String WORDS = "I walk to the zanzibar grove.";
    @LocalServerPort private int port;
    @Autowired private IntentContextAssembler assembler;
    @Autowired private ActionReader reader;
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private TaskLedger ledger;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private RulePackFixture fixture;
    private RulePackFixture.World world;
    private String cookie;
    private String csrf;

    /** Construct the injected fixture; unavailable infrastructure fails context startup. */
    InterpretationHttpTest() { }

    /** Create the fixture's campaign for the configured owner and open a browser session. */
    @BeforeEach
    void prepare() throws Exception {
        clear();
        jdbc.update("insert into identity_owner_profile (id, display_name, ui_locale, created_at, updated_at) "
                + "values (?, 'Owner', 'en', now(), now())", OWNER);
        fixture = new RulePackFixture(registry, creation, entities, manager);
        world = fixture.create(OWNER);
        cookie = "";
        csrf = "";
        var session = send("GET", "/api/v1/session", null);
        cookie = session.head().lines().filter(line -> line.toLowerCase(Locale.ROOT).startsWith("set-cookie:"))
                .findFirst().orElseThrow().substring("set-cookie:".length()).strip().split(";", 2)[0];
        csrf = JSON.readTree(session.body()).get("csrfToken").asText();
    }

    /** Remove disposable test rows, preserving production constraints and triggers. */
    @AfterEach
    void clear() {
        RulePackFixture.clear(jdbc);
    }

    /** Without a runtime a request is answered at once with the reason, and nothing is kept to read. */
    @Test
    void withoutARuntimeTheReplySaysSo() throws Exception {
        UUID request = UUID.randomUUID();
        var reply = ask(world.adventure(), world.campaign(), body(request, 0, WORDS, null));
        assertEquals(200, reply.status(), reply.body());
        assertEquals(JSON.readTree("{\"requestId\":\"" + request + "\",\"campaignId\":\"" + world.campaign()
                + "\",\"baseRevision\":0,\"status\":\"failed\",\"reason\":\"unavailable\",\"command\":null,"
                + "\"clarification\":null,\"locale\":\"en\"}"), JSON.readTree(reply.body()));
        refused(404, "COMMAND_INTERPRETATION_UNKNOWN", send("GET", path(world.adventure(), world.campaign(), "/" + request), null));
        refused(404, "COMMAND_INTERPRETATION_UNKNOWN",
                send("POST", path(world.adventure(), world.campaign(), "/" + request + "/cancel"), "{}"));
    }

    /** 202 for a request the runtime works on, 200 for every read, and the shapes of a question and of a proposal. */
    @Test
    void repliesHaveAFixedShape() {
        var runtime = new IntentTaskPort();
        var scheduler = new InferenceScheduler(new ScopedSessions(runtime, 16), runtime, ledger, SchedulerSettings.defaults(),
                Clock.systemUTC(), () -> 0.5);
        scheduler.recover();
        var controller = new InterpretationsController(new FreeTextActions(catalogs, reader, assembler, runtime,
                new ContractRunner(scheduler, Clock.systemUTC()), IntentSettings.defaults(), Clock.systemUTC()));
        String campaign = world.campaign().toString();
        String adventure = world.adventure().toString();

        runtime.waits();
        UUID first = UUID.randomUUID();
        var pending = controller.interpret(request(body(first, 0, WORDS, null)), campaign, adventure);
        assertEquals(202, pending.getStatusCode().value());
        assertEquals("pending", tree(pending).get("status").asText());
        assertEquals(200, controller.read(request(null), campaign, first.toString(), adventure).getStatusCode().value());
        var asked = runtime.seen.getFirst();
        runtime.open.getFirst().complete(asked.asks("Where to?", List.of(IntentTaskPort.reading("go", "To the grove", "MOVE", "d1"),
                IntentTaskPort.reading("stay", "Nowhere", "WAIT"))));
        var question = controller.read(request(null), campaign, first.toString(), adventure);
        assertEquals(200, question.getStatusCode().value());
        assertEquals("clarification", tree(question).get("status").asText());
        assertEquals(JSON.readTree("{\"question\":\"Where to?\",\"readings\":[{\"readingId\":\"go\",\"label\":\"To the grove\"},"
                + "{\"readingId\":\"stay\",\"label\":\"Nowhere\"}]}"), tree(question).get("clarification"));

        UUID second = UUID.randomUUID();
        var proposal = controller.interpret(request(body(second, 0, WORDS, "{\"interpretationId\":\"" + first
                + "\",\"readingId\":\"go\"}")), campaign, adventure);
        assertEquals(200, proposal.getStatusCode().value());
        assertEquals("proposed", tree(proposal).get("status").asText());
        assertEquals(JSON.readTree("{\"commandType\":\"MOVE\",\"payload\":{\"destinationId\":\"grove\"}}"),
                tree(proposal).get("command"));
        assertEquals("proposed", tree(controller.cancel(request("{}"), campaign, second.toString(), adventure)).get("status").asText());
    }

    /** Words, revisions and identities that cannot be used have the codes a command has. */
    @Test
    void refusalsUseTheCodesOfACommand() throws Exception {
        refused(409, "COMMAND_STALE_REVISION", ask(world.adventure(), world.campaign(), body(UUID.randomUUID(), 5, WORDS, null)));
        refused(422, "COMMAND_INVALID", ask(world.adventure(), world.campaign(), body(UUID.randomUUID(), 0, "  ", null)));
        refused(404, "COMMAND_INTERPRETATION_UNKNOWN", ask(world.adventure(), world.campaign(), body(UUID.randomUUID(), 0, WORDS,
                "{\"interpretationId\":\"" + UUID.randomUUID() + "\",\"readingId\":\"go\"}")));
        var foreign = fixture.create();
        for (var scope : List.of(new UUID[] {world.adventure(), UUID.randomUUID()}, new UUID[] {UUID.randomUUID(), world.campaign()},
                new UUID[] {foreign.adventure(), foreign.campaign()})) {
            refused(404, "CAMPAIGN_SCOPE_UNAVAILABLE", ask(scope[0], scope[1], body(UUID.randomUUID(), 0, WORDS, null)));
            refused(404, "CAMPAIGN_SCOPE_UNAVAILABLE", send("GET", path(scope[0], scope[1], "/" + UUID.randomUUID()), null));
            refused(404, "CAMPAIGN_SCOPE_UNAVAILABLE",
                    send("POST", path(scope[0], scope[1], "/" + UUID.randomUUID() + "/cancel"), "{}"));
        }
    }

    /** A body has exactly its four members, and a stop has none. */
    @Test
    void otherBodiesAreRefused() throws Exception {
        String id = UUID.randomUUID().toString();
        String valid = body(UUID.fromString(id), 0, WORDS, null);
        for (String body : List.of("{}", "[]", "null", "", valid.replace(",\"reading\":null", ""), valid.replace("null", "\"go\""),
                valid.replace("null", "{\"interpretationId\":\"" + id + "\"}"),
                valid.replace("null", "{\"interpretationId\":\"" + id + "\",\"readingId\":\"Go there\"}"),
                valid.replace("null", "{\"interpretationId\":\"x\",\"readingId\":\"go\"}"), valid.replace(id, "x"),
                valid.replace(":0,", ":-1,"), valid.replace(":0,", ":\"0\","), valid.replace(":0,", ":0.5,"),
                valid.replace(":0,", ":9223372036854775808,"), valid.replace("\"" + WORDS + "\"", "7"),
                valid.replace("{\"requestId\"", "{\"slot\":\"deliberate\",\"requestId\""),
                valid.replace("{\"requestId\"", "{\"text\":\"b\",\"requestId\""), valid + "x")) {
            refused(400, "COMMAND_INPUT_MALFORMED", ask(world.adventure(), world.campaign(), body));
        }
        refused(413, "COMMAND_BODY_TOO_LARGE", ask(world.adventure(), world.campaign(),
                valid + " ".repeat(InterpretationsController.MAX_BYTES)));
        for (String body : List.of("", "[]", "{\"text\":\"zanzibar\"}", " ".repeat(65))) {
            refused(400, "COMMAND_INPUT_MALFORMED",
                    send("POST", path(world.adventure(), world.campaign(), "/" + id + "/cancel"), body));
        }
        refused(400, "COMMAND_INPUT_MALFORMED", send("GET", path(world.adventure(), world.campaign(), "/not-a-uuid"), null));
        refused(400, "COMMAND_INPUT_MALFORMED", send("POST", "/api/v1/campaigns/" + world.campaign() + "/interpretations", valid));
    }

    /** Asking and stopping need the proof of the browser session, and reading needs the session. */
    @Test
    void theRoutesNeedASession() throws Exception {
        String proof = csrf;
        csrf = "wrong";
        assertEquals(403, ask(world.adventure(), world.campaign(), body(UUID.randomUUID(), 0, WORDS, null)).status());
        assertEquals(403, send("POST", path(world.adventure(), world.campaign(), "/" + UUID.randomUUID() + "/cancel"), "{}")
                .status());
        csrf = proof;
        cookie = "";
        assertEquals(403, send("GET", path(world.adventure(), world.campaign(), "/" + UUID.randomUUID()), null).status());
    }

    // --- helpers -------------------------------------------------------------------------------------------

    private static String path(UUID adventure, UUID campaign, String rest) {
        return "/api/v1/campaigns/" + campaign + "/interpretations" + rest + "?adventureId=" + adventure;
    }

    private Reply ask(UUID adventure, UUID campaign, String body) throws Exception {
        return send("POST", path(adventure, campaign, ""), body);
    }

    private static String body(UUID request, long revision, String text, String reading) {
        return "{\"requestId\":\"" + request + "\",\"expectedRevision\":" + revision + ",\"text\":\"" + text + "\",\"reading\":"
                + reading + "}";
    }

    /** Require exactly this code, so a refusal cannot repeat the words. */
    private static void refused(int status, String code, Reply reply) {
        assertEquals(status, reply.status(), reply.body());
        assertEquals("{\"code\":\"" + code + "\"}", reply.body());
        assertTrue(reply.head().toLowerCase(Locale.ROOT).contains("no-store"), reply.head());
    }

    private static JsonNode tree(ResponseEntity<?> reply) {
        return JSON.valueToTree(reply.getBody());
    }

    /** An admitted request for a controller called without the servlet stack. */
    private static MockHttpServletRequest request(String body) {
        var request = new MockHttpServletRequest();
        request.setAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE, OWNER);
        if (body != null) {
            request.setContent(body.getBytes(StandardCharsets.UTF_8));
        }
        return request;
    }

    /** One request over a bounded loopback socket, so the Host and Origin headers stay the admitted ones. */
    private Reply send(String method, String path, String body) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(10_000);
            byte[] content = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            String head = method + " " + path + " HTTP/1.1\r\nHost: 127.0.0.1:8080\r\nConnection: close\r\n"
                    + "Accept: application/json\r\n" + (cookie.isEmpty() ? "" : "Cookie: " + cookie + "\r\n")
                    + (body == null ? "" : "Origin: http://127.0.0.1:8080\r\nX-CSRF-Token: " + csrf + "\r\n"
                            + "Content-Type: application/json\r\nContent-Length: " + content.length + "\r\n") + "\r\n";
            socket.getOutputStream().write(head.getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().write(content);
            String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
            String[] parts = response.split("\r\n\r\n", 2);
            String text = parts.length > 1 ? parts[1] : "";
            if (parts[0].toLowerCase(Locale.ROOT).contains("transfer-encoding: chunked")) {
                text = joined(text);
            }
            // Chunk sizes count bytes, so the text is decoded as UTF-8 only after the chunks are joined.
            return new Reply(Integer.parseInt(parts[0].split(" ", 3)[1]), parts[0],
                    new String(text.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8));
        }
    }

    /** Remove HTTP chunk framing from a complete body with one character per byte. */
    private static String joined(String framed) {
        var text = new StringBuilder();
        int offset = 0;
        while (offset < framed.length()) {
            int end = framed.indexOf("\r\n", offset);
            int length = Integer.parseInt(framed.substring(offset, end), 16);
            if (length == 0) {
                break;
            }
            text.append(framed, end + 2, end + 2 + length);
            offset = end + 2 + length + 2;
        }
        return text.toString();
    }

    /** Detached HTTP status, raw headers and body. */
    private record Reply(int status, String head, String body) { }
}
