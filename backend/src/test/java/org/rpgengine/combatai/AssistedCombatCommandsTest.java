package org.rpgengine.combatai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.time.Clock;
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
import org.rpgengine.combat.CombatReplyQueue;
import org.rpgengine.combat.EncounterPack;
import org.rpgengine.combat.EncounterState;
import org.rpgengine.combat.EncounterWriter;
import org.rpgengine.commands.CanonicalCommitService;
import org.rpgengine.commands.CommandExecutionService;
import org.rpgengine.commands.CommandRuleCatalogs;
import org.rpgengine.commands.OperationAdmissionService;
import org.rpgengine.commands.OperationCancellationService;
import org.rpgengine.commands.OperationStatus;
import org.rpgengine.commands.RandomDrawService;
import org.rpgengine.commands.TypedCommand;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.content.PackStaging;
import org.rpgengine.identity.OwnerProfile;
import org.rpgengine.inference.contract.ContractRunner;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.rpgengine.inference.scheduling.SchedulerSettings;
import org.rpgengine.inference.scheduling.TaskLedger;
import org.rpgengine.inference.session.ScopedSessions;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real PostgreSQL acceptance of assisted non-player activations (P12.3-B.2): the real command pipeline, scheduler, ledger,
 * contract and readers, with only the runtime scripted ({@link CombatTaskPort}).
 *
 * <p>The fight is {@code ridge-retreat}: one {@code sentry} with a weak {@code jab} stands beside the player and cannot be
 * felled. Who acts first follows real dice, so between the initiative and the end of the player's first activation the sentry
 * is asked once or twice, and never more than once per operation.
 */
@SpringBootTest
class AssistedCombatCommandsTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @Autowired private CommandExecutionService springExecutions;
    @Autowired private TacticAdvisor springAdvisor;
    @Autowired private OperationAdmissionService admissions;
    @Autowired private OperationCancellationService cancellations;
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private RandomDrawService draws;
    @Autowired private CanonicalCommitService commits;
    @Autowired private CombatBindings bindings;
    @Autowired private CharacterBeliefs beliefs;
    @Autowired private TaskLedger ledger;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private UUID owner;
    private UUID adventure;
    private UUID campaign;
    private long revision;
    private CombatTaskPort port;
    private CommandExecutionService executions;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    AssistedCombatCommandsTest() { }

    /** Register the tactics pack, create a campaign on it and put an enabled advisor in front of the real pipeline. */
    @BeforeEach
    void prepare() throws Exception {
        clear();
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            var profile = OwnerProfile.create("Owner", Instant.now());
            entities.persist(profile);
            owner = profile.getId();
            var workspace = AdventureWorkspace.create(owner, "Assisted", "assisted", SupportedLocale.EN, Instant.now());
            entities.persist(workspace);
            adventure = workspace.getId();
        });
        UUID content = registry.register(adventure, new PackStaging(PackStaging.Limits.standard())
                .archive(new ByteArrayInputStream(ArmoryPack.zip(EncounterPack.tactics())))).revisionId();
        campaign = creation.create(owner, adventure, new CampaignCreationService.Request(UUID.randomUUID(), content,
                "Campaign", SupportedLocale.EN, new CharacterChoices("Player", "surveyor", Map.of(), Map.of(), null, null)))
                .campaignId();
        revision = 0;
        port = new CombatTaskPort();
        var scheduler = new InferenceScheduler(new ScopedSessions(port, 16), port, ledger, SchedulerSettings.defaults(),
                Clock.systemUTC(), () -> 0.5);
        scheduler.recover();
        executions = new CommandExecutionService(admissions, catalogs, draws, commits, entities, jdbc, manager,
                new TacticAdvisor(port, new ContractRunner(scheduler, Clock.systemUTC()), bindings::read, beliefs::own,
                        CombatAiSettings.defaults().withTactics(true), System::nanoTime), CombatReplyQueue.NONE);
    }

    /** Remove disposable rows, preserving production constraints. */
    @AfterEach
    void clear() {
        jdbc.execute("truncate campaign_story_memory, campaign_romance, book_page_mark, actor_episode, actor_life_change, "
                + "encounter_plan, encounter_participant, encounter, quest_objective, quest_state, location_visit, "
                + "item_creation, equipment_assignment, actor_condition, ai_session_record, memory_invalidation, memory_summary, "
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

    /** Off by default: the installed pipeline plays the same fight with the fixed tactic, records nothing and asks nobody. */
    @Test
    void theInstalledDefaultAsksNobody() {
        assertFalse(springAdvisor.settings().tactics());
        executions = springExecutions;
        play(new TypedCommand.Engage("ridge-retreat", null), null);
        play(new TypedCommand.RollInitiative(), null);
        play(new TypedCommand.EndActivation(), null);
        assertTrue(count("STRIKE_RESOLVED") >= 1, "the fixed tactic strikes whoever is in reach");
        assertEquals(0, count("TACTIC_DECIDED"));
        assertEquals(0, jdbc.queryForObject("select count(*) from inference_task", Integer.class));
    }

    /**
     * A participant whose runtime ends its activation neither strikes nor guards. Each choice is one internal event, the request
     * is bound to the revision the operation started from, and the receipt says nothing of it.
     */
    @Test
    void aChosenEndReplacesTheFixedTactic() {
        port.always(view -> CombatTaskPort.chosen(view, "end-activation", null, null, "conserve-resource"));
        play(new TypedCommand.Engage("ridge-retreat", null), null);
        assertEquals(0, port.seen.size(), "entering a fight asks nothing");
        int health = fight().player().health();
        long before = revision;
        play(new TypedCommand.RollInitiative(), null);
        play(new TypedCommand.EndActivation(), null);
        assertTrue(fight().playerDecision());
        assertEquals(health, fight().player().health());
        assertEquals(0, count("STRIKE_RESOLVED"));
        assertEquals(0, count("GUARD_RAISED"));

        assertFalse(port.seen.isEmpty());
        assertEquals(port.seen.size(), count("TACTIC_DECIDED"));
        for (var seen : port.seen) {
            assertEquals("sentry", seen.actor());
            assertEquals(List.of("move", "strike:jab", "guard", "end-activation"), seen.candidates());
            assertTrue(seen.envelope().path("baseRevision").asLong() >= before);
        }
        for (JsonNode decided : decisions()) {
            assertEquals("assisted", decided.get("source").asString());
            assertEquals("end-activation", decided.get("candidateId").asString());
            assertEquals("conserve-resource", decided.get("reasonCode").asString());
        }
    }

    /** A chosen move is committed as the participant's own move, which the fixed tactic would not make beside its opponent. */
    @Test
    void aChosenMoveIsCommitted() {
        port.then(view -> CombatTaskPort.chosen(view, "move", null, destination(view), null))
                .always(view -> CombatTaskPort.chosen(view, "end-activation", null, null, null));
        play(new TypedCommand.Engage("ridge-retreat", null), null);
        play(new TypedCommand.RollInitiative(), null);
        play(new TypedCommand.EndActivation(), null);
        String zone = destination(port.seen.getFirst());
        assertEquals(1, count("PARTICIPANT_MOVED"));
        assertEquals(zone, event("PARTICIPANT_MOVED").get("to").asString());
        assertEquals("sentry", event("PARTICIPANT_MOVED").get("participantId").asString());
        assertEquals(zone, fight().participant("sentry").zone());
        assertEquals(0, count("STRIKE_RESOLVED"), "nobody is in reach from there");
        assertEquals(1, count("GUARD_RAISED"), "the points left go to Guard");
    }

    /** A runtime that fails never stops the fight: the fixed tactic strikes and the receipt carries only the public notice. */
    @Test
    void aFailingRuntimeLeavesTheFightToTheFixedTactic() {
        port.alwaysFails("turn-failed");
        play(new TypedCommand.Engage("ridge-retreat", null), null);
        play(new TypedCommand.RollInitiative(), "tactic-fallback.unavailable");
        play(new TypedCommand.EndActivation(), "tactic-fallback.unavailable");
        assertTrue(fight().playerDecision());
        assertFalse(port.seen.isEmpty());
        assertEquals(port.seen.size(), count("STRIKE_RESOLVED"));
        assertEquals(port.seen.size(), count("TACTIC_DECIDED"));
        for (JsonNode decided : decisions()) {
            assertEquals("fallback", decided.get("source").asString());
            assertEquals("turn-failed", decided.get("detail").asString());
        }
    }

    /** The player can cancel while a runtime is thinking: the late choice changes nothing, and the same step can be taken again. */
    @Test
    void aCancellationDuringAChoiceWins() {
        play(new TypedCommand.Engage("ridge-retreat", null), null);
        port.always(view -> {
            UUID running = jdbc.queryForObject("select id from operation_journal where campaign_id = ? and status = 'VALIDATING'",
                    UUID.class, campaign);
            assertEquals(OperationCancellationService.Outcome.CANCELLED,
                    cancellations.cancel(owner, adventure, campaign, running));
            return CombatTaskPort.chosen(view, "end-activation", null, null, null);
        });
        TypedCommand step = new TypedCommand.RollInitiative();
        var before = world();
        var execution = submit(step);
        if (port.seen.isEmpty()) {
            // The player won the initiative, so the sentry is first asked when that activation ends.
            assertEquals(OperationStatus.COMMITTED, execution.operation().status());
            revision = execution.operation().committedRevision();
            step = new TypedCommand.EndActivation();
            before = world();
            execution = submit(step);
        }
        assertEquals(1, port.seen.size());
        assertEquals(OperationStatus.CANCELLED, execution.operation().status());
        assertEquals(before, world());
        port.always(view -> CombatTaskPort.chosen(view, "end-activation", null, null, null));
        play(step, null);
    }

    /**
     * A participant's beliefs are those of the one campaign actor it stands for: none while the campaign has no such actor, like
     * one created before campaigns started with the NPCs of their packs (ADR 0070), and none when two actors share the definition.
     */
    @Test
    void aParticipantKnowsWhatItsActorHoldsTrue() {
        CreatedNpcs.remove(jdbc, campaign);
        play(new TypedCommand.Engage("toll-parley", null), null);
        UUID encounter = fight().id();
        assertEquals(List.of(), beliefs.own(campaign, encounter, "keeper", SupportedLocale.EN));

        UUID warden = warden();
        UUID held = belief(warden, "The old bridge will not hold a cart.", "KNOWS");
        belief(warden, "The smuggler may be a friend.", "SUSPECTS");
        belief(jdbc.queryForObject("select actor_id from campaign_creation where campaign_id = ?", UUID.class, campaign),
                "The toll box is empty.", "KNOWS");
        assertEquals(List.of(new PublicFact("belief." + held, "The old bridge will not hold a cart.")),
                beliefs.own(campaign, encounter, "keeper", SupportedLocale.EN));
        assertEquals(List.of(), beliefs.own(campaign, encounter, "keeper", SupportedLocale.IT));
        assertEquals(List.of(), beliefs.own(campaign, encounter, "smuggler", SupportedLocale.EN));

        warden();
        assertEquals(List.of(), beliefs.own(campaign, encounter, "keeper", SupportedLocale.EN));
    }

    /**
     * Commit one command. When a participant was asked during it, the receipt must hold exactly the given notice, and otherwise
     * none; nothing of a decision may reach it.
     */
    private void play(TypedCommand command, String notice) {
        int asked = port.seen.size();
        var execution = submit(command);
        assertEquals(OperationStatus.COMMITTED, execution.operation().status(), command.toString());
        revision = execution.operation().committedRevision();
        assertTrue(port.seen.size() <= asked + 1, "at most one activation of the sentry per operation");
        Map<?, ?> combat = execution.receipt().get("combat") instanceof Map<?, ?> details ? details : Map.of();
        assertEquals(notice == null || port.seen.size() == asked ? null : Map.of("notice", notice), combat.get("tactics"));
        String receipt = JSON.writeValueAsString(execution.receipt());
        for (String hidden : List.of("TACTIC_DECIDED", "candidateId", "conserve-resource", "turn-failed")) {
            assertFalse(receipt.contains(hidden), hidden);
        }
    }

    private CommandExecutionService.Execution submit(TypedCommand command) {
        return executions.execute(owner, adventure, campaign, new OperationAdmissionService.Command(UUID.randomUUID().toString(),
                revision, command.type(), command.payload()));
    }

    private EncounterState fight() {
        return EncounterWriter.state(jdbc, campaign).orElseThrow();
    }

    /** The first zone the request offers for a move. */
    private static String destination(CombatTaskPort.Seen seen) {
        return seen.context().path("candidates").get(0).path("destinations").get(0).path("zoneId").asString();
    }

    private int count(String type) {
        return jdbc.queryForObject("select count(*) from campaign_event where campaign_id = ? and event_type = ?", Integer.class,
                campaign, type);
    }

    private JsonNode event(String type) {
        return JSON.readTree(jdbc.queryForObject("select payload::text from campaign_event where campaign_id = ? "
                + "and event_type = ? order by sequence desc limit 1", String.class, campaign, type));
    }

    /** Payloads of every recorded decision, which must all be internal. */
    private List<JsonNode> decisions() {
        assertEquals(List.of("INTERNAL"), jdbc.queryForList("select distinct visibility from campaign_event where campaign_id = ? "
                + "and event_type = 'TACTIC_DECIDED'", String.class, campaign));
        return jdbc.queryForList("select payload::text from campaign_event where campaign_id = ? "
                + "and event_type = 'TACTIC_DECIDED' order by sequence", String.class, campaign).stream().map(JSON::readTree)
                .toList();
    }

    /** Add a campaign actor of the NPC definition that {@code keeper} portrays. */
    private UUID warden() {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into actor (id, campaign_id, kind, definition_id, display_name, location_id, created_revision, "
                + "created_at) values (?, ?, 'NPC', 'warden', 'Warden', 'trailhead', 0, now())", id, campaign);
        return id;
    }

    /** Record a statement one actor holds since the last committed event. */
    private UUID belief(UUID holder, String statement, String stance) {
        UUID claim = UUID.randomUUID();
        long sequence = jdbc.queryForObject("select max(sequence) from campaign_event where campaign_id = ?", Long.class, campaign);
        jdbc.update("insert into knowledge_claim (id, campaign_id, subject_ref, predicate, statement, statement_locale, "
                + "disclosure, truth, established_revision, established_world_time, established_event_sequence, "
                + "truth_revision, truth_event_sequence) values (?, ?, ?, 'STATEMENT', ?, 'en', 'HOLDERS', ?, ?, 0, ?, ?, ?)",
                claim, campaign, "actor:" + holder, statement, stance.equals("KNOWS") ? "TRUE" : "UNDETERMINED", revision, sequence,
                revision, sequence);
        jdbc.update("insert into knowledge_belief (id, campaign_id, holder_actor_id, claim_id, stance, acquisition, "
                + "learned_revision, learned_world_time, learned_event_sequence) values (?, ?, ?, ?, ?, 'OBSERVED', ?, 0, ?)",
                UUID.randomUUID(), campaign, holder, claim, stance, revision, sequence);
        return claim;
    }

    /** Every table a fight's command can touch, for exact before/after comparison. */
    private Map<String, List<String>> world() {
        var tables = new LinkedHashMap<String, List<String>>();
        for (String table : List.of("campaign", "actor", "actor_resource", "campaign_event", "canonical_outbox", "encounter",
                "encounter_participant", "item_instance")) {
            tables.put(table, jdbc.queryForList("select to_jsonb(t)::text from " + table + " t order by 1", String.class));
        }
        return tables;
    }
}
