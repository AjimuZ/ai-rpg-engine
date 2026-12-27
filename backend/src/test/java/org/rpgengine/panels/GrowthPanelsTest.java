package org.rpgengine.panels;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.adventure.AdventureWorkspace;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.characters.ArmoryPack;
import org.rpgengine.combat.EncounterPack;
import org.rpgengine.combat.EncounterWriter;
import org.rpgengine.commands.CommandExecutionService;
import org.rpgengine.commands.OperationAdmissionService;
import org.rpgengine.commands.OperationStatus;
import org.rpgengine.commands.TypedCommand;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.content.PackStaging;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real PostgreSQL and servlet acceptance of growth and loot in the player panels (P13.6-F, QA-15) on the sealed growth fixture.
 * The panels show the committed standing and every choice with the price and the refusal the command itself would decide, and
 * list a lot exactly while {@code CLAIM_LOOT} would accept it. Content without carried items or progression shows neither.
 */
@DirtiesContext
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "engine.http.owner-id=00000000-0000-0000-0000-000000001366",
        "engine.stream.hold-ms=100", "engine.stream.poll-ms=50"})
class GrowthPanelsTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000001366");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @LocalServerPort private int port;
    @Autowired private CommandExecutionService executions;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private UUID adventure;
    private UUID content;
    private UUID campaign;
    private UUID player;
    private long revision;
    private String cookie;

    /** Construct the injected fixture; unavailable infrastructure fails context startup. */
    GrowthPanelsTest() { }

    /** Create an English campaign at the trailhead from the pack that declares progression, and open a browser session. */
    @BeforeEach
    void prepare() throws Exception {
        start(EncounterPack.progression());
        var session = get("/api/v1/session");
        cookie = session.headers().lines().filter(line -> line.toLowerCase().startsWith("set-cookie:"))
                .findFirst().orElseThrow().substring("set-cookie:".length()).strip().split(";", 2)[0];
    }

    /** Remove disposable rows, preserving production constraints. */
    @AfterEach
    void clear() {
        jdbc.execute("truncate campaign_story_memory, campaign_romance, book_page_mark, actor_episode, actor_life_change, "
                + "encounter_participant, encounter, quest_objective, quest_state, location_visit, item_creation, "
                + "equipment_assignment, actor_condition, ai_session_record, memory_invalidation, memory_summary, "
                + "memory_summary_job, relationship_change, faction_clock_change, learned_recipe, canon_correction, "
                + "actor_commitment, actor_sighting, knowledge_belief, knowledge_claim, inference_task, "
                + "narration_publication, presentation_event, presentation_job, campaign_stream_message, campaign_stream_head, "
                + "campaign_known_fact, campaign_known_quest, campaign_creation, character_state, item_instance, "
                + "learned_ability, plan_activation, plan_disposition, plan_admission, plan_dependency, quest_plan_artifact, "
                + "ai_job_attempt, ai_job, planning_snapshot, query_epoch, campaign_mutation_lease, operation_random_draw, "
                + "campaign_random_seed, canonical_outbox, campaign_checkpoint, reward_settlement, campaign_event, "
                + "operation_journal, actor_resource, actor, presentation_campaign_settings, campaign, "
                + "content_revision_report, content_revision_file, content_revision, adventure_workspace, "
                + "identity_owner_profile");
    }

    /** A new character is at level one with no points, and sees what every choice costs, leads to and still needs. */
    @Test
    void aNewCharacterSeesEveryChoiceWithItsPrice() throws Exception {
        JsonNode growth = panels().get("advancement");
        assertEquals(1, growth.get("level").asInt());
        assertTrue(growth.get("maxLevel").isNull());
        assertEquals(0, growth.get("experience").asLong());
        assertEquals(0, growth.get("levelStart").asLong());
        assertEquals(100, growth.get("nextLevel").asLong());
        assertEquals(0, growth.get("trainingPoints").asInt());
        assertEquals(0, growth.get("attributePoints").asInt());
        assertEquals(List.of("attribute awareness", "attribute might", "skill bladework", "skill fieldwork",
                "ability master-riposte", "ability riposte"), choices(growth));
        assertEquals(JSON.readTree("{\"kind\":\"attribute\",\"id\":\"might\",\"name\":{\"text\":\"Might\",\"locale\":\"en\","
                + "\"fallback\":false},\"from\":2,\"to\":3,\"trainingCost\":0,\"attributeCost\":1,"
                + "\"refusal\":\"NO_ATTRIBUTE_POINT\",\"needs\":[]}"), choice(growth, "might"));
        JsonNode bladework = choice(growth, "bladework");
        assertEquals("Bladework", bladework.at("/name/text").asText());
        assertEquals(List.of(2, 3, 3, 0), numbers(bladework));
        assertEquals("RANK_CAP", bladework.get("refusal").asText(), "level one allows rank two");
        JsonNode fieldwork = choice(growth, "fieldwork");
        assertEquals(List.of(1, 2, 2, 0), numbers(fieldwork));
        assertEquals("NOT_ENOUGH_TRAINING", fieldwork.get("refusal").asText());
        // An ability names each of its needs, met or not.
        JsonNode riposte = choice(growth, "riposte");
        assertEquals("Riposte", riposte.at("/name/text").asText());
        assertEquals(List.of(0, 1, 1, 0), numbers(riposte));
        assertEquals("NOT_ENOUGH_TRAINING", riposte.get("refusal").asText());
        assertEquals(List.of("skill bladework 2 true", "ability steady 1 true"), needs(riposte));
        assertEquals("Catch Breath", riposte.at("/needs/1/name/text").asText());
        JsonNode master = choice(growth, "master-riposte");
        assertEquals("PREREQUISITE_MISSING", master.get("refusal").asText());
        assertEquals(List.of("skill bladework 3 false"), needs(master));
    }

    /**
     * After an award the panel offers what the points can buy, and each purchase takes exactly the price it showed. A learned
     * ability leaves the choices and appears with the abilities.
     */
    @Test
    void pointsAreShownAndSpentAtTheShownPrice() throws Exception {
        force("experience = 90");
        win();
        JsonNode reached = panels().get("advancement");
        assertEquals(List.of(2, 110, 100, 300, 1, 1), List.of(reached.get("level").asInt(), reached.get("experience").asInt(),
                reached.get("levelStart").asInt(), reached.get("nextLevel").asInt(), reached.get("trainingPoints").asInt(),
                reached.get("attributePoints").asInt()));
        assertEquals(List.of("awareness", "might", "riposte"), available(reached));
        assertEquals("NOT_ENOUGH_TRAINING", choice(reached, "bladework").get("refusal").asText(), "level two allows rank three");

        execute(new TypedCommand.AdvanceCharacter("ability", "riposte"));
        JsonNode learned = panels();
        assertSpent(reached, learned.get("advancement"), choice(reached, "riposte"));
        assertFalse(choices(learned.get("advancement")).contains("ability riposte"));
        assertTrue(ids(learned.get("abilities"), "id").contains("riposte"), learned.get("abilities").toString());

        execute(new TypedCommand.AdvanceCharacter("attribute", "might"));
        JsonNode raised = panels().get("advancement");
        assertSpent(learned.get("advancement"), raised, choice(learned.get("advancement"), "might"));
        assertEquals(List.of(3, 4, 0, 1), numbers(choice(raised, "might")));
        assertEquals(List.of(), available(raised), "nothing is left to spend");
    }

    /** A rank at its limit and a level at the content's highest say so: no next threshold, and a refusal instead of an offer. */
    @Test
    void limitsAreShown() throws Exception {
        var files = new TreeMap<>(EncounterPack.progression());
        String growth = new String(files.get("progression.json"), StandardCharsets.UTF_8);
        String data = "\"data\":{";
        assertTrue(growth.contains(data));
        files.put("progression.json", growth.replace(data, data + "\"maxLevel\":2,").getBytes(StandardCharsets.UTF_8));
        start(files);
        force("experience = 5000, level = 2, training_points = 1, attribute_points = 1, attributes = "
                + "jsonb_set(attributes, '{might}', '4'), skills = jsonb_set(skills, '{bladework}', '3')");
        JsonNode advancement = panels().get("advancement");
        assertEquals(2, advancement.get("maxLevel").asInt());
        assertEquals(100, advancement.get("levelStart").asLong());
        assertTrue(advancement.get("nextLevel").isNull());
        assertEquals("ATTRIBUTE_CAP", choice(advancement, "might").get("refusal").asText());
        assertEquals("RANK_CAP", choice(advancement, "bladework").get("refusal").asText());
        assertEquals(List.of("skill bladework 3 true"), needs(choice(advancement, "master-riposte")));
        assertEquals(List.of("awareness", "master-riposte", "riposte"), available(advancement));
    }

    /** What a defeated opponent carried is listed at the place of the fight until it is taken, and never during a fight. */
    @Test
    void lotsAreListedWhileTheyCanBeClaimed() throws Exception {
        assertEquals(List.of(), lots(), "nobody has fallen yet");
        UUID fight = win();
        JsonNode loot = panels().get("loot");
        assertEquals(JSON.readTree("[{\"encounterId\":\"" + fight + "\",\"lotId\":\"dummy-purse\",\"holder\":{\"text\":\"Dummy\","
                + "\"locale\":\"en\",\"fallback\":false},\"definitionId\":\"coin\",\"name\":{\"text\":\"Coin\",\"locale\":\"en\","
                + "\"fallback\":false},\"quantity\":7},{\"encounterId\":\"" + fight + "\",\"lotId\":\"dummy-blade\",\"holder\":"
                + "{\"text\":\"Dummy\",\"locale\":\"en\",\"fallback\":false},\"definitionId\":\"greatsword\",\"name\":{\"text\":"
                + "\"Greatsword\",\"locale\":\"en\",\"fallback\":false},\"quantity\":1}]"), loot);

        execute(new TypedCommand.Move("grove"));
        assertEquals(List.of(), lots(), "they lie at the trailhead");
        execute(new TypedCommand.Move("trailhead"));
        assertEquals(List.of("dummy-purse", "dummy-blade"), lots());

        execute(new TypedCommand.ClaimLoot(fight, "dummy-purse"));
        assertEquals(List.of("dummy-blade"), lots());
        begin();
        assertEquals(List.of(), lots(), "a claim is refused during a fight");
        assertTrue(panels().has("advancement"), "the standing stays readable");
    }

    /** Names follow the campaign's language and say when the pack has no translation. */
    @Test
    void namesFollowTheCampaignLanguage() throws Exception {
        create(SupportedLocale.IT);
        win();
        JsonNode panels = panels();
        assertEquals("it", panels.get("locale").asText());
        for (JsonNode name : List.of(choice(panels.get("advancement"), "might").get("name"),
                choice(panels.get("advancement"), "riposte").get("name"), panels.at("/advancement/choices/4/needs/0/name"),
                panels.at("/loot/0/name"), panels.at("/loot/0/holder"))) {
            assertEquals("en", name.get("locale").asText(), name.toString());
            assertTrue(name.get("fallback").asBoolean(), name.toString());
        }
    }

    /** Each block belongs to its own declaration: opponents can carry items in content that has no levels. */
    @Test
    void eachBlockAppearsOnlyWhereContentDeclaresIt() throws Exception {
        start(EncounterPack.tactics());
        JsonNode plain = panels();
        assertFalse(plain.has("advancement"));
        assertFalse(plain.has("loot"));

        var files = new TreeMap<>(EncounterPack.tactics());
        String encounters = new String(files.get("encounters.json"), StandardCharsets.UTF_8);
        String dummy = "{\"id\":\"dummy\",";
        assertTrue(encounters.contains(dummy));
        files.put("encounters.json", encounters.replaceFirst(java.util.regex.Pattern.quote(dummy), java.util.regex.Matcher
                .quoteReplacement(dummy + "\"carries\":[{\"id\":\"purse\",\"item\":\"coin\",\"quantity\":2}],"))
                .getBytes(StandardCharsets.UTF_8));
        start(files);
        JsonNode carried = panels();
        assertFalse(carried.has("advancement"));
        assertEquals(0, carried.get("loot").size());
    }

    /** Reading the blocks writes nothing and answers the same bytes until a command commits. */
    @Test
    void readingIsFree() throws Exception {
        win();
        var before = tables();
        String first = body();
        assertEquals(first, body());
        assertEquals(before, tables(), "a panel read wrote a row");
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    /** Register a pack for the configured owner and create an English campaign from it through production code. */
    private void start(Map<String, byte[]> files) throws Exception {
        clear();
        jdbc.update("insert into identity_owner_profile (id, display_name, ui_locale, created_at, updated_at) "
                + "values (?, 'Owner', 'en', now(), now())", OWNER);
        adventure = new TransactionTemplate(manager).execute(status -> {
            var workspace = AdventureWorkspace.create(OWNER, "Growth", "growth", SupportedLocale.EN, Instant.now());
            entities.persist(workspace);
            return workspace.getId();
        });
        content = registry.register(adventure, new PackStaging(PackStaging.Limits.standard())
                .archive(new ByteArrayInputStream(ArmoryPack.zip(files)))).revisionId();
        create(SupportedLocale.EN);
    }

    /** Make a new campaign of the registered pack the current one. */
    private void create(SupportedLocale locale) {
        var created = creation.create(OWNER, adventure, new CampaignCreationService.Request(UUID.randomUUID(), content,
                "Campaign", locale, new CharacterChoices("Player", "surveyor", Map.of(), Map.of(), null, null)));
        campaign = created.campaignId();
        player = created.actorId();
        revision = 0;
    }

    /** Enter {@code close-rush} and reach the player's first decision. */
    private void begin() {
        execute(new TypedCommand.Engage("close-rush", null));
        execute(new TypedCommand.RollInitiative());
        assertTrue(EncounterWriter.state(jdbc, campaign).orElseThrow().playerDecision());
    }

    /** Defeat the dummy of {@code close-rush}, settle the fight and return its identity. */
    private UUID win() {
        begin();
        UUID fight = EncounterWriter.active(jdbc, campaign).orElseThrow().id();
        jdbc.update("update encounter_participant set health_current = 1, row_version = row_version + 1 "
                + "where participant_id = 'dummy' and encounter_id = ?", fight);
        execute(new TypedCommand.Strike("sword", "dummy"));
        execute(new TypedCommand.SettleEncounter(fight));
        return fight;
    }

    private void execute(TypedCommand command) {
        var execution = executions.execute(OWNER, adventure, campaign, new OperationAdmissionService.Command(
                UUID.randomUUID().toString(), revision, command.type(), command.payload()));
        assertEquals(OperationStatus.COMMITTED, execution.operation().status(), command.toString());
        revision = execution.operation().committedRevision();
    }

    /** Set columns of the player's stored record, as an earlier award or purchase would have left them. */
    private void force(String assignments) {
        jdbc.update("update character_state set " + assignments + ", row_version = row_version + 1 where campaign_id = ? "
                + "and actor_id = ?", campaign, player);
    }

    /** The purchase took the price its choice showed and nothing else. */
    private static void assertSpent(JsonNode before, JsonNode after, JsonNode choice) {
        assertEquals(before.get("trainingPoints").asInt() - choice.get("trainingCost").asInt(),
                after.get("trainingPoints").asInt());
        assertEquals(before.get("attributePoints").asInt() - choice.get("attributeCost").asInt(),
                after.get("attributePoints").asInt());
        assertEquals(before.get("experience"), after.get("experience"));
        assertEquals(before.get("level"), after.get("level"));
    }

    /** The choices as {@code <kind> <id>}, in reply order. */
    private static List<String> choices(JsonNode growth) {
        var result = new ArrayList<String>();
        growth.get("choices").forEach(choice -> result.add(choice.get("kind").asText() + " " + choice.get("id").asText()));
        return result;
    }

    /** The identities of the choices without a refusal, in reply order. */
    private static List<String> available(JsonNode growth) {
        var result = new ArrayList<String>();
        growth.get("choices").forEach(choice -> {
            if (choice.get("refusal").isNull()) {
                result.add(choice.get("id").asText());
            }
        });
        return result;
    }

    private static JsonNode choice(JsonNode growth, String id) {
        for (JsonNode choice : growth.get("choices")) {
            if (id.equals(choice.get("id").asText())) {
                return choice;
            }
        }
        throw new AssertionError("no choice " + id + " in " + growth);
    }

    /** A choice's from, to, training cost and attribute cost. */
    private static List<Integer> numbers(JsonNode choice) {
        return List.of(choice.get("from").asInt(), choice.get("to").asInt(), choice.get("trainingCost").asInt(),
                choice.get("attributeCost").asInt());
    }

    /** A choice's needs as {@code <kind> <id> <rank> <met>}, in reply order. */
    private static List<String> needs(JsonNode choice) {
        var result = new ArrayList<String>();
        choice.get("needs").forEach(need -> result.add(need.get("kind").asText() + " " + need.get("id").asText() + " "
                + need.get("rank").asInt() + " " + need.get("met").asBoolean()));
        return result;
    }

    /** The listed lots by identity, in reply order. */
    private List<String> lots() throws Exception {
        return ids(panels().get("loot"), "lotId");
    }

    private static List<String> ids(JsonNode list, String field) {
        var result = new ArrayList<String>();
        list.forEach(node -> result.add(node.get(field).asText()));
        return result;
    }

    private Map<String, List<String>> tables() {
        var snapshot = new LinkedHashMap<String, List<String>>();
        for (String table : List.of("campaign", "campaign_event", "operation_journal", "actor", "actor_resource",
                "character_state", "learned_ability", "item_instance", "item_creation", "reward_settlement", "encounter",
                "encounter_participant", "query_epoch", "operation_random_draw")) {
            snapshot.put(table, jdbc.queryForList("select to_jsonb(t)::text from " + table + " t order by 1", String.class));
        }
        return snapshot;
    }

    private JsonNode panels() throws Exception {
        return JSON.readTree(body());
    }

    private String body() throws Exception {
        var reply = get("/api/v1/campaigns/" + campaign + "/panels?adventureId=" + adventure);
        assertEquals(200, reply.status(), reply.body());
        return reply.body();
    }

    /** Same-origin browser GET over a loopback socket, so the Host header stays the configured local authority. */
    private Reply get(String path) throws Exception {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(10_000);
            socket.getOutputStream().write(("GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1:8080\r\nConnection: close\r\n"
                    + "Accept: application/json\r\nSec-Fetch-Site: same-origin\r\n"
                    + (cookie == null ? "" : "Cookie: " + cookie + "\r\n") + "\r\n").getBytes(StandardCharsets.US_ASCII));
            String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
            String[] parts = response.split("\r\n\r\n", 2);
            String body = parts.length > 1 ? parts[1] : "";
            if (parts[0].toLowerCase().contains("transfer-encoding: chunked")) {
                var decoded = new StringBuilder();
                int offset = 0;
                while (offset < body.length()) {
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
            // Chunk sizes count bytes, so the body is decoded as UTF-8 only after the chunks are joined.
            body = new String(body.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
            return new Reply(Integer.parseInt(parts[0].split(" ", 3)[1]), parts[0], body);
        }
    }

    /** Detached HTTP status, raw headers and body. */
    private record Reply(int status, String headers, String body) { }
}
