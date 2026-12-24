package org.rpgengine.inference.image;

import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What the gateway's own refusals (docker/gateway/gateway.py) mean for an image job, as fixed failure codes. */
final class GatewayRefusals {
    /** The code under which the gateway reports the error status of the server behind it; its text is never passed on. */
    static final String UPSTREAM_STATUS = "upstream-status";
    private static final Map<String, String> CODES = Map.ofEntries(
            Map.entry("destination-not-allowed", "image-destination-not-allowed"),
            Map.entry("not-found", "image-destination-not-allowed"),
            Map.entry("path-not-allowed", "image-destination-not-allowed"),
            Map.entry("method-not-allowed", "image-destination-not-allowed"),
            Map.entry("key-unavailable", "image-key-missing"),
            Map.entry("budget-exhausted-daily", "image-budget-exhausted"),
            Map.entry("budget-exhausted-monthly", "image-budget-exhausted"),
            Map.entry("budget-unavailable", "image-budget-unavailable"),
            Map.entry("response-too-large", "image-response-too-large"),
            Map.entry("response-refused", "image-malformed"),
            Map.entry("response-encoded", "image-malformed"),
            Map.entry("upstream-timeout", "image-timeout"),
            Map.entry("request-timeout", "image-timeout"),
            Map.entry("upstream-unreachable", "image-unreachable"),
            Map.entry("upstream-tls", "image-unreachable"),
            Map.entry("upstream-protocol", "image-unreachable"),
            Map.entry("gateway-busy", "image-unreachable"));

    private GatewayRefusals() {
    }

    /**
     * @param json mapper
     * @param body body of an answer that is not 2xx
     * @return the code the gateway wrote, or empty text when the body holds none
     */
    static String code(JsonMapper json, byte[] body) {
        try {
            JsonNode root = json.readTree(body);
            return root == null ? "" : root.path("code").asString("");
        } catch (JacksonException unreadable) {
            // Not a gateway document; only the status is known.
            return "";
        }
    }

    /**
     * @param code a code of {@link #code}
     * @return the image failure code, or null for {@link #UPSTREAM_STATUS} and for a code this table does not know
     */
    static String failure(String code) {
        return CODES.get(code);
    }
}
