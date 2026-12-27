package org.rpgengine.commands;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.adventure.AdventureWorkspace;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CampaignEvent;
import org.rpgengine.campaign.CampaignMode;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.campaign.EventVisibility;
import org.rpgengine.characters.ArmoryPack;
import org.rpgengine.combat.EncounterPack;
import org.rpgengine.combat.EncounterWriter;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.PackCompiler;
import org.rpgengine.content.PackParser;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.content.PackStaging;
import org.rpgengine.identity.OwnerProfile;
import org.rpgengine.inventory.ItemPlan;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.progression.ProgressionRules;
import org.rpgengine.progression.ProgressionStore;
import org.rpgengine.quests.QuestChanges;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real PostgreSQL acceptance of claimed loot (P13.6-E, docs/12 section 8, QA-15) on campaigns created from the sealed growth
 * fixture, whose {@code dummy} carries seven coins and an equipped greatsword. A lot is taken whole, by an explicit command and
 * once per campaign, however often its fight is won or a response is lost; a lost field, a standing opponent, another location
 * and a fight in progress offer nothing; and a claimed item counts for a quest in the same commit.
 */
@SpringBootTest
class LootCommandsTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @Autowired private CommandExecutionService executions;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private ProgressionRules rules;
    private UUID owner;
    private UUID adventure;
    private UUID campaign;
    private UUID player;
    private long revision;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    LootCommandsTest() { }

    /** Create a campaign at the trailhead from the pack whose opponent carries items. */
    @BeforeEach
    void prepare() throws Exception {
        start(EncounterPack.progression());
    }

    /** Remove disposable rows, preserving production constraints. */
    @AfterEach
    void clear() {
        jdbc.execute("truncate campaign_story_memory, campaign_romance, book_page_mark, actor_episode, actor_life_change, "
                + "encounter_participant, encounter, quest_objective, quest_state, location_visit, item_creation, "
                + "equipment_assignment, actor_condition, ai_session_record, memory_invalidation, memory_summary, "
                + "memory_summary_job, relationship_change, faction_clock_change, learned_recipe, canon_correction, actor_commitment, actor_sighting, knowledge_belief, knowledge_claim, inference_task, "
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
     * Winning gives nothing by itself: both lots wait. A claim moves one lot whole, with one settlement under the lot's key, one
     * ledger entry citing it and one public event, and leaves the other. A retry of the lost response writes nothing, and a new
     * request for the same lot is refused.
     */
    @Test
    void aDefeatedOpponentsLotIsTakenWholeAndOnce() {
        UUID fight = win();
        assertEquals(List.of(fight + " dummy-purse", fight + " dummy-blade"), lots());
        assertEquals(0, quantity("coin"), "a victory hands nothing out");

        var envelope = envelope(new TypedCommand.ClaimLoot(fight, "dummy-purse"));
        var taken = executions.execute(owner, adventure, campaign, envelope);
        assertEquals(OperationStatus.COMMITTED, taken.operation().status());
        revision = taken.operation().committedRevision();
        assertEquals(List.of("ITEM_CREATED"), eventsOf(taken));
        String source = "loot:" + fight + ":dummy-purse";
        assertEquals(JSON.readTree("{\"actorId\":\"" + player + "\",\"recipientActorId\":\"" + player
                + "\",\"definitionId\":\"coin\",\"quantity\":7,\"sourceKey\":\"" + source + "\"}"), latest("ITEM_CREATED"));
        assertEquals(List.of(Map.of("kind", "CREATED", "definitionId", "coin", "quantity", 7L)), taken.receipt().get("items"));
        assertFalse(taken.receipt().containsKey("advancement"), "items are not experience");
        assertEquals(7, quantity("coin"));
        assertEquals(JSON.readTree("{\"encounterId\":\"" + fight + "\",\"lotId\":\"dummy-purse\",\"fromParticipantId\":\"dummy\","
                + "\"unequipped\":false,\"items\":[{\"definitionId\":\"coin\",\"quantity\":7}]}"), settlements().get(source));
        assertEquals(List.of("REWARD " + source + " coin 7"), jdbc.queryForList("select source_kind || ' ' || source_key || ' ' "
                + "|| definition_id || ' ' || quantity from item_creation where campaign_id = ?", String.class, campaign));

        var before = world();
        var again = executions.execute(owner, adventure, campaign, envelope);
        assertTrue(again.replayed());
        assertEquals(taken.receipt(), again.receipt());
        assertEquals(before, world(), "the retry takes nothing");
        rejects(OperationAdmissionFailure.Kind.LOOT_UNAVAILABLE, new TypedCommand.ClaimLoot(fight, "dummy-purse"));
        assertEquals(List.of(fight + " dummy-blade"), lots());
    }

    /**
     * A pack declares its opponents' things once, so winning the same template again brings no second purse. A lot nobody took is
     * offered once, from the newest fight, and is gone after its claim whatever is won later.
     */
    @Test
    void aTemplateWonAgainOffersOnlyWhatWasNeverTaken() {
        UUID first = win();
        execute(new TypedCommand.ClaimLoot(first, "dummy-purse"));
        UUID second = win();
        assertNotEquals(first, second);
        assertEquals(List.of(second + " dummy-blade"), lots());
        rejects(OperationAdmissionFailure.Kind.LOOT_UNAVAILABLE, new TypedCommand.ClaimLoot(second, "dummy-purse"));
        rejects(OperationAdmissionFailure.Kind.LOOT_UNAVAILABLE, new TypedCommand.ClaimLoot(first, "dummy-blade"));
        execute(new TypedCommand.ClaimLoot(second, "dummy-blade"));
        assertEquals(1, quantity("greatsword"));
        assertEquals(0, jdbc.queryForObject("select count(*) from equipment_assignment e join item_instance i on i.id = "
                + "e.item_instance_id where e.campaign_id = ? and i.definition_id = 'greatsword'", Integer.class, campaign),
                "what the opponent wielded arrives in the pack, not in the hand");
        win();
        assertEquals(List.of(), lots());
        assertEquals(7, quantity("coin"));
    }

    /** An opponent that outlasts the fight keeps what it carries, although the objective was met and the player held the field. */
    @Test
    void anOpponentLeftStandingKeepsItsThings() {
        begin("close-rush");
        UUID fight = EncounterWriter.active(jdbc, campaign).orElseThrow().id();
        for (int turn = 0; EncounterWriter.state(jdbc, campaign).orElseThrow().playerDecision(); turn++) {
            assertTrue(turn < 5, "the survive objective ends the fight after three rounds");
            execute(new TypedCommand.EndActivation());
        }
        execute(new TypedCommand.SettleEncounter(fight));
        assertEquals(List.of(), lots());
        rejects(OperationAdmissionFailure.Kind.LOOT_UNAVAILABLE, new TypedCommand.ClaimLoot(fight, "dummy-purse"));

        // Defeated in a later fight, it leaves them then.
        UUID won = win();
        assertEquals(List.of(won + " dummy-purse", won + " dummy-blade"), lots());
    }

    /** A player who surrenders leaves the field to the others, so even a fallen opponent's things stay out of reach. */
    @Test
    void aLostFieldLeavesNothingToTake() throws Exception {
        var files = new TreeMap<>(EncounterPack.progression());
        String encounters = new String(files.get("encounters.json"), StandardCharsets.UTF_8);
        String squire = "{\"id\":\"squire\",";
        assertTrue(encounters.contains(squire));
        files.put("encounters.json", encounters.replace(squire, squire + "\"carries\":[{\"id\":\"squire-coin\",\"item\":\"coin\"}],")
                .getBytes(StandardCharsets.UTF_8));
        start(files);

        UUID lost = parley("lay-down-arms");
        assertEquals(List.of(), lots());
        rejects(OperationAdmissionFailure.Kind.LOOT_UNAVAILABLE, new TypedCommand.ClaimLoot(lost, "squire-coin"));
        UUID won = parley("demand-surrender");
        assertEquals(List.of(won + " squire-coin"), lots(), "the same fall, with the field kept");
    }

    /** A claim needs the player at the place of the fight, outside any fight, and names a lot that exists. */
    @Test
    void aClaimBelongsToThePlaceAndToExploration() {
        UUID fight = win();
        var purse = new TypedCommand.ClaimLoot(fight, "dummy-purse");
        rejects(OperationAdmissionFailure.Kind.LOOT_UNAVAILABLE, new TypedCommand.ClaimLoot(UUID.randomUUID(), "dummy-purse"));
        rejects(OperationAdmissionFailure.Kind.LOOT_UNAVAILABLE, new TypedCommand.ClaimLoot(fight, "dummy-hat"));

        execute(new TypedCommand.Move("grove"));
        assertEquals(List.of(), lots());
        rejects(OperationAdmissionFailure.Kind.LOOT_UNAVAILABLE, purse);
        execute(new TypedCommand.Move("trailhead"));

        begin("close-rush");
        rejects(OperationAdmissionFailure.Kind.MODE_ILLEGAL, purse);
        assertEquals(List.of(fight + " dummy-purse", fight + " dummy-blade"), lots(), "leaving them does not lose them");
    }

    /** Taking the blade the errand asks for ends the errand in the same commit, which also pays its milestone. */
    @Test
    void aClaimedItemCompletesItsQuestInTheSameCommit() {
        execute(new TypedCommand.AcceptQuest("ring-errand"));
        UUID fight = win();
        var taken = execute(new TypedCommand.ClaimLoot(fight, "dummy-blade"));
        assertEquals(List.of("ITEM_CREATED", "QUEST_OBJECTIVE_SATISFIED", "QUEST_COMPLETED", "EXPERIENCE_GAINED"),
                eventsOf(taken));
        assertEquals(Set.of("challenge:ring-fight", "loot:" + fight + ":dummy-blade", "quest:ring-errand:outcome"),
                settlements().keySet());
        assertEquals(30, ProgressionStore.read(jdbc, campaign, player).orElseThrow().standing().xp());
        assertTrue(settlements().get("loot:" + fight + ":dummy-blade").path("unequipped").asBoolean());
    }

    /** Content whose opponents carry nothing offers nothing, and a claim there is refused like any other missing lot. */
    @Test
    void contentWithoutCarriedItemsOffersNothing() throws Exception {
        start(EncounterPack.tactics());
        UUID fight = win();
        assertEquals(List.of(), lots());
        rejects(OperationAdmissionFailure.Kind.LOOT_UNAVAILABLE, new TypedCommand.ClaimLoot(fight, "dummy-purse"));
    }

    /** At commit a loot settlement belongs only to the claim that names that lot: another lot or another command cannot take it. */
    @Test
    void onlyTheNamedLotIsAttributable() {
        UUID fight = UUID.randomUUID();
        String source = "loot:" + fight + ":dummy-purse";
        assertDoesNotThrow(() -> attribute(source, new TypedCommand.ClaimLoot(fight, "dummy-purse")));
        assertThrows(IllegalStateException.class, () -> attribute(source, new TypedCommand.ClaimLoot(fight, "dummy-blade")));
        assertThrows(IllegalStateException.class,
                () -> attribute(source, new TypedCommand.ClaimLoot(UUID.randomUUID(), "dummy-purse")));
        assertThrows(IllegalStateException.class, () -> attribute(source, new TypedCommand.Wait(5)));
        assertThrows(IllegalStateException.class, () -> attribute(source, null));
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    /** Register a pack and create a campaign from it through production code. */
    private void start(Map<String, byte[]> files) throws Exception {
        clear();
        rules = ProgressionRules.from(CampaignPackSnapshot.local(new PackCompiler().compile(new PackParser().parse(files))));
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            var profile = OwnerProfile.create("Owner", Instant.now());
            entities.persist(profile);
            owner = profile.getId();
            var workspace = AdventureWorkspace.create(owner, "Loot", "loot", SupportedLocale.EN, Instant.now());
            entities.persist(workspace);
            adventure = workspace.getId();
        });
        UUID content = registry.register(adventure, new PackStaging(PackStaging.Limits.standard())
                .archive(new ByteArrayInputStream(ArmoryPack.zip(files)))).revisionId();
        var created = creation.create(owner, adventure, new CampaignCreationService.Request(UUID.randomUUID(), content,
                "Campaign", SupportedLocale.EN, new CharacterChoices("Player", "surveyor", Map.of(), Map.of(), null, null)));
        campaign = created.campaignId();
        player = created.actorId();
        revision = 0;
    }

    /** Defeat the dummy of {@code close-rush}, settle the fight and return its identity. */
    private UUID win() {
        begin("close-rush");
        UUID fight = EncounterWriter.active(jdbc, campaign).orElseThrow().id();
        setLocalHealth("dummy", 1);
        execute(new TypedCommand.Strike("sword", "dummy"));
        execute(new TypedCommand.SettleEncounter(fight));
        return fight;
    }

    /** End {@code parley-ground} with the squire fallen and the captain's certain answer to this action, and settle it. */
    private UUID parley(String action) {
        begin("parley-ground");
        UUID fight = EncounterWriter.active(jdbc, campaign).orElseThrow().id();
        setLocalHealth("squire", 0);
        execute(new TypedCommand.AnswerOffer(offerOf(execute(new TypedCommand.Interact(action, "captain"))), "accept"));
        execute(new TypedCommand.SettleEncounter(fight));
        return fight;
    }

    private void begin(String template) {
        execute(new TypedCommand.Engage(template, null));
        execute(new TypedCommand.RollInitiative());
        assertTrue(EncounterWriter.state(jdbc, campaign).orElseThrow().playerDecision());
    }

    private CommandExecutionService.Execution execute(TypedCommand command) {
        var execution = executions.execute(owner, adventure, campaign, envelope(command));
        assertEquals(OperationStatus.COMMITTED, execution.operation().status(), command.toString());
        revision = execution.operation().committedRevision();
        return execution;
    }

    private OperationAdmissionService.Command envelope(TypedCommand command) {
        return new OperationAdmissionService.Command(UUID.randomUUID().toString(), revision, command.type(), command.payload());
    }

    /** Submit a command that must be refused with this category and change nothing. */
    private void rejects(OperationAdmissionFailure.Kind kind, TypedCommand command) {
        var before = world();
        var failure = assertThrows(OperationAdmissionFailure.class, () -> executions.execute(owner, adventure, campaign,
                envelope(command)), command.toString());
        assertEquals(kind, failure.kind(), command.toString());
        assertEquals(before, world(), "a refusal writes nothing: " + command);
    }

    /** Run the commit's attribution check on a plan whose only effect is this settlement for the player. */
    private void attribute(String sourceKey, TypedCommand command) {
        var intent = command == null ? null : new CommandIntent(owner, UUID.randomUUID().toString(), 0, command);
        var context = new ResolvedCommit.Context(adventure, campaign, UUID.randomUUID(), UUID.randomUUID(), "a".repeat(64), 0, 2,
                new MutationLeaseService.Token(UUID.randomUUID(), 1));
        var event = new ResolvedCommit.Event(player, null, EventVisibility.PUBLIC,
                new CampaignEvent.Body("ITEM_CREATED", 1, 1, "{}"));
        CommandRules.requireAttributed(jdbc, campaign, Set.of(player), new ResolvedCommit(context,
                new ResolvedCommit.WorldChange(true, 0, CampaignMode.EXPLORATION, null), List.of(), List.of(event),
                List.of(new ResolvedCommit.Reward(sourceKey, player.toString(), "{}")), "{}", false,
                ResolvedCommit.Preparation.NONE, intent, List.of(), List.of(), ItemPlan.NONE, QuestChanges.NONE, List.of(),
                null, null, null, List.of(), null));
    }

    /** The open lots at the player's location as {@code <fight> <lot>}, in the order the store offers them. */
    private List<String> lots() {
        String here = jdbc.queryForObject("select location_id from actor where id = ?", String.class, player);
        return ProgressionStore.openLots(jdbc, campaign, here, rules).stream()
                .map(open -> open.loot().encounterId() + " " + open.lot().holding().lotId()).toList();
    }

    /** The identity of the offer a receipt lists as waiting for an answer. */
    private static String offerOf(CommandExecutionService.Execution execution) {
        var combat = (Map<?, ?>) execution.receipt().get("combat");
        return (String) ((Map<?, ?>) ((Map<?, ?>) combat.get("options")).get("offer")).get("offerId");
    }

    /** Every reward settled for the player, by source key. */
    private Map<String, JsonNode> settlements() {
        var settled = new LinkedHashMap<String, JsonNode>();
        jdbc.query("select source_key, rewards::text from reward_settlement where campaign_id = ? and recipient_key = ? "
                + "order by source_key", row -> {
                    settled.put(row.getString(1), JSON.readTree(row.getString(2)));
                }, campaign, player.toString());
        return settled;
    }

    /** The event types one committed operation wrote, in order. */
    private List<String> eventsOf(CommandExecutionService.Execution execution) {
        return jdbc.queryForList("select event_type from campaign_event where campaign_id = ? and sequence between ? and ? "
                + "order by sequence", String.class, campaign, execution.receipt().get("firstEventSequence"),
                execution.receipt().get("lastEventSequence"));
    }

    /** The payload of the latest event of a type. */
    private JsonNode latest(String type) {
        return JSON.readTree(jdbc.queryForObject("select payload::text from campaign_event where campaign_id = ? "
                + "and event_type = ? order by sequence desc limit 1", String.class, campaign, type));
    }

    private int quantity(String definition) {
        return jdbc.queryForObject("select coalesce(sum(quantity), 0) from item_instance where campaign_id = ? "
                + "and actor_id = ? and definition_id = ?", Integer.class, campaign, player, definition);
    }

    private void setLocalHealth(String participant, int value) {
        jdbc.update("update encounter_participant set health_current = ?, status = ?, row_version = row_version + 1 "
                + "where participant_id = ? and encounter_id = (select id from encounter where campaign_id = ? "
                + "and phase not in ('SETTLED', 'NARRATIVE_RESUME'))", value, value == 0 ? "DEFEATED" : "ACTIVE", participant, campaign);
    }

    /** Every table a command can touch, for exact before/after comparison. */
    private Map<String, List<String>> world() {
        var tables = new LinkedHashMap<String, List<String>>();
        for (String table : List.of("campaign", "actor", "actor_resource", "actor_condition", "campaign_event", "operation_journal",
                "operation_random_draw", "canonical_outbox", "encounter", "encounter_participant", "item_instance",
                "character_state", "learned_ability", "reward_settlement", "item_creation", "quest_state")) {
            tables.put(table, jdbc.queryForList("select to_jsonb(t)::text from " + table + " t order by 1", String.class));
        }
        return tables;
    }
}
