package org.rpgengine.commands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.adventure.AdventureWorkspace;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.characters.ArmoryPack;
import org.rpgengine.combat.EncounterDifficulty;
import org.rpgengine.combat.EncounterOption.Placement;
import org.rpgengine.combat.EncounterPack;
import org.rpgengine.combat.EncounterTemplate;
import org.rpgengine.combat.FrozenEncounter;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.content.PackStaging;
import org.rpgengine.encounters.EncounterPlanSettings;
import org.rpgengine.encounters.EncounterPlanWorker;
import org.rpgengine.encounters.EncounterPlanning;
import org.rpgengine.encounters.EncounterPlanning.Processed;
import org.rpgengine.encounters.EncounterPlanning.State;
import org.rpgengine.encounters.EncounterPlanning.View;
import org.rpgengine.identity.OwnerProfile;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.UnavailableTaskPort;
import org.rpgengine.inference.contract.ContractRunner;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.rpgengine.inference.scheduling.SchedulerSettings;
import org.rpgengine.inference.scheduling.TaskLedger;
import org.rpgengine.inference.session.ScopedSessions;
import org.rpgengine.panels.PlayPanels;
import org.rpgengine.preparation.JobRequest;
import org.rpgengine.preparation.PlanContentCatalogs;
import org.rpgengine.preparation.PlanningSnapshotService;
import org.rpgengine.preparation.PreparationJobService;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Real PostgreSQL acceptance of encounter preparation (P13.2-C.4, ADR 0065): the real readers, queue, snapshot capture,
 * scheduler, contract, admission and plan storage, with only the runtime scripted ({@link PlannerTaskPort}).
 *
 * <p>The surveyor of {@link EncounterPack} at full Health has a band of exactly 8. Of the encounters at the trailhead,
 * {@code close-brawl} costs 16, {@code toll-parley} 4 and the others 8, so {@code close-rush} is the first authored one that
 * fits.
 */
@SpringBootTest
class EncounterPlanningTest {
    private static final String KIND = "ENCOUNTER_PLAN";
    @Autowired private CommandExecutionService executions;
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private PlanContentCatalogs authors;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private PreparationJobService jobs;
    @Autowired private PlanningSnapshotService snapshots;
    @Autowired private EncounterPlanning springPlanning;
    @Autowired private TaskLedger ledger;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private UUID owner;
    private UUID adventure;
    private UUID campaign;
    private UUID player;
    private long revision;
    private PlannerTaskPort port;
    private final UUID worker = UUID.randomUUID();

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    EncounterPlanningTest() { }

    /** Register the encounter pack and create a campaign on it; the surveyor starts at the trailhead. */
    @BeforeEach
    void prepare() throws Exception {
        clear();
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            var profile = OwnerProfile.create("Owner", Instant.now());
            entities.persist(profile);
            owner = profile.getId();
            var workspace = AdventureWorkspace.create(owner, "Fights", "fights", SupportedLocale.EN, Instant.now());
            entities.persist(workspace);
            adventure = workspace.getId();
        });
        UUID content = registry.register(adventure, new PackStaging(PackStaging.Limits.standard())
                .archive(new ByteArrayInputStream(ArmoryPack.zip(EncounterPack.files())))).revisionId();
        var created = creation.create(owner, adventure, new CampaignCreationService.Request(UUID.randomUUID(), content,
                "Campaign", SupportedLocale.EN, new CharacterChoices("Player", "surveyor", Map.of(), Map.of(), null, null)));
        campaign = created.campaignId();
        player = created.actorId();
        revision = 0;
        port = new PlannerTaskPort();
    }

    /** Remove disposable rows, preserving production constraints; stored plans refuse deletion, so they are truncated. */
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

    /** Off by default: nothing is asked, written or run, no thread starts, and a foreign scope is refused all the same. */
    @Test
    void switchedOffNothingIsAskedOrRun() {
        var off = new View(0, false, State.NONE, null, null);
        assertFalse(springPlanning.settings().enabled());
        assertEquals(off, springPlanning.request(owner, adventure, campaign));
        assertEquals(off, springPlanning.view(owner, adventure, campaign));
        assertTrue(springPlanning.processNext(worker).isEmpty());
        var idle = new EncounterPlanWorker(springPlanning, true, 1000);
        idle.start();
        assertFalse(idle.isRunning(), "no worker thread while preparation is off");
        assertEquals(0, count("ai_job") + count("planning_snapshot") + count("encounter_plan") + count("inference_task"));

        var on = planning(port);
        for (EncounterPlanning planning : List.of(springPlanning, on)) {
            assertThrows(PlayPanels.ScopeUnavailable.class, () -> planning.view(UUID.randomUUID(), adventure, campaign));
            assertThrows(PlayPanels.ScopeUnavailable.class, () -> planning.request(owner, UUID.randomUUID(), campaign));
        }
        assertEquals(0, count("ai_job"));
    }

    /**
     * An accepted composition becomes one plan that can be entered: it composes the shown fight again and names the hash that
     * entry facts freeze to. Asking again changes nothing, the runtime saw one privileged task and no canonical row changed.
     */
    @Test
    void anAcceptedCompositionBecomesOnePlanToEnter() {
        var planning = planning(port);
        assertEquals(new View(0, true, State.NONE, null, null), planning.view(owner, adventure, campaign));
        assertEquals(State.PREPARING, planning.request(owner, adventure, campaign).state());
        assertEquals(State.PREPARING, planning.request(owner, adventure, campaign).state());
        assertEquals(1, count("ai_job"), "a running preparation is not asked for twice");

        port.then(seen -> composed(seen, "trail-ambush", "raider", "entry"));
        var processed = processed(planning);
        assertEquals(Processed.Outcome.STORED, processed.outcome(), String.valueOf(processed.code()));
        var view = planning.view(owner, adventure, campaign);
        assertEquals(State.READY, view.state());
        assertEquals(processed.planId(), view.planId());
        assertEquals("entry", view.encounter().participant("raider").zone(), "the template places the raider in the yard");
        assertEquals(view, planning.request(owner, adventure, campaign));

        var plan = EncounterPlans.enterable(jdbc, campaign, view.planId()).orElseThrow();
        assertEquals(EncounterPlans.Outcome.PROPOSED, plan.outcome());
        assertEquals("trail-ambush", plan.template());
        assertEquals(List.of(new Placement("raider", "entry")), plan.placements());
        assertEquals(8, plan.threatCost());
        assertEquals(EncounterDifficulty.STANDARD, plan.difficulty());
        var facts = facts().orElseThrow();
        assertEquals(facts.snapshot().hash(), plan.snapshotHash());
        assertEquals(FrozenEncounter.freeze(plan.encounter(), view.encounter(), facts.profile(), facts.entry(), null,
                facts.library(), facts.available(), facts.recipes()).definitionHash(), plan.definitionHash());
        assertEquals(plan.digest(), jdbc.queryForObject("select result_digest from ai_job where status = 'COMPLETED'",
                String.class));

        assertEquals(1, port.seen.size());
        assertEquals("encounter", port.seen.getFirst().envelope().path("taskKind").asString());
        assertEquals("encounter-proposer|privileged|COMPLETED", jdbc.queryForObject(
                "select role || '|' || audience || '|' || status from inference_task", String.class));
        assertEquals("PLANNER_PRIVATE", jdbc.queryForObject("select audience from planning_snapshot", String.class));
        assertEquals(1, count("ai_job"));
        assertEquals(0, count("encounter") + count("operation_journal"), "preparing starts no fight and commits nothing");
        assertEquals(0L, jdbc.queryForObject("select state_revision from campaign where id = ?", Long.class, campaign));
    }

    /**
     * An answer that stays invalid after its repair, a failed turn and a runtime that is switched off each end in the first
     * authored encounter that fits, unchanged, with the reason kept in the plan. The last one sends no task at all.
     */
    @Test
    void withoutAUsableCompositionAnAuthoredEncounterIsPrepared() {
        var planning = planning(port);
        planning.request(owner, adventure, campaign);
        port.then(EncounterPlanningTest::foreignSnapshot).then(EncounterPlanningTest::foreignSnapshot);
        assertAuthored(planning, "PROPOSAL_INVALID", "echo-mismatch");
        assertEquals(2, port.seen.size(), "one repair and no more");

        execute(new TypedCommand.Wait(60));
        planning.request(owner, adventure, campaign);
        port.then(seen -> null);
        assertAuthored(planning, "PROVIDER_UNAVAILABLE", "turn-failed");
        assertEquals(3, port.seen.size());

        execute(new TypedCommand.Wait(60));
        var off = planning(new UnavailableTaskPort());
        off.request(owner, adventure, campaign);
        new EncounterPlanWorker(off, false, 1000).pass();
        assertAuthored(off, EncounterPlans.ofJob(jdbc, campaign, newestJob()).orElseThrow(), "PROVIDER_UNAVAILABLE",
                "runtime-unavailable");
        assertEquals(3, port.seen.size(), "no task was sent");
    }

    /** Hurt, the player gets no fight outside the band; defeated, the player gets the same answer without a job. */
    @Test
    void whenNoFightSuitsThePlayerNoneIsPrepared() {
        var planning = planning(port);
        var none = new View(0, true, State.NO_ENCOUNTER, null, null);
        health(0);
        assertEquals(none, planning.request(owner, adventure, campaign));
        assertEquals(0, count("ai_job"), "nothing is spent when no fight can start");

        health(1);
        assertEquals(State.PREPARING, planning.request(owner, adventure, campaign).state());
        port.then(seen -> PlannerTaskPort.output(seen, "cannot-complete", body(null, null, List.of(), "no-fitting-roster")));
        var processed = processed(planning);
        assertEquals(Processed.Outcome.STORED, processed.outcome(), String.valueOf(processed.code()));
        assertEquals(none, planning.view(owner, adventure, campaign));
        assertEquals(none, planning.request(owner, adventure, campaign));
        assertEquals(1, count("ai_job"));
        var plan = EncounterPlans.ofJob(jdbc, campaign, processed.jobId()).orElseThrow();
        assertEquals(EncounterPlans.Outcome.NONE, plan.outcome());
        assertEquals("PROPOSAL_INVALID|no-fitting-roster", plan.cause() + "|" + plan.detail());
        assertEquals(Optional.empty(), EncounterPlans.enterable(jdbc, campaign, plan.id()));
    }

    /** A commit while the runtime works, or before the job starts, ends the job without a plan; the new revision starts over. */
    @Test
    void aCommitMakesTheRunningPreparationStale() {
        var planning = planning(port);
        planning.request(owner, adventure, campaign);
        port.then(seen -> {
            execute(new TypedCommand.Wait(60));
            return composed(seen, "trail-ambush", "raider", "entry");
        });
        assertFailed("STALE_SOURCE", planning);
        assertEquals(new View(1, true, State.NONE, null, null), planning.view(owner, adventure, campaign));

        planning.request(owner, adventure, campaign);
        execute(new TypedCommand.Wait(60));
        assertFailed("STALE_SOURCE", planning);
        assertEquals(1, port.seen.size(), "a job that is already stale sends no task");
        assertEquals(0, count("encounter_plan"));

        assertEquals(new View(2, true, State.PREPARING, null, null), planning.request(owner, adventure, campaign));
        port.then(seen -> composed(seen, "yard-duel", "bandit", "yard"));
        assertEquals(Processed.Outcome.STORED, processed(planning).outcome());
        assertEquals(State.READY, planning.view(owner, adventure, campaign).state());
    }

    /**
     * Three asks belong to one revision, however each ended: a worker that vanished with its lease, a cancellation in the
     * queue and one while the runtime worked. The fourth is refused without a job.
     */
    @Test
    void theAsksOfOneRevisionAreBounded() throws InterruptedException {
        var planning = planning(port);
        planning.request(owner, adventure, campaign);
        jobs.claim(UUID.randomUUID(), Duration.ofSeconds(1), KIND).orElseThrow();
        var deadline = Instant.now().plusSeconds(20);
        while (planning.view(owner, adventure, campaign).state() != State.FAILED) {
            assertTrue(Instant.now().isBefore(deadline), "an expired lease is not waited for");
            Thread.sleep(100);
        }

        assertEquals(State.PREPARING, planning.request(owner, adventure, campaign).state());
        jobs.requestCancel(campaign, newestJob());
        assertEquals(State.FAILED, planning.view(owner, adventure, campaign).state());

        assertEquals(State.PREPARING, planning.request(owner, adventure, campaign).state());
        port.then(seen -> {
            jobs.requestCancel(campaign, newestJob());
            return composed(seen, "trail-ambush", "raider", "entry");
        });
        assertEquals(Processed.Outcome.CANCELLED, processed(planning).outcome());

        assertEquals(new View(0, true, State.FAILED, null, null), planning.request(owner, adventure, campaign));
        assertEquals(List.of("ask-1", "ask-2", "ask-3"), jdbc.queryForList("select purpose from ai_job order by purpose",
                String.class));
        assertEquals(0, count("encounter_plan"));
    }

    /** The queue is shared: more urgent work of another kind is left alone, and an unknown contract version fails closed. */
    @Test
    void workOfAnotherKindStaysQueuedAndAnUnknownContractFailsClosed() {
        var planning = planning(port);
        UUID foreign = jobs.enqueue(adventure, campaign, job("QUEST_PLAN", "quest-plan-v1")).jobId();
        assertTrue(planning.processNext(worker).isEmpty());
        UUID unknown = jobs.enqueue(adventure, campaign, job(KIND, "encounter-plan-v0")).jobId();
        var refused = processed(planning);
        assertEquals("FAILED|UNSUPPORTED_JOB", refused.outcome() + "|" + refused.code());
        assertEquals(unknown, refused.jobId());
        assertTrue(port.seen.isEmpty());
        assertEquals("QUEUED|0", jdbc.queryForObject("select status || '|' || attempt_count from ai_job where id = ?",
                String.class, foreign));
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    /** Preparation over the real queue, ledger and scheduler; the scheduler always serves the scripted port. */
    private EncounterPlanning planning(NarrationTaskPort readiness) {
        var scheduler = new InferenceScheduler(new ScopedSessions(port, 16), port, ledger, SchedulerSettings.defaults(),
                Clock.systemUTC(), () -> 0.5);
        scheduler.recover();
        return new EncounterPlanning(jdbc, manager, catalogs, authors, jobs, snapshots, readiness,
                new ContractRunner(scheduler, Clock.systemUTC()), EncounterPlanSettings.defaults().withEnabled(true));
    }

    private Processed processed(EncounterPlanning planning) {
        return planning.processNext(worker).orElseThrow();
    }

    private void assertAuthored(EncounterPlanning planning, String cause, String detail) {
        var processed = processed(planning);
        assertEquals(Processed.Outcome.STORED, processed.outcome(), String.valueOf(processed.code()));
        assertAuthored(planning, EncounterPlans.ofJob(jdbc, campaign, processed.jobId()).orElseThrow(), cause, detail);
    }

    /** The plan is {@code close-rush} as authored, enterable now, and the view shows that template. */
    private void assertAuthored(EncounterPlanning planning, EncounterPlans.Plan plan, String cause, String detail) {
        assertEquals("AUTHORED|" + cause + "|" + detail, plan.outcome() + "|" + plan.cause() + "|" + plan.detail());
        assertEquals("close-rush", plan.template());
        assertNull(plan.placements());
        assertEquals(Optional.of(plan), EncounterPlans.enterable(jdbc, campaign, plan.id()));
        var view = planning.view(owner, adventure, campaign);
        assertEquals(plan.id(), view.planId());
        EncounterTemplate authored = facts().orElseThrow().options().stream().map(option -> option.template())
                .filter(template -> template.id().equals("close-rush")).findFirst().orElseThrow();
        assertEquals(authored, view.encounter());
    }

    private void assertFailed(String code, EncounterPlanning planning) {
        var processed = processed(planning);
        assertEquals("FAILED|" + code, processed.outcome() + "|" + processed.code());
        assertEquals("FAILED|" + code, jdbc.queryForObject("select status || '|' || failure_code from ai_job where id = ?",
                String.class, processed.jobId()));
    }

    /** One opponent of one template in one zone, for the snapshot the task was given. */
    private static String composed(PlannerTaskPort.Seen seen, String template, String participant, String zone) {
        return PlannerTaskPort.output(seen, "proposed", body(seen.context().path("snapshotHash").asString(), template,
                List.of(Map.of("participantId", participant, "zoneId", zone)), null));
    }

    /** A lawful composition for another snapshot than the one the task was given. */
    private static String foreignSnapshot(PlannerTaskPort.Seen seen) {
        return PlannerTaskPort.output(seen, "proposed", body("0".repeat(64), "trail-ambush",
                List.of(Map.of("participantId", "raider", "zoneId", "entry")), null));
    }

    private static Map<String, Object> body(String hash, String template, List<Map<String, String>> roster, String reason) {
        var body = new LinkedHashMap<String, Object>();
        body.put("snapshotHash", hash);
        body.put("templateId", template);
        body.put("roster", new ArrayList<>(roster));
        body.put("reasonCode", reason);
        return body;
    }

    /** One claimable job the preparation service did not make itself, more urgent than its own. */
    private static JobRequest job(String kind, String contract) {
        String hash = "a".repeat(64);
        return new JobRequest(kind, "revision:0", "initial", contract, hash, hash, hash, hash, 900, false, Duration.ZERO,
                Duration.ofHours(1), 2, 10, 10);
    }

    private Optional<EncounterPlanningFacts.Facts> facts() {
        var content = catalogs.pinned(owner, adventure, campaign);
        var snapshot = new TransactionTemplate(manager);
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return snapshot.execute(status -> EncounterPlanningFacts.read(jdbc, campaign, content, EncounterDifficulty.STANDARD));
    }

    private UUID newestJob() {
        return jdbc.queryForObject("select id from ai_job order by created_at desc limit 1", UUID.class);
    }

    /** Set the player's Health directly, as the reader's suite does. */
    private void health(int value) {
        jdbc.update("update actor_resource set current_value = ?, row_version = row_version + 1 where campaign_id = ? "
                + "and actor_id = ? and resource_key = 'vigor'", value, campaign, player);
    }

    private long count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Long.class);
    }

    private void execute(TypedCommand command) {
        var execution = executions.execute(owner, adventure, campaign, new OperationAdmissionService.Command(
                UUID.randomUUID().toString(), revision, command.type(), command.payload()));
        assertEquals(OperationStatus.COMMITTED, execution.operation().status(), command.toString());
        revision = execution.operation().committedRevision();
    }
}
