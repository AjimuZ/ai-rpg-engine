package org.rpgengine.rules;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.rpgengine.rules.CheckRules.Difficulty;
import org.rpgengine.rules.CheckRules.Figures;
import org.rpgengine.rules.ContestRules.Approach;
import org.rpgengine.rules.ContestRules.Result;
import org.rpgengine.rules.ContestRules.Standing;
import org.rpgengine.rules.ContestRules.Step;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The arithmetic of a contest with a person (P22.12-B, ADR 0100). Pure. */
class ContestRulesTest {
    /** Construct the stateless fixture. */
    ContestRulesTest() { }

    /** An approach with this bonus against a demanding score of 12. */
    private static Approach demanding(int bonus, boolean offends) {
        return new Approach(new Figures(bonus, 0, 0, Difficulty.DEMANDING), offends);
    }

    /** A failure strains, a success brings one step, and one that beats the score by six or more brings two. */
    @Test
    void theDiceDecideAStep() {
        var from = new Standing(1, 1);
        assertEquals(new Step(0, 1, new Standing(1, 2)), ContestRules.tried(from, demanding(2, false), 4, 5));
        assertEquals(new Step(1, 0, new Standing(2, 1)), ContestRules.tried(from, demanding(2, false), 5, 5));
        assertEquals(new Step(1, 0, new Standing(2, 1)), ContestRules.tried(from, demanding(2, false), 7, 8));
        assertEquals(new Step(2, 0, new Standing(3, 1)), ContestRules.tried(from, demanding(2, false), 8, 8));
        assertEquals(new Step(1, 0, new Standing(2, 1)), ContestRules.known(from));
    }

    /** What offends strains also when it helps, and a failure that offends strains twice. The strain never passes its end. */
    @Test
    void anOffenceStrainsEitherWay() {
        assertEquals(new Step(1, 1, new Standing(1, 1)), ContestRules.tried(Standing.START, demanding(2, true), 5, 5));
        assertEquals(new Step(0, 2, new Standing(0, 2)), ContestRules.tried(Standing.START, demanding(2, true), 1, 1));
        assertEquals(new Step(0, 2, new Standing(0, 3)), ContestRules.tried(new Standing(0, 2), demanding(2, true), 1, 1));
    }

    /** The goal is looked at first: what reaches it wins and strains nobody, also when it offends. A decided contest has no step. */
    @Test
    void theGoalIsLookedAtFirst() {
        var last = new Standing(3, 2);
        assertEquals(new Step(1, 0, new Standing(4, 2)), ContestRules.tried(last, demanding(2, true), 5, 5));
        assertEquals(new Step(2, 0, new Standing(4, 2)), ContestRules.tried(last, demanding(2, false), 10, 10));
        assertEquals(List.of(Result.WON, Result.LOST, Result.OPEN, Result.WON), List.of(new Standing(4, 0).result(),
                new Standing(3, 3).result(), last.result(), new Standing(4, 3).result()));
        assertEquals(List.of("open", "won", "lost"), java.util.Arrays.stream(Result.values()).map(Result::token).toList());
        for (var decided : List.of(new Standing(4, 1), new Standing(0, 3))) {
            assertThrows(IllegalArgumentException.class, () -> ContestRules.known(decided));
            assertThrows(IllegalArgumentException.class, () -> ContestRules.tried(decided, demanding(2, false), 5, 5));
        }
        assertThrows(IllegalArgumentException.class, () -> new Standing(5, 0));
        assertThrows(IllegalArgumentException.class, () -> new Standing(0, -1));
    }

    /** The chance looks at every way the dice can fall, with the best choice at every step. The figures are those of ADR 0100. */
    @Test
    void theChanceIsWorkedOutToTheEnd() {
        assertEquals(List.of(31, 70, 93), List.of(0, 2, 4).stream().map(bonus -> chance(0, demanding(bonus, false))).toList());
        assertEquals(List.of(46, 80), List.of(0, 2).stream().map(bonus -> chance(1, demanding(bonus, false))).toList());
        assertEquals(List.of(3, 15, 38), List.of(0, 2, 4).stream().map(bonus -> chance(0, demanding(bonus, true))).toList());
        assertEquals(70, chance(0, demanding(0, false), demanding(2, false), demanding(0, true)), "a worse way changes nothing");
        assertEquals(64, ContestRules.percent(new Standing(3, 2), 0, List.of(demanding(2, false))), "one roll decides");
    }

    /** Only what is certain is called certain, and nothing to try never wins. */
    @Test
    void theEndsOfTheChanceAreExact() {
        var certain = new Approach(new Figures(6, 0, 0, Difficulty.ROUTINE), false);
        assertEquals(100, chance(0, certain));
        assertEquals(99, chance(0, new Approach(new Figures(6, 0, 0, Difficulty.ROUTINE), true)), "three offences can still lose it");
        assertEquals(100, chance(1, new Approach(new Figures(6, 0, 0, Difficulty.ROUTINE), true)), "what they want makes up for one");
        assertEquals(0, chance(0, new Approach(new Figures(3, 0, 0, Difficulty.EXCEPTIONAL), false)));
        assertEquals(1, chance(0, new Approach(new Figures(4, 0, 0, Difficulty.EXCEPTIONAL), false)), "a small chance is not none");
        assertEquals(0, chance(3));
        assertEquals(100, chance(4));
        assertEquals(100, ContestRules.percent(new Standing(4, 0), 0, List.of()));
        assertEquals(0, ContestRules.percent(new Standing(0, 3), 2, List.of(certain)));
    }

    /** The longest contest there is ends with the step that {@link ContestRules#MAX_STEPS} counts. */
    @Test
    void everyContestEnds() {
        var standing = Standing.START;
        int steps = 0;
        for (int pair = 0; standing.result() == Result.OPEN; pair++) {
            standing = (pair % 2 == 0 ? ContestRules.known(standing) : ContestRules.tried(standing, demanding(0, false), 1, 1)).after();
            steps++;
        }
        assertEquals(ContestRules.MAX_STEPS, steps);
    }

    private static int chance(int wants, Approach... approaches) {
        return ContestRules.percent(Standing.START, wants, List.of(approaches));
    }
}
