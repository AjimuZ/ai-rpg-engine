package org.rpgengine.world;

import java.util.Map;

/**
 * Whether a person of the world is there (P22.6-A, ADR 0080). It is a fact of the world, not something the player knows: the player
 * learns of a change by being there or from somebody.
 */
public enum LifeStatus {
    /** Lives its life: it follows its routine, travels, trades and talks. */
    ACTIVE("active"),
    /** Gone from every place of the adventure, until something brings it back. */
    AWAY("away"),
    /** Held in one place: it can be spoken to there, and does not leave, trade or send news. */
    CAPTIVE("captive"),
    /** Dead, and nothing changes that. */
    DEAD("dead");

    private final String token;

    LifeStatus(String token) {
        this.token = token;
    }

    /** @return the authored spelling used in pack files and event payloads */
    public String token() {
        return token;
    }

    /** @return whether somebody with this status is in a place, where others can meet them */
    public boolean placed() {
        return this == ACTIVE || this == CAPTIVE;
    }

    /**
     * @param token authored spelling
     * @return the status it names
     * @throws IllegalArgumentException for any other spelling; the compiler refuses those first
     */
    public static LifeStatus of(String token) {
        for (LifeStatus status : values()) {
            if (status.token.equals(token)) {
                return status;
            }
        }
        throw new IllegalArgumentException("unknown life status");
    }

    /**
     * @param npc validated data of an NPC definition
     * @return the status a new campaign starts the person with
     */
    public static LifeStatus start(Map<?, ?> npc) {
        return npc.get("life") instanceof Map<?, ?> life && life.get("starts") instanceof String starts ? of(starts) : ACTIVE;
    }
}
