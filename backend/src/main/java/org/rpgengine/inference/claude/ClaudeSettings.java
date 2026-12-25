package org.rpgengine.inference.claude;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;
import org.rpgengine.inference.SelectedRuntime;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.core.env.Environment;

/**
 * Validated adapter settings, read once from {@code engine.inference.claude.*}. Values are owner/deployment
 * configuration, never task data; invalid values fail startup with a message that names the setting but not its value.
 *
 * @param socketPath the runtime's socket file
 * @param billing who pays; the runtime must report the same mode, or nothing is sent to it
 * @param queueCapacity bounded admission queue size (1–256)
 * @param maxSessions logical-session bindings kept; the least recently used is forgotten beyond it (1–4096)
 * @param requestTimeout bound for connecting, for each write and for the answer of a short operation
 * @param interruptTimeout wait for the closing line after an interrupt; the runtime itself needs up to seven seconds to
 *        stop a client that ignores the first signals
 * @param reconnectInitial first retry delay while the runtime is not usable; doubles up to {@code reconnectMax}
 * @param reconnectMax longest retry delay
 * @param statusInterval time between two readings of the runtime's status while it is usable
 */
record ClaudeSettings(Path socketPath, SelectedRuntime.Billing billing, int queueCapacity, int maxSessions,
        Duration requestTimeout, Duration interruptTimeout, Duration reconnectInitial, Duration reconnectMax,
        Duration statusInterval) {
    static final String PREFIX = "engine.inference.claude.";

    /**
     * @param environment Spring environment
     * @param billing the validated billing mode of the installation
     * @return validated settings
     * @throws IllegalStateException naming the first invalid setting
     */
    static ClaudeSettings from(Environment environment, SelectedRuntime.Billing billing) {
        Objects.requireNonNull(billing, "billing");
        return new ClaudeSettings(socket(environment.getProperty(PREFIX + "socket-path")), billing,
                count(environment, "queue-capacity", 16, 256), count(environment, "max-sessions", 256, 4096),
                duration(environment, "request-timeout", Duration.ofSeconds(10)),
                duration(environment, "interrupt-timeout", Duration.ofSeconds(10)),
                duration(environment, "reconnect-initial", Duration.ofSeconds(1)),
                duration(environment, "reconnect-max", Duration.ofSeconds(30)),
                duration(environment, "status-interval", Duration.ofSeconds(15)));
    }

    /** @return opens one new connection for each operation */
    ClaudeTaskAdapter.Connector connector() {
        return () -> new SupervisorConnection(socketPath, requestTimeout);
    }

    private static Path socket(String value) {
        if (value == null || value.isBlank() || !Path.of(value.strip()).isAbsolute()) {
            throw new IllegalStateException(PREFIX + "socket-path must be an absolute path");
        }
        return Path.of(value.strip());
    }

    private static int count(Environment environment, String key, int fallback, int max) {
        String text = environment.getProperty(PREFIX + key);
        int value;
        try {
            value = text == null || text.isBlank() ? fallback : Integer.parseInt(text.strip());
        } catch (NumberFormatException notANumber) {
            // Without the cause, whose message holds the value.
            throw new IllegalStateException(PREFIX + key + " must be a whole number");
        }
        if (value < 1 || value > max) {
            throw new IllegalStateException(PREFIX + key + " must be between 1 and " + max);
        }
        return value;
    }

    private static Duration duration(Environment environment, String key, Duration fallback) {
        String text = environment.getProperty(PREFIX + key);
        Duration value;
        try {
            value = text == null || text.isBlank() ? fallback : DurationStyle.detectAndParse(text.strip());
        } catch (IllegalArgumentException notADuration) {
            throw new IllegalStateException(PREFIX + key + " is not a duration");
        }
        if (value.isNegative() || value.isZero() || value.compareTo(Duration.ofMinutes(5)) > 0) {
            throw new IllegalStateException(PREFIX + key + " must be between 0 and 5 minutes");
        }
        return value;
    }
}
