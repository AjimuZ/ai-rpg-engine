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
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.adventure.AdventureWorkspace;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.campaign.CreatedNpcs;
import org.rpgengine.characters.ArmoryPack;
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
 * Real PostgreSQL and servlet acceptance of the shop projection (P17.1-D.4) on the sealed armory shop. It lists a merchant exactly
 * while the commands would deal with it, at the prices they count, and nothing else about it.
 */
@DirtiesContext
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "engine.http.owner-id=00000000-0000-0000-0000-000000001714",
        "engine.stream.hold-ms=100", "engine.stream.poll-ms=50"})
class ShopPanelsTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000001714");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @LocalServerPort private int port;
    @Autowired private CommandExecutionService executions;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private UUID adventure;
    private UUID campaign;
    private UUID player;
    private UUID peddler;
    private long revision;
    private String cookie;

    /** Construct the injected fixture; unavailable infrastructure fails context startup. */
    ShopPanelsTest() { }

    /** Create an English campaign beside the peddler, and open a browser session. */
    @BeforeEach
    void prepare() throws Exception {
        start(ArmoryPack.shopFiles());
        peddler = CreatedNpcs.id(jdbc, campaign, "peddler");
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

    /**
     * The peddler sells its goods at 120 percent and buys at 50. What it cannot price is on neither side: the coins, the player's
     * worn things, the kit without a value.
     */
    @Test
    void aShopListsWhatItSellsAndWhatItBuys() throws Exception {
        execute(new TypedCommand.UnequipItem(instance(player, "cloak")));
        JsonNode panel = panel();
        assertEquals(1, panel.at("/scope/stateRevision").asLong());
        assertEquals("en", panel.get("locale").asText());
        assertEquals(1, panel.get("shops").size());
        JsonNode shop = panel.at("/shops/0");
        assertEquals(peddler.toString(), shop.get("merchantActorId").asText());
        assertEquals("Peddler", shop.get("name").asText());
        assertEquals("coin Coin 60 40", shop.get("currencyId").asText() + " " + shop.at("/currencyName/text").asText() + " "
                + shop.get("purse").asLong() + " " + shop.get("wallet").asLong());
        assertEquals(List.of("arrows Arrows 20 2", "arrows Arrows 20 2", "potion Potion 3 12", "shield Shield 1 24"),
                wares(shop.get("stock")));
        assertEquals(4, shop.get("stockTotal").asInt());
        assertEquals(List.of("cloak Cloak 1 7"), wares(shop.get("purchases")));
        assertEquals(1, shop.get("purchasesTotal").asInt());
        assertEquals("rare Rare", shop.at("/purchases/0/rarity").asText() + " " + shop.at("/purchases/0/rarityName/text").asText());
        assertEquals(instance(peddler, "shield").toString(), shop.at("/stock/3/itemId").asText());
    }

    /** The listed instance and price are what the command takes: after a purchase the purse, the wallet and the shelf agree. */
    @Test
    void aListedPriceIsThePriceOfTheCommand() throws Exception {
        JsonNode ware = panel().at("/shops/0/stock/2");
        var receipt = execute(new TypedCommand.BuyItems(peddler, List.of(new TypedCommand.TradeItems.Line(
                UUID.fromString(ware.get("itemId").asText()), 2)))).receipt();
        assertEquals(2 * ware.get("unitPrice").asLong(), ((Map<?, ?>) receipt.get("shop")).get("price"));
        JsonNode shop = panel().at("/shops/0");
        assertEquals("84 16", shop.get("purse").asLong() + " " + shop.get("wallet").asLong());
        assertEquals("potion Potion 1 12", wares(shop.get("stock")).get(2));
        assertEquals(List.of("potion Potion 2 5"), wares(shop.get("purchases")), "what was bought can be sold back, for less");
    }

    /** Nobody trades where the player meets no merchant, and a pack without merchants has no shop at all. */
    @Test
    void aMerchantElsewhereIsNotConfirmed() throws Exception {
        jdbc.update("update actor set location_id = 'grove', row_version = row_version + 1 where id = ?", peddler);
        assertEquals(0, panel().get("shops").size());
        start(ArmoryPack.files());
        assertEquals(0, panel().get("shops").size());
    }

    /** The reply holds the shop and nothing else the pack says about the merchant, and reading it writes nothing. */
    @Test
    void readingIsFreeAndTellsNothingElse() throws Exception {
        var before = tables();
        String body = body();
        assertEquals(body, body());
        assertEquals(before, tables(), "a shop read wrote a row");
        for (String hidden : List.of("Percent", "role", "Trader", "warden", "schedule", "goal")) {
            assertFalse(body.contains(hidden), hidden);
        }
        assertEquals(400, get("/api/v1/campaigns/" + campaign + "/shops").status());
        var foreign = get("/api/v1/campaigns/" + UUID.randomUUID() + "/shops?adventureId=" + adventure);
        assertEquals(404, foreign.status());
        assertTrue(foreign.body().contains("CAMPAIGN_SCOPE_UNAVAILABLE"));
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    /** Register a pack for the configured owner and create an English campaign from it through production code. */
    private void start(Map<String, byte[]> files) throws Exception {
        clear();
        jdbc.update("insert into identity_owner_profile (id, display_name, ui_locale, created_at, updated_at) "
                + "values (?, 'Owner', 'en', now(), now())", OWNER);
        adventure = new TransactionTemplate(manager).execute(status -> {
            var workspace = AdventureWorkspace.create(OWNER, "Shop", "shop", SupportedLocale.EN, Instant.now());
            entities.persist(workspace);
            return workspace.getId();
        });
        UUID content = registry.register(adventure, new PackStaging(PackStaging.Limits.standard())
                .archive(new ByteArrayInputStream(ArmoryPack.zip(files)))).revisionId();
        var created = creation.create(OWNER, adventure, new CampaignCreationService.Request(UUID.randomUUID(), content,
                "Campaign", SupportedLocale.EN, new CharacterChoices("Player", "surveyor", Map.of(), Map.of(), null, null)));
        campaign = created.campaignId();
        player = created.actorId();
        revision = 0;
    }

    private CommandExecutionService.Execution execute(TypedCommand command) {
        var execution = executions.execute(OWNER, adventure, campaign, new OperationAdmissionService.Command(
                UUID.randomUUID().toString(), revision, command.type(), command.payload()));
        assertEquals(OperationStatus.COMMITTED, execution.operation().status(), command.toString());
        revision = execution.operation().committedRevision();
        return execution;
    }

    /** First instance of a definition held by an actor, in identity order. */
    private UUID instance(UUID actor, String definition) {
        return jdbc.queryForObject("select id from item_instance where campaign_id = ? and actor_id = ? and definition_id = ? "
                + "order by id limit 1", UUID.class, campaign, actor, definition);
    }

    /** Wares as {@code <definition> <name> <quantity> <unit price>}, in reply order. */
    private static List<String> wares(JsonNode list) {
        var result = new ArrayList<String>();
        list.forEach(ware -> result.add(ware.get("definitionId").asText() + " " + ware.at("/name/text").asText() + " "
                + ware.get("quantity").asInt() + " " + ware.get("unitPrice").asLong()));
        return result;
    }

    private Map<String, List<String>> tables() {
        var snapshot = new LinkedHashMap<String, List<String>>();
        for (String table : List.of("campaign", "campaign_event", "operation_journal", "actor", "item_instance", "item_creation",
                "query_epoch")) {
            snapshot.put(table, jdbc.queryForList("select to_jsonb(t)::text from " + table + " t order by 1", String.class));
        }
        return snapshot;
    }

    private JsonNode panel() throws Exception {
        return JSON.readTree(body());
    }

    private String body() throws Exception {
        var reply = get("/api/v1/campaigns/" + campaign + "/shops?adventureId=" + adventure);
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
