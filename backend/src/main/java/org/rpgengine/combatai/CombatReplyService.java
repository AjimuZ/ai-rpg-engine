package org.rpgengine.combatai;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;

import org.rpgengine.combat.CombatReplyQueue;
import org.rpgengine.combat.EncounterState;
import org.rpgengine.combat.EncounterWriter;
import org.rpgengine.combat.TacticalIntent;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.RuntimeStatus;
import org.rpgengine.inference.TaskResult;
import org.rpgengine.inference.contract.CombatReplyContext;
import org.rpgengine.inference.contract.CombatReplyContract;
import org.rpgengine.inference.contract.CombatReplyFallback;
import org.rpgengine.inference.contract.CombatReplyFallback.Cause;
import org.rpgengine.inference.contract.CombatReplyProposal;
import org.rpgengine.inference.contract.ContractCall;
import org.rpgengine.inference.contract.ContractOutcome;
import org.rpgengine.inference.contract.ContractRunner;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.inference.contract.TaskBinding;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.rpgengine.memory.ContextAssembler;
import org.rpgengine.narration.EventStatements;
import org.rpgengine.rules.CanonicalJson;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Lets the participant the player spoke to answer in a runtime's words (P12.4-C.1, docs/11 section 7.1, docs/adr/0069): queue
 * one reply after the commit, ask for it in the background and store the validated lines.
 *
 * <p><b>It never touches the fight.</b> A reply is a row of {@code combat_reply}, which no rule, event, receipt, memory or
 * narration reads. The player's next command neither waits for it nor needs it. Every way it can fail ends in silence, and the
 * sentences of the committed events have already answered the player.
 *
 * <p><b>It never speaks over a newer state.</b> A reply is shown only while the campaign is at the revision it answers, in the
 * same recovery generation and presentation settings. One statement compares them and stores the lines, so it needs no lock that
 * a command would wait for. The next committed step of the fight also cancels the call that is running, which frees the runtime.
 *
 * <p><b>What the speaker is given.</b> Its own standing and what it can see ({@link CombatReplyContext}), the player's words or
 * the public outcome of the declared action, and only beliefs the player holds as well ({@link CharacterBeliefs#shared}). What
 * the player must not learn guards the request and the reply.
 *
 * <p><b>Off by default.</b> When it is off, or no runtime is configured, nothing is queued. One reply is asked for at a time.
 * The log names the operation, fixed codes and exception classes, never a participant, a request or a line.
 */
@Component
public class CombatReplyService implements CombatReplyQueue {
    /** Wait beyond the task's budget for the port's own terminal result. */
    static final Duration WAIT_MARGIN = Duration.ofSeconds(2);
    /** Identity of the policy that decides what the speaker's context holds. */
    static final String POLICY_HASH = CanonicalJson.sha256("combat-reply-v1");
    private static final System.Logger LOG = System.getLogger(CombatReplyService.class.getName());
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String STALE = "stale-revision";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate reads;
    private final NarrationTaskPort port;
    private final ContractRunner runner;
    private final CombatBindings bindings;
    private final CharacterBeliefs beliefs;
    private final ContextAssembler context;
    private final CombatAiSettings settings;
    private final CombatReplyContract contract = new CombatReplyContract();
    private final UUID instance = UUID.randomUUID();
    private final Semaphore queued = new Semaphore(0);
    // One reply at a time: the runtime has one turn, and only then is a RUNNING row of this instance known to be abandoned.
    private final ReentrantLock turn = new ReentrantLock();
    private volatile Attempt current;

    /**
     * Wire the service; an unusable setting fails startup.
     *
     * @param jdbc local persistence
     * @param manager transaction manager of the readings
     * @param port runtime port, asked only for its readiness
     * @param scheduler fair scheduler every task goes through
     * @param bindings reader of the task binding
     * @param beliefs reader of what a participant may voice
     * @param context reader of the phrases the player must not be shown
     * @param environment settings source, {@code engine.combat.ai.*}
     */
    @Autowired
    public CombatReplyService(JdbcTemplate jdbc, PlatformTransactionManager manager, NarrationTaskPort port,
            InferenceScheduler scheduler, CombatBindings bindings, CharacterBeliefs beliefs, ContextAssembler context,
            Environment environment) {
        this(jdbc, manager, port, new ContractRunner(scheduler, Clock.systemUTC()), bindings, beliefs, context,
                CombatAiSettings.from(environment));
    }

    /** Explicit runner and settings, for suites that put a scripted port behind a real scheduler. */
    CombatReplyService(JdbcTemplate jdbc, PlatformTransactionManager manager, NarrationTaskPort port, ContractRunner runner,
            CombatBindings bindings, CharacterBeliefs beliefs, ContextAssembler context, CombatAiSettings settings) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.port = Objects.requireNonNull(port, "port");
        this.runner = Objects.requireNonNull(runner, "runner");
        this.bindings = Objects.requireNonNull(bindings, "bindings");
        this.beliefs = Objects.requireNonNull(beliefs, "beliefs");
        this.context = Objects.requireNonNull(context, "context");
        this.settings = Objects.requireNonNull(settings, "settings");
        reads = new TransactionTemplate(Objects.requireNonNull(manager, "manager"));
        reads.setReadOnly(true);
        reads.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        reads.setTimeout(15);
    }

    /** @return the validated settings */
    public CombatAiSettings settings() {
        return settings;
    }

    /**
     * End the reply this step makes late, and queue one when the step addressed somebody: a speech, or a declared action with a
     * target. Announcing the same operation twice queues one reply.
     */
    @Override
    public void committed(UUID adventure, UUID campaign, UUID operation, long revision, TacticalIntent intent) {
        Attempt running = current;
        if (running != null && running.campaign.equals(campaign)) {
            running.abandon();
        }
        String participant = switch (intent) {
            case TacticalIntent.Speech speech -> speech.recipient();
            case TacticalIntent.Interact interact -> interact.target();
            default -> null;
        };
        if (participant == null || !settings.replies() || port.status().state() == RuntimeStatus.State.DISABLED) {
            return;
        }
        var fight = EncounterWriter.active(jdbc, campaign);
        if (fight.isPresent() && jdbc.update("insert into combat_reply (operation_id, adventure_id, campaign_id, "
                + "campaign_generation, committed_revision, encounter_id, participant_id, after_sequence, status, created_at) "
                + "select ?, c.adventure_id, c.id, c.recovery_generation, ?, ?, ?, (select max(e.sequence) from campaign_event e "
                + "where e.campaign_id = c.id and e.operation_id = ?), 'QUEUED', clock_timestamp() from campaign c "
                + "where c.id = ? and c.adventure_id = ? on conflict (operation_id) do nothing",
                operation, revision, fight.get().id(), participant, operation, campaign, adventure) == 1) {
            queued.release();
        }
    }

    /**
     * Wait until a reply is queued in this process or the time has passed.
     *
     * @param most longest wait
     * @throws InterruptedException when the waiting thread is interrupted
     */
    void awaitQueued(Duration most) throws InterruptedException {
        if (queued.tryAcquire(most.toMillis(), TimeUnit.MILLISECONDS)) {
            queued.drainPermits();
        }
    }

    /**
     * Ask for the oldest queued reply and end its row. Blocks for at most the reply budget plus {@link #WAIT_MARGIN}; call it
     * outside any transaction. An interrupted thread ends the row and keeps its interrupt status.
     *
     * @return false when nothing is queued
     * @throws DataAccessException for storage failures; a claimed row that could not be ended is ended by the next call
     */
    public boolean runNext() {
        turn.lock();
        try {
            jdbc.update("update combat_reply set status = 'SILENT', cause = 'INTERRUPTED', detail = 'storage-failed', "
                    + "settled_at = clock_timestamp() where status = 'RUNNING' and runner_id = ?", instance);
            var claimed = jdbc.query("update combat_reply set status = 'RUNNING', runner_id = ?, started_at = clock_timestamp() "
                    + "where operation_id = (select operation_id from combat_reply where status = 'QUEUED' "
                    + "order by created_at, operation_id limit 1 for update skip locked) returning operation_id, adventure_id, "
                    + "campaign_id, campaign_generation, committed_revision, encounter_id, participant_id",
                    (row, index) -> new Claim(row.getObject(1, UUID.class), row.getObject(2, UUID.class),
                            row.getObject(3, UUID.class), row.getLong(4), row.getLong(5), row.getObject(6, UUID.class),
                            row.getString(7)), instance);
            if (claimed.isEmpty()) {
                return false;
            }
            var attempt = new Attempt(claimed.getFirst().campaign());
            current = attempt;
            try {
                answer(claimed.getFirst(), attempt);
            } finally {
                current = null;
            }
            return true;
        } finally {
            turn.unlock();
        }
    }

    /** Read, ask and end one claimed row. */
    private void answer(Claim claim, Attempt attempt) {
        try {
            var runtime = port.status().state();
            if (runtime != RuntimeStatus.State.READY && runtime != RuntimeStatus.State.STARTING) {
                silent(claim, Cause.PROVIDER_UNAVAILABLE, "runtime-" + runtime.name().toLowerCase(Locale.ROOT));
                return;
            }
            switch (Objects.requireNonNull(reads.execute(status -> read(claim)))) {
                case Reading.Refused refused -> silent(claim, refused.cause(), refused.detail());
                case Reading.Scene scene -> speak(claim, attempt, scene);
            }
        } catch (DataAccessException storage) {
            throw storage;
        } catch (RuntimeException failure) {
            // A context that cannot be built or a store that refuses to read: nobody answers, and the fight goes on.
            LOG.log(System.Logger.Level.WARNING, "combat reply of operation " + claim.operation() + " failed: "
                    + failure.getClass().getName());
            silent(claim, Cause.REPLY_INVALID, "reply-error");
        }
    }

    /** Read the fight and the operation's public events in the caller's snapshot. */
    private Reading read(Claim claim) {
        var bound = bindings.read(claim.adventure(), claim.campaign());
        if (bound.isEmpty()) {
            return new Reading.Refused(Cause.REPLY_INVALID, "binding-unavailable");
        }
        if (bound.get().generation() != claim.generation() || bound.get().revision() != claim.revision()) {
            return new Reading.Refused(Cause.STALE, STALE);
        }
        var fight = EncounterWriter.state(jdbc, claim.campaign()).filter(state -> state.id().equals(claim.encounter()));
        if (fight.isEmpty()) {
            return new Reading.Refused(Cause.STALE, "fight-over");
        }
        EncounterState state = fight.get();
        if (!CombatReplyContext.canReply(state, claim.participant())) {
            return new Reading.Refused(Cause.REPLY_INVALID, "speaker-cannot-reply");
        }
        var events = jdbc.query("select sequence, event_type, event_version, payload::text from campaign_event "
                + "where campaign_id = ? and operation_id = ? and visibility = 'PUBLIC' and event_type in ('COMBAT_SPEECH', "
                + "'INTERACTION_ATTEMPTED', 'SOCIAL_CHECK_RESOLVED', 'NEGOTIATION_RESPONDED') order by sequence",
                (row, index) -> new Event(row.getLong(1), row.getString(2), row.getInt(3), JSON.readTree(row.getString(4))),
                claim.campaign(), claim.operation());
        var actors = new HashSet<UUID>();
        events.forEach(event -> actors.addAll(EventStatements.referencedActors(event.payload())));
        UUID self = state.participant(claim.participant()).actorId();
        if (self != null) {
            actors.add(self);
        }
        var names = new HashMap<UUID, String>();
        jdbc.query("select id, display_name from actor where campaign_id = ? and id = any(?)", row -> {
            names.put(row.getObject(1, UUID.class), row.getString(2));
        }, claim.campaign(), actors.toArray(new UUID[0]));
        PublicFact heard = null;
        var outcome = new ArrayList<PublicFact>();
        for (Event event : events) {
            if (!claim.participant().equals(event.addressed())) {
                continue;
            }
            String id = "event." + event.sequence();
            if (event.type().equals("COMBAT_SPEECH")) {
                heard = new PublicFact(id, event.payload().path("text").asString());
            } else {
                EventStatements.state(bound.get().locale(), event.type(), event.version(), event.payload(), names)
                        .ifPresent(text -> outcome.add(new PublicFact(id, text)));
            }
        }
        if (heard == null && outcome.isEmpty()) {
            return new Reading.Refused(Cause.REPLY_INVALID, "nothing-to-answer");
        }
        // The name the committed events already use. The NPC a template portrays is not shown in a fight (docs/adr/0042), so a
        // participant without an actor of its own keeps its roster ID.
        String name = self == null ? claim.participant() : names.getOrDefault(self, claim.participant());
        return new Reading.Scene(bound.get(), state, name, heard,
                outcome.size() > CombatReplyContext.MAX_OUTCOME ? outcome.subList(0, CombatReplyContext.MAX_OUTCOME) : outcome);
    }

    /** Ask for the reply and end the row with it. */
    private void speak(Claim claim, Attempt attempt, Reading.Scene scene) {
        TaskBinding binding = scene.bound().bind(UUID.nameUUIDFromBytes(("combat-reply:" + claim.operation())
                .getBytes(StandardCharsets.UTF_8)), claim.adventure(), claim.campaign(), POLICY_HASH);
        // Both readers open a snapshot of their own. A commit in between is caught when the reply is stored.
        UUID player = scene.state().player().actorId();
        var known = beliefs.shared(claim.campaign(), claim.encounter(), claim.participant(), player, binding.outputLocale());
        var secrets = context.withheldPhrases(claim.campaign(), player);
        var call = runner.start(contract, CombatReplyContext.of(binding, scene.state(), claim.participant(), scene.name(),
                scene.heard(), scene.outcome(), known, List.of(), secrets), settings.replySlot(), settings.replyBudget());
        attempt.attach(call);
        var outcome = call.outcome().toCompletableFuture();
        try {
            // A cancelled turn can take a while to end; nothing here waits for that once the player has moved on.
            CompletableFuture.anyOf(outcome, attempt.abandoned).get(settings.replyBudget().plus(WAIT_MARGIN).toMillis(),
                    TimeUnit.MILLISECONDS);
        } catch (TimeoutException expired) {
            call.cancel();
            silent(claim, Cause.PROVIDER_UNAVAILABLE, "timeout");
            return;
        } catch (InterruptedException stopping) {
            call.cancel();
            silent(claim, Cause.INTERRUPTED, "stopping");
            // Restored only now, because a connection pool refuses an interrupted thread.
            Thread.currentThread().interrupt();
            return;
        } catch (ExecutionException impossible) {
            // The outcome stage never completes exceptionally.
            throw new IllegalStateException("a contract call failed outside its outcome", impossible);
        }
        if (attempt.abandoned.isDone()) {
            silent(claim, Cause.STALE, STALE);
            return;
        }
        // The campaign's revision of now is compared by the statement that stores the reply.
        switch (CombatReplyFallback.decide(outcome.join(), claim.revision())) {
            case CombatReplyFallback.Decision.Shown shown -> {
                if (!show(claim, binding, scene.name(), shown.reply(), provenance(outcome.join()))) {
                    silent(claim, Cause.STALE, STALE);
                }
            }
            case CombatReplyFallback.Decision.Silent silent -> silent(claim, silent.cause(), silent.detail());
        }
    }

    /** @return the runtime and settings of the accepted attempt, or null when the port reported none */
    private static TaskResult.Provenance provenance(ContractOutcome<CombatReplyProposal> outcome) {
        return outcome instanceof ContractOutcome.Accepted<CombatReplyProposal> accepted
                ? accepted.attempts().getLast().provenance() : null;
    }

    /**
     * Store the lines while everything the reply was made for is unchanged.
     *
     * @return false when the campaign moved on, was restored or changed its presentation, or the row is no longer this one's
     */
    private boolean show(Claim claim, TaskBinding binding, String name, CombatReplyProposal.Replied reply,
            TaskResult.Provenance provenance) {
        return jdbc.update("update combat_reply r set status = 'SHOWN', locale = ?, speaker_name = ?, speech = ?, narration = ?, "
                + "template_hash = ?, runtime = ?, model = ?, effort = ?, settled_at = clock_timestamp() "
                + "from campaign c join presentation_campaign_settings s on s.campaign_id = c.id "
                + "where r.operation_id = ? and r.status = 'RUNNING' and r.runner_id = ? and c.id = r.campaign_id "
                + "and c.recovery_generation = r.campaign_generation and c.state_revision = r.committed_revision "
                + "and s.narrative_locale = ? and s.locale_revision = ? and s.glossary_revision = ?",
                binding.outputLocale().tag(), name, reply.speech(), reply.narration(), contract.templateHash(),
                provenance == null ? null : provenance.runtime(), provenance == null ? null : provenance.model(),
                provenance == null ? null : provenance.effort(), claim.operation(), instance, binding.outputLocale().tag(),
                binding.localeRevision(), binding.glossaryRevision()) == 1;
    }

    /** End the claimed row without a line; a row already ended is left alone. */
    private void silent(Claim claim, Cause cause, String detail) {
        jdbc.update("update combat_reply set status = 'SILENT', cause = ?, detail = ?, settled_at = clock_timestamp() "
                + "where operation_id = ? and status = 'RUNNING' and runner_id = ?", cause.name(), detail, claim.operation(),
                instance);
        LOG.log(System.Logger.Level.INFO, "no combat reply for operation " + claim.operation() + ": " + cause + ", " + detail);
    }

    /** End what the previous process left once the application is ready; a failure is logged, never fatal. */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverAtStartup() {
        try {
            int ended = recover();
            if (ended > 0) {
                LOG.log(System.Logger.Level.INFO, "combat replies ended by the restart: " + ended);
            }
        } catch (DataAccessException failure) {
            LOG.log(System.Logger.Level.WARNING, "combat reply recovery failed: " + failure.getClass().getName());
        }
    }

    /**
     * End every reply another process had sent, because sending it again could pay twice for one answer. A queued reply was
     * never sent: it stays queued, and ends as stale when the campaign has moved on. With replies switched off it ends here.
     *
     * @return rows ended
     * @throws DataAccessException for storage failures
     */
    public int recover() {
        int ended = jdbc.update("update combat_reply set status = 'SILENT', cause = 'INTERRUPTED', detail = 'restarted', "
                + "settled_at = clock_timestamp() where status = 'RUNNING' and runner_id <> ?", instance);
        return settings.replies() ? ended : ended + jdbc.update("update combat_reply set status = 'SILENT', "
                + "cause = 'INTERRUPTED', detail = 'switched-off', settled_at = clock_timestamp() where status = 'QUEUED'");
    }

    /** One claimed row. */
    private record Claim(UUID operation, UUID adventure, UUID campaign, long generation, long revision, UUID encounter,
            String participant) { }

    /** One public event of the operation. */
    private record Event(long sequence, String type, int version, JsonNode payload) {
        /** @return the participant the event addresses, or whose answer it is */
        String addressed() {
            return payload.path(switch (type) {
                case "COMBAT_SPEECH" -> "recipientId";
                case "NEGOTIATION_RESPONDED" -> "participantId";
                default -> "targetId";
            }).asString("");
        }
    }

    /** What one snapshot says about a claimed row. */
    private sealed interface Reading {
        /** Nobody answers. */
        record Refused(Cause cause, String detail) implements Reading { }

        /** The fight at the revision of the row and what the speaker answers. */
        record Scene(CombatBindings.Bound bound, EncounterState state, String name, PublicFact heard, List<PublicFact> outcome)
                implements Reading { }
    }

    /** The reply being asked for, so that the next step of the same fight can end it at any moment. */
    private static final class Attempt {
        private final UUID campaign;
        private final CompletableFuture<Void> abandoned = new CompletableFuture<>();
        private ContractCall<?> call;

        Attempt(UUID campaign) {
            this.campaign = campaign;
        }

        synchronized void attach(ContractCall<?> started) {
            call = started;
            if (abandoned.isDone()) {
                call.cancel();
            }
        }

        synchronized void abandon() {
            abandoned.complete(null);
            if (call != null) {
                call.cancel();
            }
        }
    }
}
