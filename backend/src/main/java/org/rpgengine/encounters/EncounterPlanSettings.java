package org.rpgengine.encounters;

import java.time.Duration;
import java.util.Arrays;
import java.util.Objects;

import org.rpgengine.combat.EncounterDifficulty;
import org.rpgengine.inference.InferenceSlot;
import org.springframework.core.env.Environment;

/**
 * Validated limits of optional encounter preparation (P13.2-C.4), read from {@code engine.encounters.*}. Preparation is
 * <b>off by default</b>, because it may spend a runtime task whose result the next command makes useless. An unusable value
 * fails startup with the property name only.
 *
 * @param enabled whether a fight may be asked for and prepared at all
 * @param slot logical inference slot of the proposal task
 * @param budget total budget of one attempt's contract call, including its single repair; it must leave
 *        {@link #WAIT_MARGIN} inside the job lease
 * @param lease preparation-job lease length, 30..300 seconds
 * @param maxAttempts job attempts in total, 1..5; only a snapshot that could not be captured is tried again
 * @param timeToLive how long a queued job stays claimable, 60..86,400 seconds
 * @param priority preparation-job priority, 0..1000; above quest planning by default, because a player is waiting
 * @param difficulty difficulty every fight is planned for
 */
public record EncounterPlanSettings(boolean enabled, InferenceSlot slot, Duration budget, Duration lease, int maxAttempts,
        Duration timeToLive, int priority, EncounterDifficulty difficulty) {
    /** Wait beyond the contract budget for the port's own terminal result. */
    public static final Duration WAIT_MARGIN = Duration.ofSeconds(10);
    private static final String PREFIX = "engine.encounters.";

    /** @throws IllegalArgumentException naming the first out-of-range setting */
    public EncounterPlanSettings {
        Objects.requireNonNull(slot, "slot");
        Objects.requireNonNull(difficulty, "difficulty");
        require(lease != null && !lease.isNegative() && lease.getNano() == 0
                && lease.compareTo(Duration.ofSeconds(30)) >= 0 && lease.compareTo(Duration.ofSeconds(300)) <= 0,
                "lease-seconds");
        require(budget != null && budget.compareTo(Duration.ofSeconds(1)) >= 0
                && budget.compareTo(Duration.ofSeconds(180)) <= 0 && budget.plus(WAIT_MARGIN).compareTo(lease) < 0,
                "budget-seconds");
        require(maxAttempts >= 1 && maxAttempts <= 5, "max-attempts");
        require(timeToLive != null && timeToLive.getNano() == 0 && timeToLive.compareTo(Duration.ofSeconds(60)) >= 0
                && timeToLive.compareTo(Duration.ofDays(1)) <= 0, "time-to-live-seconds");
        require(priority >= 0 && priority <= 1000, "priority");
    }

    /**
     * Defaults: disabled; {@code standard} slot; 60-second budget; 120-second lease; two attempts; ten-minute claim window;
     * priority 500; {@code standard} difficulty.
     *
     * @return the default settings
     */
    public static EncounterPlanSettings defaults() {
        return new EncounterPlanSettings(false, InferenceSlot.STANDARD, Duration.ofSeconds(60), Duration.ofSeconds(120), 2,
                Duration.ofMinutes(10), 500, EncounterDifficulty.STANDARD);
    }

    /** @return these settings with preparation switched on or off */
    public EncounterPlanSettings withEnabled(boolean value) {
        return new EncounterPlanSettings(value, slot, budget, lease, maxAttempts, timeToLive, priority, difficulty);
    }

    /**
     * Read and validate {@code engine.encounters.*} over {@link #defaults()}.
     *
     * @param environment Spring environment
     * @return validated settings
     * @throws IllegalArgumentException for a malformed or out-of-range value
     */
    public static EncounterPlanSettings from(Environment environment) {
        EncounterPlanSettings base = defaults();
        try {
            String slot = environment.getProperty(PREFIX + "slot", base.slot().key());
            String difficulty = environment.getProperty(PREFIX + "difficulty", base.difficulty().wire());
            return new EncounterPlanSettings(
                    environment.getProperty(PREFIX + "enabled", Boolean.class, base.enabled()),
                    Arrays.stream(InferenceSlot.values()).filter(value -> value.key().equals(slot)).findFirst()
                            .orElseThrow(() -> refused("slot")),
                    Duration.ofSeconds(environment.getProperty(PREFIX + "budget-seconds", Long.class,
                            base.budget().toSeconds())),
                    Duration.ofSeconds(environment.getProperty(PREFIX + "lease-seconds", Long.class,
                            base.lease().toSeconds())),
                    environment.getProperty(PREFIX + "max-attempts", Integer.class, base.maxAttempts()),
                    Duration.ofSeconds(environment.getProperty(PREFIX + "time-to-live-seconds", Long.class,
                            base.timeToLive().toSeconds())),
                    environment.getProperty(PREFIX + "priority", Integer.class, base.priority()),
                    Arrays.stream(EncounterDifficulty.values()).filter(value -> value.wire().equals(difficulty)).findFirst()
                            .orElseThrow(() -> refused("difficulty")));
        } catch (RuntimeException malformed) {
            // Conversion failures can quote the value; report only that the preparation settings are invalid.
            if (malformed.getMessage() != null && malformed.getMessage().startsWith(PREFIX)) {
                throw malformed;
            }
            throw new IllegalArgumentException(PREFIX + "* contains a malformed value");
        }
    }

    /** Fail with the property name only. */
    private static void require(boolean valid, String name) {
        if (!valid) {
            throw refused(name);
        }
    }

    private static IllegalArgumentException refused(String name) {
        return new IllegalArgumentException(PREFIX + name + " is out of range");
    }
}
