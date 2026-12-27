package org.rpgengine.combat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

import org.rpgengine.combat.EncounterTemplate.Participant;
import org.rpgengine.combat.EncounterTemplate.Side;
import org.rpgengine.combat.EncounterTemplate.Threat;
import org.rpgengine.rules.CombatProfile;
import org.rpgengine.rules.ZoneGraph;

/**
 * The party, the opponents and the policies every balance check fights with (P22.16-A, docs/15 section 6). The engine defines no
 * body for a threat tier, so these are the assumption behind each count: whoever changes one changes what the counts mean.
 *
 * <p>Everybody is level 1 and fights under the default profile, in two open zones one edge apart: the party in {@code near}, the
 * opponents in {@code far}. Nobody has cover, a reaction beside Brace, Focus or an effect.
 *
 * <ul>
 *   <li><b>Party.</b> The player and each ally have 2 in all four roles, which is the whole creation budget, skill 2 with a
 *       {@code 1d6 + force} weapon that permits a strong hit, armor 1 and {@link #HEALTH} Health. Only the player has
 *       {@link #RECOVERY}, which heals 2 for one action point every second round.</li>
 *   <li><b>Opponents.</b> See {@link #opponent}; the standard one is the raider of the first sample.</li>
 * </ul>
 */
final class ReferenceFights {
    /** Health of the player and of each ally. */
    static final int HEALTH = 18;
    /** The player's ability to recover. */
    static final String RECOVERY = "second-wind";
    private static final String NEAR = "near";
    private static final String FAR = "far";
    private static final String WEAPON = "training-blade";
    private static final String ARMOR = "training-mail";
    private static final String SKILL = "blades";
    /** The attribute of the fixture's vocabulary behind each role. */
    private static final Map<String, String> ATTRIBUTES = Map.of("force", "brawn", "finesse", "grace", "insight", "wits",
            "resolve", "nerve");

    /**
     * Stay on one opponent until it falls, the first standing one in roster order; close in when nobody is in the player's zone;
     * recover when hurt; Guard with what is left.
     */
    static final FightLab.Policy STEADY = state -> wishes(state, true);
    /** The same without ever recovering. */
    static final FightLab.Policy WITHOUT_RECOVERY = state -> wishes(state, false);

    /** Static fixture only. */
    private ReferenceFights() {
    }

    /**
     * Freeze one reference fight under chosen combat rules.
     *
     * @param party the player and the allies together, at least 1
     * @param roster the opponents in roster order
     * @param revision the rules it is played with
     * @return the encounter at entry, everybody unhurt
     */
    static FrozenEncounter fight(int party, List<Threat> roster, CombatRevision revision) {
        var now = fight(party, roster);
        return new FrozenEncounter(now.id(), now.templateId(), now.location(), now.profile(), now.zones(), now.escapeZones(),
                now.objectives(), now.opening(), now.openingTarget(), now.participants(), now.actions(), now.effects(),
                now.disengagement(), revision);
    }

    /**
     * Freeze one reference fight as a fight entered now.
     *
     * @param party the player and the allies together, at least 1
     * @param roster the opponents in roster order; the engine admits at most the party size plus two, and eight bodies beside
     *        the player
     * @return the encounter at entry, everybody unhurt
     */
    static FrozenEncounter fight(int party, List<Threat> roster) {
        var zones = new TreeMap<String, ZoneGraph.Zone>();
        for (String zone : List.of(NEAR, FAR)) {
            zones.put(zone, new ZoneGraph.Zone(zone, Set.of(), ZoneGraph.Cover.NONE, false, 0));
        }
        var space = new ZoneGraph(zones, List.of(new ZoneGraph.Edge(NEAR, FAR, false, false),
                new ZoneGraph.Edge(FAR, NEAR, false, false)));
        var participants = new ArrayList<Participant>();
        for (int ally = 1; ally < party; ally++) {
            participants.add(new Participant("ally-" + ally, Side.ALLY, NEAR, null, Threat.STANDARD,
                    new EncounterTemplate.Stats(HEALTH, 0, 12, 12, 1, roles(2, 2, 2, 2)), List.of(attack(WEAPON, 2, 6, true))));
        }
        for (Threat threat : roster) {
            participants.add(opponent(threat.wire() + "-" + (participants.size() + 1), threat));
        }
        var template = new EncounterTemplate("reference-fight", "reference", "field", space, NEAR, Set.of(), participants,
                List.of(new EncounterObjective("win", EncounterObjective.Kind.DEFEAT_HOSTILES, null, null, 0)),
                OpeningPolicy.INITIATIVE);
        var attributes = new HashMap<String, Long>();
        ATTRIBUTES.values().forEach(attribute -> attributes.put(attribute, 2L));
        var library = new FrozenEncounter.Library(
                Map.of(WEAPON, new EncounterGear(0, 0, SKILL, attack(WEAPON, 0, 6, true)), ARMOR, new EncounterGear(0, 1, null, null)),
                Map.of(), Map.of(RECOVERY, recovery()), Map.of());
        return FrozenEncounter.freeze(new UUID(0, 22), template,
                CombatProfile.resolve("reference", ATTRIBUTES, "health", null, Map.of()),
                new FrozenEncounter.PlayerFacts(new UUID(0, 16), attributes, new FrozenEncounter.Pool(HEALTH, HEALTH), null,
                        List.of(WEAPON, ARMOR), Set.of(), Map.of(SKILL, 2L), Set.of(RECOVERY)),
                null, library);
    }

    /** One opponent of a tier; none of them permits a strong hit, so no single blow decides a fight. */
    private static Participant opponent(String id, Threat threat) {
        return switch (threat) {
            case MINOR -> opponent(id, threat, new EncounterTemplate.Stats(7, 0, 11, 10, 0, roles(1, 1, 1, 0)), 0, 4);
            case STANDARD -> opponent(id, threat, new EncounterTemplate.Stats(14, 0, 12, 11, 1, roles(1, 1, 1, 1)), 1, 6);
            case ELITE -> opponent(id, threat, new EncounterTemplate.Stats(22, 0, 13, 12, 1, roles(2, 2, 1, 2)), 1, 6);
            case ANCHOR -> opponent(id, threat, new EncounterTemplate.Stats(34, 0, 13, 13, 2, roles(2, 2, 2, 3)), 2, 8);
        };
    }

    private static Participant opponent(String id, Threat threat, EncounterTemplate.Stats stats, int skill, int sides) {
        return new Participant(id, Side.HOSTILE, FAR, null, threat, stats, List.of(attack("club", skill, sides, false)));
    }

    /** A melee attack of one die plus force. */
    private static CombatAttack attack(String id, int skill, int sides, boolean strongHit) {
        return new CombatAttack(id, "force", skill, 1, sides, "force", 0, 0, 0, CombatAttack.Defense.GUARD, strongHit, null);
    }

    /** Heals 2 for one action point every second round, like the recovery ability of both samples. */
    private static CombatAbility recovery() {
        return new CombatAbility(RECOVERY, 1, CombatAbility.Limit.NONE, 2, 0, CombatAbility.Targets.SELF, 1, 0,
                List.of(new CombatAbility.Operation(CombatAbility.Kind.HEAL, 0, 0, null, 2, 0, null, false)));
    }

    private static Map<String, Integer> roles(int force, int finesse, int insight, int resolve) {
        return Map.of("force", force, "finesse", finesse, "insight", insight, "resolve", resolve);
    }

    private static List<TacticalIntent> wishes(EncounterState state, boolean recovers) {
        var player = state.player();
        var standing = state.participants().stream()
                .filter(other -> player.opposes(other) && other.status() == EncounterState.Status.ACTIVE).toList();
        var wishes = new ArrayList<TacticalIntent>();
        var close = standing.stream().filter(other -> other.zone().equals(player.zone())).findFirst();
        if (close.isPresent()) {
            wishes.add(new TacticalIntent.Strike(WEAPON, close.get().id()));
        } else {
            wishes.add(new TacticalIntent.MoveZone(standing.getFirst().zone()));
        }
        if (recovers && player.health() < player.healthMax()) {
            wishes.add(new TacticalIntent.UseAbility(RECOVERY, List.of()));
        }
        wishes.add(new TacticalIntent.Guard());
        return wishes;
    }
}
