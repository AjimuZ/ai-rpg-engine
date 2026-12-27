package org.rpgengine.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.rpgengine.combat.EncounterTemplate.Threat.STANDARD;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * The frozen revision of the combat rules (P22.16-B, ADR 0109): what is recorded and read back, and what the second one changes.
 * Under it the opponents share their strikes out, also when one round spans several commands, while a fight frozen under the
 * first one goes on as it began.
 */
class CombatRevisionTest {
    private static final int LOW = 1;
    private static final int HIGH = 10;

    /** Construct a stateless fixture. */
    CombatRevisionTest() {
    }

    /** A new fight records its rules, one without the record has the first ones, and rules nobody knows are refused. */
    @Test
    void aFightKeepsTheRulesItWasFrozenWith() {
        var now = ReferenceFights.fight(1, List.of(STANDARD));
        assertEquals(CombatRevision.CURRENT, now.revision());
        assertTrue(now.definition().contains("\"combatRevision\":" + CombatRevision.CURRENT.number()), now.definition());
        assertFalse(ReferenceFights.fight(1, List.of(STANDARD), CombatRevision.FIRST).definition().contains("combatRevision"),
                "the definitions frozen before keep their text");

        assertEquals(CombatRevision.FIRST, CombatRevision.fromCanonical(null));
        assertEquals(CombatRevision.CURRENT, CombatRevision.fromCanonical(CombatRevision.CURRENT.number()));
        for (Object unknown : List.of(0, CombatRevision.CURRENT.number() + 1, "2", 2.5)) {
            assertThrows(IllegalArgumentException.class, () -> CombatRevision.fromCanonical(unknown), unknown.toString());
        }
    }

    /** Two opponents that act first both strike the player under the first rules, and one of each under the second. */
    @Test
    void opponentsShareTheirStrikesOut() {
        var dice = initiative(5, LOW, HIGH, HIGH);
        var first = roll(CombatRevision.FIRST, dice);
        assertEquals(List.of("player", "player"), strikesOf(first, "standard"));
        assertEquals(List.of(0, 0, 0, 0), counts(first));
        var shared = roll(CombatRevision.CURRENT, dice);
        assertEquals(List.of("player", "ally-1"), strikesOf(shared, "standard"));
        assertEquals(List.of(1, 1, 0, 0), counts(shared));
    }

    /**
     * One opponent acts before the player and one after: the second one still knows whom the first has struck at, because the
     * count is stored with the fight. The next round starts from zero.
     */
    @Test
    void theCountLastsForTheRound() {
        var before = FightLab.entering(ReferenceFights.fight(2, List.of(STANDARD, STANDARD), CombatRevision.CURRENT));
        var opened = CombatScheduler.apply(before, new TacticalIntent.RollInitiative(), initiative(5, 4, HIGH, LOW));
        assertEquals(List.of("player"), strikesOf(opened, "standard"));
        var waiting = EncounterOutcomeTest.after(before, opened);
        assertTrue(waiting.playerDecision());
        assertEquals(1, waiting.player().struck());

        var ended = CombatScheduler.apply(waiting, new TacticalIntent.EndActivation(), (ordinal, sides) -> LOW);
        assertEquals(List.of("ally-1", "player"), strikesOf(ended, "standard"), "the end of round one, then the start of round two");
        var next = EncounterOutcomeTest.after(waiting, ended);
        assertEquals(2, next.round());
        assertEquals(List.of(1, 0), List.of(next.player().struck(), next.participant("ally-1").struck()));
    }

    /** Companions go on striking the first opponent in the roster, so that they bring one down after the other. */
    @Test
    void companionsStayOnOneOpponent() {
        var fight = FightLab.entering(ReferenceFights.fight(3, List.of(STANDARD, STANDARD), CombatRevision.CURRENT));
        var plan = CombatScheduler.apply(fight, new TacticalIntent.RollInitiative(), initiative(LOW, HIGH, HIGH, LOW, LOW));
        var struck = strikesOf(plan, "ally");
        assertEquals(2, struck.size());
        assertEquals(1, struck.stream().distinct().count(), struck.toString());
    }

    /** The menu of a model lists the targets in the same order, and a nearer one always comes before one struck less. */
    @Test
    void theMenuListsTheSameOrder() {
        var struck = Map.of("player", 2, "scout", 1);
        assertEquals(List.of("scout", "player"), targets(with(CombatRevision.CURRENT, "ring", struck), "cudgel"));
        assertEquals(List.of("player", "scout"), targets(with(CombatRevision.FIRST, "ring", struck), "cudgel"));
        assertEquals(List.of("scout", "player"), targets(with(CombatRevision.CURRENT, "mid", Map.of("scout", 3)), "sling"));
    }

    private static TacticalPlan roll(CombatRevision revision, CombatScheduler.Dice dice) {
        return CombatScheduler.apply(FightLab.entering(ReferenceFights.fight(2, List.of(STANDARD, STANDARD), revision)),
                new TacticalIntent.RollInitiative(), dice);
    }

    /** Each participant's two initiative dice show its value, in roster order; every later die shows 1, so no strike hits. */
    private static CombatScheduler.Dice initiative(int... values) {
        return (ordinal, sides) -> ordinal < 2 * values.length ? values[ordinal / 2] : LOW;
    }

    /** Whom the participants with this kind of ID struck at, in order. */
    private static List<Object> strikesOf(TacticalPlan plan, String attacker) {
        return plan.notes().stream().filter(note -> note.type().equals("STRIKE_RESOLVED"))
                .filter(note -> note.payload().get("participantId").toString().startsWith(attacker))
                .map(note -> note.payload().get("targetId")).toList();
    }

    /** The counts a plan writes, in roster order. */
    private static List<Integer> counts(TacticalPlan plan) {
        return plan.participants().stream().map(TacticalPlan.ParticipantUpdate::struck).toList();
    }

    private static List<String> targets(EncounterState state, String attack) {
        return TacticCandidates.menu(state).candidate(TacticCandidates.STRIKE_PREFIX + attack).targets();
    }

    /** The bandit's decision of {@link TacticStates} under chosen rules, with the player in a chosen zone and these counts. */
    private static EncounterState with(CombatRevision revision, String zone, Map<String, Integer> struck) {
        var s = TacticStates.banditDecides();
        var roster = s.participants().stream().map(p -> new EncounterState.Combatant(p.id(), p.ordinal(), p.actorId(), p.side(),
                p.player() ? zone : p.zone(), p.status(), p.finesse(), p.initiativeModifier(), p.initiative(), p.rank(),
                p.reactions(), p.rowVersion(), p.health(), p.healthMax(), p.guarding(), p.sheet(), p.focus(), p.focusMax(),
                p.effects(), p.policies(), p.uses(), struck.getOrDefault(p.id(), 0))).toList();
        return new EncounterState(s.id(), s.rowVersion(), s.phase(), s.round(), s.cursor(), s.actionPoints(), s.speechUsed(),
                s.passages(), s.profile(), s.frozenSpace(), s.escapeZones(), s.actions(), s.opening(), s.openingTarget(),
                s.openingStatus(), roster, s.ammunition(), s.effects(), s.effectsApplied(), s.objectives(), s.openOffer(),
                s.agreement(), s.disengagement(), revision);
    }
}
