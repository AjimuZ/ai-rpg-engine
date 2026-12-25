package org.rpgengine.inference;

import java.util.Locale;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.stereotype.Component;

/**
 * The installation's one narration runtime (ADR 0020 decision 2): Codex unless
 * {@code engine.inference.runtime} names Claude. The choice is read once at startup and holds until the
 * engine restarts. A wrong or contradictory setting stops the start with a message that names the setting
 * and never its value, so an installation can neither run half switched nor quietly use the other runtime.
 */
@Component
public final class SelectedRuntime {
    /** Setting that names the runtime; unset or blank means {@link #CODEX}. */
    public static final String PROPERTY = "engine.inference.runtime";
    /** Backend name of the default runtime. */
    public static final String CODEX = "codex";
    /** Backend name of the selectable second runtime. */
    public static final String CLAUDE = "claude";
    private static final String TRANSPORT = "engine.inference.codex.transport";
    private static final String AUTH_MODE = "engine.inference.claude.auth-mode";

    /** Who pays for the runtime's work, and how. */
    public enum Billing {
        /** The owner's plan, within its usage limits. */
        SUBSCRIPTION("subscription"),
        /** The owner's API key, metered per token. */
        API_KEY("api-key");

        private final String wire;

        Billing(String wire) {
            this.wire = wire;
        }

        /** @return the stable name used in settings, records and messages */
        public String wire() {
            return wire;
        }
    }

    private final String name;
    private final boolean configured;
    private final Billing billing;

    /**
     * @param environment private settings
     * @throws IllegalStateException when the setting names no runtime, when both runtimes are enabled, or when
     *         the second runtime's billing is unknown
     */
    public SelectedRuntime(Environment environment) {
        name = text(environment, PROPERTY, CODEX);
        String transport = text(environment, TRANSPORT, "disabled");
        switch (name) {
            case CODEX -> {
                configured = !transport.equals("disabled");
                billing = Billing.SUBSCRIPTION;
            }
            case CLAUDE -> {
                if (!transport.equals("disabled")) {
                    throw new IllegalStateException(PROPERTY + " is claude, so " + TRANSPORT + " must be disabled");
                }
                configured = true;
                billing = switch (text(environment, AUTH_MODE, "subscription")) {
                    case "subscription" -> Billing.SUBSCRIPTION;
                    case "api-key" -> Billing.API_KEY;
                    default -> throw new IllegalStateException(AUTH_MODE + " must be subscription or api-key");
                };
            }
            default -> throw new IllegalStateException(PROPERTY + " must be codex or claude");
        }
    }

    private static String text(Environment environment, String key, String fallback) {
        String value = environment.getProperty(key);
        return value == null || value.isBlank() ? fallback : value.strip().toLowerCase(Locale.ROOT);
    }

    /** @return the backend name of the selected runtime, {@link #CODEX} or {@link #CLAUDE} */
    public String name() {
        return name;
    }

    /** @return whether an adapter of that runtime exists in this process; false when the engine runs without narration */
    public boolean configured() {
        return configured;
    }

    /** @return who pays for the runtime's work */
    public Billing billing() {
        return billing;
    }

    /**
     * @return whether the runtime is offered without being supported. It stays true for Claude until the owner has
     *         recorded the terms review and the live check of P20.4 (docs/17).
     */
    public boolean experimental() {
        return name.equals(CLAUDE);
    }

    /** Matches when the settings select Claude. Not an expression, because its error could echo the value. */
    public static final class ClaudeSelected implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return text(context.getEnvironment(), PROPERTY, CODEX).equals(CLAUDE);
        }
    }

    /**
     * Matches unless the settings select Claude. An unknown value matches too, so that the constructor above
     * explains it instead of a missing port.
     */
    public static final class DefaultSelected implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return !text(context.getEnvironment(), PROPERTY, CODEX).equals(CLAUDE);
        }
    }
}
