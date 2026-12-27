package org.rpgengine.commands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.adventure.AdventureWorkspace;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.characters.ArmoryPack;
import org.rpgengine.combat.CapabilitySnapshot;
import org.rpgengine.combat.CombatAbility;
import org.rpgengine.combat.EncounterDifficulty;
import org.rpgengine.combat.EncounterOption;
import org.rpgengine.combat.EncounterPack;
import org.rpgengine.combat.EncounterTemplate;
import org.rpgengine.combat.EncounterWriter;
import org.rpgengine.combat.FrozenEncounter;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.content.PackStaging;
import org.rpgengine.creative.AbilityDraft;
import org.rpgengine.creative.CreativePack;
import org.rpgengine.identity.OwnerProfile;
import org.rpgengine.inference.contract.EncounterContext;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Real PostgreSQL acceptance of the reader encounter planning starts from (P13.2-C.2, docs/12 section 2). Its options are the
 * offers of the same state, the player's facts freeze to the very definition {@code ENGAGE} stores, a commit makes an earlier
 * reading stale, and nothing is read when no fight can start.
 */
@SpringBootTest
class EncounterPlanningFactsTest {
    /** A bare hit, which the creative fixture lets a player with {@code chain-riposte} learn. */
    private static final AbilityDraft JAB = new AbilityDraft("Jab", CombatAbility.Targets.HOSTILE, 1, 0,
            List.of(new AbilityDraft.Step(CombatAbility.Kind.DAMAGE, 1, 4, null, 0, 0, null, false)));
    @Autowired private CommandExecutionService executions;
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private UUID owner;
    private UUID adventure;
    private UUID campaign;
    private UUID player;
    private long revision;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    EncounterPlanningFactsTest() { }

    /** Create an owner and an adventure; each test registers its pack. */
    @BeforeEach
    void prepare() {
        clear();
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            var profile = OwnerProfile.create("Owner", Instant.now());
            entities.persist(profile);
            owner = profile.getId();
            var workspace = AdventureWorkspace.create(owner, "Planning", "planning", SupportedLocale.EN, Instant.now());
            entities.persist(workspace);
            adventure = workspace.getId();
        });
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
     * The options are the templates the offers name, all costed at level 1, and the snapshot describes the player as committed:
     * a second reading of the same state is identical, and freezing an option with the entry facts gives the definition
     * {@code ENGAGE} then stores for it.
     */
    @Test
    void aReadingDescribesTheFightEntryWouldFreeze() throws Exception {
        campaignOf(EncounterPack.files());
        var facts = read().orElseThrow();
        assertEquals(List.of("close-brawl", "close-rush", "toll-parley", "trail-ambush", "yard-duel"), ids(facts));
        assertEquals(offered(), facts.options().stream().map(EncounterOption::template).toList());
        assertEquals(Set.of(1), Set.copyOf(facts.options().stream().map(EncounterOption::level).toList()));
        assertEquals(player, facts.player());
        assertEquals(0, facts.revision());
        assertEquals(jdbc.queryForObject("select recovery_generation from campaign where id = ?", Long.class, campaign),
                facts.generation());

        var snapshot = facts.snapshot();
        assertEquals(jdbc.queryForObject("select r.content_hash from content_revision r join campaign c "
                + "on c.content_revision_id = r.id where c.id = ?", String.class, campaign), snapshot.packHash());
        assertEquals(facts.profile().hash(), snapshot.profileHash());
        assertEquals(0, snapshot.sourceRevision());
        assertEquals("trailhead", snapshot.location());
        assertEquals(EncounterDifficulty.STANDARD, snapshot.difficulty());
        assertEquals(1, snapshot.actors().size());
        var actor = snapshot.player();
        assertEquals(player, actor.actorId());
        assertEquals(1, actor.level(), "content without advancement plans for level 1");
        assertEquals(facts.entry().health(), actor.health());
        assertEquals(List.of("cloak", "shield", "sword"), actor.equipment());
        assertEquals(Set.of("steady"), actor.abilities());
        assertEquals(Map.of(), actor.ammunition(), "no worn weapon uses any");
        assertEquals(facts, read().orElseThrow(), "the same state reads the same");
        assertEquals(snapshot.hash(), read().orElseThrow().snapshot().hash());

        assertEntryFreezes(facts, "yard-duel");
    }

    /**
     * A pack with more encounters here than one planning task takes gives the first ones in template ID order, and a pack with
     * a creative profile gives the conditions a draft may use and the player's learned recipe, both part of what entry freezes.
     */
    @Test
    void theRecipesAndConditionsOfDraftsAreRead() throws Exception {
        campaignOf(CreativePack.files());
        jdbc.update("insert into learned_ability (campaign_id, actor_id, definition_id, rank, acquired_revision) "
                + "values (?, ?, 'chain-riposte', 1, 0)", campaign, player);
        assertEquals(List.of(), read().orElseThrow().recipes());
        execute(new TypedCommand.LearnDraft("jab", JAB));

        assertEquals(EncounterContext.MAX_OPTIONS, EncounterPlanningFacts.MAX_OPTIONS, "the bound of the task contract");
        var facts = read().orElseThrow();
        assertTrue(offered().size() > EncounterPlanningFacts.MAX_OPTIONS, "the fixture offers more than one task takes");
        assertEquals(offered().subList(0, EncounterPlanningFacts.MAX_OPTIONS),
                facts.options().stream().map(EncounterOption::template).toList());
        assertEquals(Set.of("winded", "warded"), facts.available());
        assertEquals(List.of("#recipe:jab"), facts.recipes().stream().map(CombatAbility::id).toList());
        assertEquals(Set.of("grit"), facts.snapshot().player().resources().keySet(), "the profile's Focus is relied on");

        assertEntryFreezes(facts, "close-brawl");
    }

    /** A commit makes an earlier reading stale even when it changes no capability, and a move changes what can be started. */
    @Test
    void everyCommitMakesAnEarlierReadingStale() throws Exception {
        campaignOf(EncounterPack.files());
        var first = read().orElseThrow();
        execute(new TypedCommand.Wait(60));
        var waited = read().orElseThrow();
        assertEquals(revision, waited.revision());
        assertEquals(first.entry(), waited.entry());
        assertNotEquals(first.snapshot().hash(), waited.snapshot().hash());

        execute(new TypedCommand.Move("grove"));
        var moved = read().orElseThrow();
        assertEquals("grove", moved.snapshot().location());
        assertEquals(List.of("grove-watch"), ids(moved));
    }

    /** Only a worn weapon's ammunition counts: every stack the player holds of it, and an explicit zero when none is left. */
    @Test
    void ammunitionIsCountedForWornWeapons() throws Exception {
        campaignOf(EncounterPack.files());
        give("arrows", 2);
        assertEquals(Map.of(), read().orElseThrow().snapshot().player().ammunition(), "nothing worn uses the arrows");
        UUID caster = give("bolt-caster", 1);
        execute(new TypedCommand.UnequipItem(jdbc.queryForObject("select id from item_instance where campaign_id = ? "
                + "and actor_id = ? and definition_id = 'shield'", UUID.class, campaign, player)));
        execute(new TypedCommand.EquipItem(caster));
        var few = read().orElseThrow().snapshot();
        assertEquals(Map.of("arrows", 2L), few.player().ammunition());
        give("arrows", 3);
        var more = read().orElseThrow().snapshot();
        assertEquals(Map.of("arrows", 5L), more.player().ammunition());
        assertEquals(few.sourceRevision(), more.sourceRevision());
        assertNotEquals(few.hash(), more.hash(), "a capability changes the identity as well");
        jdbc.update("delete from item_instance where campaign_id = ? and definition_id = 'arrows'", campaign);
        assertEquals(Map.of("arrows", 0L), read().orElseThrow().snapshot().player().ammunition());
    }

    /**
     * Content with advancement plans for the level the player reached, never above the highest level the threat heuristic
     * accepts, and still costs every opponent at level 1, because an authored template does not grow with the player.
     */
    @Test
    void thePlayerIsPlannedForAtTheLevelReached() throws Exception {
        campaignOf(EncounterPack.progression());
        assertEquals(1, read().orElseThrow().snapshot().player().level());
        advance(110, 2);
        var second = read().orElseThrow();
        assertEquals(2, second.snapshot().player().level());
        assertEquals(Set.of(EncounterPlanningFacts.HOSTILE_LEVEL),
                Set.copyOf(second.options().stream().map(EncounterOption::level).toList()));
        advance(30_000, 25);
        assertEquals(CapabilitySnapshot.LEVEL_MAX, read().orElseThrow().snapshot().player().level());
    }

    /**
     * Nothing is read when the player can start no fight: during a fight, with a pinned pack that cannot be loaded and when
     * defeated. A reading outside a transaction is refused, because its parts could describe different revisions.
     */
    @Test
    void nothingIsReadWhenNoFightCanStart() throws Exception {
        campaignOf(EncounterPack.files());
        var content = catalogs.pinned(owner, adventure, campaign);
        assertThrows(IllegalStateException.class,
                () -> EncounterPlanningFacts.read(jdbc, campaign, content, EncounterDifficulty.STANDARD));
        assertEquals(Optional.empty(), read(CommandRuleCatalogs.Content.PAUSED));
        assertEquals(Optional.empty(), read(CommandRuleCatalogs.Content.UNAVAILABLE));

        execute(new TypedCommand.Engage("trail-ambush", null));
        assertEquals(Optional.empty(), read());

        clear();
        prepare();
        campaignOf(EncounterPack.files());
        assertTrue(read().isPresent());
        jdbc.update("update actor_resource set current_value = minimum_value, row_version = row_version + 1 "
                + "where campaign_id = ? and actor_id = ? and resource_key = 'vigor'", campaign, player);
        assertEquals(Optional.empty(), read());
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    /** Enter an option with a plain {@code ENGAGE} and compare what it stored with a freeze of the facts read before it. */
    private void assertEntryFreezes(EncounterPlanningFacts.Facts facts, String template) {
        var option = facts.options().stream().map(EncounterOption::template).filter(offer -> offer.id().equals(template))
                .findFirst().orElseThrow(() -> new AssertionError(template));
        execute(new TypedCommand.Engage(template, null));
        var stored = EncounterWriter.active(jdbc, campaign).orElseThrow();
        assertEquals(FrozenEncounter.freeze(stored.id(), option, facts.profile(), facts.entry(), null, facts.library(),
                facts.available(), facts.recipes()).definitionHash(), stored.definitionHash());
        assertEquals(facts.profile().hash(), stored.profileHash());
    }

    private static List<String> ids(EncounterPlanningFacts.Facts facts) {
        return facts.options().stream().map(option -> option.template().id()).toList();
    }

    private Optional<EncounterPlanningFacts.Facts> read() {
        return read(catalogs.pinned(owner, adventure, campaign));
    }

    /** Read in the kind of transaction the reader requires. */
    private Optional<EncounterPlanningFacts.Facts> read(CommandRuleCatalogs.Content content) {
        return snapshot().execute(status -> EncounterPlanningFacts.read(jdbc, campaign, content, EncounterDifficulty.STANDARD));
    }

    private List<EncounterTemplate> offered() {
        var content = catalogs.pinned(owner, adventure, campaign);
        return snapshot().execute(status -> EncounterOffers.offered(jdbc, campaign, content));
    }

    private TransactionTemplate snapshot() {
        var transaction = new TransactionTemplate(manager);
        transaction.setReadOnly(true);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return transaction;
    }

    /** Register a pack variant and create a campaign on it; the surveyor starts at the trailhead. */
    private void campaignOf(Map<String, byte[]> files) throws Exception {
        UUID content = registry.register(adventure, new PackStaging(PackStaging.Limits.standard())
                .archive(new ByteArrayInputStream(ArmoryPack.zip(files)))).revisionId();
        var created = creation.create(owner, adventure, new CampaignCreationService.Request(UUID.randomUUID(), content,
                "Campaign", SupportedLocale.EN, new CharacterChoices("Player", "surveyor", Map.of(), Map.of(), null, null)));
        campaign = created.campaignId();
        player = created.actorId();
        revision = 0;
    }

    /** Stock the player's inventory directly, as the item suites do. */
    private UUID give(String definition, int quantity) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into item_instance (id, campaign_id, actor_id, definition_id, quantity, maximum_stack, "
                + "acquired_revision) values (?, ?, ?, ?, ?, ?, 0)", id, campaign, player, definition, quantity,
                definition.equals("arrows") ? 20 : 1);
        return id;
    }

    /** Raise the stored experience and level directly, as the advancement suite does. */
    private void advance(long experience, int level) {
        jdbc.update("update character_state set experience = ?, level = ?, row_version = row_version + 1 "
                + "where campaign_id = ? and actor_id = ?", experience, level, campaign, player);
    }

    private void execute(TypedCommand command) {
        var execution = executions.execute(owner, adventure, campaign, new OperationAdmissionService.Command(
                UUID.randomUUID().toString(), revision, command.type(), command.payload()));
        assertEquals(OperationStatus.COMMITTED, execution.operation().status(), command.toString());
        revision = execution.operation().committedRevision();
    }
}
