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
import org.junit.jupiter.params.provider.EnumSource;
import org.rpgengine.combat.EncounterTemplate.Threat;

/**
 * How often the reference party wins on the real scheduler (P22.16-A, docs/15 section 6). The shares in {@link Measured} describe
 * the rules as they are, faults included; they are not the ranges docs/37 section 13 wants. A change of the combat rules changes
 * them on purpose, together with the table of docs/15.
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
        ONE_AGAINST_A_STANDARD(1, 99.3, 95.5, STANDARD),
        ONE_AGAINST_A_STANDARD_AND_A_MINOR(1, 88.0, 74.3, STANDARD, MINOR),
        ONE_AGAINST_THREE_MINORS(1, 95.1, 86.6, MINOR, MINOR, MINOR),
        ONE_AGAINST_AN_ELITE(1, 67.7, 42.2, ELITE),
        ONE_AGAINST_AN_ANCHOR(1, 5.1, 1.1, ANCHOR),
        TWO_AGAINST_TWO_STANDARDS(2, 93.5, 85.5, STANDARD, STANDARD),
        TWO_AGAINST_AN_ANCHOR(2, 39.5, 22.1, ANCHOR),
        THREE_AGAINST_THREE_STANDARDS(3, 81.0, 71.2, STANDARD, STANDARD, STANDARD),
        FOUR_AGAINST_FOUR_STANDARDS(4, 64.1, 55.9, STANDARD, STANDARD, STANDARD, STANDARD);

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

    /** With one standard opponent for each member, a larger party wins less: every opponent aims at the player, whose fall ends it. */
    @Test
    void aLargerPartyWinsLessAgainstOneStandardOpponentEach() {
        double before = 100;
        for (int party = 1; party <= 4; party++) {
            double won = play(party, Collections.nCopies(party, STANDARD), ReferenceFights.STEADY).won();
            assertTrue(won < before, party + " members win " + won + " percent, " + (party - 1) + " win " + before);
            before = won;
        }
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
