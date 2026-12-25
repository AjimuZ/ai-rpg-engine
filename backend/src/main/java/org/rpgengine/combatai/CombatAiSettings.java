package org.rpgengine.combatai;

import java.time.Duration;
import java.util.Arrays;
import java.util.Objects;

import org.rpgengine.inference.InferenceSlot;
import org.springframework.core.env.Environment;

/**
 * Validated limits of runtime assistance in a fight (P12.3-B.2, P12.4-C.1), read from {@code engine.combat.ai.*}. Both parts
 * are <b>off by default</b> and independent: a tactic choice makes the player wait for a runtime, a reply never does. Each asks
 * the owner's runtime once per use. An unusable value fails startup with the property name only.
 *
 * @param tactics whether a runtime is asked for the choices of non-player participants
 * @param tacticSlot logical inference slot of a tactic choice
 * @param tacticDecision longest wait for one choice, including its single repair, 1..30 seconds
 * @param tacticOperation longest wait for all the choices of one operation, 1..60 seconds and not below {@code tacticDecision};
 *        with the advisor's margin it stays far below the mutation lease, which nothing renews
 * @param replies whether an addressed participant answers the player in a runtime's words
 * @param replySlot logical inference slot of a reply
 * @param replyBudget longest a reply may take, including its single repair, 1..60 seconds
 */
public record CombatAiSettings(boolean tactics, InferenceSlot tacticSlot, Duration tacticDecision, Duration tacticOperation,
        boolean replies, InferenceSlot replySlot, Duration replyBudget) {
    private static final String PREFIX = "engine.combat.ai.";

    /** @throws IllegalArgumentException naming the first out-of-range setting */
    public CombatAiSettings {
        Objects.requireNonNull(tacticSlot, "tacticSlot");
        Objects.requireNonNull(replySlot, "replySlot");
        require(within(tacticDecision, 30), "tactics.decision-seconds");
        require(within(tacticOperation, 60) && tacticOperation.compareTo(tacticDecision) >= 0, "tactics.operation-seconds");
        require(within(replyBudget, 60), "replies.budget-seconds");
    }

    /**
     * Defaults: both disabled; tactics on the {@code light} slot with 15 seconds for one choice and 30 for one operation;
     * replies on the {@code standard} slot with 30 seconds.
     *
     * @return the default settings
     */
    public static CombatAiSettings defaults() {
        return new CombatAiSettings(false, InferenceSlot.LIGHT, Duration.ofSeconds(15), Duration.ofSeconds(30), false,
                InferenceSlot.STANDARD, Duration.ofSeconds(30));
    }

    /** @return these settings with tactic choices switched on or off */
    public CombatAiSettings withTactics(boolean value) {
        return new CombatAiSettings(value, tacticSlot, tacticDecision, tacticOperation, replies, replySlot, replyBudget);
    }

    /** @return these settings with replies switched on or off */
    public CombatAiSettings withReplies(boolean value) {
        return new CombatAiSettings(tactics, tacticSlot, tacticDecision, tacticOperation, value, replySlot, replyBudget);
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
            return new CombatAiSettings(
                    environment.getProperty(PREFIX + "tactics.enabled", Boolean.class, base.tactics()),
                    slot(environment, "tactics.slot", base.tacticSlot()),
                    seconds(environment, "tactics.decision-seconds", base.tacticDecision()),
                    seconds(environment, "tactics.operation-seconds", base.tacticOperation()),
                    environment.getProperty(PREFIX + "replies.enabled", Boolean.class, base.replies()),
                    slot(environment, "replies.slot", base.replySlot()),
                    seconds(environment, "replies.budget-seconds", base.replyBudget()));
        } catch (RuntimeException malformed) {
            // Conversion failures can quote the value; report only that the assistance settings are invalid.
            if (malformed.getMessage() != null && malformed.getMessage().startsWith(PREFIX)) {
                throw malformed;
            }
            throw new IllegalArgumentException(PREFIX + "* contains a malformed value");
        }
    }

    private static InferenceSlot slot(Environment environment, String name, InferenceSlot base) {
        String key = environment.getProperty(PREFIX + name, base.key());
        return Arrays.stream(InferenceSlot.values()).filter(value -> value.key().equals(key)).findFirst()
                .orElseThrow(() -> refused(name));
    }

    private static Duration seconds(Environment environment, String name, Duration base) {
        return Duration.ofSeconds(environment.getProperty(PREFIX + name, Long.class, base.toSeconds()));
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
