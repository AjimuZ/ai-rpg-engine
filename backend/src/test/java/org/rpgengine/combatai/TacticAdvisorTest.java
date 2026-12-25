package org.rpgengine.combatai;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.combat.CombatTactics;
import org.rpgengine.combat.CombatTactics.Choice;
import org.rpgengine.combat.EncounterState;
import org.rpgengine.combat.TacticCandidates;
import org.rpgengine.combat.TacticStates;
import org.rpgengine.combat.TacticalIntent;
import org.rpgengine.inference.InferenceSlot;
import org.rpgengine.inference.RuntimeStatus;
import org.rpgengine.inference.TaskResult;
import org.rpgengine.inference.contract.ContractRunner;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.inference.scheduling.SchedulerFixtures;
import org.rpgengine.inference.session.ScopedSessions;
import org.rpgengine.presentation.SupportedLocale;

/**
 * The advisor of non-player activations (P12.3-B.2) over the real contract, runner and scheduler with a scripted runtime: a
 * legal choice is returned from the acting character's own knowledge and session, every failure becomes a fallback with its
 * public notice, and a runtime that failed once is left alone for the rest of the operation.
 */
class TacticAdvisorTest {
    private static final UUID ADVENTURE = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
    private static final UUID CAMPAIGN = UUID.fromString("00000000-0000-4000-8000-0000000000c1");
    private static final UUID OPERATION = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final CombatBindings.Bound BOUND = new CombatBindings.Bound(2, 7, "a".repeat(64), SupportedLocale.EN, 1, 3);
    private static final String UNAVAILABLE = "tactic-fallback.unavailable";
    /** Values the acting participant must never learn. */
    private static final List<String> SECRETS = List.of(TacticStates.HIDDEN, TacticStates.PLAYER_ATTACK,
            TacticStates.PLAYER_AMMUNITION, TacticStates.PLAYER_ACTOR.toString(), "sentinel-hook");

    private final CombatTaskPort port = new CombatTaskPort();
    private CombatAiSettings settings = CombatAiSettings.defaults().withTactics(true);
    private Optional<CombatBindings.Bound> bound = Optional.of(BOUND);
    private List<PublicFact> beliefs = List.of();
    private RuntimeException broken;
    private int bindingsRead;
    private long nanos;

    /** Construct a stateless fixture. */
    TacticAdvisorTest() {
    }

    /** Off, or with no runtime configured, an operation gets the fixed tactic itself and nothing is read or asked. */
    @Test
    void withoutAssistanceAnOperationUsesTheFixedTactic() {
        settings = CombatAiSettings.defaults();
        assertThat(advisor().open(ADVENTURE, CAMPAIGN, OPERATION)).isSameAs(CombatTactics.FIXED);
        settings = settings.withTactics(true);
        port.state(RuntimeStatus.State.DISABLED);
        assertThat(advisor().open(ADVENTURE, CAMPAIGN, OPERATION)).isSameAs(CombatTactics.FIXED);
        assertThat(port.seen).isEmpty();
        assertThat(bindingsRead).isZero();
    }

    /** The choice comes back as proposed; the request is bound to the committed revision and holds no secret of the fight. */
    @Test
    void aLegalChoiceComesFromTheActorsOwnKnowledge() {
        beliefs = List.of(new PublicFact("belief.1", "The bridge is watched."),
                new PublicFact("belief.2", "The " + TacticStates.HIDDEN + " waits in the fog."));
        port.then(view -> CombatTaskPort.chosen(view, "strike:sling", "player", null, "pressure-known-target"));
        assertThat(choose(open(), TacticStates.banditDecides())).isEqualTo(
                new Choice.Assisted("strike:sling", new TacticalIntent.Strike("sling", "player"), "pressure-known-target"));

        var seen = port.seen.getFirst();
        assertThat(port.seen).hasSize(1);
        assertThat(seen.actor()).isEqualTo("bandit");
        assertThat(seen.request().slot()).isEqualTo(InferenceSlot.LIGHT);
        assertThat(seen.request().timeout()).isLessThanOrEqualTo(Duration.ofSeconds(15));
        assertThat(seen.envelope().path("baseRevision").asLong()).isEqualTo(7);
        assertThat(seen.envelope().path("taskId").asString()).isEqualTo(TacticAdvisor.taskId(OPERATION, 0).toString());
        // The belief that names the hidden participant is left out instead of costing the whole choice.
        assertThat(seen.context().path("beliefs")).hasSize(1);
        assertThat(seen.context().path("beliefs").get(0).path("text").asString()).isEqualTo("The bridge is watched.");
        for (String secret : SECRETS) {
            assertThat(seen.request().instructions()).doesNotContain(secret);
        }
    }

    /** Two participants of one operation are two tasks in two sessions, and the binding is read once for both. */
    @Test
    void eachActivationIsATaskInItsOwnSession() {
        port.choose("guard", null, null).choose("end-activation", null, null);
        var tactics = open();
        assertThat(choose(tactics, TacticStates.banditDecides()))
                .isEqualTo(new Choice.Assisted("guard", new TacticalIntent.Guard(), null));
        assertThat(choose(tactics, TacticStates.scoutDecides()))
                .isEqualTo(new Choice.Assisted("end-activation", new TacticalIntent.EndActivation(), null));
        assertThat(port.seen).extracting(CombatTaskPort.Seen::actor).containsExactly("bandit", "scout");
        assertThat(port.seen).extracting(seen -> seen.request().sessionId()).doesNotHaveDuplicates();
        assertThat(port.seen).extracting(seen -> seen.envelope().path("taskId").asString()).containsExactly(
                TacticAdvisor.taskId(OPERATION, 0).toString(), TacticAdvisor.taskId(OPERATION, 1).toString());
        assertThat(bindingsRead).isEqualTo(1);
    }

    /** A task the runtime did not complete is one request, one notice and the end of the assistance for this operation. */
    @Test
    void aRuntimeThatFailedIsNotAskedAgain() {
        for (var status : List.of(TaskResult.Status.UNAVAILABLE, TaskResult.Status.REJECTED, TaskResult.Status.FAILED,
                TaskResult.Status.TIMED_OUT, TaskResult.Status.UNRESOLVED, TaskResult.Status.CANCELLED)) {
            port.seen.clear();
            port.ends(status, "fixture-code");
            String notice = status == TaskResult.Status.CANCELLED ? "tactic-fallback.interrupted" : UNAVAILABLE;
            var tactics = open();
            assertThat(choose(tactics, TacticStates.banditDecides())).as(status.name())
                    .isEqualTo(new Choice.FellBack(notice, "fixture-code"));
            assertThat(choose(tactics, TacticStates.scoutDecides())).as(status.name())
                    .isEqualTo(new Choice.FellBack(notice, "assistance-stopped"));
            assertThat(port.seen).as(status.name()).hasSize(1);
        }
    }

    /** An answer that stays unusable through its one repair costs that activation only; the next participant is asked. */
    @Test
    void anInvalidAnswerDoesNotEndTheAssistance() {
        port.choose("strike:sling", TacticStates.HIDDEN, null).choose("strike:sling", TacticStates.HIDDEN, null)
                .choose("guard", null, null);
        var tactics = open();
        assertThat(choose(tactics, TacticStates.banditDecides()))
                .isEqualTo(new Choice.FellBack("tactic-fallback.invalid", "target-not-permitted"));
        assertThat(port.seen).hasSize(2);
        assertThat(choose(tactics, TacticStates.scoutDecides()))
                .isEqualTo(new Choice.Assisted("guard", new TacticalIntent.Guard(), null));
    }

    /** A runtime that is not ready is not sent anything, and one that becomes ready again is used. */
    @Test
    void aRuntimeThatIsNotReadyIsNotAsked() {
        var tactics = open();
        for (var state : List.of(RuntimeStatus.State.UNAVAILABLE, RuntimeStatus.State.STOPPING, RuntimeStatus.State.STOPPED)) {
            port.state(state);
            assertThat(choose(tactics, TacticStates.banditDecides())).isEqualTo(
                    new Choice.FellBack(UNAVAILABLE, "runtime-" + state.name().toLowerCase(java.util.Locale.ROOT)));
        }
        assertThat(port.seen).isEmpty();
        assertThat(bindingsRead).isZero();
        port.state(RuntimeStatus.State.READY).choose("guard", null, null);
        assertThat(choose(tactics, TacticStates.banditDecides())).isInstanceOf(Choice.Assisted.class);
    }

    /** All the choices of an operation share one allowance: the last ones get what is left, then nothing is asked. */
    @Test
    void theOperationAllowanceIsShared() {
        port.choose("guard", null, null).choose("guard", null, null);
        var tactics = open();
        choose(tactics, TacticStates.banditDecides());
        nanos = Duration.ofSeconds(26).toNanos();
        choose(tactics, TacticStates.scoutDecides());
        assertThat(port.seen.getLast().request().timeout()).isLessThanOrEqualTo(Duration.ofSeconds(4));
        nanos = Duration.ofMillis(29_500).toNanos();
        assertThat(choose(tactics, TacticStates.banditDecides())).isEqualTo(new Choice.FellBack(UNAVAILABLE, "operation-budget"));
        nanos = Duration.ofSeconds(90).toNanos();
        assertThat(choose(tactics, TacticStates.banditDecides())).isEqualTo(new Choice.FellBack(UNAVAILABLE, "operation-budget"));
        assertThat(port.seen).hasSize(2);
    }

    /** A runtime that never answers is cancelled after the allowance and its margin, about three seconds here. */
    @Test
    void aSilentRuntimeIsCancelled() {
        settings = new CombatAiSettings(true, InferenceSlot.LIGHT, Duration.ofSeconds(1), Duration.ofSeconds(2), false,
                InferenceSlot.STANDARD, Duration.ofSeconds(30));
        port.hangs();
        var tactics = open();
        assertThat(choose(tactics, TacticStates.banditDecides())).isEqualTo(new Choice.FellBack(UNAVAILABLE, "timeout"));
        assertThat(port.cancelled).containsExactly(TacticAdvisor.taskId(OPERATION, 0));
        assertThat(choose(tactics, TacticStates.scoutDecides()))
                .isEqualTo(new Choice.FellBack(UNAVAILABLE, "assistance-stopped"));
    }

    /** An interrupted wait cancels the task and keeps the interruption for the caller. */
    @Test
    void anInterruptedWaitKeepsTheInterruption() {
        port.hangs();
        var tactics = open();
        Thread.currentThread().interrupt();
        Choice choice;
        boolean kept;
        try {
            choice = choose(tactics, TacticStates.banditDecides());
        } finally {
            kept = Thread.interrupted();
        }
        assertThat(choice).isEqualTo(new Choice.FellBack("tactic-fallback.interrupted", "interrupted"));
        assertThat(kept).isTrue();
        assertThat(port.cancelled).hasSize(1);
    }

    /** A campaign that cannot be bound, and a reader that fails, are fallbacks too: nothing reaches the scheduler as an error. */
    @Test
    void nothingIsThrownIntoTheFight() {
        bound = Optional.empty();
        assertThat(choose(open(), TacticStates.banditDecides())).isEqualTo(new Choice.FellBack(UNAVAILABLE, "binding-unavailable"));
        bound = Optional.of(BOUND);
        broken = new IllegalStateException("secret text");
        assertThat(choose(open(), TacticStates.banditDecides())).isEqualTo(new Choice.FellBack(UNAVAILABLE, "advisor-error"));
        assertThat(port.seen).isEmpty();
    }

    private TacticAdvisor advisor() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-25T12:00:00Z"), ZoneOffset.UTC);
        var runner = new ContractRunner(SchedulerFixtures.scheduler(new ScopedSessions(port, 8), port, clock), clock);
        return new TacticAdvisor(port, runner, (adventure, campaign) -> {
            bindingsRead++;
            return bound;
        }, (campaign, encounter, participant, locale) -> {
            if (broken != null) {
                throw broken;
            }
            return beliefs;
        }, settings, () -> nanos);
    }

    private CombatTactics open() {
        return advisor().open(ADVENTURE, CAMPAIGN, OPERATION);
    }

    private static Choice choose(CombatTactics tactics, EncounterState state) {
        return tactics.choose(state, TacticCandidates.menu(state));
    }
}
