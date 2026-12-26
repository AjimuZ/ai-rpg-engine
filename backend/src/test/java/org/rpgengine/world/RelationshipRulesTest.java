package org.rpgengine.world;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.rpgengine.world.RelationshipRules.Cause;
import org.rpgengine.world.RelationshipRules.Companion;
import org.rpgengine.world.RelationshipRules.Dimension;
import org.rpgengine.world.RelationshipRules.Stage;
import org.rpgengine.world.RelationshipRules.Stages;
import org.rpgengine.world.RelationshipRules.Taste;
import org.rpgengine.world.RelationshipRules.Trigger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure proof of how declared bond rules are read, which way a bond leans (P22.6-C, ADR 0082), and how much a cause still counts
 * (P22.7-A, ADR 0083), when a stage of a bond can begin, and what a gift is worth (P22.7-B, ADR 0084).
 */
class RelationshipRulesTest {
    private static final RelationshipRules BOND = new RelationshipRules(
            Map.of("trust", new Dimension(-10, 20, 5), "resentment", new Dimension(0, 9, 0)),
            List.of(new Cause(Trigger.GIFT, "trust", 2), new Cause(Trigger.PROMISE_BROKEN, "trust", -4),
                    new Cause(Trigger.PROMISE_KEPT, "resentment", -1), new Cause(Trigger.PROMISE_BROKEN, "resentment", 3)), null);
    /** One world day, in seconds. */
    private static final long DAY = 86_400;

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
     * that shows it, and a contest by the person's own name for it. Without an outcome, a verdict or a result every one counts.
     */
    @Test
    void readsTheEndingsACauseNames() {
        String mercy = RelationshipRules.ending(Trigger.ENCOUNTER_ENDED, "harbor#ambush", "HOSTILE_SURRENDER");
        var rules = RelationshipRules.of(Map.of("dimensions", List.of(Map.of("id", "trust", "min", -9, "max", 9)), "causes", List.of(
                Map.of("on", "quest-ended", "quest", "ferry", "outcome", "done", "dimension", "trust", "delta", 1),
                Map.of("on", "quest-ended", "quest", "toll", "dimension", "trust", "delta", 2),
                Map.of("on", "encounter-ended", "encounter", "ambush", "verdict", "hostileSurrender", "dimension", "trust", "delta", 3),
                Map.of("on", "deed", "deed", "mercy", "dimension", "trust", "delta", 4, "limit", 8),
                Map.of("on", "deed", "deed", "cruelty", "dimension", "trust", "delta", -4),
                Map.of("on", "moment-chosen", "moment", "gate", "choice", "light", "dimension", "trust", "delta", 5),
                Map.of("on", "moment-chosen", "moment", "gate", "dimension", "trust", "delta", -1),
                Map.of("on", "contest-ended", "contest", "key", "result", "won", "dimension", "trust", "delta", 6),
                Map.of("on", "contest-ended", "contest", "key", "dimension", "trust", "delta", -2))),
                id -> "harbor#" + id, Map.of("mercy", Set.of(mercy)), Map.of());
        assertEquals(List.of(1), deltas(rules, Trigger.QUEST_ENDED, "harbor#ferry", "done"));
        assertEquals(List.of(), deltas(rules, Trigger.QUEST_ENDED, "harbor#ferry", "lost"));
        assertEquals(List.of(), deltas(rules, Trigger.QUEST_ENDED, "ferry", "done"));
        assertEquals(List.of(2), deltas(rules, Trigger.QUEST_ENDED, "harbor#toll", "lost"));
        assertEquals(List.of(3, 4), deltas(rules, Trigger.ENCOUNTER_ENDED, "harbor#ambush", "HOSTILE_SURRENDER"));
        assertEquals(List.of(), deltas(rules, Trigger.ENCOUNTER_ENDED, "harbor#ambush", "VICTORY"));
        assertEquals(List.of(5, -1), deltas(rules, Trigger.MOMENT_CHOSEN, "harbor#gate", "light"));
        assertEquals(List.of(-1), deltas(rules, Trigger.MOMENT_CHOSEN, "harbor#gate", "otherwise"));
        assertEquals(List.of(), deltas(rules, Trigger.MOMENT_CHOSEN, "harbor#ferry", "light"));
        assertEquals(List.of(6, -2), deltas(rules, Trigger.CONTEST_ENDED, "key", "won"));
        assertEquals(List.of(-2), deltas(rules, Trigger.CONTEST_ENDED, "key", "lost"));
        assertEquals(List.of(), deltas(rules, Trigger.CONTEST_ENDED, "harbor#key", "won"));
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

    /** The first stage waits for nothing and later ones longer and longer, unless the author names the days. */
    @Test
    void readsTheStagesOfABond() {
        var steps = java.util.stream.IntStream.rangeClosed(1, 7).mapToObj(index -> index == 3
                ? Map.of("id", "s3", "name", "Three", "atLeast", 3, "afterDays", 0)
                : Map.of("id", "s" + index, "name", "Another", "atLeast", index)).toList();
        var rules = RelationshipRules.of(Map.of("dimensions", List.of(Map.of("id", "trust", "min", 0, "max", 9)),
                "causes", List.of(Map.of("on", "gift", "taste", "loved", "dimension", "trust", "delta", 2)),
                "stages", Map.of("dimension", "trust", "steps", steps)));
        assertEquals(List.of(0, 1, 0, 3, 5, 7, 7), rules.stages().steps().stream().map(Stage::afterDays).toList());
        assertEquals("s4", rules.stages().latest(Set.of("s4", "s1")).id());
        assertEquals(List.of(new Cause(Trigger.GIFT, "trust", 2, null, Set.of("loved"), 0)), rules.causes());

        assertThrows(IllegalArgumentException.class, () -> new Stages("trust", List.of()));
        assertThrows(IllegalArgumentException.class, () -> new Stages("trust", List.of(new Stage("a", 2, 0), new Stage("a", 3, 1))));
        assertThrows(IllegalArgumentException.class, () -> new Stages("trust", List.of(new Stage("a", 2, 0), new Stage("b", 2, 1))));
        assertThrows(IllegalArgumentException.class, () -> new Stage("a", 2, RelationshipRules.MAX_STAGE_DAYS + 1));
        // A stage at the value the bond begins with would ask for nothing.
        assertThrows(IllegalArgumentException.class, () -> staged(new Stage("a", 0, 0)));
        assertThrows(IllegalArgumentException.class, () -> staged(new Stage("a", 11, 0)));
    }

    /** Only the next stage can begin, from its value on and on a day late enough; days are those of the calendar. */
    @Test
    void aStageBeginsAfterTheOneBeforeIt() {
        var rules = staged(new Stage("known", 2, 0), new Stage("friend", 5, 2));
        assertTrue(rules.ready("known", Set.of(), 2, 0, 0));
        assertFalse(rules.ready("known", Set.of(), 1, 0, 0));
        assertFalse(rules.ready("friend", Set.of(), 9, 0, 9 * DAY));
        assertFalse(rules.ready("known", Set.of("known"), 9, 0, 9 * DAY));
        long evening = DAY - 60;
        assertFalse(rules.ready("friend", Set.of("known"), 9, evening, 2 * DAY - 1));
        assertTrue(rules.ready("friend", Set.of("known"), 5, evening, 2 * DAY));
        assertFalse(rules.ready("friend", Set.of("known"), 4, evening, 2 * DAY));
        assertFalse(rules.ready("friend", Set.of("known", "friend"), 9, evening, 9 * DAY));
        assertFalse(BOND.ready("known", Set.of(), 9, 0, 0));
    }

    /** A stage that has begun stays; below what it asked for the bond is strained, whatever a later stage would ask. */
    @Test
    void aBondBelowItsStageIsStrained() {
        var rules = staged(new Stage("known", 2, 0), new Stage("friend", 5, 2));
        assertFalse(rules.strained(Set.of(), -10));
        assertFalse(rules.strained(Set.of("known"), 2));
        assertTrue(rules.strained(Set.of("known"), 1));
        assertTrue(rules.strained(Set.of("known", "friend"), 4));
        assertFalse(rules.strained(Set.of("known", "friend"), 5));
        assertFalse(BOND.strained(Set.of("known"), -10));
    }

    /** A cause without a taste counts for every gift, one with a taste only for that; a gift that is nothing special is neutral. */
    @Test
    void aGiftCountsByHowItIsTaken() {
        var rules = new RelationshipRules(Map.of("trust", new Dimension(-10, 10, 0)), List.of(new Cause(Trigger.GIFT, "trust", 1),
                gift(Taste.LOVED.token(), 4), gift(Taste.DISLIKED.token(), -3), gift(RelationshipRules.NEUTRAL, 2)), null);
        assertEquals(List.of(1, 4), rules.given("loved").stream().map(Cause::delta).toList());
        assertEquals(List.of(1), rules.given("liked").stream().map(Cause::delta).toList());
        assertEquals(List.of(1, -3), rules.given("disliked").stream().map(Cause::delta).toList());
        assertEquals(List.of(1, 2), rules.given(null).stream().map(Cause::delta).toList());
        // What a disliked gift lowers is something good.
        var spoiled = new RelationshipRules(Map.of("trust", new Dimension(-10, 10, 0)), List.of(gift("disliked", -3)), null);
        assertEquals(1, spoiled.leaning(Map.of("trust", 9)));
    }

    private static Cause gift(String taste, int delta) {
        return new Cause(Trigger.GIFT, "trust", delta, null, Set.of(taste), 0);
    }

    /** Trust -10..10 from 0, with these stages. */
    private static RelationshipRules staged(Stage... steps) {
        return new RelationshipRules(Map.of("trust", new Dimension(-10, 10, 0)), List.of(new Cause(Trigger.GIFT, "trust", 1)), null,
                new Stages("trust", List.of(steps)), Map.of());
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
        assertTrue(BOND.good("trust", 1) && BOND.good("resentment", -1));
        assertFalse(BOND.good("trust", -1) || BOND.good("resentment", 1));
    }

    /** A taste is read back as an event spells it. */
    @Test
    void readsATasteFromAnEvent() {
        for (Taste taste : Taste.values()) {
            assertEquals(taste, Taste.of(taste.token()));
        }
        assertNull(Taste.of("neutral"));
        assertNull(Taste.of(null));
    }
}
