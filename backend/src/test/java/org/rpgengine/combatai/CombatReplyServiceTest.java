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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.adventure.AdventureWorkspace;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.characters.ArmoryPack;
import org.rpgengine.combat.CombatReplyQueue;
import org.rpgengine.combat.CombatTacticsSource;
import org.rpgengine.combat.EncounterPack;
import org.rpgengine.combat.EncounterWriter;
import org.rpgengine.combat.TacticalIntent;
import org.rpgengine.commands.CanonicalCommitService;
import org.rpgengine.commands.CommandExecutionService;
import org.rpgengine.commands.CommandRuleCatalogs;
import org.rpgengine.commands.OperationAdmissionService;
import org.rpgengine.commands.OperationStatus;
import org.rpgengine.commands.RandomDrawService;
import org.rpgengine.commands.TypedCommand;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.content.PackStaging;
import org.rpgengine.identity.OwnerProfile;
import org.rpgengine.inference.InferenceSlot;
import org.rpgengine.inference.RuntimeStatus;
import org.rpgengine.inference.TaskResult;
import org.rpgengine.inference.contract.CombatReplyContract;
import org.rpgengine.inference.contract.ContractRunner;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.rpgengine.inference.scheduling.SchedulerSettings;
import org.rpgengine.inference.scheduling.TaskLedger;
import org.rpgengine.inference.session.ScopedSessions;
import org.rpgengine.memory.ContextAssembler;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Real PostgreSQL acceptance of combat replies (P12.4-C.1, V42, ADR 0069): the real command pipeline, scheduler, ledger, contract
 * and readers, with only the runtime scripted ({@link CombatTaskPort}).
 *
 * <p>The fight is {@code parley-ground}: an unarmed {@code captain} and {@code squire} stand beside the player, so after the
 * initiative every decision is the player's and nobody falls.
 */
@SpringBootTest
class CombatReplyServiceTest {
    private static final String LINE = "You ask much for so little, traveller.";
    private static final String REACTION = "The captain does not lower the blade.";
    private static final String SECRET = "The old bridge will not hold a cart.";
    @Autowired private CommandExecutionService springExecutions;
    @Autowired private CombatReplyService springReplies;
    @Autowired private OperationAdmissionService admissions;
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private RandomDrawService draws;
    @Autowired private CanonicalCommitService commits;
    @Autowired private CombatBindings bindings;
    @Autowired private CharacterBeliefs beliefs;
    @Autowired private ContextAssembler context;
    @Autowired private TaskLedger ledger;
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
    private CombatTaskPort port;
    private ContractRunner runner;
    private CombatReplyService replies;
    private CommandExecutionService executions;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    CombatReplyServiceTest() { }

    /** Register the tactics pack, create a campaign on it and put an enabled reply service behind the real pipeline. */
    @BeforeEach
    void prepare() throws Exception {
        clear();
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            var profile = OwnerProfile.create("Owner", Instant.now());
            entities.persist(profile);
            owner = profile.getId();
            var workspace = AdventureWorkspace.create(owner, "Replies", "replies", SupportedLocale.EN, Instant.now());
            entities.persist(workspace);
            adventure = workspace.getId();
        });
        UUID content = registry.register(adventure, new PackStaging(PackStaging.Limits.standard())
                .archive(new ByteArrayInputStream(ArmoryPack.zip(EncounterPack.tactics())))).revisionId();
        var created = creation.create(owner, adventure, new CampaignCreationService.Request(UUID.randomUUID(), content,
                "Campaign", SupportedLocale.EN, new CharacterChoices("Player", "surveyor", Map.of(), Map.of(), null, null)));
        campaign = created.campaignId();
        player = created.actorId();
        revision = 0;
        port = new CombatTaskPort();
        var scheduler = new InferenceScheduler(new ScopedSessions(port, 16), port, ledger, SchedulerSettings.defaults(),
                Clock.systemUTC(), () -> 0.5);
        scheduler.recover();
        runner = new ContractRunner(scheduler, Clock.systemUTC());
        replies = service(true);
        executions = pipeline(replies);
    }

    /** Remove disposable rows, preserving production constraints. */
    @AfterEach
    void clear() {
        jdbc.execute("truncate campaign_romance, book_page_mark, actor_episode, actor_life_change, "
                + "combat_reply, encounter_plan, encounter_participant, encounter, quest_objective, quest_state, "
                + "location_visit, item_creation, equipment_assignment, actor_condition, ai_session_record, memory_invalidation, "
                + "memory_summary, memory_summary_job, relationship_change, faction_clock_change, learned_recipe, "
                + "canon_correction, actor_commitment, actor_sighting, knowledge_belief, knowledge_claim, inference_task, "
                + "narration_publication, presentation_event, presentation_job, campaign_stream_message, campaign_stream_head, "
                + "campaign_known_fact, campaign_known_quest, campaign_creation, character_state, item_instance, "
                + "learned_ability, plan_activation, plan_disposition, plan_admission, plan_dependency, quest_plan_artifact, "
                + "ai_job_attempt, ai_job, planning_snapshot, query_epoch, campaign_mutation_lease, operation_random_draw, "
                + "campaign_random_seed, canonical_outbox, campaign_checkpoint, reward_settlement, campaign_event, "
                + "operation_journal, actor_resource, actor, presentation_campaign_settings, campaign, "
                + "content_revision_report, content_revision_file, content_revision, adventure_workspace, "
                + "identity_owner_profile");
    }

    /** Off by default: the installed pipeline queues nothing, asks nobody and starts no thread. */
    @Test
    void theInstalledDefaultQueuesNothing() {
        assertFalse(springReplies.settings().replies());
        executions = springExecutions;
        fight("parley-ground");
        play(speech("captain"));
        assertFalse(springReplies.runNext());
        assertEquals(0, rows());
        var idle = new CombatReplyWorker(springReplies, true, 1000);
        idle.start();
        assertFalse(idle.isRunning());
    }

    /**
     * The participant the player spoke to answers those words. The request is bound to the committed revision, the row names the
     * operation's last event and its speaker, and nothing of the world changes.
     */
    @Test
    void aParticipantAnswersTheWordsSpokenToIt() {
        fight("parley-ground");
        UUID operation = play(speech("captain"));
        assertEquals("QUEUED|captain", row(operation, "status || '|' || participant_id"));
        replies.committed(adventure, campaign, operation, revision, new TacticalIntent.Speech("captain", "Again."));
        assertEquals(1, rows(), "one operation gets one reply");

        port.then(view -> CombatTaskPort.replied(view, LINE, REACTION));
        var before = world();
        assertTrue(replies.runNext());
        assertEquals(before, world());
        assertEquals("SHOWN|en|captain|" + LINE + "|" + REACTION, row(operation, "status || '|' || locale || '|' || speaker_name "
                + "|| '|' || speech || '|' || narration"));
        assertEquals("scripted|fixture-model|low|" + new CombatReplyContract().templateHash(), row(operation,
                "runtime || '|' || model || '|' || effort || '|' || template_hash"));
        assertEquals(jdbc.queryForObject("select max(sequence)::text from campaign_event where operation_id = ?", String.class,
                operation), row(operation, "after_sequence::text"));
        assertFalse(replies.runNext());

        assertEquals(1, port.seen.size());
        var seen = port.seen.getFirst();
        assertEquals(InferenceSlot.STANDARD, seen.request().slot());
        assertEquals(revision, seen.envelope().path("baseRevision").asLong());
        assertEquals("captain", seen.context().path("speaker").path("participantId").asString());
        assertEquals("Let us pass.", seen.context().path("heard").path("text").asString());
        assertEquals(0, seen.context().path("outcome").size());
        assertEquals(0, seen.context().path("beliefs").size());
    }

    /** A declared action is answered from its public outcome, which the reply must cite and cannot change. */
    @Test
    void aDeclaredActionIsAnsweredFromItsOutcome() {
        fight("parley-ground");
        UUID operation = play(new TypedCommand.Interact("hopeless-plea", "captain"));
        port.then(view -> CombatTaskPort.replied(view, LINE, null));
        assertTrue(replies.runNext());
        assertEquals("SHOWN", row(operation, "status"));
        var seen = port.seen.getFirst().context();
        assertTrue(seen.path("heard").isNull());
        assertEquals(3, seen.path("outcome").size());
        assertEquals("captain refuses hopeless-plea: the fight goes on.", seen.path("outcome").get(2).path("text").asString());
        assertFalse(seen.toString().contains("difficulty"), "the check's difficulty is internal");
    }

    /**
     * A reply never speaks over a newer state: not when the player acted before it was asked for, not when the player acts while
     * it is written, and not when the campaign's language changed. The runtime is freed at once.
     */
    @Test
    void theNextStepEndsTheReplyItOvertakes() throws Exception {
        fight("parley-ground");
        UUID queued = play(speech("captain"));
        play(new TypedCommand.EndActivation());
        assertTrue(replies.runNext());
        silent(queued, "STALE|stale-revision");
        assertEquals(0, port.seen.size(), "a stale reply is not paid for");

        UUID overtaken = play(speech("captain"));
        port.then(view -> {
            play(new TypedCommand.EndActivation());
            return CombatTaskPort.replied(view, LINE, null);
        });
        assertTrue(replies.runNext());
        silent(overtaken, "STALE|stale-revision");

        UUID running = play(speech("captain"));
        port.hangs();
        int asked = port.seen.size();
        var serving = CompletableFuture.supplyAsync(replies::runNext);
        until(() -> port.seen.size() > asked);
        play(new TypedCommand.EndActivation());
        assertTrue(serving.get(10, TimeUnit.SECONDS), "the wait ends with the player's step, not with the budget");
        silent(running, "STALE|stale-revision");
        until(() -> !port.cancelled.isEmpty());
    }

    /** Lines in a language the campaign no longer uses are not shown. */
    @Test
    void aReplyInTheOldLanguageIsNotShown() {
        fight("parley-ground");
        UUID operation = play(speech("captain"));
        port.then(view -> {
            jdbc.update("update presentation_campaign_settings set narrative_locale = 'it', locale_revision = locale_revision + 1, "
                    + "updated_at = now(), row_version = row_version + 1 where campaign_id = ?", campaign);
            return CombatTaskPort.replied(view, LINE, null);
        });
        assertTrue(replies.runNext());
        silent(operation, "STALE|stale-revision");
    }

    /** Whatever goes wrong with a reply is a private reason and nothing else: an invalid one is repaired once. */
    @Test
    void withoutAUsableReplyNobodySpeaks() {
        fight("parley-ground");
        UUID invalid = play(speech("captain"));
        port.then(view -> CombatTaskPort.reply(view, "proposed", LINE, null, List.of("event.999"), null))
                .then(view -> CombatTaskPort.reply(view, "proposed", LINE, null, List.of("event.999"), null));
        assertTrue(replies.runNext());
        silent(invalid, "REPLY_INVALID|unknown-reference");
        assertEquals(2, port.seen.size());

        play(new TypedCommand.EndActivation());
        UUID declined = play(speech("captain"));
        port.then(view -> CombatTaskPort.reply(view, "cannot-complete", null, null, List.of(), "out-of-scope"));
        assertTrue(replies.runNext());
        silent(declined, "REPLY_INVALID|out-of-scope");

        play(new TypedCommand.EndActivation());
        UUID failed = play(speech("captain"));
        port.ends(TaskResult.Status.FAILED, "turn-failed");
        assertTrue(replies.runNext());
        silent(failed, "PROVIDER_UNAVAILABLE|turn-failed");

        int asked = port.seen.size();
        play(new TypedCommand.EndActivation());
        UUID down = play(speech("captain"));
        port.state(RuntimeStatus.State.UNAVAILABLE);
        assertTrue(replies.runNext());
        silent(down, "PROVIDER_UNAVAILABLE|runtime-unavailable");
        assertEquals(asked, port.seen.size());
    }

    /** Only words and actions that address somebody are queued, and none without a runtime. */
    @Test
    void onlyAnAddressedParticipantIsAsked() {
        fight("parley-ground");
        play(new TypedCommand.MoveZone("bridge"));
        play(new TypedCommand.EndActivation());
        assertEquals(0, rows());
        port.state(RuntimeStatus.State.DISABLED);
        play(new TypedCommand.Interact("sway", "squire"));
        assertEquals(0, rows());
    }

    /** The operation has committed before the queue is told, so a queue that fails costs the reply and never the command. */
    @Test
    void aBrokenQueueLeavesTheCommandCommitted() {
        executions = pipeline((adventureId, campaignId, operation, at, intent) -> {
            assertEquals("COMMITTED", jdbc.queryForObject("select status from operation_journal where id = ?", String.class,
                    operation));
            throw new IllegalStateException("fixture");
        });
        fight("parley-ground");
        UUID operation = play(speech("captain"));
        assertEquals(revision, jdbc.queryForObject("select committed_revision from operation_journal where id = ?", Long.class,
                operation));
        assertEquals(0, rows());
    }

    /** A restart sends nothing twice: what was being asked for ends, what was only queued is asked for while it is current. */
    @Test
    void aRestartNeverAsksTwice() {
        fight("parley-ground");
        UUID sent = play(speech("captain"));
        jdbc.update("update combat_reply set status = 'RUNNING', runner_id = gen_random_uuid(), started_at = now()");
        play(new TypedCommand.EndActivation());
        UUID queued = play(speech("captain"));

        var restarted = service(true);
        assertEquals(1, restarted.recover());
        silent(sent, "INTERRUPTED|restarted");
        port.then(view -> CombatTaskPort.replied(view, null, REACTION));
        assertTrue(restarted.runNext());
        assertEquals("SHOWN|" + REACTION, row(queued, "status || '|' || narration"));
        assertEquals(1, port.seen.size());

        play(new TypedCommand.EndActivation());
        UUID left = play(speech("captain"));
        assertEquals(1, service(false).recover());
        silent(left, "INTERRUPTED|switched-off");
    }

    /**
     * A participant that stands for a campaign actor voices only what the player holds true as well. What the player must not
     * learn is neither in the request nor accepted in a reply.
     */
    @Test
    void aSecretIsNeitherAskedForNorShown() {
        fight("toll-parley");
        UUID warden = UUID.randomUUID();
        jdbc.update("insert into actor (id, campaign_id, kind, definition_id, display_name, location_id, created_revision, "
                + "created_at) values (?, ?, 'NPC', 'warden', 'Warden', 'trailhead', 0, now())", warden, campaign);
        believe(warden, claim(SECRET));
        UUID shared = claim("The toll box is empty tonight.");
        believe(warden, shared);
        believe(player, shared);
        UUID operation = play(speech("keeper"));
        port.then(view -> CombatTaskPort.replied(view, SECRET, null)).then(view -> CombatTaskPort.replied(view, SECRET, null));
        assertTrue(replies.runNext());
        silent(operation, "REPLY_INVALID|scope-leak");

        var seen = port.seen.getFirst();
        assertFalse(seen.request().instructions().contains(SECRET));
        assertEquals("[{\"id\":\"belief." + shared + "\",\"text\":\"The toll box is empty tonight.\"}]",
                seen.context().path("beliefs").toString());
        assertEquals("keeper", seen.context().path("speaker").path("name").asString(), "a fight never names the portrayed NPC");
        assertFalse(seen.request().instructions().contains("Warden"));
    }

    /** A queued reply wakes the worker, which does not wait for its poll. */
    @Test
    void theWorkerAnswersAtOnce() {
        var worker = new CombatReplyWorker(replies, true, 60_000);
        worker.start();
        try {
            assertTrue(worker.isRunning());
            port.then(view -> CombatTaskPort.replied(view, LINE, null));
            fight("parley-ground");
            UUID operation = play(speech("captain"));
            until(() -> row(operation, "status").equals("SHOWN"));
        } finally {
            worker.stop();
        }
        assertFalse(worker.isRunning());
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    private CombatReplyService service(boolean enabled) {
        return new CombatReplyService(jdbc, manager, port, runner, bindings, beliefs, context,
                CombatAiSettings.defaults().withReplies(enabled));
    }

    private CommandExecutionService pipeline(CombatReplyQueue queue) {
        return new CommandExecutionService(admissions, catalogs, draws, commits, entities, jdbc, manager, CombatTacticsSource.FIXED,
                queue);
    }

    /** Enter a fight and reach the player's first decision. */
    private void fight(String template) {
        play(new TypedCommand.Engage(template, null));
        play(new TypedCommand.RollInitiative());
        assertTrue(EncounterWriter.state(jdbc, campaign).orElseThrow().playerDecision());
    }

    private static TypedCommand speech(String recipient) {
        return new TypedCommand.CombatSpeak(recipient, "Let us pass.");
    }

    /** Commit one command. @return its operation */
    private UUID play(TypedCommand command) {
        var execution = executions.execute(owner, adventure, campaign, new OperationAdmissionService.Command(
                UUID.randomUUID().toString(), revision, command.type(), command.payload()));
        assertEquals(OperationStatus.COMMITTED, execution.operation().status(), command.toString());
        assertFalse(execution.receipt().isEmpty());
        revision = execution.operation().committedRevision();
        return execution.operation().operationId();
    }

    private int rows() {
        return jdbc.queryForObject("select count(*) from combat_reply", Integer.class);
    }

    private String row(UUID operation, String columns) {
        return jdbc.queryForObject("select " + columns + " from combat_reply where operation_id = ?", String.class, operation);
    }

    /** The row ended without a line, for this private reason. */
    private void silent(UUID operation, String reason) {
        assertEquals("SILENT|" + reason, row(operation, "status || '|' || cause || '|' || detail"));
        assertEquals("true", row(operation, "(speech is null and narration is null and settled_at is not null)::text"));
    }

    private static void until(BooleanSupplier reached) {
        var deadline = Instant.now().plusSeconds(10);
        while (!reached.getAsBoolean()) {
            assertTrue(Instant.now().isBefore(deadline), "not reached in time");
            try {
                Thread.sleep(20);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
        }
    }

    /** A true statement only its holders know, established with the last committed event. */
    private UUID claim(String statement) {
        UUID claim = UUID.randomUUID();
        long sequence = lastSequence();
        jdbc.update("insert into knowledge_claim (id, campaign_id, subject_ref, predicate, statement, statement_locale, "
                + "disclosure, truth, established_revision, established_world_time, established_event_sequence, "
                + "truth_revision, truth_event_sequence) values (?, ?, ?, 'STATEMENT', ?, 'en', 'HOLDERS', 'TRUE', ?, 0, ?, ?, ?)",
                claim, campaign, "actor:" + player, statement, revision, sequence, revision, sequence);
        return claim;
    }

    private void believe(UUID holder, UUID claim) {
        jdbc.update("insert into knowledge_belief (id, campaign_id, holder_actor_id, claim_id, stance, acquisition, "
                + "learned_revision, learned_world_time, learned_event_sequence) values (?, ?, ?, ?, 'KNOWS', 'OBSERVED', ?, 0, ?)",
                UUID.randomUUID(), campaign, holder, claim, revision, lastSequence());
    }

    private long lastSequence() {
        return jdbc.queryForObject("select max(sequence) from campaign_event where campaign_id = ?", Long.class, campaign);
    }

    /** Every table of the world, for exact before/after comparison. */
    private Map<String, List<String>> world() {
        var tables = new LinkedHashMap<String, List<String>>();
        for (String table : List.of("campaign", "actor", "actor_resource", "campaign_event", "canonical_outbox", "encounter",
                "encounter_participant", "operation_journal", "presentation_job", "campaign_stream_message")) {
            tables.put(table, jdbc.queryForList("select to_jsonb(t)::text from " + table + " t order by 1", String.class));
        }
        return tables;
    }
}
