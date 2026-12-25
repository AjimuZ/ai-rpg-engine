package org.rpgengine.combat;

import java.util.Objects;

/**
 * Who decides the activation of a non-player participant (P12.3-B). {@link CombatScheduler} asks once per activation, at the
 * participant's {@code AWAITING_ACTION}, and only when there is something to choose; the answer is a proposal the scheduler
 * checks again against the same menu. A choice therefore never widens what a participant may do, and a refused or missing one
 * leaves the activation to the scheduler's own fixed tactic.
 *
 * <p>An implementation may wait for a runtime, so the caller must hold no database transaction while the scheduler runs with
 * anything other than {@link #FIXED}. It never throws: whatever goes wrong is a {@link Choice.FellBack}.
 */
@FunctionalInterface
public interface CombatTactics {
    /** The scheduler's own tactic decides every activation: nothing is asked and nothing is recorded about it. */
    CombatTactics FIXED = (state, menu) -> new Choice.Fixed();

    /**
     * Decide one activation.
     *
     * @param state the fight as it stands inside the running operation, not yet committed
     * @param menu what the acting participant observes and may choose; it holds more than the end of the activation
     * @return the decision, never null
     */
    Choice choose(EncounterState state, TacticCandidates.Menu menu);

    /** The decision for one activation. */
    sealed interface Choice {
        /** The fixed tactic plays the activation, and the operation says nothing about it. */
        record Fixed() implements Choice {
        }

        /**
         * A choice from the menu.
         *
         * @param candidateId identity of the chosen candidate
         * @param intent the chosen action with its parameter
         * @param reasonCode optional diagnostic code, which authorizes nothing and never becomes public
         */
        record Assisted(String candidateId, TacticalIntent intent, String reasonCode) implements Choice {
            /** Require the candidate and the action. */
            public Assisted {
                Objects.requireNonNull(candidateId, "candidateId");
                Objects.requireNonNull(intent, "intent");
            }
        }

        /**
         * A choice was asked for and none can be used, so the fixed tactic plays the activation and the player is told once.
         *
         * @param notice public notice code of the cause
         * @param detail fixed diagnostic code, which never becomes public
         */
        record FellBack(String notice, String detail) implements Choice {
            /** Require both codes. */
            public FellBack {
                Objects.requireNonNull(notice, "notice");
                Objects.requireNonNull(detail, "detail");
            }
        }
    }
}
