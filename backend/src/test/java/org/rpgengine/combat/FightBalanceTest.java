package org.rpgengine.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.rpgengine.combat.EncounterTemplate.Threat.ANCHOR;
import static org.rpgengine.combat.EncounterTemplate.Threat.ELITE;
import static org.rpgengine.combat.EncounterTemplate.Threat.MINOR;
import static org.rpgengine.combat.EncounterTemplate.Threat.STANDARD;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.rpgengine.combat.EncounterTemplate.Threat;

/**
 * How often the reference party wins on the real scheduler (P22.16-A, docs/15 section 6). The shares in {@link Measured} describe
 * the rules a fight entered now is played with, faults included; they are not the ranges docs/37 section 13 wants. A change of the
 * combat rules changes them on purpose, together with the table of docs/15.
 */
class FightBalanceTest {
    /** Fights of one share. */
    private static final int FIGHTS = 1_000;
    private static final long SEED = 20_261_227L;
    /** Allowed distance from an expected share, in points: more than three and a half standard deviations of the widest one. */
    private static final double TOLERANCE = 6;

    /**
     * One reference fight and the share of it that is won, in percent. The expected shares come from 20,000 fights each of a
     * separate calculation of the same rules, which also repeats the figures of docs/37 section 13 for the first sample.
     */
    enum Measured {
        ONE_AGAINST_A_STANDARD(1, 96.3, 89.3, STANDARD),
        ONE_AGAINST_A_STANDARD_AND_A_MINOR(1, 66.3, 49.3, STANDARD, MINOR),
        ONE_AGAINST_THREE_MINORS(1, 54.2, 35.2, MINOR, MINOR, MINOR),
        ONE_AGAINST_AN_ELITE(1, 71.6, 46.8, ELITE),
        ONE_AGAINST_AN_ANCHOR(1, 34.8, 17.0, ANCHOR),
        TWO_AGAINST_TWO_STANDARDS(2, 95.6, 87.8, STANDARD, STANDARD),
        TWO_AGAINST_AN_ANCHOR(2, 79.2, 66.4, ANCHOR),
        THREE_AGAINST_THREE_STANDARDS(3, 95.7, 88.2, STANDARD, STANDARD, STANDARD),
        THREE_AGAINST_FOUR_STANDARDS(3, 61.0, 44.1, STANDARD, STANDARD, STANDARD, STANDARD),
        THREE_AGAINST_FIVE_STANDARDS(3, 27.9, 15.2, STANDARD, STANDARD, STANDARD, STANDARD, STANDARD),
        FOUR_AGAINST_FOUR_STANDARDS(4, 95.5, 87.2, STANDARD, STANDARD, STANDARD, STANDARD),
        FOUR_AGAINST_FIVE_STANDARDS(4, 66.8, 50.5, STANDARD, STANDARD, STANDARD, STANDARD, STANDARD);

        private final int party;
        private final double steady;
        private final double withoutRecovery;
        private final List<Threat> roster;

        Measured(int party, double steady, double withoutRecovery, Threat... roster) {
            this.party = party;
            this.steady = steady;
            this.withoutRecovery = withoutRecovery;
            this.roster = List.copyOf(Arrays.asList(roster));
        }
    }

    /** Construct a stateless fixture. */
    FightBalanceTest() {
    }

    /** Both policies win about as often as calculated, and every fight ends with a victory or a defeat. */
    @ParameterizedTest
    @EnumSource(Measured.class)
    void theReferencePartyWinsAsOftenAsCalculated(Measured measured) {
        assertShare(measured, "steady", measured.steady, play(measured.party, measured.roster, ReferenceFights.STEADY));
        assertShare(measured, "without recovery", measured.withoutRecovery,
                play(measured.party, measured.roster, ReferenceFights.WITHOUT_RECOVERY));
    }

    /**
     * With one standard opponent for each member, a larger party won less under the first rules: every opponent aimed at the
     * player, whose fall ends the fight. Since they share their strikes out, the size of the party makes no difference.
     */
    @Test
    void aLargerPartyIsNoLongerWeaker() {
        double before = 100;
        for (int party = 1; party <= 4; party++) {
            var roster = Collections.nCopies(party, STANDARD);
            double first = FightLab.play(ReferenceFights.fight(party, roster, CombatRevision.FIRST), ReferenceFights.STEADY,
                    FIGHTS, SEED).won();
            assertTrue(first < before, party + " members win " + first + " percent, " + (party - 1) + " win " + before);
            before = first;
            double now = play(party, roster, ReferenceFights.STEADY).won();
            assertTrue(now > 90, party + " members win " + now + " percent");
        }
    }

    /**
     * Opponents of the party's own level stay about as hard while everybody grows, which is what the growth of {@link TierBody} is for:
     * the share against one elite opponent moves around the 72 percent of the first level and never far away from it.
     */
    @ParameterizedTest
    @CsvSource({"4,96.9,70.5", "8,97.9,70.2", "12,95.7,54.3", "14,99.1,79.6", "16,98.4,70.9", "20,99.0,73.7"})
    void aHigherLevelIsAboutAsHard(int level, double standard, double elite) {
        for (var expected : Map.of(STANDARD, standard, ELITE, elite).entrySet()) {
            double won = FightLab.play(ReferenceFights.fight(1, level, List.of(expected.getKey())), ReferenceFights.STEADY,
                    FIGHTS, SEED).won();
            assertEquals(expected.getValue(), won, TOLERANCE, "level " + level + " against " + expected.getKey());
        }
    }

    /** A player without companions is the only target, so both rules play the same fights. */
    @Test
    void aloneNothingChanges() {
        var roster = List.of(STANDARD, MINOR);
        assertEquals(FightLab.play(ReferenceFights.fight(1, roster, CombatRevision.FIRST), ReferenceFights.STEADY, 200, SEED),
                FightLab.play(ReferenceFights.fight(1, roster), ReferenceFights.STEADY, 200, SEED));
    }

    /** One seed always gives the same counts, and another seed other fights. */
    @Test
    void aSeriesIsRepeatedByItsSeed() {
        var frozen = ReferenceFights.fight(1, List.of(ELITE));
        var first = FightLab.play(frozen, ReferenceFights.STEADY, 200, SEED);
        assertEquals(first, FightLab.play(frozen, ReferenceFights.STEADY, 200, SEED));
        assertTrue(first.rounds() != FightLab.play(frozen, ReferenceFights.STEADY, 200, SEED + 200).rounds()
                || !first.outcomes().equals(FightLab.play(frozen, ReferenceFights.STEADY, 200, SEED + 200).outcomes()));
    }

    private static FightLab.Report play(int party, List<Threat> roster, FightLab.Policy policy) {
        return FightLab.play(ReferenceFights.fight(party, roster), policy, FIGHTS, SEED);
    }

    private static void assertShare(Measured fight, String policy, double expected, FightLab.Report report) {
        String line = fight + ", " + policy + ": " + report.won() + " percent won, " + expected + " expected, " + report;
        assertEquals(FIGHTS, report.count(EncounterOutcome.Kind.VICTORY) + report.count(EncounterOutcome.Kind.DEFEAT), line);
        assertEquals(expected, report.won(), TOLERANCE, line);
    }
}
