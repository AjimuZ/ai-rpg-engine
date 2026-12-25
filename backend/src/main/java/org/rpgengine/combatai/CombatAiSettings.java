package org.rpgengine.combatai;

import java.time.Duration;
import java.util.Arrays;
import java.util.Objects;

import org.rpgengine.inference.InferenceSlot;
import org.springframework.core.env.Environment;

/**
 * Validated limits of runtime assistance in a fight (P12.3-B.2), read from {@code engine.combat.ai.*}. Assistance is
 * <b>off by default</b>, because each choice makes the player wait for a runtime. An unusable value fails startup with the
 * property name only.
 *
 * @param tactics whether a runtime is asked for the choices of non-player participants
 * @param tacticSlot logical inference slot of a tactic choice
 * @param tacticDecision longest wait for one choice, including its single repair, 1..30 seconds
 * @param tacticOperation longest wait for all the choices of one operation, 1..60 seconds and not below {@code tacticDecision};
 *        with the advisor's margin it stays far below the mutation lease, which nothing renews
 */
public record CombatAiSettings(boolean tactics, InferenceSlot tacticSlot, Duration tacticDecision, Duration tacticOperation) {
    private static final String PREFIX = "engine.combat.ai.";

    /** @throws IllegalArgumentException naming the first out-of-range setting */
    public CombatAiSettings {
        Objects.requireNonNull(tacticSlot, "tacticSlot");
        require(within(tacticDecision, 30), "tactics.decision-seconds");
        require(within(tacticOperation, 60) && tacticOperation.compareTo(tacticDecision) >= 0, "tactics.operation-seconds");
    }

    /**
     * Defaults: disabled; {@code light} slot; 15 seconds for one choice and 30 for one operation.
     *
     * @return the default settings
     */
    public static CombatAiSettings defaults() {
        return new CombatAiSettings(false, InferenceSlot.LIGHT, Duration.ofSeconds(15), Duration.ofSeconds(30));
    }

    /** @return these settings with tactic choices switched on or off */
    public CombatAiSettings withTactics(boolean value) {
        return new CombatAiSettings(value, tacticSlot, tacticDecision, tacticOperation);
    }

    /**
     * Read and validate {@code engine.combat.ai.*} over {@link #defaults()}.
     *
     * @param environment Spring environment
     * @return validated settings
     * @throws IllegalArgumentException for a malformed or out-of-range value
     */
    public static CombatAiSettings from(Environment environment) {
        CombatAiSettings base = defaults();
        try {
            String slot = environment.getProperty(PREFIX + "tactics.slot", base.tacticSlot().key());
            return new CombatAiSettings(
                    environment.getProperty(PREFIX + "tactics.enabled", Boolean.class, base.tactics()),
                    Arrays.stream(InferenceSlot.values()).filter(value -> value.key().equals(slot)).findFirst()
                            .orElseThrow(() -> refused("tactics.slot")),
                    Duration.ofSeconds(environment.getProperty(PREFIX + "tactics.decision-seconds", Long.class,
                            base.tacticDecision().toSeconds())),
                    Duration.ofSeconds(environment.getProperty(PREFIX + "tactics.operation-seconds", Long.class,
                            base.tacticOperation().toSeconds())));
        } catch (RuntimeException malformed) {
            // Conversion failures can quote the value; report only that the assistance settings are invalid.
            if (malformed.getMessage() != null && malformed.getMessage().startsWith(PREFIX)) {
                throw malformed;
            }
            throw new IllegalArgumentException(PREFIX + "* contains a malformed value");
        }
    }

    /** @return whether the duration is 1..{@code most} seconds */
    private static boolean within(Duration value, int most) {
        return value != null && value.compareTo(Duration.ofSeconds(1)) >= 0 && value.compareTo(Duration.ofSeconds(most)) <= 0;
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
