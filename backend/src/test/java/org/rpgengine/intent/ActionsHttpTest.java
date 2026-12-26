package org.rpgengine.intent;

import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.commands.CommandExecutionService;
import org.rpgengine.commands.OperationAdmissionService;
import org.rpgengine.commands.RulePackFixture;
import org.rpgengine.commands.TypedCommand;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The action listing over the real servlet stack and PostgreSQL: its exact shape, names in the campaign's language, the
 * reasons when nothing can be done, scope refusals and what it never names. That a listed option is one admission accepts is
 * proven by {@code ExplorationOptionsTest}, which also covers a paused campaign.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "engine.http.owner-id=00000000-0000-0000-0000-000000000088")
class ActionsHttpTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000088");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @LocalServerPort private int port;
    @Autowired private CommandExecutionService executions;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private RulePackFixture fixture;
    private RulePackFixture.World world;
    private String cookie;

    /** Construct the injected fixture; unavailable infrastructure fails context startup. */
    ActionsHttpTest() { }

    /** Create the fixture's campaign for the configured owner and open a browser session. */
    @BeforeEach
    void prepare() throws Exception {
        clear();
        jdbc.update("insert into identity_owner_profile (id, display_name, ui_locale, created_at, updated_at) "
                + "values (?, 'Owner', 'en', now(), now())", OWNER);
        fixture = new RulePackFixture(registry, creation, entities, manager);
        world = fixture.create(OWNER);
        cookie = "";
        cookie = get("/api/v1/session").headers().lines()
                .filter(line -> line.toLowerCase(java.util.Locale.ROOT).startsWith("set-cookie:"))
                .findFirst().orElseThrow().substring("set-cookie:".length()).strip().split(";", 2)[0];
    }

    /** Remove disposable test rows, preserving production constraints and triggers. */
    @AfterEach
    void clear() {
        RulePackFixture.clear(jdbc);
    }

    /** Field names and their order are the contract of the page's strict parser. */
    @Test
    void listsTheOptionsInAFixedShape() throws Exception {
        JsonNode body = listing(world.campaign());
        assertEquals(List.of("scope", "locale", "available", "reason", "interpretation", "self", "destinations", "people",
                "topics", "pledges", "promises", "meetings", "contests", "abilities", "items", "quests", "rests", "activities", "wait",
                "romance", "moment"), names(body));
        assertEquals(JSON.readTree("{\"adventureId\":\"" + world.adventure() + "\",\"campaignId\":\"" + world.campaign()
                + "\",\"contentRevisionId\":\"" + world.revision() + "\",\"stateRevision\":0}"), body.get("scope"));
        assertEquals(List.of("adventureId", "campaignId", "contentRevisionId", "stateRevision"), names(body.get("scope")));
        assertEquals("en", body.get("locale").asText());
        assertTrue(body.get("available").asBoolean());
        assertTrue(body.get("reason").isNull());
        assertEquals("unavailable", body.get("interpretation").asText(), "the test context has no runtime");
        assertEquals("{\"actorId\":\"" + world.player() + "\",\"name\":\"Player\"}", body.get("self").toString());
        assertEquals("[{\"destinationId\":\"grove\",\"name\":{\"text\":\"Lantern Grove\",\"locale\":\"en\",\"fallback\":false},"
                + "\"travelSeconds\":1800}]", body.get("destinations").toString());
        assertEquals("[{\"actorId\":\"" + world.warden() + "\",\"name\":\"Warden\"}]", body.get("people").toString());
        assertEquals("[]", body.get("topics").toString());
        assertEquals("[{\"actorId\":\"" + world.warden() + "\",\"comingBack\":true,\"quests\":[\"survey\",\"test:dep#survey\"],"
                + "\"maxSeconds\":2592000}]", body.get("pledges").toString());
        assertEquals("[]", body.get("promises").toString());
        assertEquals("[]", body.get("meetings").toString(), "nobody in this pack meets the player");
        assertEquals("[]", body.get("contests").toString(), "and there is nothing to win anybody over for");
        assertEquals("{\"abilityId\":\"focus\",\"name\":{\"text\":\"Ability focus\",\"locale\":\"en\",\"fallback\":false},"
                + "\"targetPolicy\":\"single\",\"maxTargets\":1,\"costs\":[{\"resourceKey\":\"vigor\",\"amount\":3}],"
                + "\"blocked\":null}", ability(body, "focus").toString());
        assertEquals("COMMAND_PREREQUISITE_UNMET", ability(body, "rally").get("blocked").asText());
        assertEquals("COMMAND_RESOURCE_INSUFFICIENT", ability(body, "volley").get("blocked").asText());
        assertEquals("[{\"itemId\":\"" + kit() + "\",\"definitionId\":\"kit\",\"name\":{\"text\":\"Trail Kit\",\"locale\":\"en\","
                + "\"fallback\":false},\"quantity\":1,\"worn\":false,\"use\":null,\"wear\":null,\"giveable\":true}]",
                body.get("items").toString());
        assertEquals("[{\"questId\":\"survey\",\"name\":{\"text\":\"Find the Waystone\",\"locale\":\"en\",\"fallback\":false},"
                + "\"step\":\"accept\"},{\"questId\":\"test:dep#survey\",\"name\":null,\"step\":\"accept\"}]",
                body.get("quests").toString(), "a dependency's quest is offered as well, without a public name");
        assertEquals("[{\"restId\":\"breath\",\"name\":{\"text\":\"Rest\",\"locale\":\"en\",\"fallback\":false},\"seconds\":600,"
                + "\"interruptionPercent\":0,\"restores\":[{\"resourceKey\":\"vigor\",\"amount\":2}]}]",
                body.get("rests").toString());
        assertEquals("[]", body.get("activities").toString());
        assertEquals("{\"maxSeconds\":14400}", body.get("wait").toString());
        assertTrue(body.get("romance").isNull(), "nobody in this pack can be interested");
        assertTrue(body.get("moment").isNull(), "this pack has no moment");
    }

    /** An open promise is listed under the identity the panels give it, with the exact words and nothing the page does not need. */
    @Test
    void listsAnOpenPromiseWithSomebodyHere() throws Exception {
        var promising = new TypedCommand.Speak(world.warden(), "I will guard the gate.", null,
                new TypedCommand.Promise(TypedCommand.Promise.Kept.WORD, null, null));
        executions.execute(OWNER, world.adventure(), world.campaign(), new OperationAdmissionService.Command(
                UUID.randomUUID().toString(), 0, promising.type(), promising.payload()));
        UUID promise = jdbc.queryForObject("select id from actor_commitment where campaign_id = ?", UUID.class, world.campaign());
        assertEquals("[{\"commitmentId\":\"" + promise + "\",\"actorId\":\"" + world.warden() + "\",\"owed\":true,"
                + "\"words\":\"I will guard the gate.\",\"locale\":\"en\",\"keepable\":true,\"debt\":false}]",
                listing(world.campaign()).get("promises").toString());
    }

    /** A blocked link, a secret place, an unlinked one and a concealed person are absent from the whole body. */
    @Test
    void neverNamesWhatThePlayerDoesNotKnow() throws Exception {
        String body = get(path(world.adventure(), world.campaign())).body();
        for (String hidden : List.of("ridge", "cellar", "tower", "lurker", "Lurker", "dep-breath",
                world.lurker().toString())) {
            assertFalse(body.contains(hidden), hidden);
        }
    }

    /** Names use the campaign's language and say when only the source text exists; a dependency's definition has none. */
    @Test
    void namesUseTheCampaignsLanguage() throws Exception {
        UUID italian = creation.create(OWNER, world.adventure(), new CampaignCreationService.Request(UUID.randomUUID(),
                world.revision(), "Campagna", SupportedLocale.IT,
                new CharacterChoices("Aria", "surveyor", Map.of(), Map.of(), null, null))).campaignId();
        JsonNode body = listing(italian);
        assertEquals("it", body.get("locale").asText());
        assertEquals("{\"text\":\"Boschetto delle lanterne\",\"locale\":\"it\",\"fallback\":false}",
                body.at("/destinations/0/name").toString());
        assertEquals("{\"text\":\"Riprendere fiato\",\"locale\":\"it\",\"fallback\":false}",
                ability(body, "steady").get("name").toString());
        assertEquals("{\"text\":\"Ability focus\",\"locale\":\"en\",\"fallback\":true}",
                ability(body, "focus").get("name").toString());
        assertTrue(ability(body, "test:dep#steady").get("name").isNull());
    }

    /** A fight and a decision the engine cannot answer empty the listing and say why, with the command's own code. */
    @Test
    void saysWhyNothingCanBeDone() throws Exception {
        jdbc.update("update campaign set mode = 'ENCOUNTER', row_version = row_version + 1 where id = ?", world.campaign());
        unavailable("COMMAND_MODE_ILLEGAL");
        jdbc.update("update campaign set mode = 'EXPLORATION', pending_decision = '{}'::jsonb, "
                + "row_version = row_version + 1 where id = ?", world.campaign());
        unavailable("COMMAND_DECISION_UNAVAILABLE");
    }

    /** Unknown, mismatched and foreign scopes are one answer; malformed identities and a missing session are refused. */
    @Test
    void refusesOtherScopesAndBadInput() throws Exception {
        var foreign = fixture.create();
        for (String path : List.of(path(world.adventure(), UUID.randomUUID()), path(UUID.randomUUID(), world.campaign()),
                path(foreign.adventure(), world.campaign()), path(foreign.adventure(), foreign.campaign()))) {
            var hidden = get(path);
            assertEquals(404, hidden.status(), path);
            assertEquals("{\"code\":\"CAMPAIGN_SCOPE_UNAVAILABLE\"}", hidden.body());
        }
        for (String path : List.of("/api/v1/campaigns/not-a-uuid/actions?adventureId=" + world.adventure(),
                "/api/v1/campaigns/" + world.campaign() + "/actions",
                "/api/v1/campaigns/" + world.campaign() + "/actions?adventureId=x")) {
            var malformed = get(path);
            assertEquals(400, malformed.status(), path);
            assertEquals("{\"code\":\"CAMPAIGN_READ_INPUT_INVALID\"}", malformed.body());
        }
        cookie = "";
        assertEquals(403, get(path(world.adventure(), world.campaign())).status());
    }

    /** Require an empty listing with this reason. */
    private void unavailable(String code) throws Exception {
        JsonNode body = listing(world.campaign());
        assertFalse(body.get("available").asBoolean());
        assertEquals(code, body.get("reason").asText());
        assertTrue(body.get("self").isNull() && body.get("wait").isNull() && body.get("romance").isNull()
                && body.get("moment").isNull());
        for (String list : List.of("destinations", "people", "topics", "pledges", "promises", "meetings", "contests", "abilities",
                "items", "quests", "rests", "activities")) {
            assertEquals("[]", body.get(list).toString(), list);
        }
    }

    /** Read a campaign's listing, which must succeed. */
    private JsonNode listing(UUID campaign) throws Exception {
        var reply = get(path(world.adventure(), campaign));
        assertEquals(200, reply.status(), reply.body());
        return JSON.readTree(reply.body());
    }

    /** The one item the player starts with. */
    private UUID kit() {
        return jdbc.queryForObject("select id from item_instance where campaign_id = ? and actor_id = ?", UUID.class,
                world.campaign(), world.player());
    }

    /** The listed ability with this ID. */
    private static JsonNode ability(JsonNode body, String id) {
        for (JsonNode ability : body.get("abilities")) {
            if (ability.get("abilityId").asText().equals(id)) {
                return ability;
            }
        }
        throw new AssertionError("ability not listed: " + id);
    }

    /** Member names in wire order. */
    private static List<String> names(JsonNode node) {
        return List.copyOf(node.propertyNames());
    }

    /** Listing path of one scope. */
    private static String path(UUID adventure, UUID campaign) {
        return "/api/v1/campaigns/" + campaign + "/actions?adventureId=" + adventure;
    }

    /** Send a GET over a raw socket, so the Host header stays the configured local authority on any port. */
    private Reply get(String path) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(10_000);
            socket.getOutputStream().write(("GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1:8080\r\nConnection: close\r\n"
                    + (cookie.isEmpty() ? "" : "Cookie: " + cookie + "\r\n") + "\r\n").getBytes(StandardCharsets.US_ASCII));
            String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
            String[] parts = response.split("\r\n\r\n", 2);
            String body = parts[1];
            if (parts[0].toLowerCase(java.util.Locale.ROOT).contains("transfer-encoding: chunked")) {
                var decoded = new StringBuilder();
                int offset = 0;
                while (true) {
                    int end = body.indexOf("\r\n", offset);
                    int length = Integer.parseInt(body.substring(offset, end), 16);
                    if (length == 0) {
                        break;
                    }
                    decoded.append(body, end + 2, end + 2 + length);
                    offset = end + 2 + length + 2;
                }
                body = decoded.toString();
            }
            return new Reply(Integer.parseInt(parts[0].split(" ", 3)[1]), parts[0],
                    new String(body.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8));
        }
    }

    /** Detached HTTP status, raw headers and body. */
    private record Reply(int status, String headers, String body) { }
}
