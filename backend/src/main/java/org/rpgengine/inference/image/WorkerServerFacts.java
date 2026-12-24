package org.rpgengine.inference.image;

import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

import org.rpgengine.inference.ImageServerFacts;
import tools.jackson.databind.JsonNode;

/**
 * The packaged image worker's facts, read from {@code GET /v1/gpu} and {@code GET /v1/models}. The worker serves both
 * without its job slot. An answer that breaks the documented shape counts as no answer.
 */
final class WorkerServerFacts implements ImageServerFacts {
    /**
     * Shorter than the client's control bound, because the lease executor reads the GPU while it holds its monitor. Longer
     * than the four seconds the worker gives its driver tool, so that the worker's own "unknown" can still arrive.
     */
    static final Duration DEADLINE = Duration.ofSeconds(5);
    private static final int MAX_GPU_BYTES = 4 * 1024;
    private static final int MAX_LIST_BYTES = 1024 * 1024;
    private static final int MAX_CHECKPOINTS = 1024;
    private static final long BYTES_PER_MIB = 1024L * 1024L;
    /** 16 TiB: far above any card, and low enough that the byte count cannot overflow. */
    private static final long MAX_MIB = 16L * 1024 * 1024;

    private final WorkerClient client;
    private final Duration deadline;

    /** @param settings the worker's address; building this contacts nothing */
    WorkerServerFacts(WorkerSettings settings) {
        this(settings, DEADLINE);
    }

    /** @param deadline bound of each call, for tests */
    WorkerServerFacts(WorkerSettings settings, Duration deadline) {
        this.client = new WorkerClient(settings);
        this.deadline = Objects.requireNonNull(deadline, "deadline");
    }

    @Override
    public String backend() {
        return WorkerImageAdapter.BACKEND;
    }

    @Override
    public OptionalLong freeGpuBytes() {
        JsonNode free = read(WorkerClient.GPU_PATH, MAX_GPU_BYTES).map(root -> root.path("freeMiB")).orElse(null);
        if (free == null || !free.isIntegralNumber() || !free.canConvertToLong()) {
            return OptionalLong.empty();
        }
        long mib = free.longValue();
        return mib < 0 || mib > MAX_MIB ? OptionalLong.empty() : OptionalLong.of(mib * BYTES_PER_MIB);
    }

    @Override
    public Optional<Set<String>> checkpoints() {
        JsonNode files = read(WorkerClient.MODELS_PATH, MAX_LIST_BYTES).map(root -> root.path("checkpoints")).orElse(null);
        if (files == null || !files.isArray() || files.size() > MAX_CHECKPOINTS) {
            return Optional.empty();
        }
        Set<String> names = new LinkedHashSet<>();
        for (JsonNode file : files) {
            String name = WorkerClient.text(file);
            if (name == null) {
                return Optional.empty();
            }
            names.add(name);
        }
        return Optional.of(Set.copyOf(names));
    }

    /** @return the object a 2xx answer holds, or empty for any other outcome */
    private Optional<JsonNode> read(String path, int limit) {
        try {
            WorkerClient.Answer answer = client.get(path, limit, deadline);
            return answer.ok() ? Optional.ofNullable(client.object(answer.body())) : Optional.empty();
        } catch (WorkerClient.Unanswered unanswered) {
            return Optional.empty();
        }
    }
}
