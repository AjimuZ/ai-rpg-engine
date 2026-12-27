package org.rpgengine.combat;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Seeded fights on the real scheduler, for every check that counts how often a fight is won (P22.16-A, docs/37 section 13). A
 * scripted {@link Policy} plays the player; everybody else plays the tactic the engine gives them. Fight {@code i} always draws
 * from its own generator seeded with {@code seed + i}, so the same encounter, policy, seed and number give the same counts.
 *
 * <p>The counts say what the rules do for the bodies and the policy they were measured with. They are not a claim that a fight
 * is fair or fun for a person, which docs/11 section 17 reserves for playtests.
 */
final class FightLab {
    /** Safety stop of one fight, far above the player's decisions within the round cap. */
    private static final int MAX_DECISIONS = 1_000;

    /** Static entry points only. */
    private FightLab() {
    }

    /** How the scripted player decides. */
    @FunctionalInterface
    interface Policy {
        /**
         * @param state the fight at a decision of the player
         * @return what the player wants, best first; the first legal wish is made, and without one the activation ends
         */
        List<TacticalIntent> wishes(EncounterState state);
    }

    /**
     * What a series of fights came to.
     *
     * @param fights fights played, all to their verdict
     * @param outcomes how often each verdict fell; a verdict that never fell is absent
     * @param rounds rounds of all fights together, the unfinished last one of each included
     */
    record Report(int fights, Map<EncounterOutcome.Kind, Integer> outcomes, long rounds) {
        /** Freeze the counts. */
        Report {
            outcomes = Collections.unmodifiableMap(new EnumMap<>(outcomes));
        }

        /** @return how often this verdict fell */
        int count(EncounterOutcome.Kind kind) {
            return outcomes.getOrDefault(kind, 0);
        }

        /** @return the share of fights won, in percent */
        double won() {
            return 100.0 * count(EncounterOutcome.Kind.VICTORY) / fights;
        }

        /** @return the average number of rounds of a fight */
        double averageRounds() {
            return (double) rounds / fights;
        }
    }

    /**
     * Play a frozen encounter again and again, each time to its verdict.
     *
     * @param frozen the encounter as it stands at entry
     * @param policy how the player decides
     * @param fights how many fights
     * @param seed seed of the first fight; each later one uses the next number
     * @return the counts
     */
    static Report play(FrozenEncounter frozen, Policy policy, int fights, long seed) {
        var outcomes = new EnumMap<EncounterOutcome.Kind, Integer>(EncounterOutcome.Kind.class);
        long rounds = 0;
        for (int fight = 0; fight < fights; fight++) {
            var random = new SplittableRandom(seed + fight);
            CombatScheduler.Dice dice = (ordinal, sides) -> random.nextInt(1, sides + 1);
            var state = entering(frozen);
            state = EncounterOutcomeTest.after(state, CombatScheduler.apply(state, new TacticalIntent.RollInitiative(), dice));
            for (int decision = 0; state.phase() != EncounterPhase.OUTCOME_PENDING; decision++) {
                assertTrue(decision < MAX_DECISIONS, "fight " + fight + " never ends");
                var now = state;
                var intent = policy.wishes(now).stream().filter(wish -> TacticalRules.refusal(now, wish) == null).findFirst()
                        .orElseGet(TacticalIntent.EndActivation::new);
                state = EncounterOutcomeTest.after(now, CombatScheduler.apply(now, intent, dice));
            }
            outcomes.merge(EncounterOutcome.decide(state).kind(), 1, Integer::sum);
            rounds += state.round();
        }
        return new Report(fights, outcomes, rounds);
    }

    /** The state the writer stores for a frozen fight before initiative. */
    static EncounterState entering(FrozenEncounter frozen) {
        var roster = new ArrayList<EncounterState.Combatant>();
        for (var participant : frozen.participants()) {
            roster.add(new EncounterState.Combatant(participant.id(), roster.size(), participant.actorId(), participant.side(),
                    participant.zone(), EncounterState.Status.ACTIVE, Math.toIntExact(participant.roles().get("finesse")),
                    Math.toIntExact(participant.initiativeModifier()), null, null, 0, 0, Math.toIntExact(participant.health()),
                    Math.toIntExact(participant.healthMax()), false, participant.sheet(), 0, 0, List.of(), participant.policies(),
                    Map.of()));
        }
        return new EncounterState(frozen.id(), 0, EncounterPhase.ENTERING, 0, null, null, 0, List.of(), frozen.profile(),
                frozen.zones(), frozen.escapeZones(), frozen.actions(), frozen.opening(), null, "NONE", roster, List.of(),
                frozen.effects(), 0, frozen.objectives(), null, null, frozen.disengagement(), frozen.revision());
    }
}
