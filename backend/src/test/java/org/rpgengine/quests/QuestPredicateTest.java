package org.rpgengine.quests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/** Pure evaluation of world predicates over committed facts (P10.3): atoms, logic, arithmetic and misuse. */
class QuestPredicateTest {
    /**
     * Fixed facts: the player visited the grove, holds 3 coins, quest "a" is active with objective "x" satisfied,
     * the world clock reads one day, two hours and five seconds, the player stands at -15 with the guild, and the
     * guild's raid clock has 3 segments filled. The player has met Mara and spoken with her; she trusts the player with 4, travels along
     * and is owed one promise. The player heard that the well is dry, knows who dug it, won one fight on the bridge, and lit the lantern
     * at the gate.
     */
    private static final QuestPredicate.Facts FACTS = new QuestPredicate.Facts() {
        @Override public boolean visited(String location) { return location.equals("grove"); }

        @Override public long possessed(String item) { return item.equals("coin") ? 3 : 0; }

        @Override
        public QuestStatus status(String quest) {
            return quest.equals("a") ? QuestStatus.ACTIVE : QuestStatus.UNDISCOVERED;
        }

        @Override public boolean satisfied(String quest, String objective) { return quest.equals("a") && objective.equals("x"); }

        @Override public long worldTime() { return 86_400 + 2 * 3_600 + 5; }

        @Override public long reputation(String faction) { return faction.equals("guild") ? -15 : 0; }

        @Override public long clock(String faction, String clock) {
            return faction.equals("guild") && clock.equals("raid") ? 3 : 0;
        }

        @Override public SocialFacts social() { return SOCIAL; }
    };
    private static final SocialFacts SOCIAL = new SocialFacts(Set.of(new SocialFacts.Met("mara"), new SocialFacts.SpokenWith("mara"),
            new SocialFacts.Companion("mara"), new SocialFacts.Stage("mara", "friend"),
            new SocialFacts.Promise("mara", SocialFacts.PromiseState.OPEN), new SocialFacts.Heard("well/dry"),
            new SocialFacts.Learned("well/dug"), new SocialFacts.Fight("bridge", "VICTORY"), new SocialFacts.Fight("bridge", null),
            new SocialFacts.MomentOver("gate"), new SocialFacts.Chose("gate", "light"), new SocialFacts.Succeeded("climb"),
            new SocialFacts.ContestOver("mara/toll", "won")),
            Map.of(new SocialFacts.Bond("mara", "trust"), 4));

    /** Construct the stateless fixture. */
    QuestPredicateTest() { }

    /** The clock atom reads whole elapsed units of the bounded world clock, rounded down. */
    @Test
    void worldTimeReadsWholeClockUnits() {
        assertEquals(93_605, new QuestPredicate.WorldTime("seconds").value(FACTS));
        assertEquals(1_560, new QuestPredicate.WorldTime("minutes").value(FACTS));
        assertEquals(26, new QuestPredicate.WorldTime("hours").value(FACTS));
        assertEquals(1, new QuestPredicate.WorldTime("days").value(FACTS));
        var atLeastTwoDays = new QuestPredicate.Operation("ge",
                List.of(new QuestPredicate.WorldTime("days"), new QuestPredicate.Constant(2)));
        assertFalse(atLeastTwoDays.test(FACTS));
        assertThrows(IllegalArgumentException.class, () -> new QuestPredicate.WorldTime("fortnights"));
        assertThrows(IllegalStateException.class, () -> new QuestPredicate.WorldTime("days").test(FACTS));
    }

    /** A campaign that began in the evening has played only since then (P22.10); before its start nothing has passed. */
    @Test
    void worldTimeIsCountedFromTheStart() {
        assertEquals(8, new QuestPredicate.WorldTime("hours", 18 * 3_600).value(FACTS));
        assertEquals(0, new QuestPredicate.WorldTime("days", 18 * 3_600).value(FACTS));
        assertEquals(0, new QuestPredicate.WorldTime("seconds", 200_000).value(FACTS));
    }

    /** The parts of the day and the days of the week read the clock, which shows day 2 at two o'clock (P22.10). */
    @Test
    void partsOfTheDayAndWeekdaysReadTheClock() {
        assertTrue(new QuestPredicate.PartOfDay(22 * 60, 5 * 60).test(FACTS), "a part that lasts past midnight");
        assertTrue(new QuestPredicate.PartOfDay(2 * 60, 3 * 60).test(FACTS));
        assertFalse(new QuestPredicate.PartOfDay(3 * 60, 22 * 60).test(FACTS));
        assertFalse(new QuestPredicate.PartOfDay(22 * 60, 2 * 60).test(FACTS), "a part ends where the next one begins");
        assertTrue(new QuestPredicate.Weekday(1, 7).test(FACTS));
        assertFalse(new QuestPredicate.Weekday(0, 7).test(FACTS));
        assertThrows(IllegalStateException.class, () -> new QuestPredicate.Weekday(1, 7).value(FACTS));
        assertThrows(IllegalStateException.class, () -> new QuestPredicate.PartOfDay(0, 60).value(FACTS));
    }

    /** A dated event has happened from its moment on, and never stops having happened (P22.10-B). */
    @Test
    void whatHappenedStaysSo() {
        assertTrue(new QuestPredicate.Happened(93_605).test(FACTS));
        assertTrue(new QuestPredicate.Happened(60).test(FACTS));
        assertFalse(new QuestPredicate.Happened(93_606).test(FACTS));
        assertThrows(IllegalStateException.class, () -> new QuestPredicate.Happened(60).value(FACTS));
    }

    /** The reputation atom is a number read from the standing toward exactly its faction (P15.2-A). */
    @Test
    void reputationReadsTheFactionStanding() {
        assertEquals(-15, new QuestPredicate.Standing("guild").value(FACTS));
        assertEquals(0, new QuestPredicate.Standing("fleet").value(FACTS));
        assertTrue(new QuestPredicate.Operation("lt", List.of(new QuestPredicate.Standing("guild"),
                new QuestPredicate.Constant(-10))).test(FACTS));
        assertThrows(IllegalStateException.class, () -> new QuestPredicate.Standing("guild").test(FACTS));
        assertThrows(NullPointerException.class, () -> new QuestPredicate.Standing(null));
    }

    /** The clock atom is a number read from exactly its faction's clock; other clocks stand at zero (P15.2-B). */
    @Test
    void clockReadsTheFactionClock() {
        assertEquals(3, new QuestPredicate.ClockValue("guild", "raid").value(FACTS));
        assertEquals(0, new QuestPredicate.ClockValue("guild", "muster").value(FACTS));
        assertEquals(0, new QuestPredicate.ClockValue("fleet", "raid").value(FACTS));
        assertTrue(new QuestPredicate.Operation("ge", List.of(new QuestPredicate.ClockValue("guild", "raid"),
                new QuestPredicate.Constant(3))).test(FACTS));
        assertThrows(IllegalStateException.class, () -> new QuestPredicate.ClockValue("guild", "raid").test(FACTS));
        assertThrows(NullPointerException.class, () -> new QuestPredicate.ClockValue("guild", null));
    }

    /** Each atom reads exactly its own fact. */
    @Test
    void atomsReadCommittedFacts() {
        assertTrue(new QuestPredicate.Visited("grove").test(FACTS));
        assertFalse(new QuestPredicate.Visited("trailhead").test(FACTS));
        assertTrue(new QuestPredicate.Possesses("coin", 3).test(FACTS));
        assertFalse(new QuestPredicate.Possesses("coin", 4).test(FACTS));
        assertFalse(new QuestPredicate.Possesses("gem", 1).test(FACTS));
        assertTrue(new QuestPredicate.Status("a", QuestStatus.ACTIVE).test(FACTS));
        assertFalse(new QuestPredicate.Status("a", QuestStatus.COMPLETED).test(FACTS));
        assertTrue(new QuestPredicate.Status("unknown", QuestStatus.UNDISCOVERED).test(FACTS));
        assertTrue(new QuestPredicate.Objective("a", "x").test(FACTS));
        assertFalse(new QuestPredicate.Objective("a", "y").test(FACTS));
        assertFalse(new QuestPredicate.Objective("b", "x").test(FACTS));
    }

    /** Each atom of the social world is so for exactly what it names, and one that names several things needs any of them (P22.8). */
    @Test
    void socialAtomsReadWhatIsSo() {
        for (var so : SOCIAL.facts()) {
            assertTrue(QuestPredicate.Social.of(so).test(FACTS), so.toString());
        }
        for (var other : List.of(new SocialFacts.Met("tom"), new SocialFacts.SpokenWith("tom"), new SocialFacts.Companion("tom"),
                new SocialFacts.Stage("mara", "partner"), new SocialFacts.Stage("tom", "friend"),
                new SocialFacts.Promise("mara", SocialFacts.PromiseState.KEPT), new SocialFacts.Heard("well/dug"),
                new SocialFacts.Learned("well/dry"), new SocialFacts.Fight("bridge", "ESCAPE"), new SocialFacts.Fight("ford", null),
                new SocialFacts.MomentOver("stone"), new SocialFacts.Chose("gate", "otherwise"), new SocialFacts.Chose("stone", "light"),
                new SocialFacts.Succeeded("lift"), new SocialFacts.ContestOver("mara/toll", "lost"),
                new SocialFacts.ContestOver("tom/toll", "won"), new SocialFacts.ContestOver("mara/key", "won"))) {
            assertFalse(QuestPredicate.Social.of(other).test(FACTS), other.toString());
            assertTrue(QuestPredicate.Social.of(other, new SocialFacts.Met("mara")).test(FACTS), "any of the two is enough");
        }
        assertThrows(IllegalStateException.class, () -> QuestPredicate.Social.of(new SocialFacts.Met("mara")).value(FACTS));
        assertThrows(IllegalArgumentException.class, () -> new QuestPredicate.Social(Set.of()));
    }

    /** The value of a bond is a number of exactly that person and dimension; one that nobody asked for counts as nothing (P22.8). */
    @Test
    void bondReadsOneDimensionOfOnePerson() {
        var trust = new QuestPredicate.BondValue(new SocialFacts.Bond("mara", "trust"));
        assertEquals(4, trust.value(FACTS));
        assertEquals(0, new QuestPredicate.BondValue(new SocialFacts.Bond("mara", "respect")).value(FACTS));
        assertEquals(0, new QuestPredicate.BondValue(new SocialFacts.Bond("tom", "trust")).value(FACTS));
        assertTrue(new QuestPredicate.Operation("ge", List.of(trust, new QuestPredicate.Constant(4))).test(FACTS));
        assertThrows(IllegalStateException.class, () -> trust.test(FACTS));
    }

    /** Whatever a condition names is asked for, however deep it stands, and nothing else is (P22.8). */
    @Test
    void conditionsSayWhatTheyNeed() {
        var trust = new SocialFacts.Bond("mara", "trust");
        var met = new SocialFacts.Met("mara");
        var won = new SocialFacts.Fight("bridge", "VICTORY");
        var fled = new SocialFacts.Fight("bridge", "ESCAPE");
        var deep = new QuestPredicate.Operation("any", List.of(new QuestPredicate.Visited("grove"),
                new QuestPredicate.Operation("not", List.of(QuestPredicate.Social.of(met))),
                new QuestPredicate.Operation("ge", List.of(new QuestPredicate.BondValue(trust), new QuestPredicate.Constant(2)))));
        var needs = SocialFacts.Needs.of(Stream.of(deep, QuestPredicate.Social.of(won, fled)));
        assertEquals(Set.of(met, won, fled), needs.facts());
        assertEquals(Set.of(trust), needs.bonds());
        assertEquals(new SocialFacts.Needs(Set.of(), Set.of(), Set.of()),
                SocialFacts.Needs.of(Stream.of(new QuestPredicate.Visited("grove"))));
        assertEquals(new SocialFacts.Needs(Set.of(), Set.of(), Set.of("sweep")), SocialFacts.Needs.of(Stream.of(
                new QuestPredicate.Operation("ge", List.of(new QuestPredicate.TimesDone("sweep"), new QuestPredicate.Constant(2))))));
    }

    /** How often the player did something is a number, zero before the first time; doing it now counts at once (P22.10-C). */
    @Test
    void activitiesAreCounted() {
        assertEquals(0, SOCIAL.times("sweep"));
        var once = SOCIAL.did("sweep");
        assertEquals(1, once.times("sweep"));
        assertEquals(2, once.did("sweep").times("sweep"));
        assertEquals(0, once.times("read-stars"));
        assertEquals(SOCIAL.bonds(), once.bonds());
        assertTrue(once.has(new SocialFacts.Met("mara")));
        assertEquals(1, once.with(List.of()).times("sweep"), "what a command adds does not forget what was done");
    }

    /** What a command makes so is added to what was, and changes no bond (P22.8). */
    @Test
    void aCommandAddsWhatItMakesSo() {
        var more = SOCIAL.with(SocialFacts.Fight.settled("ford", "ESCAPE"));
        assertTrue(more.has(new SocialFacts.Fight("ford", "ESCAPE")));
        assertTrue(more.has(new SocialFacts.Fight("ford", null)));
        assertTrue(more.has(new SocialFacts.Met("mara")));
        assertFalse(SOCIAL.has(new SocialFacts.Fight("ford", null)));
        assertEquals(SOCIAL.bonds(), more.bonds());
        assertEquals(SOCIAL, SOCIAL.with(List.of()));
    }

    /** Logic combines operands in order, and comparisons use exact integer arithmetic. */
    @Test
    void logicAndArithmeticAreExact() {
        var yes = new QuestPredicate.Flag(true);
        var no = new QuestPredicate.Flag(false);
        assertTrue(new QuestPredicate.Operation("all", List.of(yes, yes)).test(FACTS));
        assertFalse(new QuestPredicate.Operation("all", List.of(yes, no)).test(FACTS));
        assertTrue(new QuestPredicate.Operation("any", List.of(no, yes)).test(FACTS));
        assertFalse(new QuestPredicate.Operation("any", List.of(no, no)).test(FACTS));
        assertTrue(new QuestPredicate.Operation("not", List.of(no)).test(FACTS));
        var sum = new QuestPredicate.Operation("add", List.of(new QuestPredicate.Constant(2), new QuestPredicate.Constant(3)));
        assertEquals(5, sum.value(FACTS));
        assertEquals(10, new QuestPredicate.Operation("mul", List.of(sum, new QuestPredicate.Constant(2))).value(FACTS));
        assertEquals(-2, new QuestPredicate.Operation("div", List.of(new QuestPredicate.Constant(-5),
                new QuestPredicate.Constant(2))).value(FACTS), "division truncates toward zero");
        assertEquals(4, new QuestPredicate.Operation("clamp", List.of(new QuestPredicate.Constant(9),
                new QuestPredicate.Constant(1), new QuestPredicate.Constant(4))).value(FACTS));
        assertTrue(new QuestPredicate.Operation("ge", List.of(sum, new QuestPredicate.Constant(5))).test(FACTS));
        assertFalse(new QuestPredicate.Operation("lt", List.of(sum, new QuestPredicate.Constant(5))).test(FACTS));
        assertTrue(new QuestPredicate.Operation("ne", List.of(sum, new QuestPredicate.Constant(4))).test(FACTS));
    }

    /** Short-circuit evaluation never reads an operand it does not need. */
    @Test
    void shortCircuitSkipsDecidedOperands() {
        var poisoned = new QuestPredicate.Constant(1);
        assertFalse(new QuestPredicate.Operation("all", List.of(new QuestPredicate.Flag(false), poisoned)).test(FACTS));
        assertTrue(new QuestPredicate.Operation("any", List.of(new QuestPredicate.Flag(true), poisoned)).test(FACTS));
    }

    /** A number read as a boolean, a boolean read as a number and a zero divisor are defects, not silent values. */
    @Test
    void typeMisuseFails() {
        assertThrows(IllegalStateException.class, () -> new QuestPredicate.Constant(1).test(FACTS));
        assertThrows(IllegalStateException.class, () -> new QuestPredicate.Flag(true).value(FACTS));
        assertThrows(IllegalStateException.class, () -> new QuestPredicate.Visited("grove").value(FACTS));
        assertThrows(IllegalStateException.class, () -> new QuestPredicate.Operation("div", List.of(
                new QuestPredicate.Constant(1), new QuestPredicate.Constant(0))).value(FACTS));
        assertThrows(IllegalStateException.class, () -> new QuestPredicate.Operation("add", List.of(
                new QuestPredicate.Constant(1), new QuestPredicate.Constant(1))).test(FACTS));
        assertThrows(IllegalArgumentException.class, () -> new QuestPredicate.Possesses("coin", 0));
    }

    /** Statuses round-trip through their wire names; an unknown spelling is empty. */
    @Test
    void statusWireNames() {
        for (QuestStatus status : QuestStatus.values()) {
            assertEquals(status, QuestStatus.parse(status.wire()).orElseThrow());
        }
        assertTrue(QuestStatus.parse("paused").isEmpty());
        assertEquals(Set.of(QuestStatus.COMPLETED, QuestStatus.FAILED),
                Set.copyOf(java.util.Arrays.stream(QuestStatus.values()).filter(QuestStatus::terminal).toList()));
    }
}
