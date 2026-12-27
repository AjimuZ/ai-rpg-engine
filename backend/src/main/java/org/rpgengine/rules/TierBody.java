package org.rpgengine.rules;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The statistics that decide how hard one opponent is, and the ones each threat tier stands for (P22.16-C, ADR 0110, docs/12
 * section 4). The difficulty of a fight counts the tier and the level an author declares, never the statistics, so a tier has to
 * mean about the same body in every pack.
 *
 * <p>Two bodies are compared in <em>steps</em>. One step is one point of Guard, of armor, of the attack bonus or of average damage,
 * or a quarter of the Health of the tier's body: each moves the share of fights won by about as much. An opponent fits its tier when no
 * statistic is more than {@link #STATISTIC_STEPS} steps away and all of them together, with their signs, no more than
 * {@link #TOTAL_STEPS}. A weak side can therefore make up for a strong one.
 *
 * <p>The comparison is exact integer arithmetic. It assumes the default combat profile and leaves out Resistance, range,
 * penetration, reactions, conditions and what a hit applies, so an opponent that fits may still be harder than its tier. Nothing here
 * changes a fight: the pack compiler warns the author, and that is all.
 *
 * @param health Health maximum
 * @param guard Guard defense
 * @param armor flat armor
 * @param attack best attack bonus, the attribute plus the skill of one attack
 * @param twiceDamage twice the most damage one attack does on average before armor, so half points stay whole; 0 without an attack
 */
public record TierBody(int health, int guard, int armor, int attack, int twiceDamage) {
    /** Threat tiers a pack can declare, from the weakest. */
    public static final List<String> TIERS = List.of("minor", "standard", "elite", "anchor");
    /** Highest level of an opponent. */
    public static final int LEVEL_MAX = 20;
    /** Steps one statistic may lie away from its tier. */
    public static final int STATISTIC_STEPS = 2;
    /** Steps all statistics together may lie away from their tier. */
    public static final int TOTAL_STEPS = 1;

    /** One compared statistic. */
    public enum Statistic {
        HEALTH, GUARD, ARMOR, ATTACK, DAMAGE
    }

    /**
     * The body of a tier. It grows with the level about as fast as a character who spends every point on fighting, so an opponent of
     * the party's own level stays about as hard at every level:
     * a tenth of the first Health with each level, one Guard at levels 2, 4, 6, 8, 10 and 14, one attack bonus at levels 4, 8, 12
     * and 16, and one point of damage at levels 3, 6, 9, 12 and 15. Armor does not grow.
     *
     * @param tier one of {@link #TIERS}
     * @param level 1..{@link #LEVEL_MAX}
     * @return the statistics the tier stands for at that level
     * @throws IllegalArgumentException for an unknown tier or a level out of range
     */
    public static TierBody of(String tier, int level) {
        if (level < 1 || level > LEVEL_MAX) {
            throw new IllegalArgumentException("level must be within 1.." + LEVEL_MAX);
        }
        var first = switch (tier) {
            case "minor" -> new TierBody(9, 12, 0, 1, 9);
            case "standard" -> new TierBody(14, 12, 1, 2, 11);
            case "elite" -> new TierBody(21, 13, 1, 3, 11);
            case "anchor" -> new TierBody(28, 13, 1, 3, 13);
            default -> throw new IllegalArgumentException("unknown threat tier " + tier);
        };
        return new TierBody(first.health * (9 + level) / 10, first.guard + Math.min(5, level / 2) + (level >= 14 ? 1 : 0),
                first.armor, first.attack + Math.min(4, level / 4), first.twiceDamage + 2 * Math.min(5, level / 3));
    }

    /**
     * @param tier the body this one is measured against
     * @return the statistics more than {@link #STATISTIC_STEPS} steps away from it, in the order of {@link Statistic}
     */
    public List<Statistic> strays(TierBody tier) {
        var strays = new ArrayList<Statistic>();
        for (Statistic statistic : Statistic.values()) {
            if (Math.abs(parts(statistic, tier)) > STATISTIC_STEPS * step(tier)) {
                strays.add(statistic);
            }
        }
        return strays;
    }

    /**
     * @param tier the body this one is measured against
     * @return 1 when all statistics together make it harder by more than {@link #TOTAL_STEPS} steps, -1 when they make it easier by
     *         more, otherwise 0
     */
    public int lean(TierBody tier) {
        int total = 0;
        for (Statistic statistic : Statistic.values()) {
            total += parts(statistic, tier);
        }
        return Math.abs(total) <= TOTAL_STEPS * step(tier) ? 0 : Integer.signum(total);
    }

    /**
     * @param statistic one statistic
     * @return its value as an author reads it; average damage may end in a half
     */
    public String shown(Statistic statistic) {
        return switch (Objects.requireNonNull(statistic, "statistic")) {
            case HEALTH -> Integer.toString(health);
            case GUARD -> Integer.toString(guard);
            case ARMOR -> Integer.toString(armor);
            case ATTACK -> Integer.toString(attack);
            case DAMAGE -> twiceDamage / 2 + (twiceDamage % 2 == 0 ? "" : ".5");
        };
    }

    /** One step in the unit of {@link #parts}: twice the tier's Health, which makes a quarter of it and half a damage point whole. */
    private static int step(TierBody tier) {
        return 2 * tier.health;
    }

    /** How far a statistic lies above the tier's, in parts of a {@link #step}; negative below it. */
    private int parts(Statistic statistic, TierBody tier) {
        return switch (statistic) {
            case HEALTH -> 8 * (health - tier.health);
            case GUARD -> (guard - tier.guard) * step(tier);
            case ARMOR -> (armor - tier.armor) * step(tier);
            case ATTACK -> (attack - tier.attack) * step(tier);
            case DAMAGE -> (twiceDamage - tier.twiceDamage) * tier.health;
        };
    }
}
