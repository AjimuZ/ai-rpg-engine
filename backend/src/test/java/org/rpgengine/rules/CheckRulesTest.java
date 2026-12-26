package org.rpgengine.rules;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.rpgengine.rules.CheckRules.Difficulty;
import org.rpgengine.rules.CheckRules.Figures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The arithmetic of an attempt outside a fight (P22.12-A, ADR 0099). Pure. */
class CheckRulesTest {
    /** Construct the stateless fixture. */
    CheckRulesTest() { }

    /** The five difficulties are those of docs/10, and each is found by its authored spelling. */
    @Test
    void difficultiesHaveTheirScores() {
        assertEquals(List.of(8, 12, 16, 20, 24), Arrays.stream(Difficulty.values()).map(Difficulty::score).toList());
        for (var difficulty : Difficulty.values()) {
            assertEquals(difficulty, Difficulty.of(difficulty.token()));
        }
        assertThrows(IllegalArgumentException.class, () -> Difficulty.of("easy"));
    }

    /** The chance counts the hundred pairs of dice exactly. */
    @Test
    void theChanceIsExact() {
        assertEquals(45, new Figures(0, 0, 0, Difficulty.DEMANDING).percent());
        assertEquals(64, new Figures(2, 0, 0, Difficulty.DEMANDING).percent());
        assertEquals(79, new Figures(2, 2, 0, Difficulty.DEMANDING).percent());
        assertEquals(1, new Figures(2, 1, 1, Difficulty.EXCEPTIONAL).percent());
    }

    /** An attempt is certain when the lowest dice succeed and hopeless when the highest do not; between the two it is neither. */
    @Test
    void someAttemptsNeedNoDice() {
        var certain = new Figures(2, 2, 2, Difficulty.ROUTINE);
        assertTrue(certain.certain());
        assertEquals(100, certain.percent());
        var hopeless = new Figures(3, 0, 0, Difficulty.EXCEPTIONAL);
        assertTrue(hopeless.hopeless());
        assertEquals(0, hopeless.percent());
        var open = new Figures(2, 2, 1, Difficulty.ROUTINE);
        assertFalse(open.certain());
        assertFalse(open.hopeless());
        assertEquals(99, open.percent());
    }

    /** Everything that helps or hinders counts together for three at most, and reaching the difficulty is enough. */
    @Test
    void circumstancesAreCapped() {
        assertEquals(3, new Figures(0, 0, 7, Difficulty.ROUTINE).circumstances());
        assertEquals(-3, new Figures(0, 0, -4, Difficulty.ROUTINE).circumstances());
        var figures = new Figures(2, 1, -4, Difficulty.DEMANDING);
        assertEquals(0, figures.bonus());
        assertEquals(12, figures.total(5, 7));
        assertTrue(figures.succeeds(5, 7));
        assertFalse(figures.succeeds(5, 6));
    }
}
