package org.rpgengine.world;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.rpgengine.world.Romances.Ending;
import org.rpgengine.world.Romances.Settings;
import org.rpgengine.world.Romances.Standing;
import org.rpgengine.world.RomanceRules.Answer;
import org.rpgengine.world.RomanceRules.Ask;
import org.rpgengine.world.RomanceRules.Situation;
import org.rpgengine.world.RomanceRules.Step;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Pure proof of how somebody answers a romance and of what the recorded answers add up to (P22.7-D, ADR 0091).
 */
class RomanceRulesTest {
    /** Somebody who goes as far as being a couple, once they have become friends. */
    private static final RomanceRules RULES = new RomanceRules("trust", true, 0, List.of(new Ask(Step.INTERESTED, 5, 0, null),
            new Ask(Step.COURTING, 10, 2, "friend"), new Ask(Step.TOGETHER, 10, 3, null)));
    private static final Settings ON = new Settings(true, Step.COMMITTED, false);
    /** One world day, in seconds. */
    private static final long DAY = 86_400;

    /** What the pack declares is read whole; what it leaves out has a default, and nobody undeclared as an adult has any rules. */
    @Test
    void readsWhatThePackDeclaresOfAnAdultOnly() {
        var dimensions = Map.of("trust", new RelationshipRules.Dimension(-10, 20, 1));
        Map<String, Object> bond = Map.of("romance", Map.of("dimension", "trust", "steps", List.of(
                Map.of("step", "interested", "atLeast", 5), Map.of("step", "courting", "atLeast", 9, "stage", "friend"),
                Map.of("step", "together", "atLeast", 9, "afterDays", 1))));
        assertEquals(new RomanceRules("trust", true, 1, List.of(new Ask(Step.INTERESTED, 5, 0, null),
                new Ask(Step.COURTING, 9, 2, "friend"), new Ask(Step.TOGETHER, 9, 1, null))),
                RomanceRules.of(Map.of("adult", true, "relationship", bond), dimensions));
        assertNull(RomanceRules.of(Map.of("relationship", bond), dimensions));
        assertNull(RomanceRules.of(Map.of("adult", false, "relationship", bond), dimensions));
        assertNull(RomanceRules.of(Map.of("adult", true, "relationship", Map.of()), dimensions));
        assertEquals(new RomanceRules(null, false, 0, List.of()), RomanceRules.of(Map.of("adult", true, "relationship",
                Map.of("romance", Map.of("never", true))), dimensions));
    }

    /** Of several reasons the player hears the one they can do most about, and a boundary comes before all of them. */
    @Test
    void answersWithTheFirstReasonThatHolds() {
        var ready = new Situation(10, Set.of("friend"), false, false, 2L);
        assertEquals(Answer.YES, RULES.answer(Step.COURTING, ready));
        assertEquals(Answer.TIME, RULES.answer(Step.COURTING, new Situation(10, Set.of("friend"), false, false, 1L)));
        assertEquals(Answer.BOND, RULES.answer(Step.COURTING, new Situation(9, Set.of("friend"), false, false, 1L)));
        assertEquals(Answer.STORY, RULES.answer(Step.COURTING, new Situation(9, Set.of(), false, false, 1L)));
        assertEquals(Answer.STRAINED, RULES.answer(Step.COURTING, new Situation(9, Set.of(), true, false, 1L)));
        assertEquals(Answer.EXCLUSIVE, RULES.answer(Step.COURTING, new Situation(9, Set.of(), true, true, 1L)));
        assertEquals(Answer.NO, RULES.answer(Step.COMMITTED, new Situation(20, Set.of("friend"), false, false, 99L)));
        assertEquals(Answer.NO, new RomanceRules(null, false, 0, List.of()).answer(Step.INTERESTED,
                new Situation(20, Set.of(), true, true, null)));
        // A romance begins without waiting, but not right after one that has ended.
        assertEquals(Answer.YES, RULES.answer(Step.INTERESTED, new Situation(5, Set.of(), false, false, null)));
        assertEquals(Answer.TIME, RULES.answer(Step.INTERESTED, new Situation(5, Set.of(), false, false, 6L)));
        assertEquals(Answer.YES, RULES.answer(Step.INTERESTED, new Situation(5, Set.of(), false, false, 7L)));
    }

    /** Steps that skip one, or ask for less than the one before, are no rules. */
    @Test
    void refusesStepsThatDoNotFollowEachOther() {
        assertThrows(IllegalArgumentException.class, () -> new RomanceRules("trust", true, 0,
                List.of(new Ask(Step.COURTING, 5, 0, null))));
        assertThrows(IllegalArgumentException.class, () -> new RomanceRules("trust", true, 0,
                List.of(new Ask(Step.INTERESTED, 5, 0, null), new Ask(Step.COURTING, 4, 0, null))));
        assertThrows(IllegalArgumentException.class, () -> new RomanceRules("trust", true, 6,
                List.of(new Ask(Step.INTERESTED, 5, 0, null))));
        assertThrows(IllegalArgumentException.class, () -> new RomanceRules("trust", true, 0, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new Ask(Step.COURTING, 5, 31, null));
    }

    /** A yes is a step, "not yet" leaves everything as it was, a no is for good, and either of the two can end it. */
    @Test
    void addsUpWhatWasAnsweredAndHowItEnded() {
        var standing = Standing.NONE;
        assertNull(standing.token());
        standing = Romances.after(standing, Romances.ANSWERED, Step.INTERESTED, "not-yet", 10);
        assertEquals(new Standing(null, null, false, 0, 10L), standing);
        standing = Romances.after(standing, Romances.ANSWERED, Step.INTERESTED, "yes", DAY);
        assertEquals(new Standing(Step.INTERESTED, null, false, DAY, null), standing);
        assertEquals("interested", standing.token());
        assertEquals(new Standing(Step.INTERESTED, null, true, DAY, null),
                Romances.after(standing, Romances.ANSWERED, Step.COURTING, "no", 2 * DAY));
        assertEquals(new Standing(null, Ending.ENDED, false, 3 * DAY, null),
                Romances.after(standing, Romances.ENDED, Step.INTERESTED, null, 3 * DAY));
        var left = Romances.after(standing, "FELL", null, null, 3 * DAY);
        assertEquals("left", left.token());
        assertEquals(left, Romances.after(left, "FELL", null, null, 4 * DAY), "nobody steps back twice");
        assertEquals(left, Romances.after(left, Romances.ENDED, Step.INTERESTED, null, 4 * DAY));
        assertEquals(Step.INTERESTED, Romances.after(left, Romances.ANSWERED, Step.INTERESTED, "yes", 11 * DAY).step());
    }

    /** The next step can be asked for once a day, not beyond what the player allows, and never after a no. */
    @Test
    void offersTheNextStepOnceADay() {
        assertEquals(Step.INTERESTED, Standing.NONE.open(ON, 0));
        assertNull(Standing.NONE.open(Settings.OFF, 0));
        var courting = new Standing(Step.COURTING, null, false, DAY, null);
        assertEquals(Step.TOGETHER, courting.open(ON, DAY));
        assertNull(courting.open(new Settings(true, Step.COURTING, false), DAY));
        assertNull(new Standing(Step.COMMITTED, null, false, DAY, null).open(ON, 9 * DAY));
        assertNull(new Standing(Step.COURTING, null, true, DAY, null).open(ON, 9 * DAY));
        var asked = new Standing(Step.COURTING, null, false, DAY, 2 * DAY + 60);
        assertNull(asked.open(ON, 3 * DAY - 1));
        assertEquals(Step.TOGETHER, asked.open(ON, 3 * DAY));
        assertEquals(Step.INTERESTED, new Standing(null, Ending.LEFT, false, DAY, null).open(ON, 2 * DAY));
    }
}
