package org.rpgengine.combatai;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

import org.rpgengine.combat.CombatTactics;
import org.rpgengine.combat.CombatTacticsSource;
import org.rpgengine.combat.EncounterState;
import org.rpgengine.combat.TacticCandidates;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.RuntimeStatus;
import org.rpgengine.inference.TaskRequest;
import org.rpgengine.inference.contract.ContractRunner;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.inference.contract.TacticContext;
import org.rpgengine.inference.contract.TacticContract;
import org.rpgengine.inference.contract.TacticFallback;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.rules.CanonicalJson;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Asks a runtime for the choices of non-player participants (P12.3-B.2, docs/11 section 12), one task per activation and in the
 * acting character's own session.
 *
 * <p><b>It never stalls a fight.</b> Every way a choice can fail ends in {@link CombatTactics.Choice.FellBack}, and the scheduler
 * then plays its fixed tactic. One choice waits at most the decision allowance and all choices of an operation together at most
 * the operation allowance, plus {@link #WAIT_MARGIN}. A runtime that did not answer once is not asked again in the same
 * operation, so the player waits for a broken one at most once per command.
 *
 * <p><b>Off by default.</b> When it is off, or no runtime is configured, operations get {@link CombatTactics#FIXED}: nothing is
 * read, asked or recorded, and the player is told nothing.
 *
 * <p>The log names the operation, the activation's number, fixed codes and the duration, never a participant, a belief, a
 * request or an output.
 */
@Component
public class TacticAdvisor implements CombatTacticsSource {
    /** Wait beyond the task's budget for the port's own terminal result. */
    static final Duration WAIT_MARGIN = Duration.ofSeconds(2);
    /** Identity of the policy that decides what the acting participant's context holds. */
    static final String POLICY_HASH = CanonicalJson.sha256("combat-tactic-v1");
    private static final System.Logger LOG = System.getLogger(TacticAdvisor.class.getName());

    private final NarrationTaskPort port;
    private final ContractRunner runner;
    private final Bindings bindings;
    private final Beliefs beliefs;
    private final CombatAiSettings settings;
    private final LongSupplier nanos;
    private final TacticContract contract = new TacticContract();
    private final AtomicBoolean warned = new AtomicBoolean();

    /** Reader of a campaign's binding, {@link CombatBindings#read} in production. */
    @FunctionalInterface
    interface Bindings {
        Optional<CombatBindings.Bound> read(UUID adventure, UUID campaign);
    }

    /** Reader of a participant's own beliefs, {@link CharacterBeliefs#own} in production. */
    @FunctionalInterface
    interface Beliefs {
        List<PublicFact> own(UUID campaign, UUID encounter, String participant, SupportedLocale locale);
    }

    /**
     * Wire the advisor; an unusable setting fails startup.
     *
     * @param port runtime port, asked only for its readiness
     * @param scheduler fair scheduler every task goes through
     * @param bindings reader of the task binding
     * @param beliefs reader of a participant's own beliefs
     * @param environment settings source, {@code engine.combat.ai.*}
     */
    @Autowired
    public TacticAdvisor(NarrationTaskPort port, InferenceScheduler scheduler, CombatBindings bindings, CharacterBeliefs beliefs,
            Environment environment) {
        this(port, new ContractRunner(scheduler, Clock.systemUTC()), bindings::read, beliefs::own,
                CombatAiSettings.from(environment), System::nanoTime);
    }

    /** Explicit collaborators, for suites that put a scripted port behind a real scheduler. */
    TacticAdvisor(NarrationTaskPort port, ContractRunner runner, Bindings bindings, Beliefs beliefs, CombatAiSettings settings,
            LongSupplier nanos) {
        this.port = Objects.requireNonNull(port, "port");
        this.runner = Objects.requireNonNull(runner, "runner");
        this.bindings = Objects.requireNonNull(bindings, "bindings");
        this.beliefs = Objects.requireNonNull(beliefs, "beliefs");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.nanos = Objects.requireNonNull(nanos, "nanos");
    }

    /** @return the validated settings */
    public CombatAiSettings settings() {
        return settings;
    }

    /** {@inheritDoc} */
    @Override
    public CombatTactics open(UUID adventure, UUID campaign, UUID operation) {
        if (!settings.tactics()) {
            return CombatTactics.FIXED;
        }
        if (port.status().state() == RuntimeStatus.State.DISABLED) {
            if (warned.compareAndSet(false, true)) {
                LOG.log(System.Logger.Level.WARNING, "combat tactics are enabled and no runtime is configured; "
                        + "non-player participants use the fixed tactic");
            }
            return CombatTactics.FIXED;
        }
        return new Assistance(adventure, campaign, operation);
    }

    /** The choices of one operation, made one after the other by the thread that resolves it. */
    private final class Assistance implements CombatTactics {
        private final UUID adventure;
        private final UUID campaign;
        private final UUID operation;
        private final long opened = nanos.getAsLong();
        private int asked;
        // Notice of the failure that ended the assistance of this operation, or null while a runtime may still be asked.
        private String stopped;
        // Read at the first choice, because most operations never reach one; null until then.
        private Optional<CombatBindings.Bound> bound;

        Assistance(UUID adventure, UUID campaign, UUID operation) {
            this.adventure = Objects.requireNonNull(adventure, "adventure");
            this.campaign = Objects.requireNonNull(campaign, "campaign");
            this.operation = Objects.requireNonNull(operation, "operation");
        }

        @Override
        public Choice choose(EncounterState state, TacticCandidates.Menu menu) {
            int ordinal = asked++;
            long started = nanos.getAsLong();
            Choice choice;
            try {
                choice = decide(ordinal, state, menu);
            } catch (RuntimeException failure) {
                LOG.log(System.Logger.Level.WARNING, "tactic choice " + ordinal + " of operation " + operation + " failed: "
                        + failure.getClass().getName());
                choice = unavailable("advisor-error");
            }
            if (choice instanceof Choice.FellBack fell) {
                LOG.log(System.Logger.Level.INFO, "tactic choice " + ordinal + " of operation " + operation + " fell back: "
                        + fell.notice() + ", " + fell.detail() + ", " + TimeUnit.NANOSECONDS.toMillis(nanos.getAsLong() - started)
                        + " ms");
            }
            return choice;
        }

        private Choice decide(int ordinal, EncounterState state, TacticCandidates.Menu menu) {
            if (stopped != null) {
                return new Choice.FellBack(stopped, "assistance-stopped");
            }
            var runtime = port.status().state();
            if (runtime != RuntimeStatus.State.READY && runtime != RuntimeStatus.State.STARTING) {
                return unavailable("runtime-" + runtime.name().toLowerCase(java.util.Locale.ROOT));
            }
            Duration left = settings.tacticOperation().minusNanos(nanos.getAsLong() - opened);
            Duration budget = left.compareTo(settings.tacticDecision()) < 0 ? left : settings.tacticDecision();
            if (budget.compareTo(TaskRequest.MIN_TIMEOUT) < 0) {
                return unavailable("operation-budget");
            }
            if (bound == null) {
                bound = bindings.read(adventure, campaign);
            }
            if (bound.isEmpty()) {
                return unavailable("binding-unavailable");
            }
            var values = bound.get();
            var binding = values.bind(taskId(operation, ordinal), adventure, campaign, POLICY_HASH);
            var context = TacticContext.of(binding, state, menu,
                    beliefs.own(campaign, menu.encounterId(), menu.actorId(), values.locale()));
            var call = runner.start(contract, context, settings.tacticSlot(), budget);
            try {
                var outcome = call.outcome().toCompletableFuture().get(budget.plus(WAIT_MARGIN).toMillis(), TimeUnit.MILLISECONDS);
                return switch (TacticFallback.decide(outcome, menu)) {
                    case TacticFallback.Decision.Proposed proposed ->
                            new Choice.Assisted(proposed.candidateId(), proposed.intent(), proposed.reasonCode());
                    case TacticFallback.Decision.Fallback fallback -> {
                        // An invalid choice says nothing about the next one; a runtime that did not answer would be waited for again.
                        if (fallback.cause() != TacticFallback.Cause.TACTIC_INVALID) {
                            stopped = fallback.notice().code();
                        }
                        yield new Choice.FellBack(fallback.notice().code(), fallback.detail());
                    }
                };
            } catch (TimeoutException expired) {
                call.cancel();
                stopped = TacticFallback.Cause.PROVIDER_UNAVAILABLE.noticeCode();
                return new Choice.FellBack(stopped, "timeout");
            } catch (InterruptedException interrupted) {
                call.cancel();
                Thread.currentThread().interrupt();
                stopped = TacticFallback.Cause.INTERRUPTED.noticeCode();
                return new Choice.FellBack(stopped, "interrupted");
            } catch (ExecutionException impossible) {
                // The outcome stage never completes exceptionally.
                throw new IllegalStateException("a contract call failed outside its outcome", impossible);
            }
        }
    }

    private static CombatTactics.Choice unavailable(String detail) {
        return new CombatTactics.Choice.FellBack(TacticFallback.Cause.PROVIDER_UNAVAILABLE.noticeCode(), detail);
    }

    /** Identity of one choice: stable for the operation and its activation, so a repeated submission is recognized. */
    static UUID taskId(UUID operation, int ordinal) {
        return UUID.nameUUIDFromBytes(("tactic:" + operation + ":" + ordinal).getBytes(StandardCharsets.UTF_8));
    }
}
