package org.rpgengine.inference.image;

import java.net.URI;
import java.time.Duration;
import java.util.Set;

/**
 * Validated settings of the {@code openai-images} adapter. The engine never contacts the provider itself: every call goes
 * to the gateway destination with the backend's name, which adds the owner's key and counts the calls. An invalid value
 * fails with a message naming the field and not the value.
 *
 * @param gatewayUrl scheme, host and port of the gateway, without a path
 * @param quality quality sent with every image; it decides most of the price
 * @param generateTimeout bound of one generation call, above the gateway's own 300 seconds, so that the gateway's fixed
 *        refusal arrives first
 * @param controlTimeout bound of the connect step and of the model list
 * @param maxQueued jobs that may wait behind the running one before a submission fails
 */
record OpenAiImageSettings(String gatewayUrl, String quality, Duration generateTimeout, Duration controlTimeout,
        int maxQueued) {
    static final String DEFAULT_QUALITY = "medium";
    private static final Set<String> QUALITIES = Set.of("auto", "low", "medium", "high", "xhigh", "max");
    private static final Duration LONGEST = Duration.ofMinutes(20);

    OpenAiImageSettings {
        gatewayUrl = A1111Settings.origin(gatewayUrl);
        require(quality != null && QUALITIES.contains(quality), "quality");
        require(bounded(generateTimeout), "generateTimeout");
        require(bounded(controlTimeout), "controlTimeout");
        require(maxQueued >= 1 && maxQueued <= 64, "maxQueued");
    }

    /** @return settings with the documented time bounds and queue size */
    static OpenAiImageSettings of(String gatewayUrl, String quality) {
        return new OpenAiImageSettings(gatewayUrl, quality, Duration.ofSeconds(310), Duration.ofSeconds(15), 8);
    }

    /** @return the address of a protocol route below the destination, such as {@code /v1/models} */
    URI uri(String route) {
        return URI.create(gatewayUrl + "/upstream/" + OpenAiImageAdapter.BACKEND + route);
    }

    private static boolean bounded(Duration value) {
        return value != null && !value.isNegative() && !value.isZero() && value.compareTo(LONGEST) <= 0;
    }

    private static void require(boolean valid, String field) {
        if (!valid) {
            throw new IllegalArgumentException(field + " is out of range");
        }
    }
}
