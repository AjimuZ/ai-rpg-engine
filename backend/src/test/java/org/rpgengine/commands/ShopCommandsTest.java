package org.rpgengine.commands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.time.Instant;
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
import org.rpgengine.content.PackRegistry;
import org.rpgengine.content.PackStaging;
import org.rpgengine.identity.OwnerProfile;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Buying and selling at a merchant's prices (P17.1-D.3) on real PostgreSQL. The peddler of the armory shop asks 120 percent and
 * pays 50 percent of an item's value, holds 60 coins, 3 potions, a shield and 40 arrows; the player starts with 40 coins. Every
 * deal conserves items and coins, and every refusal writes nothing.
 */
@SpringBootTest
class ShopCommandsTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @Autowired private CommandExecutionService executions;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private UUID owner;
    private UUID adventure;
    private UUID campaign;
    private UUID player;
    private UUID peddler;
    private long revision;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    ShopCommandsTest() { }

    /** Register the shop pack and create a campaign, which places the peddler with its goods beside the player. */
    @BeforeEach
    void prepare() throws Exception {
        clear();
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            var profile = OwnerProfile.create("Owner", Instant.now());
            entities.persist(profile);
            owner = profile.getId();
            var workspace = AdventureWorkspace.create(owner, "Shop", "shop", SupportedLocale.EN, Instant.now());
            entities.persist(workspace);
            adventure = workspace.getId();
        });
        UUID content = registry.register(adventure, new PackStaging(PackStaging.Limits.standard())
                .archive(new ByteArrayInputStream(ArmoryPack.zip(ArmoryPack.shopFiles())))).revisionId();
        var created = creation.create(owner, adventure, new CampaignCreationService.Request(UUID.randomUUID(), content,
                "Campaign", SupportedLocale.EN, new CharacterChoices("Player", "surveyor", Map.of(), Map.of(), null, null)));
        campaign = created.campaignId();
        player = created.actorId();
        peddler = CreatedNpcs.id(jdbc, campaign, "peddler");
        revision = 0;
    }

    /** Remove disposable rows and any fault-injection trigger, preserving production constraints. */
    @AfterEach
    void clear() {
        jdbc.execute("drop trigger if exists test_fail_job on presentation_job");
        jdbc.execute("drop function if exists test_fail_job()");
        jdbc.execute("truncate campaign_story_memory, campaign_romance, book_page_mark, encounter_participant, encounter, quest_objective, quest_state, location_visit, item_creation, equipment_assignment, actor_condition, ai_session_record, memory_invalidation, memory_summary, memory_summary_job, actor_episode, actor_life_change, relationship_change, faction_clock_change, learned_recipe, canon_correction, actor_commitment, actor_sighting, knowledge_belief, knowledge_claim, inference_task, narration_publication, presentation_event, presentation_job, campaign_stream_message, campaign_stream_head, campaign_known_fact, campaign_known_quest, campaign_creation, character_state, item_instance, "
                + "learned_ability, plan_activation, plan_disposition, plan_admission, plan_dependency, quest_plan_artifact, ai_job_attempt, "
                + "ai_job, planning_snapshot, query_epoch, campaign_mutation_lease, operation_random_draw, "
                + "campaign_random_seed, canonical_outbox, campaign_checkpoint, reward_settlement, campaign_event, "
                + "operation_journal, actor_resource, actor, presentation_campaign_settings, campaign, "
                + "content_revision_report, content_revision_file, content_revision, adventure_workspace, "
                + "identity_owner_profile");
    }

    /**
     * One purchase of two lines: a potion for 12 coins and two arrows for 2 each. Goods and money change hands in one commit, the
     * total of both stays what it was, and the receipt and the event tell the same deal.
     */
    @Test
    void aPurchaseMovesTheGoodsAndTheMoney() {
        UUID potions = instance(peddler, "potion");
        UUID arrows = instance(peddler, "arrows");
        var executed = execute(new TypedCommand.BuyItems(peddler, List.of(line(potions, 1), line(arrows, 2))));
        assertEquals(OperationStatus.COMMITTED, executed.operation().status());
        assertEquals(List.of(24, 76, 1, 2, 2, 38), List.of(held(player, "coin"), held(peddler, "coin"), held(player, "potion"),
                held(peddler, "potion"), held(player, "arrows"), held(peddler, "arrows")));
        assertEquals(0, count("item_creation"), "a deal creates nothing");
        assertEquals(List.of(received(potions, "potion", 1), received(arrows, "arrows", 2),
                Map.of("kind", "GIVEN", "definitionId", "coin", "quantity", 16L)), executed.receipt().get("items"));
        assertEquals(Map.of("kind", "BUY", "merchantActorId", peddler.toString(), "currencyId", "coin", "price", 16L),
                executed.receipt().get("shop"));
        var event = jdbc.queryForMap("select event_type, visibility, payload::text as payload from campaign_event "
                + "where campaign_id = ?", campaign);
        assertEquals("ITEM_TRADED", event.get("event_type"));
        assertEquals("PUBLIC", event.get("visibility"));
        assertEquals(JSON.readTree("{\"actorId\":\"" + player + "\",\"counterpartyActorId\":\"" + peddler + "\","
                + "\"offered\":[{\"definitionId\":\"coin\",\"quantity\":16}],\"requested\":["
                + "{\"itemInstanceId\":\"" + potions + "\",\"definitionId\":\"potion\",\"quantity\":1},"
                + "{\"itemInstanceId\":\"" + arrows + "\",\"definitionId\":\"arrows\",\"quantity\":2}],"
                + "\"givenValue\":16,\"receivedValue\":12}"), JSON.readTree((String) event.get("payload")));
    }

    /** A unique item keeps its identity, and so its picture, from the shop to the player's hand and back into the shop. */
    @Test
    void aBoughtItemIsTheOneTheMerchantHeld() {
        UUID sold = instance(peddler, "shield");
        UUID own = instance(player, "shield");
        execute(new TypedCommand.BuyItems(peddler, List.of(line(sold, 1))));
        assertEquals(player, owner(sold));
        assertEquals(16, held(player, "coin"));
        execute(new TypedCommand.UnequipItem(own));
        assertEquals(OperationStatus.COMMITTED, execute(new TypedCommand.EquipItem(sold)).operation().status());
        var sale = execute(new TypedCommand.SellItems(peddler, List.of(line(own, 1))));
        assertEquals(peddler, owner(own));
        assertEquals(26, held(player, "coin"));
        assertEquals(Map.of("kind", "SELL", "merchantActorId", peddler.toString(), "currencyId", "coin", "price", 10L),
                sale.receipt().get("shop"));
        assertEquals(List.of("GIVEN", "RECEIVED"), ((List<?>) sale.receipt().get("items")).stream()
                .map(entry -> ((Map<?, ?>) entry).get("kind")).toList());
    }

    /** Half of 15 is paid as 7 coins and the same cloak costs 18, so selling and buying back never gains money. */
    @Test
    void sellingAndBuyingBackCostsMoney() {
        UUID cloak = instance(player, "cloak");
        rejects(OperationAdmissionFailure.Kind.ITEM_UNAVAILABLE, new TypedCommand.SellItems(peddler, List.of(line(cloak, 1))));
        execute(new TypedCommand.UnequipItem(cloak));
        execute(new TypedCommand.SellItems(peddler, List.of(line(cloak, 1))));
        assertEquals(List.of(47, 53), List.of(held(player, "coin"), held(peddler, "coin")));
        execute(new TypedCommand.BuyItems(peddler, List.of(line(cloak, 1))));
        assertEquals(List.of(29, 71), List.of(held(player, "coin"), held(peddler, "coin")));
        assertEquals(player, owner(cloak));
    }

    /** Whoever pays needs the money: the player's shortage and the merchant's have categories of their own. */
    @Test
    void nobodyPaysMoreThanTheyHold() {
        rejects(OperationAdmissionFailure.Kind.RESOURCE_INSUFFICIENT, new TypedCommand.BuyItems(peddler,
                List.of(line(instance(peddler, "potion"), 3), line(instance(peddler, "shield"), 1))));
        UUID first = give(player, "greatsword", 1, 1);
        UUID second = give(player, "greatsword", 1, 1);
        rejects(OperationAdmissionFailure.Kind.TRADE_REFUSED,
                new TypedCommand.SellItems(peddler, List.of(line(first, 1), line(second, 1))));
        execute(new TypedCommand.SellItems(peddler, List.of(line(first, 1))));
        assertEquals(List.of(80, 20), List.of(held(player, "coin"), held(peddler, "coin")));
        rejects(OperationAdmissionFailure.Kind.TRADE_REFUSED, new TypedCommand.SellItems(peddler, List.of(line(second, 1))));
    }

    /** Only priced, unworn goods of the right side are sold, never the money itself, and never more than there is. */
    @Test
    void onlyWhatTheSellerHoldsAndCanPriceIsSold() {
        UUID kit = instance(player, "kit");
        UUID arrows = give(player, "arrows", 20, 20);
        rejects(OperationAdmissionFailure.Kind.ITEM_UNAVAILABLE, new TypedCommand.BuyItems(peddler, List.of(line(kit, 1))));
        rejects(OperationAdmissionFailure.Kind.ITEM_UNAVAILABLE,
                new TypedCommand.SellItems(peddler, List.of(line(instance(peddler, "potion"), 1))));
        rejects(OperationAdmissionFailure.Kind.ITEM_UNAVAILABLE,
                new TypedCommand.BuyItems(peddler, List.of(line(instance(peddler, "coin"), 1))));
        rejects(OperationAdmissionFailure.Kind.ITEM_UNAVAILABLE,
                new TypedCommand.SellItems(peddler, List.of(line(instance(player, "coin"), 1))));
        rejects(OperationAdmissionFailure.Kind.QUANTITY_ILLEGAL,
                new TypedCommand.BuyItems(peddler, List.of(line(instance(peddler, "potion"), 4))));
        rejects(OperationAdmissionFailure.Kind.TRADE_REFUSED, new TypedCommand.SellItems(peddler, List.of(line(kit, 1))));
        rejects(OperationAdmissionFailure.Kind.TRADE_REFUSED, new TypedCommand.SellItems(peddler, List.of(line(arrows, 20))));
    }

    /** Somebody who trades nothing refuses, and a merchant refuses any exchange that goes around its prices. */
    @Test
    void onlyAMerchantDealsAndOnlyAtItsPrices() {
        UUID warden = CreatedNpcs.id(jdbc, campaign, "warden");
        UUID potion = give(warden, "potion", 1, 5);
        rejects(OperationAdmissionFailure.Kind.TRADE_REFUSED, new TypedCommand.BuyItems(warden, List.of(line(potion, 1))));
        rejects(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE, new TypedCommand.BuyItems(player, List.of(line(potion, 1))));
        rejects(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE,
                new TypedCommand.BuyItems(UUID.randomUUID(), List.of(line(potion, 1))));
        UUID coins = instance(player, "coin");
        rejects(OperationAdmissionFailure.Kind.TRADE_REFUSED, new TypedCommand.TradeItems(peddler, List.of(line(coins, 40)),
                List.of(line(instance(peddler, "potion"), 1))));
        assertEquals(OperationStatus.COMMITTED, execute(new TypedCommand.TradeItems(warden, List.of(line(coins, 10)),
                List.of(line(potion, 1)))).operation().status(), "everybody else still trades value for value");
        jdbc.update("update actor set location_id = 'grove', row_version = row_version + 1 where id = ?", peddler);
        rejects(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE,
                new TypedCommand.BuyItems(peddler, List.of(line(instance(peddler, "potion"), 1))));
    }

    /** Money in many small stacks pays from the largest ones, and a price that needs more than 32 of them is refused. */
    @Test
    void aPaymentMovesABoundedNumberOfStacks() {
        jdbc.update("update item_instance set quantity = 1, row_version = row_version + 1 where id = ?", instance(player, "coin"));
        for (int stack = 0; stack < 34; stack++) {
            give(player, "coin", 1, 999);
        }
        UUID arrows = instance(peddler, "arrows");
        rejects(OperationAdmissionFailure.Kind.TRADE_REFUSED, new TypedCommand.BuyItems(peddler, List.of(line(arrows, 17))));
        execute(new TypedCommand.BuyItems(peddler, List.of(line(arrows, 16))));
        assertEquals(List.of(3, 92, 16), List.of(held(player, "coin"), held(peddler, "coin"), held(player, "arrows")));
    }

    /** A failure after the item rows were written rolls the whole deal back, and a repeated request never pays twice. */
    @Test
    void aDealHappensOnceOrNotAtAll() {
        UUID potions = instance(peddler, "potion");
        jdbc.execute("create function test_fail_job() returns trigger language plpgsql as $$ begin "
                + "raise exception 'injected job failure' using errcode = '23514'; end; $$");
        jdbc.execute("create trigger test_fail_job before insert on presentation_job for each row execute function test_fail_job()");
        var before = goods();
        assertEquals(OperationStatus.FAILED_BEFORE_COMMIT,
                execute(new TypedCommand.BuyItems(peddler, List.of(line(potions, 1)))).operation().status());
        assertEquals(before, goods());
        jdbc.execute("drop trigger test_fail_job on presentation_job");
        var input = envelope(new TypedCommand.BuyItems(peddler, List.of(line(potions, 1))));
        var first = executions.execute(owner, adventure, campaign, input);
        var after = goods();
        var replay = executions.execute(owner, adventure, campaign, input);
        assertTrue(replay.replayed());
        assertFalse(first.replayed());
        assertEquals(first.receipt(), replay.receipt());
        assertEquals(after, goods());
    }

    // --- helpers -------------------------------------------------------------------------------------------

    private static TypedCommand.TradeItems.Line line(UUID instance, int quantity) {
        return new TypedCommand.TradeItems.Line(instance, quantity);
    }

    private static Map<String, Object> received(UUID instance, String definition, long quantity) {
        return Map.of("kind", "RECEIVED", "definitionId", definition, "itemInstanceId", instance.toString(), "quantity", quantity);
    }

    private CommandExecutionService.Execution execute(TypedCommand command) {
        var execution = executions.execute(owner, adventure, campaign, envelope(command));
        if (execution.operation().committedRevision() != null) {
            revision = execution.operation().committedRevision();
        }
        return execution;
    }

    private OperationAdmissionService.Command envelope(TypedCommand command) {
        return new OperationAdmissionService.Command(UUID.randomUUID().toString(), revision, command.type(), command.payload());
    }

    /** Submit a command that must be refused at admission with the given category and change nothing. */
    private void rejects(OperationAdmissionFailure.Kind kind, TypedCommand command) {
        var before = goods();
        int operations = count("operation_journal");
        assertEquals(kind, assertThrows(OperationAdmissionFailure.class, () -> executions.execute(owner, adventure, campaign,
                envelope(command)), command.toString()).kind(), command.toString());
        assertEquals(before, goods(), "a refusal writes nothing: " + command);
        assertEquals(operations, count("operation_journal"));
    }

    /** Insert a stack held by an actor, outside any command (a test-only way to stock inventories). */
    private UUID give(UUID actor, String definition, int quantity, int maxStack) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into item_instance (id, campaign_id, actor_id, definition_id, quantity, maximum_stack, "
                + "acquired_revision) values (?, ?, ?, ?, ?, ?, 0)", id, campaign, actor, definition, quantity, maxStack);
        return id;
    }

    /** First instance of a definition held by an actor, in identity order. */
    private UUID instance(UUID actor, String definition) {
        return jdbc.queryForObject("select id from item_instance where campaign_id = ? and actor_id = ? and definition_id = ? "
                + "order by id limit 1", UUID.class, campaign, actor, definition);
    }

    private int held(UUID actor, String definition) {
        return jdbc.queryForObject("select coalesce(sum(quantity), 0) from item_instance where campaign_id = ? "
                + "and actor_id = ? and definition_id = ?", Integer.class, campaign, actor, definition);
    }

    private UUID owner(UUID instance) {
        return jdbc.queryForObject("select actor_id from item_instance where id = ?", UUID.class, instance);
    }

    private int count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }

    /** Every table a deal can touch, with storage versions, for exact before/after comparison. */
    private Map<String, List<String>> goods() {
        var tables = new LinkedHashMap<String, List<String>>();
        for (String table : List.of("campaign", "actor", "item_instance", "equipment_assignment", "item_creation", "campaign_event",
                "canonical_outbox")) {
            tables.put(table, jdbc.queryForList("select to_jsonb(t)::text from " + table + " t order by 1", String.class));
        }
        return tables;
    }
}
