package org.rpgengine.campaign;

/** Typed public creation failures; messages contain no private content or storage diagnostics. */
public final class CampaignCreationFailure extends IllegalArgumentException {
    private final Kind kind;

    /** Retain a trusted failure category; null categories fail construction. */
    public CampaignCreationFailure(Kind kind) {
        super(java.util.Objects.requireNonNull(kind, "kind").name());
        this.kind = kind;
    }

    /** Return the safe category for transport mapping; never fails. */
    public Kind kind() { return kind; }

    /** Failures that are distinct from illegal character choices. */
    public enum Kind {
        /** The adventure or its content is missing or not the owner's. */
        SCOPE_UNAVAILABLE,
        /** The request identity was already used with another payload. */
        REQUEST_CONFLICT,
        /** The content is intact, but no campaign can hold what it declares. Repeating the request cannot help. */
        CONTENT_UNSUPPORTED
    }
}
