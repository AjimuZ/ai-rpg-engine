package org.rpgengine.inference.hosted;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import org.rpgengine.inference.HostedDestinations;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link HostedDestinations} over the gateway's {@code GET /status}, which contacts no provider. An answer that breaks
 * the documented shape counts as no answer, so a different service at the configured address configures nothing.
 */
final class GatewayStatusClient implements HostedDestinations, AutoCloseable {
    static final String SCHEMA = "rpg-engine.gateway-status/1";
    private static final int MAX_BYTES = 256 * 1024;
    private static final int MAX_DESTINATIONS = 256;

    /** The answer is not the gateway's documented status. */
    private static final class Malformed extends Exception {
        private static final long serialVersionUID = 1L;

        Malformed() {
            super("malformed", null, false, false);
        }
    }

    private final HostedSettings settings;
    private final JsonMapper json = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private final HttpClient client;

    /** @param settings the gateway's address and the request deadline; building this contacts nothing */
    GatewayStatusClient(HostedSettings settings) {
        this.settings = Objects.requireNonNull(settings, "settings");
        client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER).proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(settings.requestTimeout()).build();
    }

    /** An interrupted read counts as no answer and leaves the thread's interrupt flag set. */
    @Override
    public Optional<List<Destination>> read() {
        HttpRequest request = HttpRequest.newBuilder(settings.statusUri()).timeout(settings.requestTimeout()).GET().build();
        try {
            HttpResponse<byte[]> response = client.send(request, info -> new BoundedBody(MAX_BYTES));
            return response.statusCode() == 200 ? Optional.of(parse(response.body())) : Optional.empty();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (IOException | Malformed unusable) {
            return Optional.empty();
        }
    }

    private List<Destination> parse(byte[] body) throws Malformed {
        try {
            JsonNode root = json.readTree(body);
            JsonNode listed = root == null ? null : root.path("destinations");
            if (listed == null || !SCHEMA.equals(root.path("schema").asString("")) || !listed.isArray()
                    || listed.size() > MAX_DESTINATIONS) {
                throw new Malformed();
            }
            List<Destination> destinations = new ArrayList<>();
            for (JsonNode node : listed) {
                JsonNode protocol = node.path("protocol");
                if (!protocol.isString() && !protocol.isNull()) {
                    throw new Malformed();
                }
                JsonNode budget = node.path("budget");
                destinations.add(new Destination(text(node, "id"), protocol.isNull() ? null : protocol.stringValue(),
                        Key.valueOf(text(node, "key").toUpperCase(Locale.ROOT)),
                        budget.isNull() ? null : usage(budget.path("daily")),
                        budget.isNull() ? null : usage(budget.path("monthly"))));
            }
            return List.copyOf(destinations);
        } catch (JacksonException | IllegalArgumentException malformed) {
            throw new Malformed();
        }
    }

    private static String text(JsonNode node, String field) throws Malformed {
        JsonNode value = node.path(field);
        if (!value.isString()) {
            throw new Malformed();
        }
        return value.stringValue();
    }

    private static Usage usage(JsonNode node) throws Malformed {
        JsonNode cap = node.path("cap");
        JsonNode used = node.path("used");
        if (!cap.isIntegralNumber() || !cap.canConvertToLong()
                || !(used.isNull() || used.isIntegralNumber() && used.canConvertToLong())) {
            throw new Malformed();
        }
        return new Usage(cap.longValue(), used.isNull() ? null : Long.valueOf(used.longValue()));
    }

    /** Abort a read in progress and release the client. */
    @Override
    public void close() {
        client.shutdownNow();
    }
}
