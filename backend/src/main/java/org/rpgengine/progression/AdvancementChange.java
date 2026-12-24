package org.rpgengine.progression;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * One committed change of an actor's advancement record (P13.6-B). It is either an award, which raises the standing and pool
 * maxima, or a purchase, which spends points on exactly one part of the build. It carries results, not reasons: whoever
 * plans it has already applied {@link Advancement}.
 *
 * @param actorId the actor whose record changes
 * @param expectedRowVersion version of the {@code character_state} row the change was planned on
 * @param after the whole standing after the change
 * @param attributes the whole base attribute map after a purchase, or null when it does not change
 * @param skills the whole rank map after a purchase, or null when it does not change
 * @param unlocked canonical ID of the ability a purchase learns, or null
 * @param maxima pool maxima an award raises; empty for a purchase
 */
public record AdvancementChange(UUID actorId, long expectedRowVersion, Advancement.Standing after,
        Map<String, Integer> attributes, Map<String, Integer> skills, String unlocked, List<Maximum> maxima) {
    /** Most pools one award raises: Health and Focus. */
    public static final int MAX_MAXIMA = 2;

    /**
     * A pool's new maximum. Its minimum and current value do not change, because advancement is not a refill.
     *
     * @param resourceId the pool
     * @param expectedRowVersion version of the pool's row the award was planned on
     * @param maximum the new maximum
     */
    public record Maximum(UUID resourceId, long expectedRowVersion, long maximum) {
        /** Require the pool and a non-negative version and maximum. */
        public Maximum {
            Objects.requireNonNull(resourceId, "resourceId");
            if (expectedRowVersion < 0 || maximum < 0) {
                throw new IllegalArgumentException("a pool's version and maximum are not negative");
            }
        }
    }

    /** Freeze the parts; at most one part of the build changes, and never together with a raised pool. */
    public AdvancementChange {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(after, "after");
        attributes = attributes == null ? null : Map.copyOf(attributes);
        skills = skills == null ? null : Map.copyOf(skills);
        maxima = List.copyOf(maxima);
        int bought = (attributes == null ? 0 : 1) + (skills == null ? 0 : 1) + (unlocked == null ? 0 : 1);
        if (expectedRowVersion < 0 || bought > 1 || bought == 1 && !maxima.isEmpty()) {
            throw new IllegalArgumentException("a change is one award or one purchase of an existing record");
        }
        if (maxima.size() > MAX_MAXIMA || maxima.stream().map(Maximum::resourceId).distinct().count() != maxima.size()) {
            throw new IllegalArgumentException("an award raises at most " + MAX_MAXIMA + " different pools");
        }
    }

    /** @return whether the change buys something, rather than recording earned experience */
    public boolean purchase() {
        return attributes != null || skills != null || unlocked != null;
    }
}
