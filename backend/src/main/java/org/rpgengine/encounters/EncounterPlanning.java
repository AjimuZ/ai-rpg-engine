package org.rpgengine.encounters;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.rpgengine.combat.EncounterOption;
import org.rpgengine.combat.EncounterTemplate;
import org.rpgengine.commands.CommandRuleCatalogs;
import org.rpgengine.commands.EncounterOffers;
import org.rpgengine.commands.EncounterPlanningFacts;
import org.rpgengine.commands.EncounterPlans;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.TaskResult;
import org.rpgengine.inference.contract.ContractCall;
import org.rpgengine.inference.contract.ContractOutcome;
import org.rpgengine.inference.contract.ContractRunner;
import org.rpgengine.inference.contract.EncounterAdmission;
import org.rpgengine.inference.contract.EncounterContext;
import org.rpgengine.inference.contract.EncounterContract;
import org.rpgengine.inference.contract.EncounterFallback;
import org.rpgengine.inference.contract.EncounterProposal;
import org.rpgengine.inference.contract.TaskBinding;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.rpgengine.panels.PlayPanels;
import org.rpgengine.preparation.Audience;
import org.rpgengine.preparation.JobRequest;
import org.rpgengine.preparation.PlanContentCatalogs;
import org.rpgengine.preparation.PlanningSnapshotService;
import org.rpgengine.preparation.PreparationJobService;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.rules.CanonicalJson;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Optional preparation of one fight for the player of a campaign (P13.2-C.4, docs/12 section 3, ADR 0065): ask for it, run it
 * in the background and report where it stands. No player action waits for it or needs it, and it never starts a fight: its
 * only product is one stored {@link EncounterPlans.Plan}, which the player may enter.
 *
 * <p><b>Ask</b> ({@link #request}). One preparation belongs to one campaign revision and recovery generation, so any commit or
 * restore ends its use. Asking again returns the same preparation while it runs or once it has an answer; after a failure it
 * makes a new job, at most {@value #MAX_ASKS} per revision, so a page cannot spend without bound. When the player can start no
 * fight at all, no job is made and nothing is spent.
 *
 * <p><b>Run</b> ({@link #processNext}). Read the player and the offered encounters in one snapshot
 * ({@link EncounterPlanningFacts}), capture the private planning snapshot, run the {@code encounter} contract with its single
 * repair, read everything again, decide ({@link EncounterFallback}) and admit ({@link EncounterAdmission}) against the second
 * reading, then store the plan in the transaction that completes the job. A runtime that is switched off, fails or answers
 * badly therefore still ends in a plan, an authored encounter or none, and never in a failed job. A job fails only when the
 * campaign moved on meanwhile ({@code STALE_SOURCE}), when its snapshot could not be captured ({@code STALE_SNAPSHOT}, the
 * only failure tried again) or for a contract version this class does not know ({@code UNSUPPORTED_JOB}).
 *
 * <p><b>Report</b> ({@link #view}). The state names nothing of how a preparation ended: whether a runtime took part, why it did
 * not and what the opponents cost stay in the stored plan (ADR 0042).
 */
@Component
public class EncounterPlanning {
    /** The only preparation-job kind this class makes, claims and runs. */
    static final String KIND = "ENCOUNTER_PLAN";
    /** Version of the job contract; a job of another version fails closed. */
    static final String JOB_CONTRACT = "encounter-plan-v1";
    /** Most jobs one campaign revision may be asked for. */
    static final int MAX_ASKS = 3;
    /** Opaque job-level usage estimate; the scheduler reserves its own per-task estimate. */
    static final long JOB_USAGE_ESTIMATE = 10_000;
    /** SHA-256 identifying the proposer's tool-less privileged policy; bound to job, snapshot and task. */
    static final String POLICY_HASH = CanonicalJson.sha256("encounter-proposer|privileged|tool-less|" + JOB_CONTRACT);

    private final JdbcTemplate jdbc;
    private final CommandRuleCatalogs catalogs;
    private final PlanContentCatalogs authors;
    private final PreparationJobService jobs;
    private final PlanningSnapshotService snapshots;
    private final NarrationTaskPort port;
    private final ContractRunner runner;
    private final EncounterPlanSettings settings;
    private final TransactionTemplate reads;
    private final EncounterContract contract = new EncounterContract();
    private final String schemaHash = CanonicalJson.sha256(contract.outputSchema());

    /**
     * Spring constructor: the installation's fair scheduler and {@code engine.encounters.*}.
     *
     * @throws IllegalArgumentException for out-of-range preparation settings
     */
    @Autowired
    public EncounterPlanning(JdbcTemplate jdbc, PlatformTransactionManager manager, CommandRuleCatalogs catalogs,
            PlanContentCatalogs authors, PreparationJobService jobs, PlanningSnapshotService snapshots, NarrationTaskPort port,
            InferenceScheduler scheduler, Environment environment) {
        this(jdbc, manager, catalogs, authors, jobs, snapshots, port, new ContractRunner(scheduler, Clock.systemUTC()),
                EncounterPlanSettings.from(environment));
    }

    /**
     * Explicit runner and settings, for embedding and for suites that put a scripted port behind a real scheduler.
     *
     * @param jdbc local persistence
     * @param manager transaction manager of the readings
     * @param catalogs pinned rule catalogs, the ones commands use
     * @param authors pinned author constraints a planning snapshot is bound to
     * @param jobs preparation queue
     * @param snapshots capture of the private planning snapshot
     * @param port runtime port, asked only for its readiness
     * @param runner contract runner over the fair scheduler
     * @param settings validated preparation settings
     */
    public EncounterPlanning(JdbcTemplate jdbc, PlatformTransactionManager manager, CommandRuleCatalogs catalogs,
            PlanContentCatalogs authors, PreparationJobService jobs, PlanningSnapshotService snapshots, NarrationTaskPort port,
            ContractRunner runner, EncounterPlanSettings settings) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.catalogs = Objects.requireNonNull(catalogs, "catalogs");
        this.authors = Objects.requireNonNull(authors, "authors");
        this.jobs = Objects.requireNonNull(jobs, "jobs");
        this.snapshots = Objects.requireNonNull(snapshots, "snapshots");
        this.port = Objects.requireNonNull(port, "port");
        this.runner = Objects.requireNonNull(runner, "runner");
        this.settings = Objects.requireNonNull(settings, "settings");
        reads = new TransactionTemplate(Objects.requireNonNull(manager, "manager"));
        reads.setReadOnly(true);
        reads.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        reads.setTimeout(15);
    }

    /** @return the validated settings */
    public EncounterPlanSettings settings() {
        return settings;
    }

    /** Where the preparation of the campaign's present revision stands. */
    public enum State {
        /** Nobody asked at this revision. */
        NONE,
        /** Queued or running. */
        PREPARING,
        /** A fight can be entered by its plan. */
        READY,
        /** No fight suits the player now. */
        NO_ENCOUNTER,
        /** The last ask ended without an answer. */
        FAILED
    }

    /**
     * What the player may learn of a preparation.
     *
     * @param revision campaign revision the state belongs to
     * @param enabled whether a preparation can be asked for
     * @param state where it stands
     * @param planId plan to enter, or null unless {@link State#READY}
     * @param encounter the prepared fight, or null unless {@link State#READY}; the caller shows only what an offer may reveal
     */
    public record View(long revision, boolean enabled, State state, UUID planId, EncounterTemplate encounter) {
        /** Require the state, and a plan with its fight exactly when one is ready. */
        public View {
            Objects.requireNonNull(state, "state");
            if ((state == State.READY) != (planId != null) || (planId == null) != (encounter == null)) {
                throw new IllegalArgumentException("exactly a ready preparation has a plan and a fight");
            }
        }
    }

    /**
     * Read where the preparation of the present revision stands, without asking for one.
     *
     * @param owner locally admitted owner
     * @param adventure adventure that must own the campaign
     * @param campaign campaign identity
     * @return the state
     * @throws PlayPanels.ScopeUnavailable for a missing, foreign or mismatched scope
     * @throws IllegalStateException inside an ambient transaction or for an unreadable stored plan
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public View view(UUID owner, UUID adventure, UUID campaign) {
        var content = catalogs.pinned(owner, adventure, campaign);
        return Objects.requireNonNull(reads.execute(status ->
                standing(scope(owner, adventure, campaign), campaign, content)));
    }

    /**
     * Ask for a preparation of the present revision; never waits for it. A preparation that runs, is ready or found no fight
     * is returned as it is. With preparation switched off this is {@link #view}.
     *
     * @param owner locally admitted owner
     * @param adventure adventure that must own the campaign
     * @param campaign campaign identity
     * @return the state after asking; {@link State#NO_ENCOUNTER} without a job when no fight can start, and
     *         {@link State#FAILED} without a new job after {@value #MAX_ASKS} asks
     * @throws PlayPanels.ScopeUnavailable for a missing, foreign or mismatched scope
     * @throws IllegalStateException inside an ambient transaction or for an unreadable stored plan
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public View request(UUID owner, UUID adventure, UUID campaign) {
        if (!settings.enabled()) {
            return view(owner, adventure, campaign);
        }
        var content = catalogs.pinned(owner, adventure, campaign);
        Ask ask = Objects.requireNonNull(reads.execute(status -> {
            Scope scope = scope(owner, adventure, campaign);
            View current = standing(scope, campaign, content);
            if (current.state() != State.NONE && current.state() != State.FAILED) {
                return new Ask(current, null);
            }
            var facts = EncounterPlanningFacts.read(jdbc, campaign, content, settings.difficulty());
            if (facts.isEmpty()) {
                return new Ask(new View(scope.revision(), true, State.NO_ENCOUNTER, null, null), null);
            }
            int asked = Objects.requireNonNull(jdbc.queryForObject("select count(*) from ai_job where campaign_id = ? "
                    + "and kind = ? and target = ? and campaign_generation = ?", Integer.class, campaign, KIND,
                    target(scope.revision()), scope.generation()));
            // A finished job keeps its identity, so a new ask needs a new purpose. Two pages asking at once compute the same
            // one and get the same job.
            return asked >= MAX_ASKS ? new Ask(current, null)
                    : new Ask(current, job(target(scope.revision()), "ask-" + (asked + 1), facts.get().snapshot().hash()));
        }));
        if (ask.job() == null) {
            return ask.view();
        }
        jobs.enqueue(adventure, campaign, ask.job());
        return view(owner, adventure, campaign);
    }

    /**
     * Claim and run one preparation to its stored plan or its failure. Blocks the calling worker for at most the contract
     * budget plus {@link EncounterPlanSettings#WAIT_MARGIN}; call it outside any transaction.
     *
     * @param holder worker identity owning the lease
     * @return empty when preparation is off or nothing is claimable, otherwise what happened
     * @throws org.springframework.dao.DataAccessException for storage failures; the lease then expires
     */
    public Optional<Processed> processNext(UUID holder) {
        Objects.requireNonNull(holder, "holder");
        if (!settings.enabled()) {
            return Optional.empty();
        }
        var claimed = jobs.claim(holder, settings.lease(), KIND);
        if (claimed.isEmpty()) {
            return Optional.empty();
        }
        PreparationJobService.Lease lease = claimed.get();
        var job = jdbc.queryForObject("select w.owner_id, j.adventure_id, j.target, j.contract_version from ai_job j "
                + "join adventure_workspace w on w.id = j.adventure_id where j.id = ?", (row, index) -> new Job(
                        row.getObject(1, UUID.class), row.getObject(2, UUID.class), row.getString(3), row.getString(4)),
                lease.jobId());
        try {
            // No other consumer claims this kind, so a version this class cannot run would never be served.
            return Optional.of(JOB_CONTRACT.equals(job.contract()) ? run(lease, job)
                    : failed(lease, "UNSUPPORTED_JOB", false));
        } catch (IllegalStateException lost) {
            // An expired or fenced lease or a retired generation: this worker has no authority left and writes nothing more.
            return Optional.of(new Processed(lease.jobId(), Processed.Outcome.LEASE_LOST, "LEASE_LOST", null));
        }
    }

    /** Read, capture, propose, read again, admit and store one claimed attempt. */
    private Processed run(PreparationJobService.Lease lease, Job job) {
        UUID campaign = lease.campaignId();
        var content = catalogs.pinned(job.owner(), job.adventure(), campaign);
        Source source = read(campaign, content);
        if (source.facts().isEmpty() || !target(source.facts().get().revision()).equals(job.target())) {
            return failed(lease, "STALE_SOURCE", false);
        }
        var facts = source.facts().get();
        UUID snapshot;
        try {
            snapshot = capture(job.adventure(), campaign, facts, source);
        } catch (IllegalStateException stale) {
            // The campaign or its presentation settings changed since the reading; the next attempt reads again.
            return failed(lease, "STALE_SNAPSHOT", true);
        }
        UUID taskId = named("encounter-plan-task:" + lease.jobId() + ":" + lease.attempt());
        jobs.bindSnapshot(lease, snapshot);
        jobs.start(lease, settings.lease(), 0, "inference-scheduler", taskId.toString());
        var binding = new TaskBinding(taskId, job.adventure(), campaign, facts.generation(), facts.revision(), source.locale(),
                source.localeRevision(), source.glossaryRevision(), facts.snapshot().packHash(), POLICY_HASH);
        var outcome = propose(new EncounterContext(binding, facts.snapshot(), facts.options()));
        if (cancelRequested(lease)) {
            // A cancellation discards whatever came back; nothing is recorded.
            jobs.confirmCancelled(lease);
            return new Processed(lease.jobId(), Processed.Outcome.CANCELLED, "CANCELLED", null);
        }
        var again = read(campaign, content).facts();
        if (again.isEmpty() || again.get().revision() != facts.revision() || again.get().generation() != facts.generation()
                || !again.get().options().equals(facts.options())) {
            return failed(lease, "STALE_SOURCE", false);
        }
        var plan = plan(lease, new EncounterContext(binding, again.get().snapshot(), again.get().options()), again.get(),
                outcome);
        jobs.recordResult(lease, plan.digest(), 0);
        jobs.complete(lease, store -> EncounterPlans.insert(store, plan));
        return new Processed(lease.jobId(), Processed.Outcome.STORED, null, plan.id());
    }

    /** Decide and admit against the second reading and describe the result as one plan. */
    private EncounterPlans.Plan plan(PreparationJobService.Lease lease, EncounterContext current,
            EncounterPlanningFacts.Facts facts, ContractOutcome<EncounterProposal> outcome) {
        // Every offered template belongs to the player's own pack, so one profile serves them all.
        String pack = facts.options().getFirst().template().pack();
        var entry = new EncounterAdmission.Entry(named("encounter-plan:" + lease.jobId()), Map.of(pack, facts.profile()),
                facts.entry(), facts.library(), facts.available(), facts.recipes());
        UUID id = named("encounter-plan-row:" + lease.jobId());
        String hash = facts.snapshot().hash();
        return switch (EncounterAdmission.admit(EncounterFallback.decide(outcome, current), current, entry)) {
            case EncounterAdmission.Result.Admitted admitted -> {
                boolean proposed = admitted.source() == EncounterAdmission.Source.PROPOSED;
                yield new EncounterPlans.Plan(id, lease.campaignId(), facts.generation(), facts.revision(), lease.jobId(), hash,
                        settings.difficulty(), proposed ? EncounterPlans.Outcome.PROPOSED : EncounterPlans.Outcome.AUTHORED,
                        proposed ? null : admitted.cause().name(), admitted.detail(), entry.encounterId(),
                        admitted.option().template().id(), proposed ? placements(admitted.encounter()) : null,
                        admitted.threat().cost(), admitted.frozen().definitionHash());
            }
            case EncounterAdmission.Result.NoEncounter none -> new EncounterPlans.Plan(id, lease.campaignId(),
                    facts.generation(), facts.revision(), lease.jobId(), hash, settings.difficulty(),
                    EncounterPlans.Outcome.NONE, none.cause().name(), none.detail(), null, null, null, null, null);
        };
    }

    /** @return the opponents of a composed variant with their zones, which compose the same variant again */
    private static List<EncounterOption.Placement> placements(EncounterTemplate composed) {
        return composed.participants().stream().filter(participant -> participant.side() == EncounterTemplate.Side.HOSTILE)
                .map(participant -> new EncounterOption.Placement(participant.id(), participant.zone()))
                .toList();
    }

    /** Run the contract, or answer for a runtime that cannot take the task; never throws for a runtime problem. */
    private ContractOutcome<EncounterProposal> propose(EncounterContext context) {
        switch (port.status().state()) {
            // STARTING queues tasks, so only states that end every task UNAVAILABLE short-circuit.
            case DISABLED, UNAVAILABLE, STOPPING, STOPPED -> {
                return missing(context, TaskResult.Status.UNAVAILABLE, "runtime-unavailable");
            }
            case STARTING, READY -> { }
        }
        ContractCall<EncounterProposal> call;
        try {
            call = runner.start(contract, context, settings.slot(), settings.budget());
        } catch (IllegalArgumentException oversized) {
            // Rendered instructions above the task port bound.
            return missing(context, TaskResult.Status.FAILED, "context-too-large");
        }
        Duration wait = settings.budget().plus(EncounterPlanSettings.WAIT_MARGIN);
        try {
            return call.outcome().toCompletableFuture().get(wait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException expired) {
            call.cancel();
        } catch (InterruptedException interrupted) {
            call.cancel();
            Thread.currentThread().interrupt();
        } catch (ExecutionException impossible) {
            // The outcome stage never completes exceptionally; treat a violation as a failed turn.
        }
        return missing(context, TaskResult.Status.TIMED_OUT, "wait-expired");
    }

    private static ContractOutcome<EncounterProposal> missing(EncounterContext context, TaskResult.Status status, String code) {
        return new ContractOutcome.NotCompleted<>(status, code, context.binding(), List.of());
    }

    /** Capture the private planning snapshot of one reading; it names the capabilities and templates by identity only. */
    private UUID capture(UUID adventure, UUID campaign, EncounterPlanningFacts.Facts facts, Source source) {
        var catalog = authors.preload(campaign).catalog();
        if (catalog == null) {
            throw new IllegalStateException("snapshot content unavailable");
        }
        String selected = CanonicalJson.write(Map.of("snapshotHash", facts.snapshot().hash(), "templates",
                facts.options().stream().map(option -> option.template().id()).toList()));
        return snapshots.capture(adventure, campaign, new PlanningSnapshotService.SnapshotRequest(Audience.PLANNER_PRIVATE,
                selected, "[]", List.of(), catalog.authorConstraintHash(), POLICY_HASH, facts.revision(), facts.generation(),
                source.localeRevision(), source.glossaryRevision())).id();
    }

    /** Read the facts and the presentation tokens in one snapshot. */
    private Source read(UUID campaign, CommandRuleCatalogs.Content content) {
        return Objects.requireNonNull(reads.execute(status -> {
            jdbc.execute("set local statement_timeout = '5s'");
            var facts = EncounterPlanningFacts.read(jdbc, campaign, content, settings.difficulty());
            return jdbc.queryForObject("select coalesce(p.narrative_locale, w.source_locale), coalesce(p.locale_revision, 0), "
                    + "coalesce(p.glossary_revision, 0) from campaign c join adventure_workspace w on w.id = c.adventure_id "
                    + "left join presentation_campaign_settings p on p.campaign_id = c.id where c.id = ?",
                    (row, index) -> new Source(facts, SupportedLocale.fromTag(row.getString(1)), row.getLong(2),
                            row.getLong(3)), campaign);
        }));
    }

    /** Authorize the scope inside the caller's snapshot. */
    private Scope scope(UUID owner, UUID adventure, UUID campaign) {
        jdbc.execute("set local statement_timeout = '5s'");
        return jdbc.query("select c.state_revision, c.recovery_generation from campaign c join adventure_workspace w "
                + "on w.id = c.adventure_id where c.id = ? and c.adventure_id = ? and w.owner_id = ?",
                (row, index) -> new Scope(row.getLong(1), row.getLong(2)), campaign, adventure, owner)
                .stream().findFirst().orElseThrow(PlayPanels.ScopeUnavailable::new);
    }

    /**
     * The state of the newest job of this revision. A job whose lease or claim window ran out counts as failed: nothing moves
     * it on by itself, and a page must not wait for it.
     */
    private View standing(Scope scope, UUID campaign, CommandRuleCatalogs.Content content) {
        var newest = jdbc.query("select id, status, coalesce(status = 'QUEUED' and expires_at > clock_timestamp() "
                + "or status in ('LEASED', 'RUNNING', 'RESULT_RECEIVED', 'VALIDATING') "
                + "and lease_expires_at > clock_timestamp(), false) from ai_job where campaign_id = ? and kind = ? "
                + "and target = ? and campaign_generation = ? order by purpose desc limit 1",
                (row, index) -> new Newest(row.getObject(1, UUID.class), row.getString(2), row.getBoolean(3)), campaign, KIND,
                target(scope.revision()), scope.generation()).stream().findFirst();
        if (newest.isEmpty()) {
            return new View(scope.revision(), settings.enabled(), State.NONE, null, null);
        }
        State state = newest.get().live() ? State.PREPARING : State.FAILED;
        if ("COMPLETED".equals(newest.get().status())) {
            var plan = EncounterPlans.ofJob(jdbc, campaign, newest.get().id()).orElse(null);
            if (plan != null && plan.outcome() == EncounterPlans.Outcome.NONE) {
                state = State.NO_ENCOUNTER;
            } else if (plan != null) {
                var authored = EncounterOffers.offered(jdbc, campaign, content).stream()
                        .filter(template -> template.id().equals(plan.template())).findFirst();
                if (authored.isPresent()) {
                    return new View(scope.revision(), settings.enabled(), State.READY, plan.id(), plan.fight(authored.get()));
                }
            }
        }
        return new View(scope.revision(), settings.enabled(), state, null, null);
    }

    /** One preparation job of this contract. */
    private JobRequest job(String target, String purpose, String fingerprint) {
        return new JobRequest(KIND, target, purpose, JOB_CONTRACT, fingerprint,
                CanonicalJson.sha256(target + "|" + purpose), schemaHash, POLICY_HASH, settings.priority(), false,
                Duration.ZERO, settings.timeToLive(), settings.maxAttempts(), JOB_USAGE_ESTIMATE, JOB_USAGE_ESTIMATE);
    }

    /** @return the logical target of the preparation of one campaign revision */
    private static String target(long revision) {
        return "revision:" + revision;
    }

    /** @return whether someone requested cancellation of the leased job meanwhile */
    private boolean cancelRequested(PreparationJobService.Lease lease) {
        return "CANCEL_REQUESTED".equals(jdbc.queryForObject("select status from ai_job where id = ?", String.class,
                lease.jobId()));
    }

    /** Close the attempt with a failure code and report it. */
    private Processed failed(PreparationJobService.Lease lease, String code, boolean retryable) {
        jobs.fail(lease, code, retryable);
        return new Processed(lease.jobId(), Processed.Outcome.FAILED, code, null);
    }

    private static UUID named(String name) {
        return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
    }

    /** The campaign row a reading is bound to. */
    private record Scope(long revision, long generation) { }

    /** The claimed job's owner, adventure, target and contract version. */
    private record Job(UUID owner, UUID adventure, String target, String contract) { }

    /** The newest job of a revision and whether it can still end by itself. */
    private record Newest(UUID id, String status, boolean live) { }

    /** The state found by an ask, and the job to add when one is needed. */
    private record Ask(View view, JobRequest job) { }

    /** One reading of the campaign with the presentation tokens a planning snapshot is bound to. */
    private record Source(Optional<EncounterPlanningFacts.Facts> facts, SupportedLocale locale, long localeRevision,
            long glossaryRevision) { }

    /**
     * Result of {@link #processNext}.
     *
     * @param jobId processed job
     * @param outcome what happened
     * @param code fixed failure code, or null when a plan was stored
     * @param planId stored plan, or null
     */
    public record Processed(UUID jobId, Outcome outcome, String code, UUID planId) {
        /** Processing outcomes. */
        public enum Outcome {
            /** The plan is stored, with a fight or without one. */
            STORED,
            /** The job failed, or waits for another attempt, with the code. */
            FAILED,
            /** A cancellation request discarded the attempt. */
            CANCELLED,
            /** The lease was lost; nothing more was written. */
            LEASE_LOST
        }
    }
}
