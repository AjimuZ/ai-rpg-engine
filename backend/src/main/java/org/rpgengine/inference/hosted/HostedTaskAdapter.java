package org.rpgengine.inference.hosted;

import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import org.rpgengine.inference.BackendCheck;
import org.rpgengine.inference.CompletedTaskHandle;
import org.rpgengine.inference.EffectiveSettings;
import org.rpgengine.inference.HostedDestinations;
import org.rpgengine.inference.ModelOffer;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.ProfileResolver;
import org.rpgengine.inference.RuntimeStatus;
import org.rpgengine.inference.TaskHandle;
import org.rpgengine.inference.TaskRequest;
import org.rpgengine.inference.TaskResult;
import org.rpgengine.inference.TaskResult.Status;
import org.springframework.context.SmartLifecycle;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Adapter of one hosted text API behind the runtime-neutral {@link NarrationTaskPort} (P21.3-E.3, ADR 0021 decision 5).
 * It speaks only to the gateway, which adds the owner's key and enforces the owner's call budget.
 *
 * <p>Admission, concurrency, conversations, cancellation and shutdown follow the local adapter, from which this class
 * was written: one bounded FIFO queue, one dispatcher thread, one request at a time, and the earlier messages of a
 * session sent again with each task and kept in memory only. A fix in one of the two classes is probably needed in both.
 *
 * <p>Readiness: READY means that the gateway holds this backend's destination and key, and that the provider listed its
 * models or has no list. It is read at start, every {@code catalog-interval}, after a failure that puts it in doubt and
 * when the owner checks a slot; never before a task, because a paid call must not wait for a second one. None of these
 * reads uses the call budget.
 *
 * <p>Per task: {@link ProfileResolver} resolves the slot afresh. A listed pair wins, so an owner-approved alternative
 * replaces a model the provider withdrew. When no pair is listed the primary one is sent all the same, because a list
 * need not name every alias; the owner's allowlist still refuses it when one is set.
 *
 * <p>Money: nothing is ever sent twice for one task. A call that may have reached the provider keeps its provenance or
 * ends UNRESOLVED, so the scheduler counts it. Closing the connection is the only stop signal, so a cancelled or
 * timed-out request may still be finished and billed by the provider; its reply cannot reach the engine. There is no
 * conversation to reconcile at the provider, so {@link #attachJournal} and {@link #reconcile} stay without effect.
 */
final class HostedTaskAdapter implements NarrationTaskPort, SmartLifecycle {
    /** The gateway's own bound of a text answer. */
    static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
    /** Longest pause that a provider's {@code Retry-After} can impose on later tasks. */
    static final Duration LONGEST_COOL_DOWN = Duration.ofMinutes(5);
    /** Bound of the one request of a live check. */
    static final Duration LIVE_CHECK_TIMEOUT = Duration.ofSeconds(60);
    /** Output limit of a live check; far above the reply, because it includes what the model thinks first. */
    static final int LIVE_CHECK_TOKENS = 4_096;
    static final String LIVE_CHECK_INSTRUCTIONS = "Reply with a JSON object whose field ok is true.";
    private static final String LIVE_CHECK_SCHEMA = "{\"type\":\"object\",\"properties\":{\"ok\":{\"type\":\"boolean\"}},"
            + "\"required\":[\"ok\"],\"additionalProperties\":false}";
    /** Longest single wait of a thread, so cancellation and shutdown are noticed promptly. */
    private static final long POLL_SLICE_NANOS = TimeUnit.MILLISECONDS.toNanos(50);
    /** Problems that are an answer about the owner's configuration, not a missing one. */
    private static final Set<String> ANSWERED = Set.of("key-rejected", "catalog-malformed");
    /** Task codes after which the last reading can no longer be trusted. */
    private static final Set<String> DOUBTFUL = Set.of("gateway-unreachable", "destination-not-configured",
            "destination-protocol-mismatch", "key-missing", "key-rejected", "model-unknown", "connection-lost");

    /** What one session has said so far; confined to the dispatcher once fetched from {@link #sessions}. */
    private static final class Conversation {
        private final List<HostedProtocol.Message> messages = new ArrayList<>();
        private long bytes;

        void clear() {
            messages.clear();
            bytes = 0;
        }

        void add(String role, String content) {
            HostedProtocol.Message message = new HostedProtocol.Message(role, content);
            messages.add(message);
            bytes += message.bytes();
        }
    }

    /**
     * One reading of the gateway and the provider.
     *
     * @param problem fixed reason the backend cannot be used now, or null
     * @param models the provider's list; null when there is a problem or the server has no list
     */
    private record Reading(String problem, Map<String, HostedProtocol.Model> models) {
    }

    /** A finished exchange with the pause its answer asks for, or null. */
    private record Settled(TaskResult result, Duration coolDown) {
    }

    private final HostedSettings settings;
    private final HostedProtocol protocol;
    private final ProfileResolver profiles;
    private final HostedDestinations destinations;
    private final JsonMapper json = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private final ArrayBlockingQueue<Job> queue;
    private final Map<UUID, Job> live = new ConcurrentHashMap<>();
    private final Object admission = new Object();
    private final Map<UUID, Conversation> sessions;
    private volatile RuntimeStatus.State state = RuntimeStatus.State.STOPPED;
    private volatile String reason = "not-started";
    private volatile boolean stopping;
    private volatile Job active;
    private volatile Thread dispatcher;
    private volatile HttpClient client;
    // Replaced whole by the dispatcher and read by checks and offers on other threads. Null: the list is unknown.
    private volatile Map<String, HostedProtocol.Model> catalog;
    /** Set by a check that saw something else than the last reading, so the dispatcher reads again at once. */
    private volatile boolean recheck;

    // Dispatcher-confined state, apart from its initial values.
    private long backoffMillis;
    private long nextCheck;
    private long coolUntil;

    /**
     * @param settings validated settings
     * @param protocol the API to speak
     * @param profiles resolves each task's slot to explicit settings
     * @param destinations what the owner configured in the gateway
     */
    HostedTaskAdapter(HostedSettings settings, HostedProtocol protocol, ProfileResolver profiles,
            HostedDestinations destinations) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.protocol = Objects.requireNonNull(protocol, "protocol");
        this.profiles = Objects.requireNonNull(profiles, "profiles");
        this.destinations = Objects.requireNonNull(destinations, "destinations");
        this.queue = new ArrayBlockingQueue<>(settings.queueCapacity());
        int maxSessions = settings.maxSessions();
        this.sessions = new LinkedHashMap<>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<UUID, Conversation> eldest) {
                return size() > maxSessions;
            }
        };
    }

    // ---------------------------------------------------------------- port

    /** Admit a task without blocking; see {@link NarrationTaskPort#submit}. */
    @Override
    public TaskHandle submit(TaskRequest request) {
        Objects.requireNonNull(request, "request");
        synchronized (admission) {
            RuntimeStatus.State current = state;
            if (stopping || current == RuntimeStatus.State.STOPPING || current == RuntimeStatus.State.STOPPED) {
                return rejected(request, Status.REJECTED, "not-running");
            }
            if (current == RuntimeStatus.State.UNAVAILABLE) {
                return rejected(request, Status.UNAVAILABLE, reason);
            }
            Job job = new Job(request);
            if (live.putIfAbsent(request.taskId(), job) != null) {
                return rejected(request, Status.REJECTED, "duplicate-task");
            }
            if (!queue.offer(job)) {
                live.remove(request.taskId(), job);
                return rejected(request, Status.REJECTED, "queue-full");
            }
            return job;
        }
    }

    private static TaskHandle rejected(TaskRequest request, Status status, String code) {
        return new CompletedTaskHandle(TaskResult.withoutTurn(request.taskId(), status, code));
    }

    /** Forget the conversation of {@code sessionId}; idempotent. */
    @Override
    public void retireSession(UUID sessionId) {
        Objects.requireNonNull(sessionId, "sessionId");
        synchronized (sessions) {
            sessions.remove(sessionId);
        }
    }

    /** @return non-sensitive readiness and queue counts; {@code active} is 1 while a request runs */
    @Override
    public RuntimeStatus status() {
        RuntimeStatus.State current = state;
        return new RuntimeStatus(protocol.backend(), current, current == RuntimeStatus.State.READY ? null : reason,
                queue.size(), active != null ? 1 : 0);
    }

    /** @return whether the provider's last list names {@code model}; empty without a current list */
    @Override
    public Optional<Boolean> listsModel(String backend, String model) {
        Objects.requireNonNull(model, "model");
        return listed(backend).map(models -> models.containsKey(model));
    }

    /**
     * @return the models of the provider's last list, by name, each with the efforts the list gives; a model that accepts
     *         none is offered with {@link HostedProtocol#MODEL_DEFAULT_EFFORT}, and one the list does not describe with
     *         no effort. Empty without a current list
     */
    @Override
    public Optional<List<ModelOffer>> availableModels(String backend) {
        return listed(backend).map(models -> models.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(model -> offer(model.getKey(), model.getValue().efforts())).toList());
    }

    private static ModelOffer offer(String model, List<String> efforts) {
        return efforts != null && efforts.isEmpty()
                ? new ModelOffer(model, List.of(HostedProtocol.MODEL_DEFAULT_EFFORT), HostedProtocol.MODEL_DEFAULT_EFFORT)
                : new ModelOffer(model, efforts == null ? List.of() : efforts, null);
    }

    private Optional<Map<String, HostedProtocol.Model>> listed(String backend) {
        Objects.requireNonNull(backend, "backend");
        return backend.equals(protocol.backend()) && state == RuntimeStatus.State.READY ? Optional.ofNullable(catalog)
                : Optional.empty();
    }

    /**
     * Read the gateway and the provider's list now, and with {@code live} send one short request too. The free form fails
     * a model the list does not name; the live form lets the provider decide, because a list need not name every alias.
     * Blocks the caller for at most two request timeouts, plus {@link #LIVE_CHECK_TIMEOUT} for the live form.
     */
    @Override
    public Optional<BackendCheck> check(String backend, EffectiveSettings effective, boolean live) {
        Objects.requireNonNull(backend, "backend");
        Objects.requireNonNull(effective, "effective");
        if (!backend.equals(protocol.backend())) {
            return Optional.empty();
        }
        if (stopping || dispatcher == null) {
            return Optional.of(BackendCheck.unreachable("runtime-stopped"));
        }
        try {
            Reading reading = readiness();
            boolean known = state == RuntimeStatus.State.READY && reading.problem() == null
                    && Objects.equals(reading.models(), catalog);
            if (!known) {
                recheck = true;
            }
            if (reading.problem() != null) {
                return Optional.of(verdict(reading.problem()));
            }
            return Optional.of(live ? tryOnce(effective) : describe(effective, reading.models()));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Optional.of(BackendCheck.unreachable("probe-error"));
        }
    }

    private static BackendCheck verdict(String problem) {
        return ANSWERED.contains(problem) ? BackendCheck.failed(problem) : BackendCheck.unreachable(problem);
    }

    private static BackendCheck describe(EffectiveSettings effective, Map<String, HostedProtocol.Model> models) {
        if (models == null) {
            return BackendCheck.ready();
        }
        HostedProtocol.Model model = models.get(effective.model());
        if (model == null) {
            return BackendCheck.failed("model-not-listed");
        }
        if (Boolean.FALSE.equals(model.structured())) {
            return BackendCheck.failed("model-lacks-structured-output");
        }
        boolean named = !effective.effort().equals(HostedProtocol.MODEL_DEFAULT_EFFORT);
        return named && model.efforts() != null && !model.efforts().contains(effective.effort())
                ? BackendCheck.failed("effort-not-supported") : BackendCheck.ready();
    }

    private BackendCheck tryOnce(EffectiveSettings effective) throws InterruptedException {
        byte[] body = json.writeValueAsBytes(protocol.body(effective, List.of(), LIVE_CHECK_INSTRUCTIONS,
                (ObjectNode) json.readTree(LIVE_CHECK_SCHEMA), LIVE_CHECK_TOKENS));
        TaskResult result = exchange(UUID.randomUUID(), body, System.nanoTime() + LIVE_CHECK_TIMEOUT.toNanos(),
                () -> false, provenance(effective, null), true).result();
        return switch (result.status()) {
            case COMPLETED -> confirms(result.output()) ? BackendCheck.ready() : BackendCheck.failed("live-reply-invalid");
            case FAILED -> BackendCheck.failed(result.errorCode());
            case CANCELLED -> BackendCheck.unreachable("runtime-stopped");
            default -> verdict(result.errorCode());
        };
    }

    private boolean confirms(String output) {
        try {
            JsonNode reply = json.readTree(output);
            return reply != null && reply.isObject() && reply.path("ok").isBoolean();
        } catch (JacksonException malformed) {
            return false;
        }
    }

    // ---------------------------------------------------------------- lifecycle

    /** Start the dispatcher; tasks queue until the first reading ends. */
    @Override
    public void start() {
        synchronized (admission) {
            if (dispatcher != null) {
                return;
            }
            stopping = false;
            state = RuntimeStatus.State.STARTING;
            reason = "connecting";
            backoffMillis = settings.reconnectInitial().toMillis();
            nextCheck = System.nanoTime();
            coolUntil = nextCheck;
            client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                    .followRedirects(HttpClient.Redirect.NEVER).proxy(HttpClient.Builder.NO_PROXY)
                    .connectTimeout(settings.requestTimeout()).build();
            dispatcher = Thread.ofPlatform().daemon().name(protocol.backend() + "-dispatcher").start(this::dispatch);
        }
    }

    /** Stop admissions, cancel queued tasks and abort the running request; bounded by the request timeout. */
    @Override
    public void stop() {
        Thread worker;
        synchronized (admission) {
            if (dispatcher == null) {
                return;
            }
            stopping = true;
            state = RuntimeStatus.State.STOPPING;
            reason = "stopping";
            worker = dispatcher;
        }
        drainQueue(Status.CANCELLED, "shutdown");
        try {
            worker.join(settings.requestTimeout().toMillis() + 1000);
            if (worker.isAlive()) {
                worker.interrupt();
                worker.join(2000);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        drainQueue(Status.CANCELLED, "shutdown");
        synchronized (admission) {
            dispatcher = null;
            state = RuntimeStatus.State.STOPPED;
            reason = "stopped";
        }
    }

    /** @return whether the dispatcher is running */
    @Override
    public boolean isRunning() {
        return dispatcher != null;
    }

    // ---------------------------------------------------------------- dispatcher

    private void dispatch() {
        try {
            while (!stopping) {
                if (recheck || System.nanoTime() - nextCheck >= 0) {
                    recheck = false;
                    Reading reading = readiness();
                    if (reading.problem() != null) {
                        nextCheck = System.nanoTime();
                        unavailable(reading.problem());
                        continue;
                    }
                    catalog = reading.models();
                    nextCheck = System.nanoTime() + settings.catalogInterval().toNanos();
                    ready();
                }
                Job job = queue.poll(250, TimeUnit.MILLISECONDS);
                if (job != null) {
                    active = job;
                    try {
                        run(job);
                    } finally {
                        active = null;
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            // A programming error must not leave callers waiting forever: the finally block
            // settles every task, and the status stays non-ready until a restart.
            synchronized (admission) {
                state = RuntimeStatus.State.UNAVAILABLE;
                reason = "adapter-failure";
            }
        } finally {
            Job job = active;
            if (job != null) {
                finish(job, TaskResult.withoutTurn(job.request.taskId(), Status.UNRESOLVED, "shutdown"));
            }
            drainQueue(Status.CANCELLED, "shutdown");
            client.shutdownNow();
        }
    }

    private void ready() {
        synchronized (admission) {
            if (!stopping) {
                state = RuntimeStatus.State.READY;
                reason = null;
            }
        }
        backoffMillis = settings.reconnectInitial().toMillis();
    }

    /** Mark unavailable, end queued tasks with {@code code} and back off, unless a check asks for a new reading. */
    private void unavailable(String code) throws InterruptedException {
        synchronized (admission) {
            if (!stopping) {
                state = RuntimeStatus.State.UNAVAILABLE;
                reason = code;
            }
        }
        drainQueue(Status.UNAVAILABLE, code);
        long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(backoffMillis);
        while (!stopping && !recheck && System.nanoTime() - until < 0) {
            Thread.sleep(Math.min(50, Math.max(1, TimeUnit.NANOSECONDS.toMillis(until - System.nanoTime()))));
        }
        backoffMillis = Math.min(backoffMillis * 2, settings.reconnectMax().toMillis());
    }

    private void drainQueue(Status status, String code) {
        List<Job> drained = new ArrayList<>();
        queue.drainTo(drained);
        drained.forEach(job -> finish(job, TaskResult.withoutTurn(job.request.taskId(), status, code)));
    }

    private void finish(Job job, TaskResult result) {
        if (job.future.complete(result)) {
            live.remove(job.request.taskId(), job);
        }
    }

    // ---------------------------------------------------------------- readiness

    /** Ask the gateway for this backend's destination, then the provider for its models. Changes no state. */
    private Reading readiness() throws InterruptedException {
        Optional<List<HostedDestinations.Destination>> configured = destinations.read();
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
        if (configured.isEmpty()) {
            return new Reading("gateway-unreachable", null);
        }
        Optional<HostedDestinations.Destination> own = configured.get().stream()
                .filter(destination -> destination.id().equals(protocol.backend())).findFirst();
        if (own.isEmpty()) {
            return new Reading("destination-not-configured", null);
        }
        if (!protocol.backend().equals(own.get().protocol())) {
            return new Reading("destination-protocol-mismatch", null);
        }
        return own.get().key() == HostedDestinations.Key.MISSING ? new Reading("key-missing", null) : models();
    }

    private Reading models() throws InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(settings.uri(protocol.backend(), protocol.modelsRoute()))
                .timeout(settings.requestTimeout()).GET().build();
        CompletableFuture<HttpResponse<byte[]>> pending = client.sendAsync(request,
                info -> new BoundedBody(MAX_RESPONSE_BYTES));
        try {
            while (!stopping) {
                try {
                    return models(GatewayAnswer.of(json, pending.get(POLL_SLICE_NANOS, TimeUnit.NANOSECONDS)));
                } catch (TimeoutException slice) {
                    continue;
                } catch (ExecutionException failed) {
                    if (causedBy(failed, BoundedBody.TooLarge.class)) {
                        return new Reading("catalog-malformed", null);
                    }
                    // The gateway has just answered, so anything but a refused connection is the provider's silence.
                    return new Reading(unconnected(failed) ? "gateway-unreachable" : "provider-unreachable", null);
                }
            }
            return new Reading("runtime-stopped", null);
        } finally {
            pending.cancel(true);
        }
    }

    private Reading models(GatewayAnswer answer) {
        if (answer.notSent() != null) {
            return new Reading(answer.notSent(), null);
        }
        if (answer.refusal() != null) {
            return new Reading(answer.uncertain() ? "provider-unreachable" : "provider-error", null);
        }
        return switch (answer.status()) {
            case 200 -> {
                try {
                    yield new Reading(null, protocol.parseModels(answer.body()));
                } catch (HostedProtocol.Refused refused) {
                    yield new Reading(refused.code(), null);
                }
            }
            case 401, 403 -> new Reading("key-rejected", null);
            case 402, 429 -> new Reading("provider-rate-limited", null);
            case 404, 405 -> new Reading(protocol.listOptional() ? null : "provider-error", null);
            default -> new Reading("provider-error", null);
        };
    }

    // ---------------------------------------------------------------- one task

    private void run(Job job) throws InterruptedException {
        TaskRequest request = job.request;
        UUID id = request.taskId();
        if (job.cancelRequested) {
            finish(job, TaskResult.withoutTurn(id, Status.CANCELLED, "cancelled"));
            return;
        }
        if (System.nanoTime() - job.deadline >= 0) {
            finish(job, TaskResult.withoutTurn(id, Status.TIMED_OUT, "expired-in-queue"));
            return;
        }
        ProfileResolver.Resolution resolution = resolve(request);
        if (!(resolution instanceof ProfileResolver.Resolved resolved)) {
            finish(job, TaskResult.withoutTurn(id, Status.FAILED, ((ProfileResolver.Refused) resolution).code()));
            return;
        }
        ObjectNode schema = schema(request.outputSchema());
        if (schema == null) {
            finish(job, TaskResult.withoutTurn(id, Status.FAILED, "invalid-output-schema"));
            return;
        }
        if (System.nanoTime() - coolUntil < 0) {
            finish(job, TaskResult.withoutTurn(id, Status.UNAVAILABLE, "provider-rate-limited"));
            return;
        }
        Conversation conversation;
        synchronized (sessions) {
            conversation = sessions.computeIfAbsent(request.sessionId(), session -> new Conversation());
        }
        long next = new HostedProtocol.Message("user", request.instructions()).bytes();
        if (conversation.bytes + next > settings.maxConversationBytes()) {
            conversation.clear();
        }
        boolean fresh = conversation.messages.isEmpty();
        byte[] body = json.writeValueAsBytes(protocol.body(resolved.settings(), conversation.messages,
                request.instructions(), schema, settings.maxTokens(resolved.slot())));
        Settled settled = exchange(id, body, job.deadline, () -> job.cancelRequested,
                provenance(resolved.settings(), resolved.degradedFrom()), fresh);
        TaskResult result = settled.result();
        if (result.status() == Status.COMPLETED) {
            // On a retired session this is a detached object: the retirement stands.
            conversation.add("user", request.instructions());
            conversation.add("assistant", result.output());
        } else if (DOUBTFUL.contains(result.errorCode())) {
            nextCheck = System.nanoTime();
        }
        if (settled.coolDown() != null) {
            coolUntil = System.nanoTime() + settled.coolDown().toNanos();
        }
        finish(job, result);
    }

    private ProfileResolver.Resolution resolve(TaskRequest request) {
        Map<String, HostedProtocol.Model> models = catalog;
        ProfileResolver.Resolution listed = profiles.resolve(request.slot(), protocol.backend(),
                candidate -> models == null || models.containsKey(candidate.model()));
        return listed instanceof ProfileResolver.Refused refused && refused.code().equals("slot-unsupported")
                ? profiles.resolve(request.slot(), protocol.backend(), candidate -> true) : listed;
    }

    private ObjectNode schema(String text) {
        try {
            return json.readTree(text) instanceof ObjectNode schema ? schema : null;
        } catch (JacksonException malformed) {
            return null;
        }
    }

    private TaskResult.Provenance provenance(EffectiveSettings effective, EffectiveSettings degradedFrom) {
        return new TaskResult.Provenance(protocol.backend(), protocol.version(), effective.model(), effective.effort(),
                degradedFrom);
    }

    /** Send one request and wait for its result, aborting it on cancellation, deadline or shutdown. */
    private Settled exchange(UUID id, byte[] body, long deadline, BooleanSupplier cancelled,
            TaskResult.Provenance provenance, boolean fresh) throws InterruptedException {
        HttpRequest http = HttpRequest.newBuilder(settings.uri(protocol.backend(), protocol.taskRoute()))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        CompletableFuture<HttpResponse<byte[]>> pending = client.sendAsync(http,
                info -> new BoundedBody(MAX_RESPONSE_BYTES));
        try {
            while (true) {
                if (stopping || cancelled.getAsBoolean()) {
                    return new Settled(new TaskResult(id, Status.CANCELLED, null, stopping ? "shutdown" : "cancelled",
                            provenance, fresh), null);
                }
                if (System.nanoTime() - deadline >= 0) {
                    return new Settled(new TaskResult(id, Status.TIMED_OUT, null, "timeout", provenance, fresh), null);
                }
                try {
                    GatewayAnswer answer = GatewayAnswer.of(json, pending.get(POLL_SLICE_NANOS, TimeUnit.NANOSECONDS));
                    return new Settled(reply(id, answer, provenance, fresh), coolDown(answer));
                } catch (TimeoutException slice) {
                    continue;
                } catch (ExecutionException failed) {
                    return new Settled(failure(id, failed, provenance, fresh), null);
                }
            }
        } finally {
            pending.cancel(true);
        }
    }

    /** @return the pause a provider's own 429 asks for; the gateway's budget refusal needs none, because it costs nothing */
    private static Duration coolDown(GatewayAnswer answer) {
        if (answer.refusal() != null || answer.status() != 429 || answer.retryAfter() == null) {
            return null;
        }
        return answer.retryAfter().compareTo(LONGEST_COOL_DOWN) > 0 ? LONGEST_COOL_DOWN : answer.retryAfter();
    }

    /**
     * Provenance marks a call that the provider may have run, which the scheduler then counts, or one that was refused for
     * what it holds. The session registry retires the session of both, because an oversized history is a likely cause.
     */
    private TaskResult reply(UUID id, GatewayAnswer answer, TaskResult.Provenance provenance, boolean fresh) {
        if (answer.notSent() != null) {
            return TaskResult.withoutTurn(id, Status.UNAVAILABLE, answer.notSent());
        }
        if (answer.uncertain()) {
            return new TaskResult(id, Status.UNRESOLVED, null, "connection-lost", provenance, fresh);
        }
        if (answer.refusal() != null) {
            return failed(id, answer.status() < 500 ? "turn-rejected" : "response-refused", provenance, fresh);
        }
        return switch (answer.status()) {
            case 200 -> {
                try {
                    yield new TaskResult(id, Status.COMPLETED, protocol.parseReply(answer.body()), null, provenance, fresh);
                } catch (HostedProtocol.Refused refused) {
                    yield failed(id, refused.code(), provenance, fresh);
                }
            }
            case 401, 403 -> TaskResult.withoutTurn(id, Status.UNAVAILABLE, "key-rejected");
            case 402, 429 -> TaskResult.withoutTurn(id, Status.UNAVAILABLE, "provider-rate-limited");
            case 404 -> TaskResult.withoutTurn(id, Status.FAILED, "model-unknown");
            default -> failed(id, answer.status() >= 500 ? "provider-error" : answer.status() >= 400 ? "turn-rejected"
                    : "malformed-completion", provenance, fresh);
        };
    }

    private static TaskResult failed(UUID id, String code, TaskResult.Provenance provenance, boolean fresh) {
        return new TaskResult(id, Status.FAILED, null, code, provenance, fresh);
    }

    private static TaskResult failure(UUID id, Throwable cause, TaskResult.Provenance provenance, boolean fresh) {
        if (causedBy(cause, BoundedBody.TooLarge.class)) {
            return failed(id, "response-refused", provenance, fresh);
        }
        // Without a connection nothing was sent.
        return unconnected(cause) ? TaskResult.withoutTurn(id, Status.UNAVAILABLE, "gateway-unreachable")
                : new TaskResult(id, Status.UNRESOLVED, null, "connection-lost", provenance, fresh);
    }

    private static boolean unconnected(Throwable failure) {
        return causedBy(failure, ConnectException.class) || causedBy(failure, HttpConnectTimeoutException.class);
    }

    private static boolean causedBy(Throwable failure, Class<? extends Throwable> type) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (type.isInstance(current)) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- handle

    /** Queued or running task; the caller's handle. */
    private final class Job implements TaskHandle {
        private final TaskRequest request;
        private final long deadline;
        private final CompletableFuture<TaskResult> future = new CompletableFuture<>();
        private volatile boolean cancelRequested;

        private Job(TaskRequest request) {
            this.request = request;
            this.deadline = System.nanoTime() + request.timeout().toNanos();
        }

        @Override
        public UUID taskId() {
            return request.taskId();
        }

        @Override
        public CompletionStage<TaskResult> result() {
            return future.minimalCompletionStage();
        }

        @Override
        public boolean cancel() {
            if (future.isDone()) {
                return false;
            }
            cancelRequested = true;
            if (queue.remove(this)) {
                finish(this, TaskResult.withoutTurn(request.taskId(), Status.CANCELLED, "cancelled"));
            }
            return true;
        }
    }
}
