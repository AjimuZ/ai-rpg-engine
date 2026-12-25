package org.rpgengine.world;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.rpgengine.world.RelationshipRules.Cause;
import org.rpgengine.world.RelationshipRules.Companion;
import org.rpgengine.world.RelationshipRules.Dimension;
import org.rpgengine.world.RelationshipRules.Trigger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Pure proof of how declared bond rules are read, which way a bond leans (P22.6-C, ADR 0082), and how much a cause still counts
 * (P22.7-A, ADR 0083).
 */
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

    /**
     * An ending is named as the campaign knows it: the quest and the fight by their canonical ID, a deed by every ending of the closure
     * that shows it. Without an outcome or a verdict every one counts.
     */
    @Test
    void readsTheEndingsACauseNames() {
        String mercy = RelationshipRules.ending(Trigger.ENCOUNTER_ENDED, "harbor#ambush", "HOSTILE_SURRENDER");
        var rules = RelationshipRules.of(Map.of("dimensions", List.of(Map.of("id", "trust", "min", -9, "max", 9)), "causes", List.of(
                Map.of("on", "quest-ended", "quest", "ferry", "outcome", "done", "dimension", "trust", "delta", 1),
                Map.of("on", "quest-ended", "quest", "toll", "dimension", "trust", "delta", 2),
                Map.of("on", "encounter-ended", "encounter", "ambush", "verdict", "hostileSurrender", "dimension", "trust", "delta", 3),
                Map.of("on", "deed", "deed", "mercy", "dimension", "trust", "delta", 4, "limit", 8),
                Map.of("on", "deed", "deed", "cruelty", "dimension", "trust", "delta", -4))),
                id -> "harbor#" + id, Map.of("mercy", Set.of(mercy)));
        assertEquals(List.of(1), deltas(rules, Trigger.QUEST_ENDED, "harbor#ferry", "done"));
        assertEquals(List.of(), deltas(rules, Trigger.QUEST_ENDED, "harbor#ferry", "lost"));
        assertEquals(List.of(), deltas(rules, Trigger.QUEST_ENDED, "ferry", "done"));
        assertEquals(List.of(2), deltas(rules, Trigger.QUEST_ENDED, "harbor#toll", "lost"));
        assertEquals(List.of(3, 4), deltas(rules, Trigger.ENCOUNTER_ENDED, "harbor#ambush", "HOSTILE_SURRENDER"));
        assertEquals(List.of(), deltas(rules, Trigger.ENCOUNTER_ENDED, "harbor#ambush", "VICTORY"));
        assertEquals(8, rules.causes().get(3).limit());
        assertThrows(IllegalArgumentException.class, () -> new Cause(Trigger.DEED, "trust", 1));
    }

    /** What the end of something moves. */
    private static List<Integer> deltas(RelationshipRules rules, Trigger trigger, String id, String how) {
        return rules.causesOf(trigger, id, how).stream().map(Cause::delta).toList();
    }

    /** The first time on a day counts in full, then 60 and 30 percent, then nothing; a broken promise always counts in full. */
    @Test
    void repeatingACauseOnOneDayCountsLessAndLess() {
        var gift = new Cause(Trigger.GIFT, "trust", 5);
        assertEquals(List.of(5, 3, 2, 0, 0), java.util.stream.IntStream.range(0, 5).mapToObj(times ->
                RelationshipRules.share(gift, times, 0)).toList());
        assertEquals(-6, RelationshipRules.share(new Cause(Trigger.TRADE, "trust", -10), 1, 0));
        assertEquals(-4, RelationshipRules.share(new Cause(Trigger.PROMISE_BROKEN, "trust", -4), 7, 0));
    }

    /** A limit is the most one cause moves a value in all, whichever way it goes. */
    @Test
    void aLimitEndsWhatOneCauseCanDo() {
        var limited = new Cause(Trigger.DEED, "trust", -5, "cruelty", Set.of(), 8);
        assertEquals(-5, RelationshipRules.share(limited, 0, 3));
        assertEquals(-3, RelationshipRules.share(limited, 0, 5));
        assertEquals(0, RelationshipRules.share(limited, 0, 8));
        assertEquals(0, RelationshipRules.share(limited, 0, 9));
    }

    /** How an ending is meant is not known, so it says nothing about whether a dimension measures something bad. */
    @Test
    void anEndingDoesNotMakeADimensionHarmful() {
        var rules = new RelationshipRules(Map.of("trust", new Dimension(-10, 10, 0)), List.of(new Cause(Trigger.GIFT, "trust", 1),
                new Cause(Trigger.DEED, "trust", -10, "cruelty", Set.of(), 0)), null);
        assertEquals(-1, rules.leaning(Map.of("trust", -10)));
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
