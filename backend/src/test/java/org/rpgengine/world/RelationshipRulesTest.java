package org.rpgengine.world;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.rpgengine.world.RelationshipRules.Cause;
import org.rpgengine.world.RelationshipRules.Companion;
import org.rpgengine.world.RelationshipRules.Dimension;
import org.rpgengine.world.RelationshipRules.Trigger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Pure proof of how declared bond rules are read and of which way a bond leans (P22.6-C, ADR 0082). */
class RelationshipRulesTest {
    private static final RelationshipRules BOND = new RelationshipRules(
            Map.of("trust", new Dimension(-10, 20, 5), "resentment", new Dimension(0, 9, 0)),
            List.of(new Cause(Trigger.GIFT, "trust", 2), new Cause(Trigger.PROMISE_BROKEN, "trust", -4),
                    new Cause(Trigger.PROMISE_KEPT, "resentment", -1), new Cause(Trigger.PROMISE_BROKEN, "resentment", 3)), null);

    /** What the pack declares is read whole; a value left out is zero. */
    @Test
    void readsWhatThePackDeclares() {
        assertEquals(new RelationshipRules(Map.of("trust", new Dimension(-5, 5, 0)), List.of(new Cause(Trigger.SPOKEN_TO, "trust", 2)),
                new Companion("trust", 4)),
                RelationshipRules.of(Map.of("dimensions", List.of(Map.of("id", "trust", "min", -5, "max", 5)),
                        "causes", List.of(Map.of("on", "spoken-to", "dimension", "trust", "delta", 2)),
                        "companion", Map.of("dimension", "trust", "atLeast", 4))));
    }

    /** A third of the room between the start and the end is what makes a bond lean, in either direction. */
    @Test
    void leansFromAThirdOfTheRoom() {
        assertEquals(0, BOND.leaning(Map.of()));
        assertEquals(0, BOND.leaning(Map.of("trust", 9)));
        assertEquals(1, BOND.leaning(Map.of("trust", 10)));
        assertEquals(0, BOND.leaning(Map.of("trust", 1)));
        assertEquals(-1, BOND.leaning(Map.of("trust", 0)));
    }

    /** What good deeds lower is something bad, so more of it is worse; of two equal ones the worse decides. */
    @Test
    void aHarmfulDimensionCountsTheOtherWay() {
        assertEquals(0, BOND.leaning(Map.of("resentment", 2)));
        assertEquals(-1, BOND.leaning(Map.of("resentment", 3)));
        assertEquals(1, BOND.leaning(Map.of("resentment", 3, "trust", 15)));
        assertEquals(-1, BOND.leaning(Map.of("resentment", 3, "trust", 10)));
    }
}
