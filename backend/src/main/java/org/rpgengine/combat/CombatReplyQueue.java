package org.rpgengine.combat;

import java.util.UUID;

/**
 * Where a committed step of a fight goes when a participant could answer it (P12.4-C.1, docs/adr/0069). The command pipeline
 * announces every committed tactical operation and does not wait: whether anybody answers, and what, is presentation that no
 * rule reads.
 */
@FunctionalInterface
public interface CombatReplyQueue {
    /** Nobody answers; the committed events and their sentences are all the player sees. */
    CombatReplyQueue NONE = (adventure, campaign, operation, revision, intent) -> { };

    /**
     * Announce one tactical operation right after its commit. The caller holds no transaction and no lock, and treats a failure
     * as silence, because the operation has already happened.
     *
     * @param adventure adventure of the campaign
     * @param campaign campaign of the fight
     * @param operation the committed operation
     * @param revision the revision it committed
     * @param intent what the player did
     */
    void committed(UUID adventure, UUID campaign, UUID operation, long revision, TacticalIntent intent);
}
