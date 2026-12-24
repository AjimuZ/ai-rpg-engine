package org.rpgengine.inference;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * What the owner configured in the gateway for hosted APIs and owner-run endpoints: which destinations exist, whether
 * each has its key, and how much of its call budget is used. Never an address, a header or a key: the gateway reports
 * none, and nothing here has a place for one.
 */
public interface HostedDestinations {
    /** Whether the gateway holds the credential of a destination. */
    enum Key {
        /** The key file was read when the gateway started. */
        READY,
        /** A key is configured and could not be read. */
        MISSING,
        /** The destination needs no key. */
        NONE
    }

    /**
     * Calls of one budget period.
     *
     * @param cap calls the owner allows in the period
     * @param used calls already counted, or null when the gateway cannot read its count
     */
    record Usage(long cap, Long used) {
        /** @throws IllegalArgumentException for a negative number */
        public Usage {
            if (cap < 0 || (used != null && used < 0)) {
                throw new IllegalArgumentException("inconsistent usage");
            }
        }
    }

    /**
     * One configured destination.
     *
     * @param id its name, which is the name of the backend that uses it
     * @param protocol protocol the gateway speaks to it, or null for a plain destination
     * @param key state of its credential
     * @param daily calls of the current UTC day, or null without a budget
     * @param monthly calls of the current UTC month, or null without a budget
     */
    record Destination(String id, String protocol, Key key, Usage daily, Usage monthly) {
        private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9-]{0,63}");

        /** @throws IllegalArgumentException for a malformed name or half a budget */
        public Destination {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(key, "key");
            if (!ID.matcher(id).matches() || (protocol != null && !ID.matcher(protocol).matches())
                    || (daily == null) != (monthly == null)) {
                throw new IllegalArgumentException("inconsistent destination");
            }
        }
    }

    /**
     * Ask the gateway now. Bounded by the control timeout of the implementation and free of charge.
     *
     * @return the configured destinations, possibly none; empty when the gateway gave no usable answer
     */
    Optional<List<Destination>> read();

    /**
     * Ask the gateway now whether a backend has its own destination there: one with the backend's name and protocol, and
     * with its key when it needs one.
     *
     * @param backend protocol adapter name
     * @return {@code gateway-unreachable}, {@code destination-not-configured}, {@code destination-protocol-mismatch} or
     *         {@code key-missing}, or empty when nothing stands in the way of a call
     */
    default Optional<String> problem(String backend) {
        return problem(read(), backend);
    }

    /**
     * The same verdict over a status that was already read, for a caller that judges several backends at once.
     *
     * @param configured what {@link #read} returned
     * @param backend protocol adapter name
     * @return as {@link #problem(String)}
     */
    static Optional<String> problem(Optional<List<Destination>> configured, String backend) {
        if (configured.isEmpty()) {
            return Optional.of("gateway-unreachable");
        }
        Optional<Destination> own = configured.get().stream().filter(destination -> destination.id().equals(backend))
                .findFirst();
        if (own.isEmpty()) {
            return Optional.of("destination-not-configured");
        }
        if (!backend.equals(own.get().protocol())) {
            return Optional.of("destination-protocol-mismatch");
        }
        return own.get().key() == Key.MISSING ? Optional.of("key-missing") : Optional.empty();
    }
}
