package org.rpgengine.combat;

import java.util.UUID;

/** Opens the {@link CombatTactics} of one operation (P12.3-B), so that its choices share one time allowance and one binding. */
@FunctionalInterface
public interface CombatTacticsSource {
    /** Every operation uses the scheduler's own tactic. */
    CombatTacticsSource FIXED = (adventure, campaign, operation) -> CombatTactics.FIXED;

    /**
     * Open the tactics of one operation. Cheap and without side effects: anything to read is read at the first choice, which most
     * operations never reach.
     *
     * @param adventure adventure of the campaign
     * @param campaign campaign the operation belongs to
     * @param operation the operation
     * @return the tactics to resolve the operation with, never null
     */
    CombatTactics open(UUID adventure, UUID campaign, UUID operation);
}
