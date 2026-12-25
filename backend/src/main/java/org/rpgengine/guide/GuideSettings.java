package org.rpgengine.guide;

import java.time.Duration;
import java.util.Locale;
import java.util.Objects;

import org.rpgengine.inference.InferenceSlot;
import org.springframework.core.env.Environment;

/**
 * Validated settings of the in-game help, read from {@code engine.guide.*}. The default {@link Mode#HELP} spends no quota and
 * sends nothing. A malformed or out-of-range value fails startup with the property name only.
 *
 * @param mode what the help section offers
 * @param slot logical inference slot of a written answer; used in {@link Mode#AI} only
 * @param budget total budget of one written answer, 1..60 whole seconds
 */
public record GuideSettings(Mode mode, InferenceSlot slot, Duration budget) {
    private static final String PREFIX = "engine.guide.";

    /** What the help section offers. */
    public enum Mode {
        /** No help section. */
        OFF,
        /** Topics and lookup, without inference. */
        HELP,
        /** The same, and a written answer: the question and what the character knows go to the configured provider. */
        AI;

        /** @return the lowercase name used in settings and replies */
        public String wire() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** @throws IllegalArgumentException naming an out-of-range setting */
    public GuideSettings {
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(slot, "slot");
        if (budget == null || budget.getNano() != 0 || budget.compareTo(Duration.ofSeconds(1)) < 0
                || budget.compareTo(Duration.ofSeconds(60)) > 0) {
            throw new IllegalArgumentException(PREFIX + "budget-seconds is out of range");
        }
    }

    /** @return the defaults: help without inference, the {@code standard} slot and 30 seconds */
    public static GuideSettings defaults() {
        return new GuideSettings(Mode.HELP, InferenceSlot.STANDARD, Duration.ofSeconds(30));
    }

    /**
     * Read and validate {@code engine.guide.*} over {@link #defaults()}.
     *
     * @param environment Spring environment
     * @return validated settings
     * @throws IllegalArgumentException for a malformed or out-of-range value; the message never quotes it
     */
    public static GuideSettings from(Environment environment) {
        GuideSettings base = defaults();
        Long seconds;
        try {
            seconds = environment.getProperty(PREFIX + "budget-seconds", Long.class, base.budget().toSeconds());
        } catch (RuntimeException malformed) {
            // A conversion failure quotes the value; report the property only.
            throw new IllegalArgumentException(PREFIX + "budget-seconds is out of range");
        }
        // Bounded before the conversion, so an extreme number cannot overflow inside Duration.
        return new GuideSettings(choice(environment, "mode", Mode.class, base.mode()),
                choice(environment, "slot", InferenceSlot.class, base.slot()),
                Duration.ofSeconds(Math.clamp(seconds, 0L, 61L)));
    }

    /** Read one lowercase enumeration name; anything else fails with the property name only. */
    private static <E extends Enum<E>> E choice(Environment environment, String name, Class<E> type, E fallback) {
        String value = environment.getProperty(PREFIX + name, "").strip();
        if (value.isEmpty()) {
            return fallback;
        }
        for (E constant : type.getEnumConstants()) {
            if (constant.name().toLowerCase(Locale.ROOT).equals(value)) {
                return constant;
            }
        }
        throw new IllegalArgumentException(PREFIX + name + " has an unknown value");
    }
}
