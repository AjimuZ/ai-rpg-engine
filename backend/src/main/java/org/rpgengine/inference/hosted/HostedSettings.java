package org.rpgengine.inference.hosted;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Locale;
import org.rpgengine.inference.InferenceSlot;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.core.env.Environment;

/**
 * Validated settings of the hosted text adapters, read once from {@code engine.inference.gateway.url} and
 * {@code engine.inference.hosted.*}. The engine never contacts a provider itself: every call goes through the gateway,
 * which holds the keys. Values are owner configuration, never task data; an invalid value fails startup with a message
 * that names the setting but not its value.
 *
 * @param gatewayUrl scheme, host and port of the gateway, without a trailing slash
 * @param queueCapacity tasks that may wait at each adapter (1–256)
 * @param requestTimeout connect, status and model-list deadline; a task is bounded by its own budget
 * @param reconnectInitial first retry delay after a failed readiness read; doubles up to {@code reconnectMax}
 * @param reconnectMax longest retry delay
 * @param catalogInterval how often an idle adapter reads the provider's model list again
 * @param maxSessions conversations kept per adapter; the least recently used is forgotten beyond it
 * @param maxConversationBytes UTF-8 bytes of history plus the next task above which a conversation starts over
 * @param lightTokens output limit of a {@code light} task, which includes what the model thinks
 * @param standardTokens output limit of a {@code standard} task
 * @param deliberateTokens output limit of a {@code deliberate} task
 * @param genericDialect whether the chat API gets only the field names that older compatible servers know
 */
record HostedSettings(String gatewayUrl, int queueCapacity, Duration requestTimeout, Duration reconnectInitial,
        Duration reconnectMax, Duration catalogInterval, int maxSessions, long maxConversationBytes, int lightTokens,
        int standardTokens, int deliberateTokens, boolean genericDialect) {
    static final String PREFIX = "engine.inference.hosted.";
    static final String GATEWAY_URL = "engine.inference.gateway.url";

    /**
     * @param environment Spring environment
     * @return validated settings
     * @throws IllegalStateException naming the first invalid setting
     */
    static HostedSettings from(Environment environment) {
        String url = baseUrl(environment.getProperty(GATEWAY_URL, ""));
        int capacity = number(environment, "queue-capacity", Integer.class, 16);
        int sessions = number(environment, "max-sessions", Integer.class, 256);
        if (capacity < 1 || capacity > 256 || sessions < 1 || sessions > 4096) {
            throw new IllegalStateException(PREFIX + "queue-capacity or max-sessions out of range");
        }
        long conversation = number(environment, "max-conversation-bytes", Long.class, 1024L * 1024);
        if (conversation < 64 * 1024 || conversation > 4 * 1024 * 1024) {
            // The gateway accepts 8 MiB in one request, and JSON escaping can nearly double a text.
            throw new IllegalStateException(PREFIX + "max-conversation-bytes out of range");
        }
        return new HostedSettings(url, capacity, duration(environment, "request-timeout", Duration.ofSeconds(15),
                Duration.ofMinutes(1)), duration(environment, "reconnect-initial", Duration.ofSeconds(2),
                Duration.ofMinutes(5)), duration(environment, "reconnect-max", Duration.ofSeconds(60),
                Duration.ofMinutes(5)), duration(environment, "catalog-interval", Duration.ofMinutes(15),
                Duration.ofHours(24)), sessions, conversation, tokens(environment, "light-max-tokens", 8_192),
                tokens(environment, "standard-max-tokens", 16_384), tokens(environment, "deliberate-max-tokens", 32_768),
                generic(environment));
    }

    /**
     * @param destination gateway destination, which has the name of the backend
     * @param route route of the protocol, starting with a slash
     * @return the address of that route at the gateway
     */
    URI uri(String destination, String route) {
        return URI.create(gatewayUrl + "/upstream/" + destination + route);
    }

    /** @return the address of the gateway's own status route */
    URI statusUri() {
        return URI.create(gatewayUrl + "/status");
    }

    /** @return the output limit of a slot */
    int maxTokens(InferenceSlot slot) {
        return switch (slot) {
            case LIGHT -> lightTokens;
            case STANDARD -> standardTokens;
            case DELIBERATE -> deliberateTokens;
        };
    }

    private static String baseUrl(String text) {
        URI uri;
        try {
            uri = new URI(text.strip());
        } catch (URISyntaxException malformed) {
            // The exception quotes its input, which may hold a private address.
            throw new IllegalStateException(GATEWAY_URL + " must be an http or https URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        if (!(scheme.equals("http") || scheme.equals("https")) || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null || !(path.isEmpty() || path.equals("/"))) {
            throw new IllegalStateException(GATEWAY_URL + " must be an http or https URL with a host and no path");
        }
        return scheme + "://" + uri.getRawAuthority();
    }

    private static boolean generic(Environment environment) {
        String text = environment.getProperty(PREFIX + "openai-dialect", "");
        return switch (text.strip()) {
            case "", "openai" -> false;
            case "generic" -> true;
            default -> throw new IllegalStateException(PREFIX + "openai-dialect must be openai or generic");
        };
    }

    private static int tokens(Environment environment, String key, int fallback) {
        int value = number(environment, key, Integer.class, fallback);
        if (value < 256 || value > 128_000) {
            throw new IllegalStateException(PREFIX + key + " out of range");
        }
        return value;
    }

    private static <T> T number(Environment environment, String key, Class<T> type, T fallback) {
        try {
            return environment.getProperty(PREFIX + key, type, fallback);
        } catch (RuntimeException malformed) {
            // Conversion failures can quote the value.
            throw new IllegalStateException(PREFIX + key + " is not a number");
        }
    }

    private static Duration duration(Environment environment, String key, Duration fallback, Duration longest) {
        String text = environment.getProperty(PREFIX + key);
        Duration value;
        try {
            value = text == null || text.isBlank() ? fallback : DurationStyle.detectAndParse(text.strip());
        } catch (IllegalArgumentException malformed) {
            throw new IllegalStateException(PREFIX + key + " is not a duration");
        }
        if (value.isNegative() || value.isZero() || value.compareTo(longest) > 0) {
            throw new IllegalStateException(PREFIX + key + " out of range");
        }
        return value;
    }
}
