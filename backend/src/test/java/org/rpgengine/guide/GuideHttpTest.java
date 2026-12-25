package org.rpgengine.guide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.commands.RulePackFixture;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.identity.LocalHttpAdmission;
import org.rpgengine.inference.InferenceSlot;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.contract.ContractRunner;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.rpgengine.memory.ContextAssembler;
import org.rpgengine.memory.PackGlossaries;
import org.rpgengine.panels.PlayPanels;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The help route over the real servlet stack and PostgreSQL (P15.3-B): the exact shape of both replies, the language of the
 * campaign, and the refusals of a scope, a question or a body, none of which repeats the question. What an answer may contain is
 * proven by {@code GuideServiceTest}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "engine.http.owner-id=00000000-0000-0000-0000-000000001533")
class GuideHttpTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000001533");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @LocalServerPort private int port;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private PlayPanels panels;
    @Autowired private ContextAssembler context;
    @Autowired private PackGlossaries glossaries;
    @Autowired private NarrationTaskPort runtime;
    @Autowired private InferenceScheduler scheduler;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private RulePackFixture fixture;
    private RulePackFixture.World world;
    private String cookie;
    private String csrf;

    /** Construct the injected fixture; unavailable infrastructure fails context startup. */
    GuideHttpTest() { }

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

    /** The section lists the topics in a fixed shape. The defaults offer no written answer. */
    @Test
    void theSectionHasAFixedShape() throws Exception {
        JsonNode body = JSON.readTree(succeeded(send("GET", path(world.adventure(), world.campaign()), null)));
        assertEquals(List.of("scope", "locale", "mode", "answers", "topics"), names(body));
        assertEquals(JSON.readTree("{\"adventureId\":\"" + world.adventure() + "\",\"campaignId\":\"" + world.campaign()
                + "\",\"stateRevision\":0}"), body.get("scope"));
        assertEquals("en", body.get("locale").asText());
        assertEquals("help", body.get("mode").asText());
        assertEquals("disabled", body.get("answers").asText());
        assertEquals(10, body.get("topics").size());
        assertEquals(List.of("id", "title", "text"), names(body.at("/topics/0")));
        assertEquals("topic:time", body.at("/topics/0/id").asText());
    }

    /** A question gets its entries, topics and knowledge alike, and never the engine's own search words. */
    @Test
    void aQuestionGetsItsEntries() throws Exception {
        String reply = succeeded(ask(world.adventure(), world.campaign(), "{\"question\":\"  How do quests work? \"}"));
        JsonNode body = JSON.readTree(reply);
        assertEquals(List.of("scope", "outcome", "answer", "matches"), names(body));
        assertEquals("help", body.get("outcome").asText());
        assertTrue(body.get("answer").isNull());
        assertEquals(List.of("id", "kind", "title", "text"), names(body.at("/matches/0")));
        assertEquals("topic:quests", body.at("/matches/0/id").asText());
        assertEquals("topic", body.at("/matches/0/kind").asText());
        assertFalse(reply.contains("keywords") || reply.contains("definition"), reply);

        JsonNode place = JSON.readTree(succeeded(ask(world.adventure(), world.campaign(), "{\"question\":\"Where am I?\"}")));
        assertEquals("place:here", place.at("/matches/0/id").asText());
        assertEquals("knowledge", place.at("/matches/0/kind").asText());
        JsonNode nothing = JSON.readTree(succeeded(ask(world.adventure(), world.campaign(), "{\"question\":\"zeppelin\"}")));
        assertEquals("[]", nothing.get("matches").toString());
        assertEquals(0, jdbc.queryForObject("select state_revision from campaign where id = ?", Integer.class, world.campaign()));
    }

    /** The help speaks the campaign's language, whatever the owner's profile says, and accepts accents. */
    @Test
    void theHelpSpeaksTheCampaignLanguage() throws Exception {
        UUID italian = creation.create(OWNER, world.adventure(), new CampaignCreationService.Request(UUID.randomUUID(),
                world.revision(), "Campagna", SupportedLocale.IT,
                new CharacterChoices("Aria", "surveyor", Map.of(), Map.of(), null, null))).campaignId();
        JsonNode section = JSON.readTree(succeeded(send("GET", path(world.adventure(), italian), null)));
        assertEquals("it", section.get("locale").asText());
        assertEquals("Il tempo nel mondo", section.at("/topics/0/title").asText());
        JsonNode reply = JSON.readTree(succeeded(ask(world.adventure(), italian, "{\"question\":\"È la verità?\"}")));
        assertEquals("topic:knowledge", reply.at("/matches/0/id").asText());
        assertEquals("Ciò che il tuo personaggio sa", reply.at("/matches/0/title").asText());
    }

    /** Unknown, mismatched and foreign scopes are one answer for both methods; a session and its proof are required. */
    @Test
    void otherScopesAreRefused() throws Exception {
        var foreign = fixture.create();
        for (String path : List.of(path(world.adventure(), UUID.randomUUID()), path(UUID.randomUUID(), world.campaign()),
                path(foreign.adventure(), world.campaign()), path(foreign.adventure(), foreign.campaign()))) {
            refused(404, "CAMPAIGN_SCOPE_UNAVAILABLE", send("GET", path, null));
            refused(404, "CAMPAIGN_SCOPE_UNAVAILABLE", send("POST", path, "{\"question\":\"Where am I?\"}"));
        }
        for (String path : List.of("/api/v1/campaigns/not-a-uuid/guide?adventureId=" + world.adventure(),
                "/api/v1/campaigns/" + world.campaign() + "/guide", "/api/v1/campaigns/" + world.campaign()
                + "/guide?adventureId=x")) {
            refused(400, "CAMPAIGN_READ_INPUT_INVALID", send("GET", path, null));
        }
        csrf = "wrong";
        assertEquals(403, ask(world.adventure(), world.campaign(), "{\"question\":\"Where am I?\"}").status());
        cookie = "";
        assertEquals(403, send("GET", path(world.adventure(), world.campaign()), null).status());
    }

    /** The body is one bounded question and nothing else. */
    @Test
    void otherBodiesAreRefused() throws Exception {
        String longest = "a".repeat(GuideService.MAX_QUESTION);
        for (String body : List.of("{}", "[]", "null", "\"zeppelin\"", "{\"question\":null}", "{\"question\":7}",
                "{\"question\":\"  \"}", "{\"question\":\"zeppelin\\nnow\"}", "{\"question\":\"" + longest + "a\"}",
                "{\"question\":\"zeppelin\",\"slot\":\"deliberate\"}", "{\"question\":\"zeppelin\",\"question\":\"b\"}",
                "{\"question\":\"zeppelin\"", "question: zeppelin")) {
            refused(400, "CAMPAIGN_READ_INPUT_INVALID", ask(world.adventure(), world.campaign(), body));
        }
        succeeded(ask(world.adventure(), world.campaign(), "{\"question\":\"" + longest + "\"}"));
        refused(413, "COMMAND_BODY_TOO_LARGE", ask(world.adventure(), world.campaign(),
                "{\"question\":\"zeppelin\"}" + " ".repeat(GuideController.MAX_BYTES)));
    }

    /** With the help off the section says so without topics, and a question finds nothing to answer it. */
    @Test
    void theHelpCanBeOff() {
        var off = new GuideController(new GuideService(panels, jdbc, context, glossaries, runtime,
                new ContractRunner(scheduler, Clock.systemUTC()),
                new GuideSettings(GuideSettings.Mode.OFF, InferenceSlot.STANDARD, Duration.ofSeconds(30))));
        JsonNode section = JSON.valueToTree(off.read(request(null), world.campaign().toString(),
                world.adventure().toString()).getBody());
        assertEquals("off", section.get("mode").asText());
        assertEquals("[]", section.get("topics").toString());
        ResponseEntity<?> refused = off.ask(request("{\"question\":\"Where am I?\"}"), world.campaign().toString(),
                world.adventure().toString());
        assertEquals(404, refused.getStatusCode().value());
        assertEquals(Map.of("code", "CAMPAIGN_SCOPE_UNAVAILABLE"), refused.getBody());
    }

    /** A written answer has its own fixed shape. */
    @Test
    void aWrittenAnswerHasAFixedShape() {
        var scope = new PlayPanels.Scope(new UUID(0, 1), new UUID(0, 2), new UUID(0, 3), 4);
        var answer = new GuideService.Answer("You stand here.", true, List.of(new GuideService.Source("place:here", "Where you are")),
                List.of(new GuideService.Source("action:talk", "Write what you want to say")));
        assertEquals("{\"scope\":{\"adventureId\":\"" + scope.adventureId() + "\",\"campaignId\":\"" + scope.campaignId()
                + "\",\"stateRevision\":4},\"outcome\":\"answered\",\"answer\":{\"text\":\"You stand here.\",\"uncertain\":true,"
                + "\"sources\":[{\"id\":\"place:here\",\"label\":\"Where you are\"}],\"suggestions\":[{\"id\":\"action:talk\","
                + "\"label\":\"Write what you want to say\"}]},\"matches\":[]}", JSON.writeValueAsString(GuideController.body(
                        new GuideService.Reply(scope, GuideService.Outcome.ANSWERED, answer, List.of()))));
        assertEquals("busy", GuideController.body(new GuideService.Reply(scope, GuideService.Outcome.BUSY, null, List.of()))
                .get("outcome"));
    }

    // --- helpers -------------------------------------------------------------------------------------------

    private static String path(UUID adventure, UUID campaign) {
        return "/api/v1/campaigns/" + campaign + "/guide?adventureId=" + adventure;
    }

    private Reply ask(UUID adventure, UUID campaign, String body) throws Exception {
        return send("POST", path(adventure, campaign), body);
    }

    private static String succeeded(Reply reply) {
        assertEquals(200, reply.status(), reply.body());
        return reply.body();
    }

    /** Require exactly this code, so a refusal cannot repeat what was asked. */
    private static void refused(int status, String code, Reply reply) {
        assertEquals(status, reply.status(), reply.body());
        assertEquals("{\"code\":\"" + code + "\"}", reply.body());
    }

    private static List<String> names(JsonNode node) {
        return List.copyOf(node.propertyNames());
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
