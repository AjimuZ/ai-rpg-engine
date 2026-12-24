package org.rpgengine.inference.hosted;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One answer of the gateway, which is either the provider's status, with a body only when it succeeded, or a refusal of
 * the gateway itself with a fixed code. The gateway tells the two apart in its body and never passes the text of a
 * provider's error, so a status says all that is known about one.
 *
 * @param status HTTP status
 * @param refusal the gateway's own code when it refused the call, or null when the status is the provider's
 * @param retryAfter the wait the answer asks for, or null when it names none in seconds
 * @param body the body of an answer with status 200, otherwise empty
 */
record GatewayAnswer(int status, String refusal, Duration retryAfter, byte[] body) {
    /** The code under which the gateway reports a provider's own error status. */
    private static final String UPSTREAM_STATUS = "upstream-status";
    private static final Pattern CODE = Pattern.compile("[a-z][a-z0-9-]{0,63}");
    private static final Pattern SECONDS = Pattern.compile("[0-9]{1,6}");

    /** Refusals that end a call before anything reaches the provider, with the code the engine reports for each. */
    private static final Map<String, String> NOT_SENT = Map.ofEntries(
            Map.entry("destination-not-allowed", "destination-not-configured"),
            Map.entry("not-found", "destination-not-configured"),
            Map.entry("path-not-allowed", "destination-protocol-mismatch"),
            Map.entry("method-not-allowed", "destination-protocol-mismatch"),
            Map.entry("key-unavailable", "key-missing"),
            Map.entry("budget-exhausted-daily", "budget-exhausted-daily"),
            Map.entry("budget-exhausted-monthly", "budget-exhausted-monthly"),
            Map.entry("budget-unavailable", "budget-unavailable"),
            Map.entry("gateway-busy", "gateway-busy"),
            Map.entry("request-timeout", "gateway-busy"));
    /** Refusals after which nobody knows whether the provider did the work. */
    private static final Set<String> UNCERTAIN = Set.of("upstream-timeout", "upstream-unreachable", "upstream-protocol",
            "upstream-tls", "gateway-internal");

    /**
     * @param json mapper
     * @param response a complete response of the gateway
     * @return what it says
     */
    static GatewayAnswer of(JsonMapper json, HttpResponse<byte[]> response) {
        int status = response.statusCode();
        String wait = response.headers().firstValue("Retry-After").orElse("");
        Duration retryAfter = SECONDS.matcher(wait).matches() ? Duration.ofSeconds(Long.parseLong(wait)) : null;
        return status == 200 ? new GatewayAnswer(status, null, retryAfter, response.body())
                : new GatewayAnswer(status, refusal(json, response.body()), retryAfter, new byte[0]);
    }

    private static String refusal(JsonMapper json, byte[] body) {
        try {
            JsonNode root = json.readTree(body);
            String code = root == null ? "" : root.path("code").asString("");
            return code.equals(UPSTREAM_STATUS) || !CODE.matcher(code).matches() ? null : code;
        } catch (JacksonException malformed) {
            return null;
        }
    }

    /** @return the engine's code when the gateway refused before contacting the provider, otherwise null */
    String notSent() {
        return refusal == null ? null : NOT_SENT.get(refusal);
    }

    /** @return whether the call may have reached the provider and its outcome is lost */
    boolean uncertain() {
        return refusal != null && UNCERTAIN.contains(refusal);
    }
}
