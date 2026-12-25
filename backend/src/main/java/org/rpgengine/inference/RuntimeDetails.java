package org.rpgengine.inference;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;

/**
 * What one adapter can say about its runtime beyond {@link RuntimeStatus}, for the owner's status view. It
 * never holds an account identity, a path, an endpoint or text of the runtime.
 *
 * @param version runtime version the adapter was written for, known before any connection
 * @param signIn one of {@link #SIGN_IN_STATES}, or null when the adapter does not know or has no sign-in
 * @param loginExpiresAt when the stored sign-in ends, or null when unknown
 * @param unavailableUntil when a usage limit is expected to end, or null when nothing holds the runtime or
 *        the end is unknown
 * @param estimatedCostMicroUsd the runtime's own estimate of what was billed since the engine started, in
 *        millionths of a US dollar, or null when it gives none
 */
public record RuntimeDetails(String version, String signIn, Instant loginExpiresAt, Instant unavailableUntil,
        Long estimatedCostMicroUsd) {
    /** The closed set of sign-in words; {@code api-key} means that no sign-in is used. */
    public static final Set<String> SIGN_IN_STATES = Set.of("signed-in", "signed-out", "unsupported", "api-key", "unknown");

    /** Require a version, a known sign-in word and a non-negative estimate. */
    public RuntimeDetails {
        Objects.requireNonNull(version, "version");
        if (signIn != null && !SIGN_IN_STATES.contains(signIn)) {
            throw new IllegalArgumentException("unknown sign-in state");
        }
        if (estimatedCostMicroUsd != null && estimatedCostMicroUsd < 0) {
            throw new IllegalArgumentException("the estimate must not be negative");
        }
    }

    /** @return the details of a runtime that reports nothing but its version */
    public static RuntimeDetails ofVersion(String version) {
        return new RuntimeDetails(version, null, null, null, null);
    }
}
