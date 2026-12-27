package org.rpgengine.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.rpgengine.rules.TierBody.Statistic;

/** The body behind each threat tier, its growth and the comparison an author is warned by (P22.16-C, ADR 0110). */
class TierBodyTest {
    private static final TierBody STANDARD = TierBody.of("standard", 1);

    /** Construct a stateless fixture. */
    TierBodyTest() {
    }

    /** The first level and the table of docs/12 section 4. */
    @Test
    void theBodiesGrowWithTheLevel() {
        assertEquals(new TierBody(9, 12, 0, 1, 9), TierBody.of("minor", 1));
        assertEquals(new TierBody(14, 12, 1, 2, 11), STANDARD);
        assertEquals(new TierBody(21, 13, 1, 3, 11), TierBody.of("elite", 1));
        assertEquals(new TierBody(28, 13, 1, 3, 13), TierBody.of("anchor", 1));
        assertEquals(new TierBody(18, 14, 1, 3, 13), TierBody.of("standard", 4));
        assertEquals(new TierBody(44, 18, 1, 6, 19), TierBody.of("elite", 12));
        assertEquals(new TierBody(48, 19, 1, 6, 19), TierBody.of("elite", 14));
        assertEquals(new TierBody(81, 19, 1, 7, 23), TierBody.of("anchor", TierBody.LEVEL_MAX));
    }

    /** No level is weaker than the one before, and no tier weaker than the one below it. */
    @Test
    void nothingShrinks() {
        for (int level = 1; level <= TierBody.LEVEL_MAX; level++) {
            for (int tier = 0; tier < TierBody.TIERS.size(); tier++) {
                var body = TierBody.of(TierBody.TIERS.get(tier), level);
                if (level > 1) {
                    assertTrue(covers(body, TierBody.of(TierBody.TIERS.get(tier), level - 1)), body.toString());
                }
                if (tier > 0) {
                    var below = TierBody.of(TierBody.TIERS.get(tier - 1), level);
                    assertTrue(covers(body, below), body.toString());
                    assertEquals(1, body.lean(below), body + " is no harder than " + below);
                }
            }
        }
    }

    /** Only declared tiers and levels have a body. */
    @Test
    void refusesWhatHasNoBody() {
        assertThrows(IllegalArgumentException.class, () -> TierBody.of("boss", 1));
        assertThrows(IllegalArgumentException.class, () -> TierBody.of("minor", 0));
        assertThrows(IllegalArgumentException.class, () -> TierBody.of("minor", TierBody.LEVEL_MAX + 1));
    }

    /** A tier fits itself, and one step to either side still does; a second one no longer. */
    @Test
    void oneStepMoreOrLessStillFits() {
        assertFits(0, STANDARD);
        // The raider of the first sample does one point less damage.
        assertFits(0, new TierBody(14, 12, 1, 2, 9));
        assertFits(0, new TierBody(14, 12, 1, 2, 13));
        assertFits(1, new TierBody(14, 13, 1, 2, 13));
        assertFits(-1, new TierBody(14, 12, 0, 1, 11));
        // A quarter of 14 is three and a half: three points of Health are less than a step, four are more.
        assertFits(0, new TierBody(17, 12, 1, 2, 11));
        assertFits(1, new TierBody(18, 12, 1, 2, 11));
        assertFits(0, new TierBody(11, 12, 1, 2, 11));
        assertFits(-1, new TierBody(10, 12, 1, 2, 11));
    }

    /** What is weak on one side can be strong on another, but no statistic leaves its tier by more than two steps. */
    @Test
    void aWeakSideMakesUpForAStrongOne() {
        assertFits(0, new TierBody(7, 12, 1, 2, 15));
        assertFits(0, new TierBody(21, 10, 1, 2, 11));
        var glass = new TierBody(6, 12, 1, 2, 17);
        assertEquals(0, glass.lean(STANDARD));
        assertEquals(List.of(Statistic.HEALTH, Statistic.DAMAGE), glass.strays(STANDARD));
        var wall = new TierBody(20, 40, 0, 0, 0);
        assertEquals(1, wall.lean(STANDARD));
        assertEquals(List.of(Statistic.GUARD, Statistic.DAMAGE), wall.strays(STANDARD));
    }

    /** An author reads half points of average damage as they are. */
    @Test
    void showsHalfPoints() {
        assertEquals("5.5", STANDARD.shown(Statistic.DAMAGE));
        assertEquals("6", new TierBody(14, 12, 1, 2, 12).shown(Statistic.DAMAGE));
        assertEquals("14", STANDARD.shown(Statistic.HEALTH));
        assertEquals("2", STANDARD.shown(Statistic.ATTACK));
    }

    /** No statistic strays, and all together lean the given way. */
    private static void assertFits(int lean, TierBody body) {
        assertEquals(List.of(), body.strays(STANDARD), body.toString());
        assertEquals(lean, body.lean(STANDARD), body.toString());
    }

    private static boolean covers(TierBody body, TierBody other) {
        return body.health() >= other.health() && body.guard() >= other.guard() && body.armor() >= other.armor()
                && body.attack() >= other.attack() && body.twiceDamage() >= other.twiceDamage();
    }
}
