package org.rpgengine.inference.contract;

/**
 * How a person can meet the words said to them (P22.6-C, ADR 0082). The engine offers two or three of these, computed from the bond,
 * from what the player's character last did to the person and from the card, and a reply names the one it takes.
 */
public enum CharacterStance {
    /** Closer than the person usually is. */
    WARM("warm"),
    /** The person's ordinary manner. */
    PLAIN("plain"),
    /** Says little and keeps a distance. */
    GUARDED("guarded"),
    /** Shows that something is wrong between them. */
    COLD("cold"),
    /** Holds to something the person refuses, whatever is offered. */
    REFUSING("refusing");

    private final String wire;

    /** @param wire the lowercase name of the context and the output */
    CharacterStance(String wire) {
        this.wire = wire;
    }

    /** @return the lowercase wire name */
    public String wire() {
        return wire;
    }
}
