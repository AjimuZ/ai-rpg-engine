package org.rpgengine.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.rpgengine.content.PackStaging;

/**
 * Seeded fights of both bundled samples on the real scheduler (P22.1, docs/37 section 13). A scripted player closes in, strikes
 * and spends what is left on the pack's recovery ability or on Guard. Fight {@code i} always draws from its own generator seeded
 * with {@code SEED + i}, so every run gives the same counts. The bounds are wide on purpose: they prove the direction of the
 * content change and which character it helps, not a balance claim, which docs/11 section 17 reserves for a revision with human
 * playtests.
 */
class SampleFightsTest {
    /** Fights of one cell; the half-width of a 95 percent interval is then at most about three points. */
    private static final int FIGHTS = 1_000;
    private static final long SEED = 20_261_224L;
    /** Safety stop of one fight, far above the player's decisions within the round cap. */
    private static final int MAX_DECISIONS = 1_000;

    /** One bundled sample: its folder, encounter, opponent, ready-made character and what that character starts with. */
    enum Sample {
        FORD("/sample-adventure", "ford-ambush", "raider", "steady", List.of("sword", "cloak"),
                Map.of("awareness", 2L, "might", 2L), Map.of("bladework", 2L, "fieldwork", 1L), "reeds"),
        LANE("/sample-adventure-2", "lane-standoff", "enforcer", "stim-patch", List.of("pistol", "jacket"),
                Map.of("reflex", 2L, "tech", 2L), Map.of("shooting", 2L, "netrunning", 1L), "roof");

        private final String folder;
        private final String encounter;
        private final String opponent;
        private final String recovery;
        private final List<String> worn;
        private final Map<String, Long> attributes;
        private final Map<String, Long> skills;
        private final String exit;

        Sample(String folder, String encounter, String opponent, String recovery, List<String> worn,
                Map<String, Long> attributes, Map<String, Long> skills, String exit) {
            this.folder = folder;
            this.encounter = encounter;
            this.opponent = opponent;
            this.recovery = recovery;
            this.worn = worn;
            this.attributes = attributes;
            this.skills = skills;
            this.exit = exit;
        }
    }

    /** Construct a stateless fixture. */
    SampleFightsTest() {
    }

    /**
     * The ready-made character wins most fights with a pool of 12 and the recovery ability, and clearly more than with the pool
     * of 8 and no recovery that both samples had before. The simulator of the design measured 93 and 61 percent.
     */
    @ParameterizedTest
    @EnumSource(Sample.class)
    void theReadyMadeCharacterUsuallyWinsTheFirstFight(Sample sample) throws Exception {
        var rules = rules(sample);
        int before = wins(sample, play(sample, rules, sample.attributes, sample.skills, 8, Set.of()));
        int after = wins(sample, play(sample, rules, sample.attributes, sample.skills, 12, Set.of(sample.recovery)));
        assertTrue(after >= FIGHTS * 85 / 100, sample + ": " + after + " of " + FIGHTS + " fights won");
        assertTrue(after - before >= FIGHTS * 20 / 100, sample + ": from " + before + " to " + after);
    }

    /**
     * A character whose attributes and skills all stay at 0 still loses most fights: the content change does not repair that, so
     * such a player needs the way out or the truce.
     */
    @ParameterizedTest
    @EnumSource(Sample.class)
    void anUntrainedCharacterStillNeedsAnotherWay(Sample sample) throws Exception {
        var rules = rules(sample);
        var untrained = new TreeMap<String, Long>();
        sample.attributes.keySet().forEach(attribute -> untrained.put(attribute, 0L));
        int won = wins(sample, play(sample, rules, untrained, Map.of(), 12, Set.of(sample.recovery)));
        assertTrue(won <= FIGHTS * 25 / 100, sample + ": " + won + " of " + FIGHTS + " fights won");
        var left = play(sample, rules, untrained, Map.of(), 12, Set.of(),
                state -> List.of(new TacticalIntent.Withdraw(sample.exit)));
        assertEquals(Map.of(EncounterOutcome.Kind.ESCAPE, FIGHTS), left, "leaving at once always works");
    }

    /** @return fights won; every fight must be decided by a victory, a defeat or the round cap */
    private static int wins(Sample sample, Map<EncounterOutcome.Kind, Integer> outcomes) {
        assertTrue(Set.of(EncounterOutcome.Kind.VICTORY, EncounterOutcome.Kind.DEFEAT, EncounterOutcome.Kind.STALEMATE)
                .containsAll(outcomes.keySet()), sample + ": " + outcomes);
        return outcomes.getOrDefault(EncounterOutcome.Kind.VICTORY, 0);
    }

    /** The script of the measurements: strike when possible, otherwise close in, then recover when hurt, then Guard. */
    private static Map<EncounterOutcome.Kind, Integer> play(Sample sample, CombatRules rules, Map<String, Long> attributes,
            Map<String, Long> skills, int pool, Set<String> learned) {
        return play(sample, rules, attributes, skills, pool, learned, state -> {
            var player = state.player();
            var wishes = new ArrayList<TacticalIntent>();
            player.sheet().attacks().forEach(attack -> wishes.add(new TacticalIntent.Strike(attack.id(), sample.opponent)));
            wishes.add(new TacticalIntent.MoveZone(state.participant(sample.opponent).zone()));
            if (player.health() < player.healthMax()) {
                learned.forEach(ability -> wishes.add(new TacticalIntent.UseAbility(ability, List.of())));
            }
            wishes.add(new TacticalIntent.Guard());
            return wishes;
        });
    }

    /**
     * Play every seeded fight to its verdict.
     *
     * @param wishes what the player wants at a decision, best first; the first legal one is made, and none ends the activation
     * @return how often each verdict fell
     */
    private static Map<EncounterOutcome.Kind, Integer> play(Sample sample, CombatRules rules, Map<String, Long> attributes,
            Map<String, Long> skills, int pool, Set<String> learned, Function<EncounterState, List<TacticalIntent>> wishes) {
        var template = rules.templates().get(sample.encounter);
        var health = new FrozenEncounter.Pool(pool, pool);
        var frozen = FrozenEncounter.freeze(new UUID(0, 1), template, rules.profiles().get(template.pack()),
                new FrozenEncounter.PlayerFacts(new UUID(0, 2), attributes, health, null, sample.worn, Set.of(), skills, learned),
                null, rules.library());
        var outcomes = new EnumMap<EncounterOutcome.Kind, Integer>(EncounterOutcome.Kind.class);
        for (int fight = 0; fight < FIGHTS; fight++) {
            var random = new SplittableRandom(SEED + fight);
            CombatScheduler.Dice dice = (ordinal, sides) -> random.nextInt(1, sides + 1);
            var state = entering(frozen);
            state = EncounterOutcomeTest.after(state, CombatScheduler.apply(state, new TacticalIntent.RollInitiative(), dice));
            for (int decision = 0; state.phase() != EncounterPhase.OUTCOME_PENDING; decision++) {
                assertTrue(decision < MAX_DECISIONS, "fight " + fight + " never ends");
                var now = state;
                var intent = wishes.apply(now).stream().filter(wish -> TacticalRules.refusal(now, wish) == null).findFirst()
                        .orElseGet(TacticalIntent.EndActivation::new);
                state = EncounterOutcomeTest.after(now, CombatScheduler.apply(now, intent, dice));
            }
            outcomes.merge(EncounterOutcome.decide(state).kind(), 1, Integer::sum);
        }
        return outcomes;
    }

    /** The state the writer stores for a frozen fight before initiative. */
    private static EncounterState entering(FrozenEncounter frozen) {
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
                frozen.effects(), 0, frozen.objectives());
    }

    /** Compile the bundled bytes of a sample and project its combat rules. */
    private static CombatRules rules(Sample sample) throws Exception {
        return EncounterPack.rules(new PackStaging(PackStaging.Limits.standard())
                .directory(Path.of(SampleFightsTest.class.getResource(sample.folder).toURI())).files());
    }
}
