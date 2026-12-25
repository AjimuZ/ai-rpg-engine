package org.rpgengine.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * Chosen non-player activations (P12.3-B) on {@link CombatScheduler}: a choice from the menu is carried out through the
 * scheduler's own steps, a choice the menu does not list changes nothing but the record, and a participant with nothing to
 * decide is never asked about.
 *
 * <p>Every fight starts at the player's decision of round one in {@link TacticStates}, so ending the activation runs the hidden
 * ally, the scout and, in round two, the bandit, before it stops at the player again.
 */
class AssistedTacticTest {
    /** Every die shows one, so an attack always misses and nobody falls. */
    private static final CombatScheduler.Dice LOW = (ordinal, sides) -> 1;
    private static final CombatScheduler.Dice NONE = (ordinal, sides) -> {
        throw new AssertionError("nothing may be drawn");
    };
    private static final CombatTactics.Choice END =
            new CombatTactics.Choice.Assisted("end-activation", new TacticalIntent.EndActivation(), null);

    private final List<TacticCandidates.Menu> asked = new ArrayList<>();

    /** Construct a stateless fixture. */
    AssistedTacticTest() {
    }

    /** The former entry point and the explicit fixed tactic give the same plan, and neither records a decision. */
    @Test
    void theFixedTacticIsUnchanged() {
        var state = playerDecides(3);
        var plain = CombatScheduler.apply(state, new TacticalIntent.EndActivation(), LOW);
        assertEquals(plain, CombatScheduler.apply(state, new TacticalIntent.EndActivation(), LOW, CombatTactics.FIXED));
        // Someone who declines to choose leaves the same plan too, although each activation was asked about.
        assertEquals(plain, CombatScheduler.apply(state, new TacticalIntent.EndActivation(), LOW, (now, menu) -> {
            asked.add(menu);
            return new CombatTactics.Choice.Fixed();
        }));
        assertEquals(List.of(TacticStates.HIDDEN, "scout", "bandit"), asked.stream().map(TacticCandidates.Menu::actorId).toList());
        assertFalse(plain.summary().containsKey("tactics"));
        assertTrue(plain.notes().stream().noneMatch(note -> note.type().equals("TACTIC_DECIDED")));
    }

    /** A chosen strike hits the chosen target with the chosen attack, where the fixed tactic takes the nearest, then guards. */
    @Test
    void aChosenStrikeIsCarriedOut() {
        var plan = bandit(LOW, "strike:sling", new TacticalIntent.Strike("sling", "player"));
        assertEquals(List.of("STRIKE_RESOLVED", "GUARD_RAISED"), actions(plan, "bandit"));
        var strike = note(plan, "STRIKE_RESOLVED").payload();
        assertEquals("player", strike.get("targetId"));
        assertEquals("sling", strike.get("attackId"));
        assertEquals("scout", note(CombatScheduler.apply(playerDecides(3), new TacticalIntent.EndActivation(), LOW, (now, menu) ->
                menu.actorId().equals("bandit") ? new CombatTactics.Choice.Fixed() : END), "STRIKE_RESOLVED").payload()
                .get("targetId"), "the fixed tactic strikes the nearest");
        assertAssisted(plan, "strike:sling");
    }

    /** A chosen move reaches the chosen zone, then strikes whoever is in reach there; no point is left for Guard. */
    @Test
    void aChosenMoveIsFollowedByAStrikeInReach() {
        var plan = bandit(LOW, "move", new TacticalIntent.MoveZone("mid"));
        assertEquals(List.of("PARTICIPANT_MOVED", "STRIKE_RESOLVED"), actions(plan, "bandit"));
        assertEquals("mid", note(plan, "PARTICIPANT_MOVED").payload().get("to"));
        assertEquals("player", note(plan, "STRIKE_RESOLVED").payload().get("targetId"));
        assertAssisted(plan, "move");
    }

    /** Guard and the end of the activation draw nothing, and neither is followed by an attack. */
    @Test
    void guardAndTheEndDrawNothing() {
        var guarded = bandit(NONE, "guard", new TacticalIntent.Guard());
        assertEquals(List.of("GUARD_RAISED"), actions(guarded, "bandit"));
        assertEquals(2, note(guarded, "GUARD_RAISED").payload().get("remainingActionPoints"));
        assertAssisted(guarded, "guard");

        var ended = bandit(NONE, "end-activation", new TacticalIntent.EndActivation());
        assertEquals(List.of(), actions(ended, "bandit"));
        assertAssisted(ended, "end-activation");
    }

    /**
     * A choice the menu does not list is refused rather than forced: the steps and the draws are those of the fixed tactic, plus
     * one internal record and the public notice.
     */
    @Test
    void aChoiceOutsideTheMenuFallsBack() {
        for (TacticalIntent refused : List.of(new TacticalIntent.Strike("cudgel", "player"),
                new TacticalIntent.Strike("sling", TacticStates.HIDDEN), new TacticalIntent.MoveZone("far"),
                new TacticalIntent.Withdraw("mid"))) {
            var expectedDraws = new ArrayList<Integer>();
            var fixed = CombatScheduler.apply(playerDecides(3), new TacticalIntent.EndActivation(), recording(expectedDraws),
                    (now, menu) -> menu.actorId().equals("bandit") ? new CombatTactics.Choice.Fixed() : END);
            var draws = new ArrayList<Integer>();
            var plan = bandit(recording(draws), "whatever", refused);
            assertEquals(fixed.steps(), plan.steps(), refused.toString());
            assertEquals(expectedDraws, draws, refused.toString());
            assertEquals(fixed.participants(), plan.participants(), refused.toString());
            assertEquals(publicNotes(fixed), publicNotes(plan), refused.toString());
            assertEquals(Map.of("notice", "tactic-fallback.invalid"), plan.summary().get("tactics"));
            var decided = decisions(plan, "bandit");
            assertEquals(1, decided.size());
            assertEquals("fallback", decided.getFirst().payload().get("source"));
            assertEquals("stale-choice", decided.getFirst().payload().get("detail"));
            assertNull(decided.getFirst().payload().get("candidateId"));
        }
    }

    /** Two failures give one notice, the first; what caused them and what was chosen stays out of everything public. */
    @Test
    void theNoticeAppearsOnceAndExplainsNothing() {
        var state = playerDecides(3);
        var plan = CombatScheduler.apply(state, new TacticalIntent.EndActivation(), LOW, (now, menu) -> switch (menu.actorId()) {
            case "scout" -> new CombatTactics.Choice.FellBack("tactic-fallback.unavailable", "secret-detail");
            case "bandit" -> new CombatTactics.Choice.FellBack("tactic-fallback.interrupted", "secret-detail");
            default -> new CombatTactics.Choice.Assisted("end-activation", new TacticalIntent.EndActivation(), "secret-reason");
        });
        assertEquals(Map.of("notice", "tactic-fallback.unavailable"), plan.summary().get("tactics"));
        assertEquals("secret-reason", decisions(plan, TacticStates.HIDDEN).getFirst().payload().get("reasonCode"));
        assertEquals("tactic-fallback.interrupted", decisions(plan, "bandit").getFirst().payload().get("notice"));
        assertEquals(3, plan.notes().stream().filter(note -> note.type().equals("TACTIC_DECIDED")).count());
        assertTrue(plan.notes().stream().filter(note -> note.type().equals("TACTIC_DECIDED"))
                .allMatch(note -> note.internal() && !note.byPlayer()));
        String visible = publicNotes(plan) + " " + plan.summary();
        for (String hidden : List.of("TACTIC_DECIDED", "secret-detail", "secret-reason", "candidateId", "tactic-fallback.interrupted")) {
            assertFalse(visible.contains(hidden), hidden);
        }
        // Fallbacks change what is recorded, never what happens.
        var fixed = CombatScheduler.apply(state, new TacticalIntent.EndActivation(), LOW, (now, menu) ->
                menu.actorId().equals(TacticStates.HIDDEN) ? END : new CombatTactics.Choice.Fixed());
        assertEquals(fixed.steps(), plan.steps());
        assertEquals(publicNotes(fixed), publicNotes(plan));
    }

    /** A participant prevented from acting, or without an attack, has no decision: nobody is asked about it. */
    @Test
    void aParticipantThatCannotActIsNotAskedAbout() {
        var stun = new CombatEffect("stun", "stun", CombatEffect.Stacking.STRONGEST, 1, CombatEffect.Clock.PERSISTENT, 0, false,
                0, 0, 0, 0, 0, Set.of(CombatEffect.Prevents.ACTIONS), List.of(), false);
        var stunned = TacticStates.state(1, 3, List.of(new CombatEffects.Active("e1", "stun", null, 1, 0, 1, 0, null, false)),
                Map.of("stun", stun), false);
        CombatScheduler.apply(stunned, new TacticalIntent.EndActivation(), LOW, this::end);
        assertEquals(List.of(TacticStates.HIDDEN, "scout"), asked.stream().map(TacticCandidates.Menu::actorId).toList());

        asked.clear();
        CombatScheduler.apply(unarmed(playerDecides(3), "scout"), new TacticalIntent.EndActivation(), LOW, this::end);
        assertEquals(List.of(TacticStates.HIDDEN, "bandit"), asked.stream().map(TacticCandidates.Menu::actorId).toList());
    }

    /** What a choice is asked over is the fight as it stands then: the bandit decides in round two with its points refreshed. */
    @Test
    void theMenuIsReadAtTheActivation() {
        CombatScheduler.apply(playerDecides(3), new TacticalIntent.EndActivation(), LOW, this::end);
        var menu = asked.getLast();
        assertEquals("bandit", menu.actorId());
        assertEquals(2, menu.round());
        assertEquals(3, menu.actionPoints());
        assertTrue(menu.admits(new TacticalIntent.Strike("sling", "player")));
        assertTrue(menu.observed().stream().noneMatch(seen -> seen.participantId().equals(TacticStates.HIDDEN)));
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    /** Record the menu and end the activation. */
    private CombatTactics.Choice end(EncounterState state, TacticCandidates.Menu menu) {
        asked.add(menu);
        return END;
    }

    /** End the player's activation with everyone but the bandit passing, and the bandit making this choice. */
    private static TacticalPlan bandit(CombatScheduler.Dice dice, String candidate, TacticalIntent choice) {
        return CombatScheduler.apply(playerDecides(3), new TacticalIntent.EndActivation(), dice, (state, menu) ->
                menu.actorId().equals("bandit") ? new CombatTactics.Choice.Assisted(candidate, choice, "press") : END);
    }

    private static EncounterState playerDecides(int points) {
        return TacticStates.deciding(1, points, List.of());
    }

    /** The same fight with one participant holding no attack. */
    private static EncounterState unarmed(EncounterState s, String participant) {
        var roster = s.participants().stream().map(p -> !p.id().equals(participant) ? p
                : new EncounterState.Combatant(p.id(), p.ordinal(), p.actorId(), p.side(), p.zone(), p.status(), p.finesse(),
                        p.initiativeModifier(), p.initiative(), p.rank(), p.reactions(), p.rowVersion(), p.health(), p.healthMax(),
                        p.guarding(), new EncounterState.Sheet(p.sheet().guard(), p.sheet().resistance(), p.sheet().armor(),
                                p.sheet().roles(), List.of()))).toList();
        return new EncounterState(s.id(), s.rowVersion(), s.phase(), s.round(), s.cursor(), s.actionPoints(), s.speechUsed(),
                s.passages(), s.profile(), s.frozenSpace(), s.escapeZones(), s.actions(), s.opening(), s.openingTarget(),
                s.openingStatus(), roster, s.ammunition());
    }

    /** The bandit's decision is recorded once, internally, and the plan still stops at the player's next decision. */
    private static void assertAssisted(TacticalPlan plan, String candidate) {
        var decided = decisions(plan, "bandit");
        assertEquals(1, decided.size());
        assertEquals("assisted", decided.getFirst().payload().get("source"));
        assertEquals(candidate, decided.getFirst().payload().get("candidateId"));
        assertEquals("press", decided.getFirst().payload().get("reasonCode"));
        assertTrue(decided.getFirst().internal());
        assertFalse(plan.summary().containsKey("tactics"), "a used choice needs no notice");
        assertEquals(EncounterPhase.AWAITING_ACTION, plan.last().phase());
        assertEquals(2, plan.last().round());
        assertEquals(1, plan.last().cursor());
    }

    private static List<TacticalPlan.Note> decisions(TacticalPlan plan, String participant) {
        return plan.notes().stream().filter(note -> note.type().equals("TACTIC_DECIDED")
                && participant.equals(note.payload().get("participantId"))).toList();
    }

    private static List<TacticalPlan.Note> publicNotes(TacticalPlan plan) {
        return plan.notes().stream().filter(note -> !note.internal()).toList();
    }

    /** Public action events of one participant, in order. */
    private static List<String> actions(TacticalPlan plan, String participant) {
        return publicNotes(plan).stream()
                .filter(note -> List.of("PARTICIPANT_MOVED", "STRIKE_RESOLVED", "GUARD_RAISED").contains(note.type()))
                .filter(note -> participant.equals(note.payload().get("participantId")))
                .map(TacticalPlan.Note::type).toList();
    }

    private static TacticalPlan.Note note(TacticalPlan plan, String type) {
        return plan.notes().stream().filter(note -> note.type().equals(type)).findFirst().orElseThrow();
    }

    /** Dice that always show one and record the sides asked for. */
    private static CombatScheduler.Dice recording(List<Integer> sides) {
        return (ordinal, faces) -> {
            sides.add(faces);
            return 1;
        };
    }
}
