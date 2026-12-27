package org.rpgengine.commands;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.adventure.AdventureWorkspace;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CampaignEvent;
import org.rpgengine.campaign.CampaignMode;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.campaign.CreatedNpcs;
import org.rpgengine.campaign.EventVisibility;
import org.rpgengine.content.CampaignDependencies;
import org.rpgengine.content.ClosureDiagnosis;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.content.PackStaging;
import org.rpgengine.identity.LocalHttpAdmission;
import org.rpgengine.identity.OwnerProfile;
import org.rpgengine.inference.CompletedTaskHandle;
import org.rpgengine.inference.InferenceSlot;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.RuntimeStatus;
import org.rpgengine.inference.TaskHandle;
import org.rpgengine.inference.TaskRequest;
import org.rpgengine.inference.TaskResult;
import org.rpgengine.inference.contract.ContractRunner;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.rpgengine.inference.scheduling.ScheduledTask;
import org.rpgengine.inference.scheduling.SchedulerSettings;
import org.rpgengine.inference.scheduling.TaskLedger;
import org.rpgengine.inference.scheduling.WorkClass;
import org.rpgengine.inference.session.AiRole;
import org.rpgengine.inference.session.Audience;
import org.rpgengine.inference.session.RenewalPolicy;
import org.rpgengine.inference.session.ScopedSessions;
import org.rpgengine.inference.session.SessionJournal;
import org.rpgengine.inference.session.SessionScope;
import org.rpgengine.knowledge.KnowledgeChange;
import org.rpgengine.knowledge.KnowledgeChange.Acquisition;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentDisclosure;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentKind;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentStatus;
import org.rpgengine.knowledge.KnowledgeChange.Disclosure;
import org.rpgengine.knowledge.KnowledgeChange.Predicate;
import org.rpgengine.knowledge.KnowledgeChange.Stance;
import org.rpgengine.knowledge.KnowledgeChange.Truth;
import org.rpgengine.memory.ContextAssembler;
import org.rpgengine.memory.ContextBudget;
import org.rpgengine.memory.ContextEnvelope;
import org.rpgengine.memory.ContextItem;
import org.rpgengine.memory.ContextItem.Standing;
import org.rpgengine.memory.ContinuitySummarizer;
import org.rpgengine.memory.ContinuitySummarizer.Processed;
import org.rpgengine.memory.MemoryReconciliation;
import org.rpgengine.memory.MemorySettings;
import org.rpgengine.memory.MemorySummaries;
import org.rpgengine.memory.MemorySummaries.Freshness;
import org.rpgengine.memory.MemoryWorker;
import org.rpgengine.memory.OperationalCheckpoints;
import org.rpgengine.memory.OperationalCheckpoints.Capture;
import org.rpgengine.memory.OperationalCheckpoints.Verification;
import org.rpgengine.memory.PackGlossaries;
import org.rpgengine.memory.ResumeCards;
import org.rpgengine.memory.SessionRehydration;
import org.rpgengine.memory.SessionRenewalService;
import org.rpgengine.memory.StoryMemory;
import org.rpgengine.memory.StoryMemoryController;
import org.rpgengine.presentation.NarrationPort;
import org.rpgengine.presentation.PresentationEventStore;
import org.rpgengine.presentation.PresentationJobService;
import org.rpgengine.presentation.PresentationScopePort;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Real PostgreSQL proof of P09.3 (docs/08 sections 3, 8 and 10, docs/21 section 10, ADR 0005,
 * ADR 0007) over a campaign created by production code from sealed registered packs, with history
 * from ordinary player commands, knowledge from trusted internal operations through the real
 * canonical commit, and only the summarizer runtime scripted ({@link PlannerTaskPort}) behind a real
 * fair scheduler.
 *
 * <p>The suite proves that operational checkpoints are deterministic, hash-verified, taken only at
 * safe boundaries and bounded; that summary jobs are requested under pressure and at the end of a
 * scene (P22.13-B), deduplicated, bounded, retried and failed without touching canonical state; that
 * a recorded summary has exact coverage and versioned sources, stays inside its audience and is
 * assembled as a labelled, optional {@code summary} item; that freshness detects newer events,
 * explicit invalidations and a restore-style generation change while play that goes on leaves a
 * summary usable; that a stretch a correction took away is told again; and that summaries become chapters and
 * chapters a book (P22.13-C), which a correction takes away as well. The story memory is on in every case but those about turning it on
 * and off (P22.13-D).
 *
 * <p>P09.4 cases prove renewal triggers, session records and rehydration. P09.5 cases prove restart
 * reconciliation (docs/08 section 10): unusable checkpoints are replaced from canonical state,
 * summary work of a diverged or rolled-back history is retired and stays stale, a lost pinned
 * dependency pauses mutation and is explained by the resume card, and committed narration that a
 * crash interrupted resumes exactly once after a restart, behind a rehydrated narrator that does not
 * replay the opening.
 */
@SpringBootTest
class MemoryContinuityTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String HASH = "c".repeat(64);
    private static final String POLICY = "d".repeat(64);
    private static final String SECRET = "A surveyor moved the boundary stones at night.";
    private static final String HELD = "The warden hides a key under the waystone.";
    private static final String PROMISE = "I will show you the hidden ford before dusk.";
    private static final String SUMMARY = "The traveller waited at the trailhead while the warden kept watch.";
    private static final String CHAPTER = "The traveller spent the whole day at the trailhead while the warden kept watch.";
    @Autowired private CommandExecutionService executions;
    @Autowired private CanonicalCommitService commits;
    @Autowired private MutationLeaseService leases;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private TaskLedger ledger;
    @Autowired private ContextAssembler assembler;
    @Autowired private OperationalCheckpoints checkpoints;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    @Autowired private SessionJournal journal;
    @Autowired private SessionRehydration rehydration;
    @Autowired private MemoryReconciliation reconciliation;
    @Autowired private ResumeCards cards;
    @Autowired private CampaignDependencies dependencies;
    @Autowired private PackGlossaries glossaries;
    @Autowired private PresentationJobService presentations;
    @Autowired private PresentationEventStore presentationEvents;
    @Autowired private PresentationScopePort presentationScopes;
    @Autowired private JournalRecoveryService journalRecovery;
    private UUID owner;
    private UUID adventure;
    private UUID revision;
    private UUID campaign;
    private UUID player;
    private UUID warden;
    private UUID hermit;
    private UUID promise;
    private PlannerTaskPort port;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    MemoryContinuityTest() { }

    /** Register the dependency and root packs, then create an English campaign through production code and turn its story memory on. */
    @BeforeEach
    void prepare() throws Exception {
        clear();
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            var profile = OwnerProfile.create("Owner", Instant.now());
            entities.persist(profile);
            owner = profile.getId();
            var workspace = AdventureWorkspace.create(owner, "Memory", "memory", SupportedLocale.EN, Instant.now());
            entities.persist(workspace);
            adventure = workspace.getId();
        });
        var fixture = new TreeMap<>(new PackStaging(PackStaging.Limits.standard()).directory(
                Path.of(getClass().getResource("/packs/fantasy-exploration").toURI())).files());
        var dependency = register(CommandExecutionTest.dependencyPack(fixture), "test:dep", List.of());
        revision = register(rootPack(fixture), "test:memory", List.of(CommandExecutionTest.pin(dependency)))
                .revisionId();
        var created = creation.create(owner, adventure, new CampaignCreationService.Request(UUID.randomUUID(),
                revision, "Campaign", SupportedLocale.EN, new CharacterChoices("Player", "surveyor", Map.of(), Map.of(),
                        null, null)));
        campaign = created.campaignId();
        player = created.actorId();
        warden = CreatedNpcs.id(jdbc, campaign, "warden");
        hermit = CreatedNpcs.id(jdbc, campaign, "hermit");
        jdbc.update("insert into campaign_story_memory (campaign_id, enabled) values (?, true)", campaign);
    }

    /** Remove disposable rows, preserving production constraints and triggers. */
    @AfterEach
    void clear() {
        jdbc.execute("truncate campaign_story_memory, campaign_romance, book_page_mark, encounter_participant, encounter, quest_objective, quest_state, location_visit, item_creation, equipment_assignment, actor_condition, ai_session_record, memory_invalidation, memory_summary, memory_summary_job, actor_episode, actor_life_change, relationship_change, faction_clock_change, learned_recipe, canon_correction, actor_commitment, actor_sighting, "
                + "knowledge_belief, knowledge_claim, inference_task, narration_publication, presentation_event, presentation_job, "
                + "campaign_stream_message, campaign_stream_head, campaign_known_fact, campaign_known_quest, "
                + "campaign_creation, character_state, item_instance, learned_ability, plan_activation, "
                + "plan_disposition, plan_admission, plan_dependency, quest_plan_artifact, ai_job_attempt, ai_job, "
                + "planning_snapshot, query_epoch, campaign_mutation_lease, operation_random_draw, campaign_random_seed, "
                + "canonical_outbox, campaign_checkpoint, reward_settlement, campaign_event, operation_journal, "
                + "actor_resource, actor, presentation_campaign_settings, campaign, content_revision_report, "
                + "content_revision_file, content_revision, adventure_workspace, identity_owner_profile");
    }

    /**
     * A checkpoint is the canonical jsonb snapshot with its SQL-computed hash: equal state yields the
     * existing checkpoint, a later revision makes it outdated, a live mutation lease refuses capture,
     * a tampered or divergent row is detected, the RNG seed is never recorded and retention is bounded.
     */
    @Test
    void operationalCheckpointsAreDeterministicVerifiedAndTakenOnlyAtSafeBoundaries() throws Exception {
        assertEquals(Verification.Status.NONE, checkpoints.verify(campaign).status());
        execute(new TypedCommand.Wait(60));
        Capture first = checkpoints.capture(campaign);
        assertEquals(Capture.Outcome.CAPTURED, first.outcome());
        assertEquals(revision(), first.revision());
        assertEquals(Capture.Outcome.EXISTING, checkpoints.capture(campaign).outcome());
        assertEquals(Verification.Status.VALID, checkpoints.verify(campaign).status());
        var stored = checkpoints.latest(campaign).orElseThrow();
        assertEquals(sha256(stored.snapshotJson()), stored.snapshotHash(), "hash of the canonical jsonb text");
        JsonNode snapshot = JSON.readTree(stored.snapshotJson());
        assertEquals("operational", snapshot.path("kind").asString());
        assertEquals(revision(), snapshot.path("campaign").path("stateRevision").asLong());
        assertEquals(player.toString(), snapshot.path("playerActorId").asString());
        assertEquals(3, snapshot.path("actors").size());
        assertTrue(snapshot.path("encounter").isNull());
        assertTrue(snapshot.path("rng").isObject() || snapshot.path("rng").isNull());
        assertFalse(stored.snapshotJson().contains("\"seed\""), "the RNG seed is never part of a checkpoint");

        execute(new TypedCommand.Wait(30));
        assertEquals(Verification.Status.OUTDATED, checkpoints.verify(campaign).status());
        assertEquals(Capture.Outcome.CAPTURED, checkpoints.capture(campaign).outcome());
        assertEquals(Verification.Status.VALID, checkpoints.verify(campaign).status());

        // A live mutation lease marks a possible commit in progress: nothing is written.
        UUID operation = accepted();
        var grant = leases.acquire(adventure, campaign, operation, operation, Duration.ofSeconds(60));
        try {
            assertEquals(Capture.Outcome.UNSAFE_BOUNDARY, checkpoints.capture(campaign).outcome());
        } finally {
            leases.release(adventure, campaign, operation, grant.token());
        }

        // Retention keeps the newest checkpoints only.
        execute(new TypedCommand.Wait(30));
        assertEquals(Capture.Outcome.CAPTURED, checkpoints.capture(campaign).outcome());
        assertEquals(1, checkpoints.prune(campaign, 2));
        assertEquals(2, count("campaign_checkpoint"));
        assertEquals(revision(), checkpoints.latest(campaign).orElseThrow().revision(), "the newest are kept");

        // Tampering and divergence are detected; capture refuses to confirm a divergent row.
        jdbc.update("delete from campaign_checkpoint where campaign_id = ? and state_revision = ?", campaign, revision());
        forge("{\"kind\":\"operational\"}", "0".repeat(64));
        assertEquals(Verification.Status.CORRUPT, checkpoints.verify(campaign).status());
        jdbc.update("delete from campaign_checkpoint where campaign_id = ? and state_revision = ?", campaign, revision());
        forge("{\"kind\":\"operational\"}", null);
        assertEquals(Verification.Status.DIVERGED, checkpoints.verify(campaign).status());
        assertEquals(Capture.Outcome.MISMATCH, checkpoints.capture(campaign).outcome());
    }

    /**
     * Summaries are requested only under pressure (or at the end of a scene, from half of it on),
     * deduplicated while pending, and recorded with exactly the supplied events, every supplied
     * source with its row version and the named entities. The public summarizer never sees the
     * secret, and the recorded summary is assembled as a labelled, optional item for the public
     * audience only; newer events make it behind, not stale.
     */
    @Test
    void summariesAreDuePerPolicyAndRecordPreciseSourceLinkedCoverage() {
        seedKnowledge();
        var summaries = summaries(MemorySettings.defaults().withSummaries(true).withPressure(8));
        var summarizer = summarizer(summaries);
        while (publicEvents().size() < 7) {
            execute(new TypedCommand.Wait(60));
        }
        assertEquals(MemorySummaries.Request.Outcome.NOT_DUE, summaries.request(campaign, Audience.PUBLIC).outcome());
        execute(new TypedCommand.Wait(60));
        var requested = summaries.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, requested.outcome());
        var again = summaries.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.PENDING, again.outcome());
        assertEquals(requested.jobId(), again.jobId(), "a pending job is deduplicated");
        var publicEvents = publicEvents();
        assertEquals(publicEvents.getFirst(), requested.rangeFrom());
        assertEquals(publicEvents.getLast(), requested.rangeTo());

        long before = revision();
        port.then(MemoryContinuityTest::summarized);
        Processed processed = summarizer.processNext(UUID.randomUUID()).orElseThrow();
        assertEquals(Processed.Outcome.RECORDED, processed.outcome(), String.valueOf(processed.code()));
        assertEquals(before, revision(), "recording a summary never changes canonical state");

        JsonNode seen = port.seen.getFirst().context();
        assertEquals("summary", port.seen.getFirst().envelope().path("taskKind").asString());
        assertEquals("summarizer", port.seen.getFirst().envelope().path("role").asString());
        assertEquals("public", port.seen.getFirst().envelope().path("audience").asString());
        assertFalse(seen.toString().contains(SECRET), "the public summarizer never receives the secret");
        assertTrue(seen.toString().contains(HELD) && seen.toString().contains(PROMISE));

        var row = jdbc.queryForMap("select audience, covered_events::text as covered, sources::text as sources, "
                + "source_revision, body::text as body from memory_summary where id = ?", processed.summaryId());
        assertEquals("public", row.get("audience"));
        assertEquals(publicEvents.toString().replace("[", "{").replace("]", "}").replace(" ", ""), row.get("covered"));
        JsonNode sources = JSON.readTree((String) row.get("sources"));
        assertTrue(sources.toString().contains("commitment:" + promise));
        sources.forEach(source -> assertTrue(source.path("version").isNumber()));
        assertTrue(((String) row.get("body")).contains(SUMMARY));
        assertEquals(Freshness.Status.CURRENT, summaries.freshness(processed.summaryId()).status());
        assertEquals(MemorySummaries.Request.Outcome.UP_TO_DATE, summaries.request(campaign, Audience.PUBLIC).outcome());

        var envelope = assembled(AiRole.NARRATOR, Audience.PUBLIC);
        ContextItem summary = only(envelope, Standing.SUMMARY);
        assertFalse(summary.mandatory());
        assertEquals("current", summary.fields().get("freshness"));
        assertEquals(SUMMARY, summary.fields().get("summary"));
        assertEquals(publicEvents.stream().map(sequence -> "event:" + sequence).toList(),
                summary.fields().get("coveredEvents"));
        assertTrue(envelope.json().contains("A derived summary of the listed earlier events"));
        assertTrue(assembled(AiRole.QUEST_PLANNER, Audience.PRIVILEGED).all().stream()
                .noneMatch(item -> item.standing() == Standing.SUMMARY), "a public summary stays public");

        execute(new TypedCommand.Wait(60));
        var behind = summaries.freshness(processed.summaryId());
        assertEquals(Freshness.Status.BEHIND, behind.status());
        assertEquals(1, behind.uncoveredEvents());
        assertEquals("behind", only(assembled(AiRole.NARRATOR, Audience.PUBLIC), Standing.SUMMARY).fields().get("freshness"));
        execute(new TypedCommand.Wait(60));
        execute(new TypedCommand.Wait(60));
        assertEquals(MemorySummaries.Request.Outcome.NOT_DUE, summaries.request(campaign, Audience.PUBLIC).outcome());

        // The player's character walking to another place ends a scene: half of the pressure is enough.
        execute(new TypedCommand.Move("grove"));
        var scene = summaries.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, scene.outcome());
        assertEquals(nextPublic(publicEvents.getLast()), scene.rangeFrom());
        assertEquals(publicEvents().getLast(), scene.rangeTo());
    }

    /**
     * Play that goes on leaves a summary usable (P22.13-B): a promise kept later only silences the note about it, and a story that
     * goes on in another language keeps it in its own. An invalidation that names what it covers makes it stale and takes it out of
     * every context, and a restore-style generation change retires it; an unrelated invalidation does not touch it. A source
     * changing between assembly and recording is caught under the lock, and the attempt is retried.
     */
    @Test
    void aSummaryOutlivesWhatChangesLaterButNotACorrectionOrARestore() {
        seedKnowledge();
        var summaries = summaries(MemorySettings.defaults().withSummaries(true).withPressure(1));
        var summarizer = summarizer(summaries);
        execute(new TypedCommand.Wait(60));

        // The traveller changes their mind while the summarizer works: the result is not recorded and the job retries.
        UUID heldBelief = jdbc.queryForObject("select id from knowledge_belief where holder_actor_id = ?", UUID.class,
                player);
        UUID heldClaim = jdbc.queryForObject("select claim_id from knowledge_belief where id = ?", UUID.class, heldBelief);
        var first = summaries.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, first.outcome());
        port.then(seen -> {
            internal(1, List.of(new KnowledgeChange.Belief(UUID.randomUUID(), player, heldClaim, Stance.DOUBTS,
                    Acquisition.INFERRED, null, null, new KnowledgeChange.Supersession(heldBelief, 0), 0)));
            return summarized(seen);
        });
        Processed raced = summarizer.processNext(UUID.randomUUID()).orElseThrow();
        assertEquals(Processed.Outcome.STALE, raced.outcome());
        assertEquals("QUEUED", jobStatus(raced.jobId()));
        assertEquals(0, count("memory_summary"));
        makeDue(raced.jobId());
        UUID summary = recorded(summarizer);
        assertEquals(new Freshness(Freshness.Status.CURRENT, List.of(), List.of(), 0), summaries.freshness(summary));
        assertEquals(List.of(Map.of("ref", "commitment:" + promise, "note", "This promise is still open.")),
                only(assembled(AiRole.NARRATOR, Audience.PUBLIC), Standing.SUMMARY).fields().get("obligations"));

        // The promise is kept: what the summary tells still happened, but its note is out of date.
        internal(1, List.of(new KnowledgeChange.Resolution(promise, 0, CommitmentStatus.FULFILLED, 0)));
        assertEquals(new Freshness(Freshness.Status.CURRENT, List.of(), List.of("commitment:" + promise), 0),
                summaries.freshness(summary));
        var kept = only(assembled(AiRole.NARRATOR, Audience.PUBLIC), Standing.SUMMARY);
        assertEquals(SUMMARY, kept.fields().get("summary"));
        assertEquals(List.of(), kept.fields().get("obligations"), "a kept promise is not told as open");
        assertEquals(MemorySummaries.Request.Outcome.UP_TO_DATE, summaries.request(campaign, Audience.PUBLIC).outcome());

        // The story goes on in Italian: the summary stays, labelled with the language it was written in.
        jdbc.update("update presentation_campaign_settings set narrative_locale = 'it', locale_revision = "
                + "locale_revision + 1, row_version = row_version + 1 where campaign_id = ?", campaign);
        assertEquals(Freshness.Status.CURRENT, summaries.freshness(summary).status());
        assertEquals("en", only(assembled(AiRole.NARRATOR, Audience.PUBLIC), Standing.SUMMARY).language());
        jdbc.update("update presentation_campaign_settings set narrative_locale = 'en', locale_revision = "
                + "locale_revision + 1, row_version = row_version + 1 where campaign_id = ?", campaign);

        // Only a correction of what it tells takes it away, and the same stretch is told again.
        summaries.invalidate(campaign, "CORRECTION", List.of("actor:" + hermit));
        assertEquals(Freshness.Status.CURRENT, summaries.freshness(summary).status(), "an unrelated correction");
        summaries.invalidate(campaign, "CORRECTION", List.of("event:" + first.rangeFrom()));
        var stale = summaries.freshness(summary);
        assertEquals(Freshness.Status.STALE, stale.status());
        assertEquals(List.of("invalidated:CORRECTION"), stale.reasons());
        assertTrue(assembled(AiRole.NARRATOR, Audience.PUBLIC).all().stream()
                .noneMatch(item -> item.standing() == Standing.SUMMARY));
        var replacement = summaries.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, replacement.outcome());
        assertEquals(first.rangeFrom(), replacement.rangeFrom());
        assertEquals(first.rangeTo(), replacement.rangeTo());
        UUID fresh = recorded(summarizer);
        assertEquals(Freshness.Status.CURRENT, summaries.freshness(fresh).status());

        // A restore-style generation change retires every summary and every queued job.
        execute(new TypedCommand.Wait(60));
        var queued = summaries.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, queued.outcome());
        jdbc.update("update campaign set recovery_generation = recovery_generation + 1, row_version = row_version + 1 "
                + "where id = ?", campaign);
        assertTrue(summaries.freshness(fresh).reasons().contains("generation"));
        assertEquals(1, summaries.recover());
        assertEquals("CANCELLED", jobStatus(queued.jobId()));
        assertTrue(summaries.claim(UUID.randomUUID()).isEmpty());
    }

    /**
     * A correction leaves a hole between two summaries. It is told again at once, however few events it holds, and the summary that
     * tells the newest events stays the one in use. Two jobs start between two events at most, and a campaign's day has a ceiling.
     */
    @Test
    void aCorrectedStretchIsToldAgainWithinTheCeilings() {
        var eager = summaries(MemorySettings.defaults().withSummaries(true).withPressure(1));
        var ordinary = summaries(MemorySettings.defaults().withSummaries(true));
        var summarizer = summarizer(eager);
        var told = new ArrayList<MemorySummaries.Request>();
        UUID newest = null;
        for (int index = 0; index < 3; index++) {
            execute(new TypedCommand.Wait(60));
            told.add(eager.request(campaign, Audience.PUBLIC));
            assertEquals(MemorySummaries.Request.Outcome.REQUESTED, told.getLast().outcome());
            newest = recorded(summarizer);
        }
        assertEquals(MemorySummaries.Request.Outcome.UP_TO_DATE, ordinary.request(campaign, Audience.PUBLIC).outcome());

        MemorySummaries.Request middle = told.get(1);
        eager.invalidate(campaign, "CORRECTION", List.of("event:" + middle.rangeFrom()));
        var again = ordinary.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, again.outcome(), "no event can join it, so it does not wait");
        assertEquals(List.of(middle.rangeFrom(), middle.rangeTo()), List.of(again.rangeFrom(), again.rangeTo()));
        recorded(summarizer);
        assertEquals("summary:" + newest, only(assembled(AiRole.NARRATOR, Audience.PUBLIC), Standing.SUMMARY).ref());

        eager.invalidate(campaign, "CORRECTION", List.of("event:" + middle.rangeFrom()));
        assertEquals(MemorySummaries.Request.Outcome.TURN_LIMIT, eager.request(campaign, Audience.PUBLIC).outcome(),
                "two jobs have started since the newest event");
        execute(new TypedCommand.Wait(60));
        assertEquals(MemorySummaries.Request.Outcome.DAILY_LIMIT, summaries(MemorySettings.defaults().withSummaries(true)
                .withPressure(1).withDailyAttempts(4)).request(campaign, Audience.PUBLIC).outcome(), "four attempts today");
        var next = eager.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, next.outcome());
        assertEquals(middle.rangeFrom(), next.rangeFrom(), "the hole comes before the newest events");
    }

    /**
     * When everything told so far is invalid, telling starts again from the beginning; the first new summary is used although
     * summaries of later events exist, because those are stale.
     */
    @Test
    void whatIsToldAgainIsFoundBesideNewerStaleSummaries() {
        var summaries = summaries(MemorySettings.defaults().withSummaries(true).withPressure(1));
        var summarizer = summarizer(summaries);
        execute(new TypedCommand.Wait(60));
        execute(new TypedCommand.Move("grove"));
        long arrived = publicEvents().getLast();
        execute(new TypedCommand.Wait(60));
        assertEquals(arrived, summaries.request(campaign, Audience.PUBLIC).rangeTo(), "the scene that ended");
        recorded(summarizer);
        assertEquals(nextPublic(arrived), summaries.request(campaign, Audience.PUBLIC).rangeFrom());
        UUID later = recorded(summarizer);

        summaries.invalidate(campaign, "CORRECTION", List.of());
        assertEquals(Freshness.Status.STALE, summaries.freshness(later).status());
        execute(new TypedCommand.Wait(60));
        var again = summaries.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, again.outcome());
        assertEquals(publicEvents().getFirst(), again.rangeFrom());
        assertEquals(arrived, again.rangeTo());
        UUID retold = recorded(summarizer);
        var used = only(assembled(AiRole.NARRATOR, Audience.PUBLIC), Standing.SUMMARY);
        assertEquals("summary:" + retold, used.ref());
        assertEquals("behind", used.fields().get("freshness"));
        assertEquals(nextPublic(arrived), summaries.request(campaign, Audience.PUBLIC).rangeFrom(), "and telling goes on from there");
    }

    /** A stretch whose text is refused twice is left out: it costs no third job and does not hold back what follows. */
    @Test
    void aStretchWhoseTextFailsTwiceIsLeftOut() {
        var settings = MemorySettings.defaults().withSummaries(true).withPressure(1).withAttempts(1);
        execute(new TypedCommand.Wait(60));
        long last = publicEvents().getLast();
        for (int hours = 0; hours < 4; hours += 2) {
            var summaries = summaries(settings, hours);
            var requested = summaries.request(campaign, Audience.PUBLIC);
            assertEquals(MemorySummaries.Request.Outcome.REQUESTED, requested.outcome(), "after " + hours + " hours");
            assertEquals(last, requested.rangeTo());
            var summarizer = summarizer(summaries);
            for (int reply = 0; reply < 2; reply++) {
                port.then(seen -> summarized(seen, body -> ((List<Object>) body.get("coveredEvents")).add("event:999999")));
            }
            assertEquals(Processed.Outcome.INVALID, summarizer.processNext(UUID.randomUUID()).orElseThrow().outcome());
            assertEquals("FAILED", jobStatus(requested.jobId()));
        }
        var patient = summaries(settings, 4);
        assertEquals(MemorySummaries.Request.Outcome.UP_TO_DATE, patient.request(campaign, Audience.PUBLIC).outcome());
        execute(new TypedCommand.Wait(60));
        var next = patient.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, next.outcome());
        assertEquals(nextPublic(last), next.rangeFrom());
    }

    /**
     * Long speeches fill the room of a summary task before the events run out. The summary then tells the first of them, not none, and
     * the next one goes on where it stopped.
     */
    @Test
    void moreWordsThanATaskCanHoldAreToldInParts() {
        var summaries = summaries(MemorySettings.defaults().withSummaries(true).withPressure(1));
        var summarizer = summarizer(summaries);
        String words = "Tell me again about the old road. ".repeat(27).strip();
        for (int index = 0; index < 14; index++) {
            execute(new TypedCommand.Speak(warden, words));
        }
        var requested = summaries.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, requested.outcome());
        assertEquals(publicEvents().getLast(), requested.rangeTo());
        UUID first = recorded(summarizer);
        assertEquals(1, port.seen.size(), "one task, whatever had to be tried to fill it");
        var range = jdbc.queryForMap("select covered_from, covered_to, cardinality(covered_events) as events from memory_summary where "
                + "id = ?", first);
        long reached = (long) range.get("covered_to");
        assertEquals(publicEvents().getFirst(), range.get("covered_from"));
        assertTrue(reached < requested.rangeTo(), "not everything fits");
        assertEquals((int) publicEvents().stream().filter(event -> event <= reached).count(), range.get("events"), "without a gap");
        assertEquals(nextPublic(reached), summaries.request(campaign, Audience.PUBLIC).rangeFrom());
    }

    /**
     * A stretch the runtime fails on twice is left out for a day, so that later ones are told, and is asked for again afterwards. A job
     * that nobody ran, as when the game was closed, expires without a pause and without counting.
     */
    @Test
    void aStretchTheRuntimeFailsOnComesBackAfterADay() {
        var settings = MemorySettings.defaults().withSummaries(true).withPressure(1).withAttempts(1);
        execute(new TypedCommand.Wait(60));
        long first = publicEvents().getFirst();
        long last = publicEvents().getLast();
        for (int hours = 0; hours < 4; hours += 2) {
            var summaries = summaries(settings, hours);
            var requested = summaries.request(campaign, Audience.PUBLIC);
            assertEquals(MemorySummaries.Request.Outcome.REQUESTED, requested.outcome(), "after " + hours + " hours");
            assertEquals(List.of(first, last), List.of(requested.rangeFrom(), requested.rangeTo()));
            var summarizer = summarizer(summaries);
            port.then(seen -> null);
            assertEquals("RUNTIME_FAILED", summarizer.processNext(UUID.randomUUID()).orElseThrow().code());
        }
        var patient = summaries(settings, 4);
        assertEquals(MemorySummaries.Request.Outcome.UP_TO_DATE, patient.request(campaign, Audience.PUBLIC).outcome());
        execute(new TypedCommand.Wait(60));
        var next = patient.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, next.outcome());
        assertEquals(nextPublic(last), next.rangeFrom());

        var tomorrow = summaries(settings, 28);
        assertEquals(1, tomorrow.recover());
        assertEquals("FAILED|EXPIRED|0", jdbc.queryForObject("select status || '|' || failure_code || '|' || attempt_count from "
                + "memory_summary_job where id = ?", String.class, next.jobId()));
        var again = tomorrow.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, again.outcome());
        assertEquals(List.of(first, publicEvents().getLast()), List.of(again.rangeFrom(), again.rangeTo()));
    }

    /** What is left of a day's attempts is all the next job may use, and an attempt nothing answered is given back. */
    @Test
    void theLastJobOfADayGetsWhatIsLeft() {
        var summaries = summaries(MemorySettings.defaults().withSummaries(true).withPressure(1).withDailyAttempts(2));
        execute(new TypedCommand.Wait(60));
        var requested = summaries.request(campaign, Audience.PUBLIC);
        assertEquals(2, jdbc.queryForObject("select max_attempts from memory_summary_job where id = ?", Integer.class,
                requested.jobId()));
        assertEquals(MemorySummaries.Request.Outcome.DAILY_LIMIT, summaries.request(campaign, Audience.PRIVILEGED).outcome(),
                "a waiting job counts with all it may use");
        assertFalse(summaries.fail(summaries.claim(UUID.randomUUID()).orElseThrow(), "RUNTIME_UNAVAILABLE", false));
        assertEquals(MemorySummaries.Request.Outcome.RESTING, summaries.request(campaign, Audience.PUBLIC).outcome());
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, summaries.request(campaign, Audience.PRIVILEGED).outcome());
        assertEquals(2, jdbc.queryForObject("select max_attempts from memory_summary_job where audience = 'privileged' and campaign_id = "
                + "?", Integer.class, campaign));
    }

    /**
     * Six summaries become a chapter (P22.13-C). It takes over their events, a context tells it beside the summaries it does not tell,
     * and a correction of one of its events takes it away until the summary and then the chapter are written again.
     */
    @Test
    void sixSummariesBecomeAChapterUntilACorrectionNamesOneOfItsEvents() {
        seedKnowledge();
        var eager = summaries(MemorySettings.defaults().withSummaries(true).withPressure(1));
        var ordinary = summaries(MemorySettings.defaults().withSummaries(true));
        var summarizer = summarizer(eager);
        var told = tell(eager, summarizer, 6);
        var requested = ordinary.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, requested.outcome());
        assertEquals(MemorySummaries.Kind.CHAPTER, requested.kind());
        assertEquals(List.of(publicEvents().getFirst(), publicEvents().getLast()), List.of(requested.rangeFrom(), requested.rangeTo()));
        assertEquals(MemorySummaries.Kind.CHAPTER, ordinary.request(campaign, Audience.PUBLIC).kind(), "the waiting job");

        long before = revision();
        UUID chapter = chapter(summarizer);
        assertEquals(before, revision(), "a chapter never changes canonical state");
        JsonNode envelope = port.seen.getLast().envelope();
        assertEquals("chapter", envelope.path("taskKind").asString());
        assertEquals("public", envelope.path("audience").asString());
        JsonNode seen = port.seen.getLast().context();
        assertEquals("chapter", seen.path("level").asString());
        assertEquals(6, seen.path("parts").size());
        seen.path("parts").forEach(part -> assertEquals(SUMMARY, part.path("text").asString()));
        assertFalse(seen.toString().contains(SECRET));

        var row = jdbc.queryForMap("select kind, covered_events::text as covered, sources::text as sources, body::text as body from "
                + "memory_summary where id = ?", chapter);
        assertEquals("CHAPTER", row.get("kind"));
        assertEquals(publicEvents().toString().replace("[", "{").replace("]", "}").replace(" ", ""), row.get("covered"));
        assertTrue(((String) row.get("sources")).contains("commitment:" + promise), "the sources of its summaries are its own");
        var parts = new ArrayList<String>();
        JSON.readTree((String) row.get("body")).path("parts").forEach(part -> parts.add(part.asString()));
        assertEquals(told.stream().map(id -> "summary:" + id).toList(), parts);
        assertEquals(MemorySummaries.Request.Outcome.UP_TO_DATE, ordinary.request(campaign, Audience.PUBLIC).outcome());

        var context = assembled(AiRole.NARRATOR, Audience.PUBLIC);
        assertEquals("summary:" + told.getLast(), only(context, Standing.SUMMARY).ref(), "the newest summary keeps its place");
        assertEquals(List.of("chapter " + requested.rangeFrom() + "-" + requested.rangeTo() + " " + CHAPTER), story(context));
        assertEquals(0, only(context, Standing.CHAPTER).fields().get("leftOut"));
        assertTrue(assembled(AiRole.QUEST_PLANNER, Audience.PRIVILEGED).all().stream()
                .noneMatch(item -> item.standing() == Standing.CHAPTER), "a public chapter stays public");

        // Two more summaries: the older one is told after the chapter, the newest one where it always is.
        tell(eager, summarizer, 2);
        assertEquals(List.of("chapter", "summary"), levels(assembled(AiRole.NARRATOR, Audience.PUBLIC)));
        var ready = assertInstanceOf(org.rpgengine.inference.session.Rehydrator.Ready.class, rehydration.prepare(narrator(),
                "turn-ceiling", false));
        assertTrue(ready.text().contains(CHAPTER) && ready.text().contains("\"standing\":\"event\""), "there is room for both");

        // A correction of one event: the chapter and one summary are gone, and both are written again, the summary first.
        eager.invalidate(campaign, "CORRECTION", List.of("event:" + covered(told.get(2)).getFirst()));
        assertEquals(Freshness.Status.STALE, eager.freshness(chapter).status());
        assertEquals(List.of("summary", "summary", "summary", "summary", "summary", "summary"),
                levels(assembled(AiRole.NARRATOR, Audience.PUBLIC)));
        execute(new TypedCommand.Wait(60));
        var again = ordinary.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Kind.CONTINUITY, again.kind());
        assertEquals(covered(told.get(2)), List.of(again.rangeFrom(), again.rangeTo()));
        recorded(summarizer);
        var retold = ordinary.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, retold.outcome());
        assertEquals(new MemorySummaries.Request(MemorySummaries.Request.Outcome.REQUESTED, MemorySummaries.Kind.CHAPTER, retold.jobId(),
                requested.rangeFrom(), requested.rangeTo()), retold, "the same stretch");
        chapter(summarizer);
        assertEquals(List.of("chapter", "summary"), levels(assembled(AiRole.NARRATOR, Audience.PUBLIC)));
    }

    /**
     * A quest that ended closes a chapter earlier, and its end stands among the turning points the chapter is written from. A chapter
     * that loses a part while it is written is not stored and not asked for a second time in vain; the hole is told at once.
     */
    @Test
    void aQuestThatEndedClosesAChapterAndACorrectionMeanwhileStopsIt() {
        var eager = summaries(MemorySettings.defaults().withSummaries(true).withPressure(1));
        var ordinary = summaries(MemorySettings.defaults().withSummaries(true));
        var summarizer = summarizer(eager);
        var told = new ArrayList<>(tell(eager, summarizer, 2));
        assertEquals(MemorySummaries.Request.Outcome.UP_TO_DATE, ordinary.request(campaign, Audience.PUBLIC).outcome());
        commit(EventVisibility.PUBLIC, 1, new CampaignEvent.Body("QUEST_FAILED", 1, 1,
                "{\"questId\":\"lost-errand\",\"outcomeId\":\"lapsed\"}"), List.of());
        long ended = publicEvents().getLast();
        assertEquals(MemorySummaries.Kind.CONTINUITY, eager.request(campaign, Audience.PUBLIC).kind());
        told.add(recorded(summarizer));

        var requested = ordinary.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Kind.CHAPTER, requested.kind());
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, requested.outcome());
        assertEquals(ended, requested.rangeTo());
        port.then(seen -> {
            assertEquals(3, seen.context().path("parts").size());
            var points = new ArrayList<String>();
            seen.context().path("milestones").forEach(point -> points.add(point.path("id").asString() + " "
                    + point.path("text").asString()));
            assertTrue(points.stream().anyMatch(point -> point.startsWith("event:" + ended + " ") && point.contains("has failed")),
                    points.toString());
            eager.invalidate(campaign, "CORRECTION", List.of("event:" + covered(told.get(1)).getFirst()));
            return chaptered(seen);
        });
        Processed raced = summarizer.processNext(UUID.randomUUID()).orElseThrow();
        assertEquals(Processed.Outcome.STALE, raced.outcome(), String.valueOf(raced.code()));
        assertEquals("QUEUED", jobStatus(raced.jobId()));
        int asked = port.seen.size();
        makeDue(raced.jobId());
        assertEquals("STALE_SOURCE", summarizer.processNext(UUID.randomUUID()).orElseThrow().code());
        assertEquals("FAILED", jobStatus(raced.jobId()));
        assertEquals(asked, port.seen.size(), "without its part there is nothing to ask");
        assertEquals(0, jdbc.queryForObject("select count(*) from memory_summary where kind = 'CHAPTER'", Integer.class));

        execute(new TypedCommand.Wait(60));
        var hole = ordinary.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, hole.outcome(), "no pause");
        assertEquals(covered(told.get(1)), List.of(hole.rangeFrom(), hole.rangeTo()));
    }

    /** Ten chapters become a book. A context tells it, and the newest chapter whole beside it. */
    @Test
    void tenChaptersBecomeABook() {
        while (publicEvents().size() < 10) {
            execute(new TypedCommand.Wait(60));
        }
        var events = publicEvents().subList(0, 10);
        for (long event : events) {
            stored(MemorySummaries.Kind.CHAPTER, List.of(event), "The traveller waited.");
        }
        var summaries = summaries(MemorySettings.defaults().withSummaries(true).withPressure(MemorySummaries.MAX_RANGE));
        var requested = summaries.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, requested.outcome());
        assertEquals(MemorySummaries.Kind.BOOK, requested.kind());
        assertEquals(List.of(events.getFirst(), events.getLast()), List.of(requested.rangeFrom(), requested.rangeTo()));
        UUID book = chapter(summarizer(summaries));
        JsonNode seen = port.seen.getLast().context();
        assertEquals("book", seen.path("level").asString());
        assertEquals("Hour " + events.getFirst() + ". The traveller waited.", seen.path("parts").get(0).path("text").asString());
        assertEquals("BOOK", jdbc.queryForObject("select kind from memory_summary where id = ?", String.class, book));
        assertEquals(List.of("book " + events.getFirst() + "-" + events.getLast() + " " + CHAPTER, "chapter " + events.getLast() + "-"
                + events.getLast() + " The traveller waited."), story(assembled(AiRole.NARRATOR, Audience.PUBLIC)));
        assertEquals(MemorySummaries.Request.Outcome.NOT_DUE, summaries.request(campaign, Audience.PUBLIC).outcome());
    }

    /** The background pass asks for no summary while a campaign's narration is still owed, and tells the story afterwards. */
    @Test
    void theBackgroundPassWaitsForTheNarration() {
        var summaries = summaries(MemorySettings.defaults().withSummaries(true).withPressure(1));
        var worker = new MemoryWorker(checkpoints, summaries, summarizer(summaries), jdbc, false, 5_000);
        execute(new TypedCommand.Wait(60));
        worker.pass();
        assertEquals(0, count("memory_summary_job"));
        endNarration();
        port.then(MemoryContinuityTest::summarized);
        worker.pass();
        assertEquals(1, count("memory_summary"));
    }

    /** No text is asked for or written before the player turns the story memory on, neither by a request nor in the background. */
    @Test
    void theStoryMemoryStartsTurnedOff() {
        jdbc.update("delete from campaign_story_memory where campaign_id = ?", campaign);
        var summaries = summaries(MemorySettings.defaults().withPressure(1));
        var memory = new StoryMemory(jdbc, manager, summaries);
        var worker = new MemoryWorker(checkpoints, summaries, summarizer(summaries), jdbc, false, 5_000);
        execute(new TypedCommand.Wait(60));
        endNarration();
        assertEquals(new StoryMemory.View(true, false, 0, 40), memory.read(owner, adventure, campaign).orElseThrow());
        assertEquals(MemorySummaries.Request.Outcome.DISABLED, summaries.request(campaign, Audience.PUBLIC).outcome());
        worker.pass();
        assertEquals(0, count("memory_summary_job"));

        long before = revision();
        assertEquals(new StoryMemory.View(true, true, 0, 40), memory.store(owner, adventure, campaign, true).orElseThrow());
        assertEquals(before, revision(), "it is the player's decision and no change of the world");
        port.then(MemoryContinuityTest::summarized);
        worker.pass();
        assertEquals(1, count("memory_summary"));
        assertEquals(new StoryMemory.View(true, true, 1, 40), memory.read(owner, adventure, campaign).orElseThrow());
        assertEquals(Optional.empty(), memory.read(UUID.randomUUID(), adventure, campaign), "nobody else's decision");
        assertEquals(Optional.empty(), memory.store(UUID.randomUUID(), adventure, campaign, false));
        assertTrue(memory.read(owner, adventure, campaign).orElseThrow().on());
    }

    /**
     * Turning the story memory off cancels what waits. What is being written may be finished, but it is not tried again, and what is
     * written already goes on being told.
     */
    @Test
    void turningTheStoryMemoryOffStopsNewTextsOnly() {
        var summaries = summaries(MemorySettings.defaults().withPressure(1));
        var summarizer = summarizer(summaries);
        var memory = new StoryMemory(jdbc, manager, summaries);
        tell(summaries, summarizer, 1);
        execute(new TypedCommand.Wait(60));
        UUID waiting = summaries.request(campaign, Audience.PUBLIC).jobId();
        for (int time = 0; time < 2; time++) {
            assertEquals(new StoryMemory.View(true, false, 1, 40), memory.store(owner, adventure, campaign, false).orElseThrow());
        }
        assertEquals("CANCELLED|TURNED_OFF", ending(waiting));
        assertEquals(MemorySummaries.Request.Outcome.DISABLED, summaries.request(campaign, Audience.PUBLIC).outcome());
        assertEquals(SUMMARY, only(assembled(AiRole.NARRATOR, Audience.PUBLIC), Standing.SUMMARY).fields().get("summary"));

        // It is turned off while an attempt runs: the attempt fails, and no other follows.
        memory.store(owner, adventure, campaign, true);
        UUID running = summaries.request(campaign, Audience.PUBLIC).jobId();
        var lease = summaries.claim(UUID.randomUUID()).orElseThrow();
        assertEquals(running, lease.jobId());
        assertEquals(2, memory.store(owner, adventure, campaign, false).orElseThrow().attempts());
        assertEquals("RUNNING", jobStatus(running));
        assertTrue(summaries.fail(lease, "RUNTIME_FAILED", true));
        makeDue(running);
        assertEquals(Optional.empty(), summaries.claim(UUID.randomUUID()));
        assertEquals(1, summaries.recover());
        assertEquals("CANCELLED|TURNED_OFF", ending(running));

        // Turned on again, it goes on where it stopped, without the rest that follows a failure.
        memory.store(owner, adventure, campaign, true);
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, summaries.request(campaign, Audience.PUBLIC).outcome());

        // An attempt nothing answered was not counted before it is turned off, and is not counted after.
        var unanswered = summaries.claim(UUID.randomUUID()).orElseThrow();
        assertTrue(summaries.fail(unanswered, "RUNTIME_UNAVAILABLE", true));
        assertEquals(2, memory.read(owner, adventure, campaign).orElseThrow().attempts());
        assertEquals(new StoryMemory.View(true, false, 2, 40), memory.store(owner, adventure, campaign, false).orElseThrow());
        assertEquals("CANCELLED|RUNTIME_UNAVAILABLE", ending(unanswered.jobId()));
    }

    /**
     * The route answers with what is in force or a fixed code and takes exactly its documented member. The installation has the last
     * word.
     */
    @Test
    void theStoryMemoryRouteAnswersWithFixedCodes() {
        var controller = new StoryMemoryController(new StoryMemory(jdbc, manager, summaries(MemorySettings.defaults())));
        String on = "{\"scope\":{\"adventureId\":\"" + adventure + "\",\"campaignId\":\"" + campaign + "\"},\"offered\":true,\"on\":true,"
                + "\"attempts\":{\"used\":0,\"limit\":40}}";
        String off = on.replace("\"on\":true", "\"on\":false");
        var read = controller.read(admitted(null), campaign.toString(), adventure.toString());
        assertEquals(200, read.getStatusCode().value());
        assertEquals(JSON.readTree(on), JSON.valueToTree(read.getBody()));
        for (boolean wanted : List.of(false, true, false)) {
            var stored = controller.store(admitted("{\"on\":" + wanted + "}"), campaign.toString(), adventure.toString());
            assertEquals(200, stored.getStatusCode().value());
            assertEquals(JSON.readTree(wanted ? on : off), JSON.valueToTree(stored.getBody()));
        }
        for (String body : List.of("", "[]", "{}", "on: true", "{\"on\":\"true\"}", "{\"on\":null}", "{\"on\":true,\"limit\":900}")) {
            code(400, "CAMPAIGN_READ_INPUT_INVALID", controller.store(admitted(body), campaign.toString(), adventure.toString()));
        }
        code(400, "CAMPAIGN_READ_INPUT_INVALID", controller.read(admitted(null), campaign.toString(), null));
        code(404, "CAMPAIGN_SCOPE_UNAVAILABLE", controller.read(admitted(null), UUID.randomUUID().toString(), adventure.toString()));
        code(404, "CAMPAIGN_SCOPE_UNAVAILABLE", controller.store(admitted("{\"on\":true}"), campaign.toString(),
                UUID.randomUUID().toString()));
        code(413, "COMMAND_BODY_TOO_LARGE", controller.store(admitted("{\"on\":true}" + " ".repeat(600)), campaign.toString(),
                adventure.toString()));
        code(403, "LOCAL_ADMISSION_DENIED", controller.read(new MockHttpServletRequest(), campaign.toString(), adventure.toString()));

        var closed = new StoryMemoryController(new StoryMemory(jdbc, manager, summaries(MemorySettings.defaults().withSummaries(false))));
        code(409, "STORY_MEMORY_NOT_OFFERED", closed.store(admitted("{\"on\":true}"), campaign.toString(), adventure.toString()));
        assertEquals(List.of(false), jdbc.queryForList("select enabled from campaign_story_memory where campaign_id = ?", Boolean.class,
                campaign), "what is refused stores nothing");
        assertEquals(JSON.readTree(off.replace("\"offered\":true", "\"offered\":false")), JSON.valueToTree(closed.store(
                admitted("{\"on\":false}"), campaign.toString(), adventure.toString()).getBody()), "it can always be turned off");
    }

    /**
     * Invalid and leaking outputs are repaired once and then use the job's bounded attempts; after a
     * failed job nothing is requested for an hour, whatever is played; a runtime failure is retryable; an expired lease is
     * recovered with a new fence that locks the old worker out; the installation bound throttles;
     * disabled summaries write nothing. No failure changes canonical state.
     */
    @Test
    void failuresAreBoundedRetriedFencedAndNeverTouchCanonicalState() {
        seedKnowledge();
        var settings = MemorySettings.defaults().withSummaries(true).withPressure(1).withAttempts(2).withMaxPending(1);
        var summaries = summaries(settings);
        var summarizer = summarizer(summaries);
        execute(new TypedCommand.Wait(60));
        long before = revision();
        assertEquals(MemorySummaries.Request.Outcome.DISABLED, summaries(settings.withSummaries(false))
                .request(campaign, Audience.PUBLIC).outcome());
        assertEquals(0, count("memory_summary_job"));

        var job = summaries.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.THROTTLED,
                summaries.request(campaign, Audience.PRIVILEGED).outcome(), "the installation bound holds");
        // Attempt 1: a public summary repeating the withheld secret, then one claiming an unsupplied event.
        port.then(seen -> summarized(seen, body -> body.put("summary", "The warden knows: " + SECRET)));
        port.then(seen -> summarized(seen, body -> ((List<Object>) body.get("coveredEvents")).add("event:999999")));
        Processed invalid = summarizer.processNext(UUID.randomUUID()).orElseThrow();
        assertEquals(Processed.Outcome.INVALID, invalid.outcome());
        assertEquals(2, port.seen.size(), "exactly one repair");
        assertEquals("QUEUED", jobStatus(job.jobId()));
        assertTrue(summarizer.processNext(UUID.randomUUID()).isEmpty(), "the retry waits for its backoff");

        // Attempt 2: the runtime fails the turn; attempts are spent and the audience rests.
        makeDue(job.jobId());
        port.then(seen -> null);
        Processed unavailable = summarizer.processNext(UUID.randomUUID()).orElseThrow();
        assertEquals("RUNTIME_FAILED", unavailable.code());
        assertEquals("FAILED", jobStatus(job.jobId()));
        assertEquals(2, jdbc.queryForObject("select attempt_count from memory_summary_job where id = ?", Integer.class,
                job.jobId()));
        assertEquals(MemorySummaries.Request.Outcome.RESTING, summaries.request(campaign, Audience.PUBLIC).outcome());
        execute(new TypedCommand.Wait(60));
        assertEquals(MemorySummaries.Request.Outcome.RESTING, summaries.request(campaign, Audience.PUBLIC).outcome(),
                "playing on does not end the pause");

        // Two hours later the same stretch is asked for again, now with what was played since. A lost lease: recovery requeues
        // with a new fence, and the old worker can neither fail nor record.
        var later = summaries(settings, 2);
        var next = later.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, next.outcome());
        assertEquals(job.rangeFrom(), next.rangeFrom());
        assertEquals(publicEvents().getLast(), next.rangeTo());
        var lease = later.claim(UUID.randomUUID()).orElseThrow();
        jdbc.update("update memory_summary_job set lease_expires_at = ?, row_version = row_version + 1 where id = ?",
                Timestamp.from(Instant.now().minusSeconds(1)), lease.jobId());
        assertEquals(1, later.recover());
        assertEquals("QUEUED", jobStatus(lease.jobId()));
        assertThrows(IllegalStateException.class, () -> later.fail(lease, "RUNTIME_FAILED", true));
        assertThrows(IllegalStateException.class, () -> later.record(lease, new MemorySummaries.Recording(
                List.of(lease.rangeFrom()), List.of(), List.of(), "{}", HASH, HASH, 0, before, "en", 0, 0, 0)));
        assertEquals(0, count("memory_summary"));
        assertEquals(before + 1, revision(), "only the player's own wait changed canonical state");

        // Database guards: terminal jobs and stored summaries never change.
        assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.update("update memory_summary_job "
                + "set status = 'QUEUED', row_version = row_version + 1 where id = ?", job.jobId()));
        assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.update("insert into "
                + "memory_summary_job (id, adventure_id, campaign_id, campaign_generation, audience, range_from, "
                + "range_to, status, max_attempts, due_at, expires_at, created_at, updated_at) values (?, ?, ?, 0, "
                + "'public', 1, 1, 'QUEUED', 1, now(), now() + interval '1 hour', now(), now())", UUID.randomUUID(),
                adventure, campaign), "one unfinished job per campaign and audience");
    }

    /**
     * A privileged summary receives facts with their truth and is stored for the privileged
     * audience; it is assembled only into privileged contexts, never a public one.
     */
    @Test
    void privilegedSummariesKeepFactsAwayFromThePublicAudience() {
        seedKnowledge();
        var summaries = summaries(MemorySettings.defaults().withSummaries(true).withPressure(1));
        var summarizer = summarizer(summaries);
        execute(new TypedCommand.Wait(60));
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, summaries.request(campaign, Audience.PRIVILEGED).outcome());
        port.then(MemoryContinuityTest::summarized);
        Processed processed = summarizer.processNext(UUID.randomUUID()).orElseThrow();
        assertEquals(Processed.Outcome.RECORDED, processed.outcome(), String.valueOf(processed.code()));
        assertEquals("summary-privileged", port.seen.getFirst().envelope().path("taskKind").asString());
        assertEquals("privileged", port.seen.getFirst().envelope().path("audience").asString());
        assertTrue(port.seen.getFirst().context().toString().contains(SECRET), "privileged input holds the secret fact");
        assertTrue(port.seen.getFirst().context().toString().contains("\"standing\":\"fact\""));
        assertEquals(1, assembled(AiRole.QUEST_PLANNER, Audience.PRIVILEGED).all().stream()
                .filter(item -> item.standing() == Standing.SUMMARY).count());
        assertTrue(assembled(AiRole.NARRATOR, Audience.PUBLIC).all().stream()
                .noneMatch(item -> item.standing() == Standing.SUMMARY));
        assertThrows(IllegalArgumentException.class, () -> summaries.request(campaign,
                Audience.character("actor:" + warden)));
    }

    // ----------------------------------------------------------------------------------------------
    // P09.4 renewal: real scheduler, real session registry, journal and rehydration; scripted runtime

    /**
     * The turn ceiling renews a line at its next task: the fresh session's first task carries the
     * continuity block (renewal notice, the pending starting decision, a verified checkpoint) and
     * no opening text, the durable records link the two sessions with their counters and the
     * checkpoint hash, and the campaign row, its events and the transcript are exactly unchanged.
     */
    @Test
    void theTurnCeilingRenewsTheLineAndRehydratesAtThePendingDecisionWithoutTouchingTheCampaign() throws Exception {
        String campaignBefore = campaignRow();
        int eventsBefore = count("campaign_event");
        var runtime = new RenewalPort();
        var sessions = renewalSessions(runtime, new RenewalPolicy(2, 128_000, 75, 85));
        var scheduler = renewalScheduler(sessions, runtime);

        assertEquals(TaskResult.Status.COMPLETED, run(scheduler, narrator(), "first task").status());
        assertEquals(TaskResult.Status.COMPLETED, run(scheduler, narrator(), "second task").status());
        assertEquals(TaskResult.Status.COMPLETED, run(scheduler, narrator(), "third task").status());

        TaskRequest first = runtime.requests.get(0);
        TaskRequest third = runtime.requests.get(2);
        assertEquals(first.sessionId(), runtime.requests.get(1).sessionId(), "the ceiling allows two tasks");
        assertEquals("first task", first.instructions(), "a line's first session carries no block");
        assertNotEquals(first.sessionId(), third.sessionId(), "the third task runs in a renewed session");
        assertEquals(List.of(first.sessionId()), runtime.retired, "the runtime forgets the retired conversation");
        assertTrue(third.instructions().startsWith("SESSION RENEWAL."));
        assertTrue(third.instructions().endsWith("\n\nthird task"), "the task's own instructions follow unchanged");
        assertFalse(third.instructions().contains("You arrive at the trail shelter"), "the opening is not replayed");
        JsonNode continuity = continuity(third);
        assertEquals("turn-ceiling", continuity.path("renewal").path("cause").asString());
        assertEquals("starting-situation", continuity.path("resume").path("pendingDecision").asString());
        assertEquals(revision(), continuity.path("resume").path("stateRevision").asLong());
        assertEquals("checkpoint", continuity.path("basis").asString());
        assertEquals("valid", continuity.path("checkpoint").path("status").asString());
        assertEquals("public", continuity.path("context").path("stamp").path("audience").asString(),
                "the context is assembled for the session's own audience");
        assertEquals(1L, sessions.status().retired().get(ScopedSessions.Reason.TURN_CEILING));

        var records = records();
        assertEquals(2, records.size());
        assertEquals("RETIRED", records.get(0).get("status"));
        assertEquals("TURN_CEILING", records.get(0).get("retired_reason"));
        assertEquals("FIRST", records.get(0).get("opened_cause"));
        assertEquals("NONE", records.get(0).get("rehydration_basis"));
        assertEquals(2, records.get(0).get("completed_tasks"));
        assertEquals(first.sessionId(), records.get(0).get("id"));
        assertEquals("ACTIVE", records.get(1).get("status"));
        assertEquals("TURN_CEILING", records.get(1).get("opened_cause"));
        assertEquals(first.sessionId(), records.get(1).get("predecessor_id"));
        assertEquals(2L, records.get(1).get("line_generation"));
        assertEquals("CHECKPOINT", records.get(1).get("rehydration_basis"));
        assertEquals(sha256(continuityLine(third)), records.get(1).get("rehydration_digest"));
        assertEquals(jdbc.queryForObject("select snapshot_hash from campaign_checkpoint where campaign_id = ? and "
                + "state_revision = ?", String.class, campaign, revision()), records.get(1).get("checkpoint_hash"));
        assertFalse(third.instructions().contains((String) records.get(1).get("checkpoint_hash")),
                "the checkpoint hash digests privileged data and is never rendered");
        assertEquals(1, records.get(1).get("completed_tasks"));

        assertEquals(campaignBefore, campaignRow(), "renewal never changes the campaign");
        assertEquals(eventsBefore, count("campaign_event"), "renewal writes no event");
        assertEquals(0, count("narration_publication"), "renewal writes no transcript entry");
        // Summary tasks are self-contained: a renewed summarizer line never receives a block. Neither does a character's own voice,
        // because the block would tell what the character knows and the player's character does not (P22.6-C).
        for (var scope : List.of(new SessionScope(adventure, campaign, narrator().campaignGeneration(), AiRole.SUMMARIZER,
                Audience.PUBLIC, HASH, POLICY), new SessionScope(adventure, campaign, narrator().campaignGeneration(),
                AiRole.CHARACTER_VOICE, Audience.character("actor:" + warden), HASH, POLICY))) {
            assertEquals(new org.rpgengine.inference.session.Rehydrator.Unavailable(SessionRehydration.SELF_CONTAINED),
                    rehydration.prepare(scope, "turn-ceiling", true));
        }
    }

    /**
     * A turn that ran but did not complete retires its session at once; the replacement is
     * rehydrated with the free-input decision. Context pressure then renews before the window fills,
     * after counting the warning threshold.
     */
    @Test
    void anUnreliableTurnRetiresTheSessionAndPressureRenewsBeforeTheWindowFills() throws Exception {
        execute(new TypedCommand.Wait(60));
        var runtime = new RenewalPort();
        var sessions = renewalSessions(runtime, new RenewalPolicy(10, 8_000, 30, 60));
        var scheduler = renewalScheduler(sessions, runtime);
        String large = "x".repeat(8_000);

        runtime.script.add(TaskResult.Status.FAILED);
        assertEquals(TaskResult.Status.FAILED, run(scheduler, narrator(), large).status());
        UUID failed = runtime.requests.get(0).sessionId();
        assertEquals(List.of(failed), runtime.retired, "an uncertain conversation is retired at once");
        assertEquals(1L, sessions.status().retired().get(ScopedSessions.Reason.UNRELIABLE));

        assertEquals(TaskResult.Status.COMPLETED, run(scheduler, narrator(), large).status());
        TaskRequest replacement = runtime.requests.get(1);
        assertNotEquals(failed, replacement.sessionId());
        JsonNode continuity = continuity(replacement);
        assertEquals("unreliable", continuity.path("renewal").path("cause").asString());
        assertEquals("free-input", continuity.path("resume").path("pendingDecision").asString());
        assertTrue(sessions.status().warned() >= 1, "the warning threshold was crossed");

        assertEquals(TaskResult.Status.COMPLETED, run(scheduler, narrator(), large).status());
        assertNotEquals(replacement.sessionId(), runtime.requests.get(2).sessionId(), "pressure renews the line");
        assertEquals("context-pressure", continuity(runtime.requests.get(2)).path("renewal").path("cause").asString());
        var records = records();
        assertEquals(List.of("UNRELIABLE", "CONTEXT_PRESSURE"), records.stream().limit(2)
                .map(row -> (String) row.get("retired_reason")).toList());
        assertEquals(1, records.get(0).get("turns"));
        assertEquals(0, records.get(0).get("completed_tasks"));
        assertEquals(true, records.get(1).get("context_warned"));
        assertTrue((long) records.get(1).get("context_units") > 0);
    }

    /**
     * A due renewal waits while a mutation lease is live, then happens at the next task. A restart
     * retires the journal's active record, and the new process's first session of the line is
     * rehydrated because the journal knows the line's history.
     */
    @Test
    void anUnsafeBoundaryDefersRenewalAndARestartRehydratesFromTheJournal() throws Exception {
        var runtime = new RenewalPort();
        var sessions = renewalSessions(runtime, new RenewalPolicy(1, 128_000, 75, 85));
        var scheduler = renewalScheduler(sessions, runtime);
        run(scheduler, narrator(), "first task");

        UUID operation = accepted();
        var grant = leases.acquire(adventure, campaign, operation, operation, Duration.ofSeconds(60));
        try {
            run(scheduler, narrator(), "during a commit");
        } finally {
            leases.release(adventure, campaign, operation, grant.token());
        }
        assertEquals(runtime.requests.get(0).sessionId(), runtime.requests.get(1).sessionId(),
                "never renew inside an unresolved commit race");
        assertEquals("during a commit", runtime.requests.get(1).instructions());
        assertEquals(1L, sessions.status().deferred());

        run(scheduler, narrator(), "after the commit");
        assertNotEquals(runtime.requests.get(0).sessionId(), runtime.requests.get(2).sessionId());
        assertEquals("turn-ceiling", continuity(runtime.requests.get(2)).path("renewal").path("cause").asString());

        // A new process: empty registry, same journal.
        var restarted = new RenewalPort();
        var after = renewalSessions(restarted, new RenewalPolicy(10, 128_000, 75, 85));
        var schedulerAfter = renewalScheduler(after, restarted);
        assertEquals("RESTART", records().get(1).get("retired_reason"));
        run(schedulerAfter, narrator(), "after a restart");
        assertEquals("restart", continuity(restarted.requests.getFirst()).path("renewal").path("cause").asString());
        var records = records();
        assertEquals(3, records.size());
        assertEquals("RESTART", records.get(2).get("opened_cause"));
        assertEquals(records.get(1).get("id"), records.get(2).get("predecessor_id"));
    }

    /**
     * Manual idle renewal is refused while the campaign is busy and for a foreign owner; once idle
     * it retires the campaign's sessions without changing the campaign, and the next session is
     * rehydrated from the audience's usable continuity summary, which carries the open promise but
     * never the secret.
     */
    @Test
    void ownerIdleRenewalWaitsForIdlenessAndTheNextSessionResumesFromTheSummary() throws Exception {
        seedKnowledge();
        var summaries = summaries(MemorySettings.defaults().withSummaries(true).withPressure(1));
        var summarizer = summarizer(summaries);
        for (int index = 0; index < 5; index++) {
            execute(new TypedCommand.Wait(60));
        }
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, summaries.request(campaign, Audience.PUBLIC).outcome());
        port.then(MemoryContinuityTest::summarized);
        Processed processed = summarizer.processNext(UUID.randomUUID()).orElseThrow();
        assertEquals(Processed.Outcome.RECORDED, processed.outcome(), String.valueOf(processed.code()));

        var runtime = new RenewalPort();
        var sessions = renewalSessions(runtime, RenewalPolicy.defaults());
        var scheduler = renewalScheduler(sessions, runtime);
        var renewal = new SessionRenewalService(jdbc, manager, sessions);
        run(scheduler, narrator(), "before renewal");
        String campaignBefore = campaignRow();

        UUID operation = accepted();
        assertEquals(SessionRenewalService.Outcome.BUSY, renewal.renewIdle(owner, adventure, campaign).outcome(),
                "an operation being validated keeps the campaign busy");
        var grant = leases.acquire(adventure, campaign, operation, operation, Duration.ofSeconds(60));
        try {
            new TransactionTemplate(manager).executeWithoutResult(status -> entities.find(CampaignOperation.class,
                    operation).transitionTo(OperationStatus.CANCELLED, Instant.now()));
            assertEquals(SessionRenewalService.Outcome.BUSY, renewal.renewIdle(owner, adventure, campaign).outcome(),
                    "a live mutation lease alone keeps the campaign busy");
        } finally {
            leases.release(adventure, campaign, operation, grant.token());
        }
        assertTrue(sessions.activeSession(narrator()).isPresent(), "a refused renewal retires nothing");
        assertEquals(SessionRenewalService.Outcome.SCOPE_UNAVAILABLE,
                renewal.renewIdle(UUID.randomUUID(), adventure, campaign).outcome());
        var renewed = renewal.renewIdle(owner, adventure, campaign);
        assertEquals(SessionRenewalService.Outcome.RENEWED, renewed.outcome());
        assertEquals(1, renewed.renewedSessions());
        assertEquals(revision(), renewed.stateRevision());
        assertEquals(campaignBefore, campaignRow(), "renewal never changes the campaign");

        run(scheduler, narrator(), "after renewal");
        TaskRequest next = runtime.requests.get(1);
        JsonNode continuity = continuity(next);
        assertEquals("owner", continuity.path("renewal").path("cause").asString());
        assertEquals("summary", continuity.path("basis").asString());
        String block = continuityLine(next);
        assertTrue(block.contains(SUMMARY) && block.contains(PROMISE), "summary and open promise resume the story");
        assertFalse(next.instructions().contains(SECRET), "the public block never carries the secret");
        var records = records();
        assertEquals("OWNER", records.get(0).get("retired_reason"));
        assertEquals("OWNER", records.get(1).get("opened_cause"));
        assertEquals("SUMMARY", records.get(1).get("rehydration_basis"));
        assertEquals(processed.summaryId(), records.get(1).get("summary_id"));
    }

    /**
     * P09.5 checkpoints: restart reconciliation captures a missing or outdated checkpoint; discards a
     * corrupt one and recaptures it without touching summaries; discards one that diverges from
     * canonical state at the same revision (which capture alone cannot repair), recaptures it from
     * canonical state and invalidates every earlier summary; discards one ahead of the campaign; leaves
     * an unsafe boundary to a later pass; never changes canonical state; and a second pass does nothing.
     */
    @Test
    void restartReconciliationReplacesUnusableCheckpointsFromCanonicalState() {
        execute(new TypedCommand.Wait(60));
        String campaignBefore = campaignRow();
        int eventsBefore = count("campaign_event");
        var first = reconciliation.reconcile(campaign);
        assertEquals(campaignBefore, campaignRow(), "reconciliation never changes the campaign");
        assertEquals(eventsBefore, count("campaign_event"), "reconciliation writes no event");
        assertEquals(ClosureDiagnosis.AVAILABLE, first.content());
        assertEquals(Verification.Status.NONE, first.checkpoint().found());
        assertEquals(Capture.Outcome.CAPTURED, first.checkpoint().captured());
        assertEquals(Verification.Status.VALID, first.checkpoint().now());
        var again = reconciliation.reconcile(campaign);
        assertEquals(new MemoryReconciliation.CheckpointResult(Verification.Status.VALID, List.of(), false, null,
                Verification.Status.VALID), again.checkpoint(), "a second pass finds nothing to repair");

        jdbc.update("delete from campaign_checkpoint where campaign_id = ?", campaign);
        forge("{\"kind\":\"operational\"}", "0".repeat(64));
        var corrupt = reconciliation.reconcile(campaign).checkpoint();
        assertEquals(List.of(Verification.Status.CORRUPT), corrupt.discarded());
        assertFalse(corrupt.diverged());
        assertEquals(Capture.Outcome.CAPTURED, corrupt.captured());
        assertEquals(Verification.Status.VALID, corrupt.now());
        assertEquals(0, count("memory_invalidation"), "a tampered checkpoint says nothing about summaries");

        jdbc.update("delete from campaign_checkpoint where campaign_id = ?", campaign);
        forge("{\"kind\":\"operational\"}", null);
        assertEquals(Capture.Outcome.MISMATCH, checkpoints.capture(campaign).outcome(), "capture alone cannot repair it");
        var diverged = reconciliation.reconcile(campaign).checkpoint();
        assertEquals(List.of(Verification.Status.DIVERGED), diverged.discarded());
        assertTrue(diverged.diverged());
        assertEquals(Verification.Status.VALID, diverged.now());
        assertEquals(List.of(MemoryReconciliation.DIVERGED + ":0"), jdbc.queryForList("select reason || ':' || "
                + "cardinality(refs) from memory_invalidation where campaign_id = ?", String.class, campaign));

        // A checkpoint ahead of the campaign (state rolled back) is discarded; the valid one remains.
        jdbc.update("insert into campaign_checkpoint (id, campaign_id, state_revision, event_high_water, game_turn, "
                + "world_time_seconds, content_hash, ruleset_hash, snapshot_schema_version, snapshot_hash, snapshot, "
                + "created_at) select ?, campaign_id, state_revision + 5, event_high_water, game_turn, world_time_seconds, "
                + "content_hash, ruleset_hash, snapshot_schema_version, snapshot_hash, snapshot, now() from "
                + "campaign_checkpoint where campaign_id = ? and state_revision = ?", UUID.randomUUID(), campaign, revision());
        var ahead = reconciliation.reconcile(campaign).checkpoint();
        assertEquals(List.of(Verification.Status.DIVERGED), ahead.discarded());
        assertNull(ahead.captured());
        assertEquals(Verification.Status.VALID, ahead.now());

        // A live mutation lease is an unsafe boundary: nothing is captured until a later pass.
        execute(new TypedCommand.Wait(30));
        UUID operation = accepted();
        var grant = leases.acquire(adventure, campaign, operation, operation, Duration.ofSeconds(60));
        try {
            var unsafe = reconciliation.reconcile(campaign).checkpoint();
            assertEquals(Verification.Status.OUTDATED, unsafe.found());
            assertEquals(Capture.Outcome.UNSAFE_BOUNDARY, unsafe.captured());
            assertEquals(Verification.Status.OUTDATED, unsafe.now());
        } finally {
            leases.release(adventure, campaign, operation, grant.token());
        }
        String settled = campaignRow();
        int events = count("campaign_event");
        assertEquals(Capture.Outcome.CAPTURED, reconciliation.reconcile(campaign).checkpoint().captured());
        assertEquals(settled, campaignRow(), "reconciliation never changes the campaign");
        assertEquals(events, count("campaign_event"), "reconciliation writes no event");
    }

    /**
     * P09.5 summaries: when every summary of an audience is stale, reconciliation requests one
     * replacement (deduplicated while pending); after the campaign is rolled back outside the restore
     * path (no generation change), queued work over vanished events is cancelled, a summary built from
     * the vanished revision is stale and invalidated once, and it stays stale after the campaign grows
     * past it again.
     */
    @Test
    void restartReconciliationRetiresStaleAndRolledBackSummaryWork() {
        seedKnowledge();
        var summaries = summaries(MemorySettings.defaults().withSummaries(true).withPressure(1));
        var summarizer = summarizer(summaries);
        var pass = new MemoryReconciliation(jdbc, manager, dependencies, checkpoints, summaries);
        for (int index = 0; index < 5; index++) {
            execute(new TypedCommand.Wait(60));
        }
        var first = summaries.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, first.outcome());
        port.then(MemoryContinuityTest::summarized);
        assertEquals(Processed.Outcome.RECORDED, summarizer.processNext(UUID.randomUUID()).orElseThrow().outcome());
        var clean = pass.reconcile(campaign);
        assertEquals(List.of(new MemoryReconciliation.SummaryResult("public",
                MemoryReconciliation.SummaryResult.State.CURRENT, null), new MemoryReconciliation.SummaryResult(
                        "privileged", MemoryReconciliation.SummaryResult.State.NONE, null)), clean.summaries());
        assertFalse(clean.rolledBack());

        // What it tells is corrected: every public summary is stale, so one replacement is requested.
        summaries.invalidate(campaign, "CORRECTION", List.of("event:" + first.rangeFrom()));
        var stale = pass.reconcile(campaign).summaries().getFirst();
        assertEquals(MemoryReconciliation.SummaryResult.State.STALE, stale.state());
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, stale.requested());
        assertEquals(MemorySummaries.Request.Outcome.PENDING, pass.reconcile(campaign).summaries().getFirst().requested(),
                "a second pass does not duplicate the pending job");
        port.then(MemoryContinuityTest::summarized);
        Processed replaced = summarizer.processNext(UUID.randomUUID()).orElseThrow();
        assertEquals(Processed.Outcome.RECORDED, replaced.outcome(), String.valueOf(replaced.code()));
        UUID summary = replaced.summaryId();
        assertEquals(Freshness.Status.CURRENT, summaries.freshness(summary).status());

        // New work is queued, then the campaign is rolled back below the summary and the job's range.
        execute(new TypedCommand.Wait(60));
        var queued = summaries.request(campaign, Audience.PUBLIC);
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, queued.outcome());
        long revision = revision();
        long events = jdbc.queryForObject("select event_sequence from campaign where id = ?", Long.class, campaign);
        long sourceRevision = jdbc.queryForObject("select source_revision from memory_summary where id = ?", Long.class,
                summary);
        jdbc.update("delete from campaign_checkpoint where campaign_id = ?", campaign);
        counters(sourceRevision - 1, queued.rangeFrom() - 1);
        assertTrue(summaries.freshness(summary).reasons().contains("rolled-back"));
        var rolled = pass.reconcile();
        assertEquals(1, rolled.campaigns());
        assertEquals(0, rolled.failures());
        assertEquals(1, rolled.summaryJobsRetired());
        assertEquals("CANCELLED|RANGE_UNAVAILABLE", jdbc.queryForObject("select status || '|' || failure_code from "
                + "memory_summary_job where id = ?", String.class, queued.jobId()));
        assertEquals(1, rolled.invalidations());
        assertEquals(List.of("CORRECTION:1", MemoryReconciliation.ROLLED_BACK + ":0"), jdbc.queryForList("select reason || ':' || "
                + "cardinality(refs) from memory_invalidation where campaign_id = ? order by sequence", String.class, campaign));
        assertEquals(1, rolled.checkpointsCaptured(), "the checkpoint is recaptured from the rolled-back state");

        // The campaign grows past the summary again: it stays stale, and nothing is invalidated twice.
        counters(revision, events);
        assertEquals(List.of("invalidated:" + MemoryReconciliation.ROLLED_BACK), summaries.freshness(summary).reasons());
        var grown = pass.reconcile(campaign);
        assertFalse(grown.rolledBack());
        assertEquals(2, count("memory_invalidation"));
        assertTrue(assembled(AiRole.NARRATOR, Audience.PUBLIC).all().stream()
                .noneMatch(item -> item.standing() == Standing.SUMMARY), "a summary of a vanished history is never used");
    }

    /** Nothing goes on telling the privileged audience by itself, so a restart only reports that its summary is stale (P22.13-B). */
    @Test
    void aStalePrivilegedSummaryIsOnlyReported() {
        var summaries = summaries(MemorySettings.defaults().withSummaries(true).withPressure(1));
        var summarizer = summarizer(summaries);
        var pass = new MemoryReconciliation(jdbc, manager, dependencies, checkpoints, summaries);
        execute(new TypedCommand.Wait(60));
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, summaries.request(campaign, Audience.PRIVILEGED).outcome());
        recorded(summarizer);
        summaries.invalidate(campaign, "CORRECTION", List.of());
        assertEquals(new MemoryReconciliation.SummaryResult("privileged", MemoryReconciliation.SummaryResult.State.STALE, null),
                pass.reconcile(campaign).summaries().getLast());
        assertEquals(1, count("memory_summary_job"));
    }

    /**
     * P09.5 missing dependencies: after the pinned dependency pack is lost, a fresh process (new
     * dependency cache, catalogs and admission) diagnoses the campaign by the missing pack's pinned
     * coordinates and pauses mutation: a fresh command is refused with nothing journaled or changed,
     * while an identical retry of an earlier command still replays. The resume card shows the pause
     * and the issue beside the unchanged committed state, and the startup pass counts the campaign.
     */
    @Test
    void aLostDependencyPausesMutationAndTheResumeCardExplainsIt() {
        var earlier = new OperationAdmissionService.Command(UUID.randomUUID().toString(), revision(), "WAIT",
                new TypedCommand.Wait(30).payload());
        assertEquals(OperationStatus.COMMITTED, executions.execute(owner, adventure, campaign, earlier).operation().status());
        UUID dependency = jdbc.queryForObject("select id from content_revision where adventure_id = ? and pack_id = "
                + "'test:dep'", UUID.class, adventure);
        jdbc.execute("alter table content_revision_report disable trigger content_revision_report_immutable");
        try {
            jdbc.update("delete from content_revision_report where content_revision_id = ?", dependency);
        } finally {
            jdbc.execute("alter table content_revision_report enable trigger content_revision_report_immutable");
        }

        var restarted = new CampaignDependencies(registry, jdbc);
        var diagnosis = restarted.forCampaign(campaign).orElseThrow();
        assertTrue(diagnosis.pausesMutation());
        assertEquals(List.of(new ClosureDiagnosis.Issue(ClosureDiagnosis.Code.DEPENDENCY_MISSING, "test:dep", "1.0.0")),
                diagnosis.issues());
        var admissions = new OperationAdmissionService(entities, jdbc, manager,
                new CommandRuleCatalogs(jdbc, registry, manager, restarted));
        int journaled = jdbc.queryForObject("select count(*) from operation_journal where campaign_id = ?", Integer.class,
                campaign);
        String before = campaignRow();
        for (String type : List.of("WAIT", "MOVE")) {
            Map<String, Object> payload = type.equals("WAIT") ? new TypedCommand.Wait(30).payload()
                    : new TypedCommand.Move("grove").payload();
            var refused = assertThrows(OperationAdmissionFailure.class, () -> admissions.submit(owner, adventure, campaign,
                    new OperationAdmissionService.Command(UUID.randomUUID().toString(), revision(), type, payload)));
            assertEquals(OperationAdmissionFailure.Kind.DEPENDENCIES_MISSING, refused.kind());
        }
        assertEquals(journaled, jdbc.queryForObject("select count(*) from operation_journal where campaign_id = ?",
                Integer.class, campaign), "a paused campaign journals nothing");
        assertEquals(before, campaignRow());
        assertTrue(admissions.submit(owner, adventure, campaign, earlier).replayed(), "earlier requests still replay");

        // The warden, seen here by the earlier wait, leaves unseen: the card shows what the player
        // knows, never real positions, and the hermit, never seen here, is not listed.
        jdbc.update("update actor set location_id = 'grove', row_version = row_version + 1 where id = ?", warden);
        before = campaignRow();
        var card = new ResumeCards(jdbc, manager, restarted, glossaries, checkpoints).read(owner, adventure, campaign);
        assertEquals(new ResumeCards.Dependencies("MISSING", true, List.of(new ResumeCards.DependencyIssue(
                "DEPENDENCY_MISSING", "test:dep", "1.0.0"))), card.dependencies());
        assertEquals(List.of("Warden"), card.presentActors().stream().map(ResumeCards.PresentActor::name).toList());
        assertEquals("trailhead", card.location().id(), "committed state is still shown");
        assertEquals("FREE_INPUT", card.pendingDecision());
        assertEquals(revision(), card.scope().stateRevision());
        assertFalse(card.resources().isEmpty());
        assertNull(card.encounter());
        assertEquals(before, campaignRow(), "reading the card writes nothing");
        var report = new MemoryReconciliation(jdbc, manager, restarted, checkpoints,
                summaries(MemorySettings.defaults().withSummaries(false))).reconcile();
        assertEquals(1, report.paused());
        assertEquals(0, report.failures());
    }

    /**
     * P09.5 committed narration pending across a restart (QA-18 with QA-08): an action committed
     * before a crash during its narration keeps its effects; restart recovery requeues the interrupted
     * narration and reconciliation counts it; the resume card shows the receipt meanwhile; the
     * narrator's first session after the restart is rehydrated at the free-input decision with the
     * pending narration counted and without the opening; and the narration is published exactly once
     * without re-running the action. A narration that ends pending keeps its receipt and its retries.
     */
    @Test
    void aRestartResumesCommittedNarrationOnceWithoutReplayingTheAction() throws Exception {
        var runtime = new RenewalPort();
        var scheduler = renewalScheduler(renewalSessions(runtime, RenewalPolicy.defaults()), runtime);
        run(scheduler, narrator(), "before the crash");
        var executed = executions.execute(owner, adventure, campaign, new OperationAdmissionService.Command(
                UUID.randomUUID().toString(), revision(), "WAIT", new TypedCommand.Wait(60).payload()));
        UUID operation = executed.operation().operationId();
        String world = world();
        // The process stops while an attempt narrates: the job is running with a lease that expires.
        jdbc.update("update presentation_job set status = 'RUNNING', attempt_count = 1, fence = 1, lease_holder = "
                + "gen_random_uuid(), lease_expires_at = clock_timestamp() - interval '1 second', row_version = "
                + "row_version + 1 where operation_id = ?", operation);
        jdbc.update("update operation_journal set status = 'NARRATING', operation_version = operation_version + 1, "
                + "row_version = row_version + 1 where id = ?", operation);
        var interrupted = cards.read(owner, adventure, campaign);
        assertEquals(1, interrupted.awaitingNarrationTotal());
        var owed = interrupted.awaitingNarration().getFirst();
        assertEquals(operation, owed.operationId());
        assertEquals("NARRATING", owed.status());
        assertEquals("IN_PROGRESS", owed.narration().mode());
        assertEquals(revision(), ((Number) owed.receipt().get("stateRevision")).longValue(), "the receipt is the recap");

        // Restart: journal, presentation and scheduler recovery, then memory reconciliation.
        assertEquals(0, journalRecovery.reconcile());
        assertEquals(1L, presentations.reconcile());
        var restarted = new RenewalPort();
        var after = renewalScheduler(renewalSessions(restarted, RenewalPolicy.defaults()), restarted);
        var reconciled = reconciliation.reconcile(campaign);
        assertEquals(1, reconciled.narrationResuming());
        assertEquals(0, reconciled.narrationPending());
        assertEquals(world, world(), "recovery never re-runs the action");

        run(after, narrator(), "narrate the committed action");
        TaskRequest first = restarted.requests.getFirst();
        JsonNode continuity = continuity(first);
        assertEquals("restart", continuity.path("renewal").path("cause").asString());
        assertEquals("free-input", continuity.path("resume").path("pendingDecision").asString());
        assertEquals(1, continuity.path("resume").path("narrationPending").asInt());
        assertFalse(first.instructions().contains("You arrive at the trail shelter"), "the opening is not replayed");

        var calls = new AtomicInteger();
        var jobs = new PresentationJobService(entities, jdbc, manager, request -> {
            calls.incrementAndGet();
            return NarrationPort.Result.delivered(new NarrationPort.Publication(SupportedLocale.EN, 0, 0, "c".repeat(64),
                    false, List.of(new NarrationPort.Passage(NarrationPort.PassageKind.NARRATION, null, null,
                            "Time passes quietly.", List.of("event.1"))), List.of(), null, null, null));
        }, presentationEvents, presentationScopes);
        // The requeued attempt's backoff elapses.
        jdbc.update("update presentation_job set due_at = clock_timestamp(), row_version = row_version + 1 where "
                + "operation_id = ?", operation);
        assertEquals(1, jobs.drain(4));
        assertEquals(0, jobs.drain(4));
        assertEquals(1, calls.get(), "the owed narration is produced once");
        assertEquals("DELIVERED", jdbc.queryForObject("select status from operation_journal where id = ?", String.class,
                operation));
        assertEquals(1, count("narration_publication"));
        assertEquals(world, world(), "narration never re-runs the action");
        assertEquals(0, cards.read(owner, adventure, campaign).awaitingNarrationTotal());

        // Narration that ends pending keeps the receipt as the presentation and its retries.
        execute(new TypedCommand.Wait(30));
        assertEquals(1, new PresentationJobService(entities, jdbc, manager,
                request -> NarrationPort.Result.of(NarrationPort.Outcome.UNAVAILABLE), presentationEvents,
                presentationScopes).drain(4));
        var pending = cards.read(owner, adventure, campaign).awaitingNarration().getFirst();
        assertEquals("COMMITTED_NARRATION_PENDING", pending.status());
        assertEquals(new ResumeCards.Narration("RECEIPT", "NARRATION_UNAVAILABLE", 3), pending.narration());
        var counted = reconciliation.reconcile(campaign);
        assertEquals(0, counted.narrationResuming());
        assertEquals(1, counted.narrationPending());

        // A delivered narration-only retry publishes the narration while the journal keeps recording
        // that the action was saved without it: the action no longer awaits narration.
        assertEquals(PresentationJobService.Retry.QUEUED, presentations.retry(adventure, campaign,
                pending.operationId()));
        assertEquals(1, jobs.drain(4));
        assertEquals("COMMITTED_NARRATION_PENDING", jdbc.queryForObject("select status from operation_journal where "
                + "id = ?", String.class, pending.operationId()));
        assertEquals(2, count("narration_publication"));
        assertEquals(0, cards.read(owner, adventure, campaign).awaitingNarrationTotal());
        assertEquals(0, reconciliation.reconcile(campaign).narrationPending());
    }

    /** Scripted runtime of the renewal tests: answers each task with the next scripted status. */
    private static final class RenewalPort implements NarrationTaskPort {
        final List<TaskRequest> requests = Collections.synchronizedList(new ArrayList<>());
        final List<UUID> retired = Collections.synchronizedList(new ArrayList<>());
        final Deque<TaskResult.Status> script = new ArrayDeque<>();

        @Override
        public synchronized TaskHandle submit(TaskRequest request) {
            requests.add(request);
            TaskResult.Status status = script.isEmpty() ? TaskResult.Status.COMPLETED : script.poll();
            return new CompletedTaskHandle(status == TaskResult.Status.COMPLETED
                    ? new TaskResult(request.taskId(), status, "{\"done\":true}", null, PlannerTaskPort.PROVENANCE, false)
                    : new TaskResult(request.taskId(), status, null, "turn-failed", PlannerTaskPort.PROVENANCE, false));
        }

        @Override
        public void retireSession(UUID sessionId) {
            retired.add(sessionId);
        }

        @Override
        public RuntimeStatus status() {
            return new RuntimeStatus("scripted", RuntimeStatus.State.READY, null, 0, 0);
        }
    }

    /** A registry with the real journal and rehydration over this campaign's storage. */
    private ScopedSessions renewalSessions(RenewalPort runtime, RenewalPolicy policy) {
        return new ScopedSessions(runtime, 16, policy, journal, rehydration, UUID::randomUUID, Clock.systemUTC());
    }

    /** A recovered scheduler in front of the registry; recovery also retires stale journal records. */
    private InferenceScheduler renewalScheduler(ScopedSessions sessions, RenewalPort runtime) {
        var scheduler = new InferenceScheduler(sessions, runtime, ledger, SchedulerSettings.defaults(), Clock.systemUTC(),
                () -> 0.5);
        scheduler.recover();
        return scheduler;
    }

    /** Run one interactive task to its settled result. */
    private static TaskResult run(InferenceScheduler scheduler, SessionScope scope, String instructions)
            throws Exception {
        return scheduler.submit(new ScheduledTask(UUID.randomUUID(), scope, WorkClass.INTERACTIVE, InferenceSlot.LIGHT,
                instructions, "{\"type\":\"object\"}", Duration.ofSeconds(30))).result().toCompletableFuture()
                .get(30, TimeUnit.SECONDS);
    }

    /** @return the public narrator scope of the campaign at its current generation */
    private SessionScope narrator() {
        long generation = jdbc.queryForObject("select recovery_generation from campaign where id = ?", Long.class,
                campaign);
        return new SessionScope(adventure, campaign, generation, AiRole.NARRATOR, Audience.PUBLIC, HASH, POLICY);
    }

    /** @return the continuity JSON line of a request's block */
    private static String continuityLine(TaskRequest request) {
        String text = request.instructions();
        int start = text.indexOf(SessionRehydration.MARKER + "\n");
        assertTrue(start >= 0, "a continuity block is present");
        start += SessionRehydration.MARKER.length() + 1;
        return text.substring(start, text.indexOf('\n', start));
    }

    /** @return the parsed continuity JSON of a request's block */
    private static JsonNode continuity(TaskRequest request) {
        return JSON.readTree(continuityLine(request));
    }

    /** @return the campaign's session records in line order */
    private List<Map<String, Object>> records() {
        return jdbc.queryForList("select * from ai_session_record where campaign_id = ? order by line_generation",
                campaign);
    }

    /**
     * Move the campaign's counters outside every production path, as a hand-made database restore
     * without a recovery-generation change would; the campaign's guard triggers are re-enabled even
     * when the update fails.
     */
    private void counters(long stateRevision, long eventSequence) {
        jdbc.execute("alter table campaign disable trigger user");
        try {
            jdbc.update("update campaign set state_revision = ?, event_sequence = ? where id = ?", stateRevision,
                    eventSequence, campaign);
        } finally {
            jdbc.execute("alter table campaign enable trigger user");
        }
    }

    /** @return the campaign row, its events, its resources and its receipts as canonical JSON text */
    private String world() {
        return jdbc.queryForObject("select (select to_jsonb(c)::text from campaign c where id = ?) || (select "
                + "coalesce(jsonb_agg(to_jsonb(e) order by e.sequence), '[]')::text from campaign_event e where "
                + "e.campaign_id = ?) || (select coalesce(jsonb_agg(to_jsonb(r) order by r.actor_id, r.resource_key), "
                + "'[]')::text from actor_resource r where r.campaign_id = ?) || (select coalesce(jsonb_agg(o.receipt "
                + "order by o.id), '[]')::text from operation_journal o where o.campaign_id = ?)", String.class, campaign,
                campaign, campaign, campaign);
    }

    /** @return the campaign row as canonical JSON text */
    private String campaignRow() {
        return jdbc.queryForObject("select to_jsonb(c)::text from campaign c where id = ?", String.class, campaign);
    }

    // ----------------------------------------------------------------------------------------------
    // Fixture helpers

    /** A valid summary echoing every supplied event, obligation note and belief uncertainty. */
    static String summarized(PlannerTaskPort.Seen seen) {
        return summarized(seen, body -> { });
    }

    /** A valid summary changed by {@code change}. */
    static String summarized(PlannerTaskPort.Seen seen, java.util.function.Consumer<Map<String, Object>> change) {
        JsonNode context = seen.context();
        var events = new ArrayList<Object>();
        context.path("events").forEach(event -> events.add(event.path("id").asString()));
        var obligations = new ArrayList<Object>();
        var uncertainties = new ArrayList<Object>();
        context.path("sources").forEach(source -> {
            String standing = source.path("standing").asString();
            if (standing.equals("obligation")) {
                obligations.add(note(source.path("id").asString(), "This promise is still open."));
            } else if (standing.equals("belief")) {
                uncertainties.add(note(source.path("id").asString(), "Heard as a rumor; unconfirmed."));
            }
        });
        var entities = new ArrayList<Object>();
        context.path("entities").forEach(entity -> {
            if (entities.size() < 2) {
                entities.add(entity.path("ref").asString());
            }
        });
        var body = new LinkedHashMap<String, Object>();
        body.put("summary", SUMMARY);
        body.put("coveredEvents", events);
        body.put("obligations", obligations);
        body.put("entities", entities);
        body.put("uncertainties", uncertainties);
        body.put("reasonCode", null);
        change.accept(body);
        return PlannerTaskPort.output(seen, "proposed", body);
    }

    /** A longer text hides only what it was written from: a summary it was written without is told beside it. */
    @Test
    void whatALongerTextLeftOutIsToldBesideIt() {
        while (publicEvents().size() < 4) {
            execute(new TypedCommand.Wait(60));
        }
        var events = publicEvents();
        long first = events.get(0);
        long third = events.get(2);
        stored(MemorySummaries.Kind.CONTINUITY, List.of(first), "Told by the chapter.");
        stored(MemorySummaries.Kind.CONTINUITY, List.of(events.get(1)), "Told by none.");
        stored(MemorySummaries.Kind.CONTINUITY, List.of(events.get(3)), "The newest.");
        stored(MemorySummaries.Kind.CHAPTER, List.of(first, third), "The traveller waited.");
        assertEquals(List.of("chapter " + first + "-" + third + " The traveller waited.", "summary " + events.get(1) + "-" + events.get(1)
                + " Told by none."), story(assembled(AiRole.NARRATOR, Audience.PUBLIC)));
    }

    /** What is told of a long story shrinks with the room there is: first fewer whole texts, then the newest chapter alone. */
    @Test
    void aLongStoryIsToldShorterWhereThereIsLittleRoom() {
        while (publicEvents().size() < 9) {
            execute(new TypedCommand.Wait(60));
        }
        for (long event : publicEvents().subList(0, 9)) {
            stored(MemorySummaries.Kind.CHAPTER, List.of(event), "x".repeat(880));
        }
        var told = new ArrayList<String>();
        for (int room = 1_000; room <= 8_000; room += 200) {
            var budget = new ContextBudget(room, 0, 0, Map.of(ContextItem.Section.HISTORY, room));
            var result = assembler.assemble(new ContextAssembler.Request(adventure, campaign, AiRole.NARRATOR, Audience.PUBLIC, null,
                    List.of(), null, 0, budget, POLICY));
            if (result instanceof ContextAssembler.Assembled context && context.envelope().all().stream().anyMatch(item ->
                    item.standing() == Standing.CHAPTER)) {
                var list = (List<?>) only(context.envelope(), Standing.CHAPTER).fields().get("list");
                long whole = list.stream().filter(piece -> ((Map<?, ?>) piece).containsKey("text")).count();
                told.add(whole + " whole, " + (list.size() - whole) + " in a line");
            }
        }
        assertEquals(List.of("1 whole, 0 in a line", "1 whole, 8 in a line", "3 whole, 6 in a line"), told.stream().distinct().toList());
    }

    /** A valid chapter of every supplied part. */
    private static String chaptered(PlannerTaskPort.Seen seen) {
        var parts = new ArrayList<Object>();
        seen.context().path("parts").forEach(part -> parts.add(part.path("id").asString()));
        var body = new LinkedHashMap<String, Object>();
        body.put("title", "The long watch");
        body.put("text", CHAPTER);
        body.put("line", "The traveller waited and the warden watched.");
        body.put("parts", parts);
        body.put("reasonCode", null);
        return PlannerTaskPort.output(seen, "proposed", body);
    }

    /** Wait so many times and have each time told by a summary of its own. */
    private List<UUID> tell(MemorySummaries eager, ContinuitySummarizer summarizer, int count) {
        var told = new ArrayList<UUID>();
        for (int index = 0; index < count; index++) {
            execute(new TypedCommand.Wait(60));
            var requested = eager.request(campaign, Audience.PUBLIC);
            assertEquals(MemorySummaries.Request.Outcome.REQUESTED, requested.outcome());
            assertEquals(MemorySummaries.Kind.CONTINUITY, requested.kind());
            told.add(recorded(summarizer));
        }
        return told;
    }

    /** Run the waiting chapter or book with a valid answer; returns what was recorded. */
    private UUID chapter(ContinuitySummarizer summarizer) {
        port.then(MemoryContinuityTest::chaptered);
        Processed processed = summarizer.processNext(UUID.randomUUID()).orElseThrow();
        assertEquals(Processed.Outcome.RECORDED, processed.outcome(), String.valueOf(processed.code()));
        return processed.summaryId();
    }

    /** Store a text that tells some events, as if it had been written from something that is no matter here. */
    private void stored(MemorySummaries.Kind kind, List<Long> events, String text) {
        long from = events.getFirst();
        long to = events.getLast();
        var body = kind == MemorySummaries.Kind.CONTINUITY
                ? Map.of("summary", text, "obligations", List.of(), "entities", List.of(), "uncertainties", List.of())
                : Map.of("title", "Hour " + from, "text", text, "line", "Nothing happened.", "parts", List.of());
        UUID job = UUID.randomUUID();
        jdbc.update("insert into memory_summary_job (id, adventure_id, campaign_id, campaign_generation, audience, kind, range_from, "
                + "range_to, status, max_attempts, due_at, expires_at, failure_code, created_at, updated_at) select ?, adventure_id, id, "
                + "recovery_generation, 'public', ?, ?, ?, 'CANCELLED', 1, now(), now() + interval '1 hour', 'TEST', now(), now() "
                + "from campaign where id = ?", job, kind.name(), from, to, campaign);
        jdbc.update("insert into memory_summary (id, campaign_id, job_id, campaign_generation, audience, kind, covered_from, covered_to, "
                + "covered_events, source_revision, event_high_water, locale, locale_revision, glossary_revision, "
                + "invalidation_high_water, context_digest, template_hash, sources, entity_refs, body, body_digest, created_at) select ?, "
                + "id, ?, recovery_generation, 'public', ?, ?, ?, cast(? as bigint[]), state_revision, event_sequence, 'en', "
                + "0, 0, 0, ?, ?, cast('[]' as jsonb), cast('[]' as jsonb), cast(? as jsonb), ?, now() from campaign where id = ?",
                UUID.randomUUID(), job, kind.name(), from, to, events.toArray(new Long[0]), HASH, HASH, JSON.writeValueAsString(body), HASH,
                campaign);
    }

    /** @return the first and the last event a stored text tells */
    private List<Long> covered(UUID summary) {
        return jdbc.queryForObject("select covered_from, covered_to from memory_summary where id = ?", (row, index) ->
                List.of(row.getLong(1), row.getLong(2)), summary);
    }

    /** @return level, events and text of everything a context tells before the newest summary */
    @SuppressWarnings("unchecked")
    private static List<String> story(ContextEnvelope envelope) {
        return ((List<Map<String, Object>>) only(envelope, Standing.CHAPTER).fields().get("list")).stream().map(piece ->
                piece.get("level") + " " + piece.get("events") + " " + piece.get("text")).toList();
    }

    /** @return the levels alone */
    private static List<String> levels(ContextEnvelope envelope) {
        return story(envelope).stream().map(piece -> piece.substring(0, piece.indexOf(' '))).toList();
    }

    private static Map<String, Object> note(String ref, String note) {
        var entry = new LinkedHashMap<String, Object>();
        entry.put("ref", ref);
        entry.put("note", note);
        return entry;
    }

    /** Summary jobs over the real storage. */
    private MemorySummaries summaries(MemorySettings settings) {
        return summaries(settings, 0);
    }

    /** Summary jobs over the real storage whose clock is some hours ahead. */
    private MemorySummaries summaries(MemorySettings settings, int hours) {
        return new MemorySummaries(jdbc, manager, settings, Clock.offset(Clock.systemUTC(), Duration.ofHours(hours)));
    }

    /** Run the waiting job with a valid answer; returns the recorded summary. */
    private UUID recorded(ContinuitySummarizer summarizer) {
        port.then(MemoryContinuityTest::summarized);
        Processed processed = summarizer.processNext(UUID.randomUUID()).orElseThrow();
        assertEquals(Processed.Outcome.RECORDED, processed.outcome(), String.valueOf(processed.code()));
        return processed.summaryId();
    }

    /** The summarizer with the scripted runtime behind a real scheduler. */
    private ContinuitySummarizer summarizer(MemorySummaries summaries) {
        port = new PlannerTaskPort();
        var scheduler = new InferenceScheduler(new ScopedSessions(port, 16), port, ledger, SchedulerSettings.defaults(),
                Clock.systemUTC(), () -> 0.5);
        scheduler.recover();
        return new ContinuitySummarizer(jdbc, summaries, assembler, new ContractRunner(scheduler, Clock.systemUTC()));
    }

    /**
     * Claims (a held statement the player has heard as a rumor, a secret the warden knows), and the
     * warden's open promise to the player.
     */
    private void seedKnowledge() {
        UUID held = UUID.randomUUID();
        UUID secret = UUID.randomUUID();
        promise = UUID.randomUUID();
        internal(2, List.of(
                new KnowledgeChange.Claim(held, "actor:" + warden, Predicate.STATEMENT, null, null, null, HELD, "en",
                        Disclosure.HOLDERS, Truth.UNDETERMINED, null, 0),
                new KnowledgeChange.Claim(secret, "actor:" + warden, Predicate.STATEMENT, null, null, null, SECRET,
                        "en", Disclosure.HOLDERS, Truth.TRUE, null, 0),
                new KnowledgeChange.Belief(UUID.randomUUID(), player, held, Stance.RUMORED, Acquisition.TOLD, warden,
                        null, null, 1),
                new KnowledgeChange.Belief(UUID.randomUUID(), warden, secret, Stance.KNOWS, Acquisition.OBSERVED, null,
                        null, null, 1),
                new KnowledgeChange.Commitment(promise, CommitmentKind.PROMISE, warden, player, "location:grove",
                        PROMISE, "en", true, CommitmentDisclosure.PARTIES, null, 1)));
    }

    /** @return the assembled envelope of the current campaign for a role and audience */
    private ContextEnvelope envelope(AiRole role, Audience audience) {
        return assertInstanceOf(ContextAssembler.Assembled.class, assembler.assemble(new ContextAssembler.Request(
                adventure, campaign, role, audience, null, List.of(), null, 1_000,
                ContextBudget.standard(audience.kind() == Audience.Kind.PRIVILEGED), POLICY))).envelope();
    }

    /** Alias kept short for the assertions. */
    private ContextEnvelope assembled(AiRole role, Audience audience) {
        return envelope(role, audience);
    }

    /** @return the single selected item of a standing */
    private static ContextItem only(ContextEnvelope envelope, Standing standing) {
        var items = envelope.all().stream().filter(item -> item.standing() == standing).toList();
        assertEquals(1, items.size(), standing + " in " + envelope.json());
        return items.getFirst();
    }

    /** @return sequences of the campaign's public events in order */
    private List<Long> publicEvents() {
        return jdbc.queryForList("select sequence from campaign_event where campaign_id = ? and visibility = 'PUBLIC' "
                + "order by sequence", Long.class, campaign);
    }

    /** @return the first public event after a sequence */
    private long nextPublic(long sequence) {
        return publicEvents().stream().filter(event -> event > sequence).findFirst().orElseThrow();
    }

    /** @return the job status */
    private String jobStatus(UUID job) {
        return jdbc.queryForObject("select status from memory_summary_job where id = ?", String.class, job);
    }

    /** @return status and failure code of a job */
    private String ending(UUID job) {
        return jdbc.queryForObject("select status || '|' || failure_code from memory_summary_job where id = ?", String.class, job);
    }

    /** @return a request of the admitted owner, with a body when one is given */
    private MockHttpServletRequest admitted(String body) {
        var request = new MockHttpServletRequest();
        request.setAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE, owner);
        if (body != null) {
            request.setContent(body.getBytes(StandardCharsets.UTF_8));
        }
        return request;
    }

    /** Require a fixed error answer. */
    private static void code(int status, String code, ResponseEntity<?> answer) {
        assertEquals(status, answer.getStatusCode().value());
        assertEquals(Map.of("code", code), answer.getBody());
    }

    /** End the narration that is still owed, without a runtime that could write it. */
    private void endNarration() {
        new PresentationJobService(entities, jdbc, manager, request -> NarrationPort.Result.of(NarrationPort.Outcome.UNAVAILABLE),
                presentationEvents, presentationScopes).drain(4);
    }

    /** Skip a retry backoff without waiting. */
    private void makeDue(UUID job) {
        jdbc.update("update memory_summary_job set due_at = ?, row_version = row_version + 1 where id = ?",
                Timestamp.from(Instant.now().minusSeconds(1)), job);
    }

    /** @return the row count of a fixed table */
    private int count(String table) {
        return jdbc.queryForObject("select count(*) from " + table + " where campaign_id = ?", Integer.class, campaign);
    }

    /**
     * Insert a checkpoint row of the current layout at the current revision with the given snapshot and
     * hash (null: its true hash).
     */
    private void forge(String snapshot, String hash) {
        jdbc.update("insert into campaign_checkpoint (id, campaign_id, state_revision, event_high_water, game_turn, "
                + "world_time_seconds, content_hash, ruleset_hash, snapshot_schema_version, snapshot_hash, snapshot, "
                + "created_at) select ?, c.id, c.state_revision, c.event_sequence, c.game_turn, c.world_time_seconds, "
                + "r.content_hash, r.ruleset_hash, ?, coalesce(?, encode(sha256(convert_to(cast(? as jsonb)::text, "
                + "'UTF8')), 'hex')), cast(? as jsonb), now() from campaign c join content_revision r on "
                + "r.id = c.content_revision_id where c.id = ?", UUID.randomUUID(),
                OperationalCheckpoints.SNAPSHOT_SCHEMA_VERSION, hash, snapshot, snapshot, campaign);
    }

    /** @return a newly accepted operation in validation, ready for a mutation lease */
    private UUID accepted() {
        long base = revision();
        return new TransactionTemplate(manager).execute(status -> {
            var created = CampaignOperation.accept(campaign, UUID.randomUUID().toString(), HASH, "memory-test", base,
                    Instant.now());
            created.transitionTo(OperationStatus.PLANNING, Instant.now());
            created.transitionTo(OperationStatus.VALIDATING, Instant.now());
            entities.persist(created);
            return created.getId();
        });
    }

    /** Commit a trusted internal operation with knowledge changes; returns its revision. */
    private long internal(int events, List<KnowledgeChange> knowledge) {
        return commit(EventVisibility.INTERNAL, events, new CampaignEvent.Body("test-knowledge", 1, 1, "{}"), knowledge);
    }

    /** Commit an operation of the engine with some equal events; returns its revision. */
    private long commit(EventVisibility visibility, int events, CampaignEvent.Body body, List<KnowledgeChange> knowledge) {
        long base = revision();
        UUID operation = accepted();
        long version = jdbc.queryForObject("select operation_version from operation_journal where id = ?", Long.class,
                operation);
        var grant = leases.acquire(adventure, campaign, operation, operation, Duration.ofSeconds(60));
        try {
            var list = new ArrayList<ResolvedCommit.Event>();
            for (int index = 0; index < events; index++) {
                list.add(new ResolvedCommit.Event(null, null, visibility, body));
            }
            return commits.commit(new ResolvedCommit(new ResolvedCommit.Context(adventure, campaign, operation,
                    revision, HASH, base, version, grant.token()),
                    new ResolvedCommit.WorldChange(false, 0, CampaignMode.EXPLORATION, null), List.of(), list,
                    List.of(), "{}", false, ResolvedCommit.Preparation.NONE, null, List.of(), knowledge)).stateRevision();
        } finally {
            leases.release(adventure, campaign, operation, grant.token());
        }
    }

    /** Execute one ordinary player intention at the current revision; it must commit. */
    private void execute(TypedCommand command) {
        var execution = executions.execute(owner, adventure, campaign, new OperationAdmissionService.Command(
                UUID.randomUUID().toString(), revision(), command.type(), command.payload()));
        assertEquals(OperationStatus.COMMITTED, execution.operation().status());
    }

    /** Current committed state revision. */
    private long revision() {
        return jdbc.queryForObject("select state_revision from campaign where id = ?", Long.class, campaign);
    }

    /** @return lowercase SHA-256 hex of UTF-8 text */
    private static String sha256(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    /** Root pack of the command suites plus a hermit in the grove (the same variant as the context suite). */
    private static Map<String, byte[]> rootPack(Map<String, byte[]> fixture) {
        var files = CommandExecutionTest.rootPack(fixture);
        files.put("npcs.json", JSON.writeValueAsBytes(Map.of("schemaVersion", 1, "definitions", List.of(
                Map.of("id", "warden", "kind", "npc", "data", Map.of("name", "Warden", "role", "Trail keeper",
                        "location", "trailhead")),
                Map.of("id", "hermit", "kind", "npc", "data", Map.of("name", "Hermit", "role", "Recluse",
                        "location", "grove"))))));
        return files;
    }

    /** Register a fixture variant through real ZIP staging and sealing. */
    private PackRegistry.Registration register(Map<String, byte[]> original, String id,
            List<Map<String, Object>> dependencies) throws Exception {
        var files = new TreeMap<>(original);
        var manifest = CommandExecutionTest.document(files, "adventure.json");
        manifest.put("id", id);
        manifest.put("version", "1.0.0");
        manifest.put("dependencies", dependencies);
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            zip.setLevel(0);
            for (var file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue());
                zip.closeEntry();
            }
        }
        return registry.register(adventure, new PackStaging(PackStaging.Limits.standard())
                .archive(new ByteArrayInputStream(output.toByteArray())));
    }
}
