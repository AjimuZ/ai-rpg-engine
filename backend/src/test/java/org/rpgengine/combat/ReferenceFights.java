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
import org.rpgengine.rules.TierBody;
import org.rpgengine.rules.ZoneGraph;

/**
 * The party, the opponents and the policies every balance check fights with (P22.16-A, docs/15 section 6). The party is the
 * assumption behind each count: whoever changes it changes what the counts mean. The opponents are the bodies the engine measures
 * the threat tiers by ({@link TierBody}, P22.16-C).
 *
 * <p>Everybody has the same level and fights under the default profile, in two open zones one edge apart: the party in {@code near},
 * the opponents in {@code far}. Nobody has cover, a reaction beside Brace, Focus or an effect.
 *
 * <ul>
 *   <li><b>Party.</b> The player and each ally begin with 2 in all four roles, which is the whole creation budget, skill 2 with a
 *       {@code 1d6 + force} weapon that permits a strong hit, armor 1 and 18 Health. Each level gives 2 Health. The attribute
 *       points go to force and finesse in turns, the training points to the skill. Only the player has {@link #RECOVERY}, which
 *       heals 2 for one action point every second round at every level.</li>
 *   <li><b>Opponents.</b> See {@link #opponent}.</li>
 * </ul>
 */
final class ReferenceFights {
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
        return fight(party, 1, roster);
    }

    /**
     * Freeze one reference fight as a fight entered now, everybody at one level.
     *
     * @param party the player and the allies together, at least 1
     * @param level level of the party and of its opponents
     * @param roster the opponents in roster order
     * @return the encounter at entry, everybody unhurt
     */
    static FrozenEncounter fight(int party, int level, List<Threat> roster) {
        int health = 16 + 2 * level;
        // One attribute point on every even level, force first, and no attribute above 6; one training point a level, rank n for n.
        int force = 2 + Math.min(4, (level / 2 + 1) / 2);
        int finesse = 2 + Math.min(4, level / 4);
        int skill = 2 + (level >= 4 ? 1 : 0) + (level >= 8 ? 1 : 0) + (level >= 13 ? 1 : 0);
        var zones = new TreeMap<String, ZoneGraph.Zone>();
        for (String zone : List.of(NEAR, FAR)) {
            zones.put(zone, new ZoneGraph.Zone(zone, Set.of(), ZoneGraph.Cover.NONE, false, 0));
        }
        var space = new ZoneGraph(zones, List.of(new ZoneGraph.Edge(NEAR, FAR, false, false),
                new ZoneGraph.Edge(FAR, NEAR, false, false)));
        var participants = new ArrayList<Participant>();
        for (int ally = 1; ally < party; ally++) {
            participants.add(new Participant("ally-" + ally, Side.ALLY, NEAR, null, Threat.STANDARD,
                    new EncounterTemplate.Stats(health, 0, 10 + finesse, 12, 1, roles(force, finesse, 2, 2)),
                    List.of(attack(WEAPON, skill, 6, 0, true))));
        }
        for (Threat threat : roster) {
            participants.add(opponent(threat.wire() + "-" + (participants.size() + 1), threat, level));
        }
        var template = new EncounterTemplate("reference-fight", "reference", "field", space, NEAR, Set.of(), participants,
                List.of(new EncounterObjective("win", EncounterObjective.Kind.DEFEAT_HOSTILES, null, null, 0)),
                OpeningPolicy.INITIATIVE);
        var attributes = new HashMap<String, Long>();
        ATTRIBUTES.values().forEach(attribute -> attributes.put(attribute, 2L));
        attributes.put(ATTRIBUTES.get("force"), (long) force);
        attributes.put(ATTRIBUTES.get("finesse"), (long) finesse);
        var library = new FrozenEncounter.Library(
                Map.of(WEAPON, new EncounterGear(0, 0, SKILL, attack(WEAPON, 0, 6, 0, true)), ARMOR, new EncounterGear(0, 1, null, null)),
                Map.of(), Map.of(RECOVERY, recovery()), Map.of());
        return FrozenEncounter.freeze(new UUID(0, 22), template,
                CombatProfile.resolve("reference", ATTRIBUTES, "health", null, Map.of()),
                new FrozenEncounter.PlayerFacts(new UUID(0, 16), attributes, new FrozenEncounter.Pool(health, health), null,
                        List.of(WEAPON, ARMOR), Set.of(), Map.of(SKILL, (long) skill), Set.of(RECOVERY)),
                null, library);
    }

    /**
     * One opponent with exactly the body of its tier and level, finesse and insight 1. Its attack is one die, four sides for a minor
     * and eight for an anchor, otherwise six, plus what the average damage still needs. None permits a strong hit, so no
     * single blow decides a fight.
     */
    private static Participant opponent(String id, Threat threat, int level) {
        var body = TierBody.of(threat.wire(), level);
        int force = (body.attack() + 1) / 2;
        int sides = threat == Threat.MINOR ? 4 : threat == Threat.ANCHOR ? 8 : 6;
        int flat = (body.twiceDamage() - sides - 1) / 2 - force;
        return new Participant(id, Side.HOSTILE, FAR, null, threat,
                new EncounterTemplate.Stats(body.health(), 0, body.guard(), 11, body.armor(), roles(force, 1, 1, 1)),
                List.of(attack("club", body.attack() - force, sides, flat, false)));
    }

    /** A melee attack of one die plus force and a fixed part. */
    private static CombatAttack attack(String id, int skill, int sides, int flat, boolean strongHit) {
        return new CombatAttack(id, "force", skill, 1, sides, "force", flat, 0, 0, CombatAttack.Defense.GUARD, strongHit, null);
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
