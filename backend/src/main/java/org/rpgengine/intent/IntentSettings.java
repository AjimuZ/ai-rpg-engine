package org.rpgengine.intent;

import java.time.Duration;
import java.util.Locale;
import java.util.Objects;

import org.rpgengine.inference.InferenceSlot;
import org.springframework.core.env.Environment;

/**
 * Validated settings of free-text interpretation, read from {@code engine.intent.*}. It is on by default, because words are
 * interpreted only when the player asks for it and nothing happens before a confirmation. The list of possible actions never
 * depends on it. A malformed or out-of-range value fails startup with the property name only.
 *
 * @param enabled whether a draft may be interpreted
 * @param slot logical inference slot that interprets
 * @param budget total time of one interpretation, queueing and the single repair included, 10..180 whole seconds
 * @param retention how long a finished interpretation can still be read or answered, 60..3600 whole seconds
 * @param capacity most interpretations held in memory, 1..1024
 */
public record IntentSettings(boolean enabled, InferenceSlot slot, Duration budget, Duration retention, int capacity) {
    private static final String PREFIX = "engine.intent.";

    /** @throws IllegalArgumentException naming the first out-of-range setting */
    public IntentSettings {
        Objects.requireNonNull(slot, "slot");
        requireSeconds(budget, 10, 180, "budget-seconds");
        requireSeconds(retention, 60, 3600, "retention-seconds");
        if (capacity < 1 || capacity > 1024) {
            throw outOfRange("capacity");
        }
    }

    /** @return the defaults: on, the {@code light} slot, 60 seconds, ten minutes and 64 interpretations */
    public static IntentSettings defaults() {
        return new IntentSettings(true, InferenceSlot.LIGHT, Duration.ofSeconds(60), Duration.ofSeconds(600), 64);
    }

    /**
     * Read and validate {@code engine.intent.*} over {@link #defaults()}. A blank value counts as absent, as Compose passes one.
     *
     * @param environment Spring environment
     * @return validated settings
     * @throws IllegalArgumentException for a malformed or out-of-range value; the message never quotes it
     */
    public static IntentSettings from(Environment environment) {
        IntentSettings base = defaults();
        return new IntentSettings(enabled(environment, base.enabled()), slot(environment, base.slot()),
                Duration.ofSeconds(number(environment, "budget-seconds", base.budget().toSeconds())),
                Duration.ofSeconds(number(environment, "retention-seconds", base.retention().toSeconds())),
                number(environment, "capacity", base.capacity()));
    }

    /** Read a switch written as {@code true} or {@code false}. */
    private static boolean enabled(Environment environment, boolean fallback) {
        return switch (text(environment, "enabled").toLowerCase(Locale.ROOT)) {
            case "" -> fallback;
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException(PREFIX + "enabled has an unknown value");
        };
    }

    /** Read one lowercase slot name. */
    private static InferenceSlot slot(Environment environment, InferenceSlot fallback) {
        String value = text(environment, "slot");
        if (value.isEmpty()) {
            return fallback;
        }
        for (InferenceSlot slot : InferenceSlot.values()) {
            if (slot.name().toLowerCase(Locale.ROOT).equals(value)) {
                return slot;
            }
        }
        throw new IllegalArgumentException(PREFIX + "slot has an unknown value");
    }

    /** Read a whole number; anything else is out of every range. */
    private static int number(Environment environment, String name, long fallback) {
        String value = text(environment, name);
        try {
            return value.isEmpty() ? Math.toIntExact(fallback) : Integer.parseInt(value);
        } catch (NumberFormatException malformed) {
            throw outOfRange(name);
        }
    }

    private static String text(Environment environment, String name) {
        return environment.getProperty(PREFIX + name, "").strip();
    }

    private static void requireSeconds(Duration value, long least, long most, String name) {
        if (value == null || value.getNano() != 0 || value.toSeconds() < least || value.toSeconds() > most) {
            throw outOfRange(name);
        }
    }

    private static IllegalArgumentException outOfRange(String name) {
        return new IllegalArgumentException(PREFIX + name + " is out of range");
    }
}
