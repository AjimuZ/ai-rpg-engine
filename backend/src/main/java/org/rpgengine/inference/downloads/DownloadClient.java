package org.rpgengine.inference.downloads;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.rpgengine.inference.ModelDownloads;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link ModelDownloads} over the routes of docker/model-fetch/model_downloads.py. Follows no redirect, keeps no cookie,
 * uses no proxy and bounds every call and body. An answer that breaks the documented shape counts as no answer, and nothing
 * the service says becomes text of an exception.
 */
final class DownloadClient implements ModelDownloads, AutoCloseable {
    static final String DOWNLOADS_PATH = "/v1/downloads";
    static final String CANCEL_PATH = "/v1/cancel";
    /** One short line for each model of the catalog and one for the job. */
    static final int MAX_BYTES = 256 * 1024;
    private static final int MAX_MODELS = 1024;
    private static final Map<String, Refusal> REFUSALS = Map.of("unknown-model", Refusal.UNKNOWN_MODEL,
            "license-mismatch", Refusal.LICENSE_CHANGED, "busy", Refusal.BUSY, "already-installed", Refusal.INSTALLED,
            "file-conflict", Refusal.FILE_CONFLICT, "no-job", Refusal.NOT_RUNNING);

    /** The answer is not one the service documents. */
    private static final class Malformed extends Exception {
        private static final long serialVersionUID = 1L;

        Malformed() {
            super("malformed", null, false, false);
        }
    }

    private final DownloadSettings settings;
    private final JsonMapper json = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private final HttpClient client;

    /** @param settings the service's address and the time limit; building this contacts nothing */
    DownloadClient(DownloadSettings settings) {
        this.settings = Objects.requireNonNull(settings, "settings");
        client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER).proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(settings.timeout()).build();
    }

    @Override
    public Optional<Status> read() {
        try {
            HttpResponse<byte[]> response = exchange(HttpRequest.newBuilder(settings.uri(DOWNLOADS_PATH)).GET());
            return response.statusCode() == 200 ? Optional.of(status(object(response))) : Optional.empty();
        } catch (Malformed unusable) {
            return Optional.empty();
        }
    }

    @Override
    public Outcome start(String model, String license) {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(license, "license");
        return request(DOWNLOADS_PATH, Map.of("model", model, "license", license));
    }

    @Override
    public Outcome cancel() {
        return request(CANCEL_PATH, Map.of());
    }

    private Outcome request(String path, Map<String, String> body) {
        try {
            HttpResponse<byte[]> response = exchange(HttpRequest.newBuilder(settings.uri(path))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))));
            JsonNode root = object(response);
            if (response.statusCode() == 202) {
                return Outcome.accepted(job(root.path("job")));
            }
            Refusal refusal = REFUSALS.get(text(root, "error"));
            return Outcome.refused(refusal == null ? Refusal.UNAVAILABLE : refusal);
        } catch (Malformed unusable) {
            return Outcome.refused(Refusal.UNAVAILABLE);
        }
    }

    /** An interrupted call counts as no answer and leaves the thread's interrupt flag set. */
    private HttpResponse<byte[]> exchange(HttpRequest.Builder request) throws Malformed {
        CompletableFuture<HttpResponse<byte[]>> pending = client.sendAsync(request.timeout(settings.timeout()).build(),
                DownloadClient::bounded);
        try {
            return pending.get(settings.timeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Malformed();
        } catch (ExecutionException | TimeoutException unanswered) {
            throw new Malformed();
        } finally {
            pending.cancel(true);
        }
    }

    /** The service declares every length, so a body without one or above the limit is never read into memory. */
    private static HttpResponse.BodySubscriber<byte[]> bounded(HttpResponse.ResponseInfo info) {
        long length = info.headers().firstValueAsLong("Content-Length").orElse(-1);
        return length < 0 || length > MAX_BYTES ? HttpResponse.BodySubscribers.replacing(null)
                : HttpResponse.BodySubscribers.ofByteArray();
    }

    private JsonNode object(HttpResponse<byte[]> response) throws Malformed {
        try {
            JsonNode root = response.body() == null ? null : json.readTree(response.body());
            if (root == null || !root.isObject()) {
                throw new Malformed();
            }
            return root;
        } catch (JacksonException malformed) {
            throw new Malformed();
        }
    }

    private static Status status(JsonNode root) throws Malformed {
        JsonNode listed = root.path("models");
        if (!listed.isArray() || listed.size() > MAX_MODELS) {
            throw new Malformed();
        }
        Map<String, ModelState> models = new HashMap<>();
        for (JsonNode node : listed) {
            if (models.put(text(node, "id"), constant(ModelState.class, text(node, "state"))) != null) {
                throw new Malformed();
            }
        }
        JsonNode job = root.path("job");
        JsonNode free = root.path("freeBytes");
        try {
            return new Status(models, free.isNull() ? null : Long.valueOf(number(root, "freeBytes")),
                    job.isNull() ? null : job(job));
        } catch (IllegalArgumentException inconsistent) {
            throw new Malformed();
        }
    }

    private static Job job(JsonNode node) throws Malformed {
        try {
            return new Job(text(node, "id"), text(node, "model"), constant(JobState.class, text(node, "state")),
                    number(node, "receivedBytes"), number(node, "totalBytes"),
                    node.path("error").isNull() ? null : text(node, "error"));
        } catch (IllegalArgumentException inconsistent) {
            throw new Malformed();
        }
    }

    private static <E extends Enum<E>> E constant(Class<E> type, String name) throws Malformed {
        for (E candidate : type.getEnumConstants()) {
            if (candidate.name().toLowerCase(Locale.ROOT).equals(name)) {
                return candidate;
            }
        }
        throw new Malformed();
    }

    private static String text(JsonNode node, String field) throws Malformed {
        JsonNode value = node.path(field);
        if (!value.isString()) {
            throw new Malformed();
        }
        return value.stringValue();
    }

    private static long number(JsonNode node, String field) throws Malformed {
        JsonNode value = node.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong()) {
            throw new Malformed();
        }
        return value.longValue();
    }

    /** Abort a call in progress and release the client. */
    @Override
    public void close() {
        client.shutdownNow();
    }
}
