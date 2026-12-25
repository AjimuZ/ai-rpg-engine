package org.rpgengine.inference.claude;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.rpgengine.inference.CompletedTaskHandle;
import org.rpgengine.inference.DispatchJournal;
import org.rpgengine.inference.EffectiveSettings;
import org.rpgengine.inference.ModelOffer;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.ProfileResolver;
import org.rpgengine.inference.RuntimeDetails;
import org.rpgengine.inference.RuntimeStatus;
import org.rpgengine.inference.SelectedRuntime;
import org.rpgengine.inference.TaskHandle;
import org.rpgengine.inference.TaskRequest;
import org.rpgengine.inference.TaskResult;
import org.rpgengine.inference.TaskResult.Status;
import org.springframework.context.SmartLifecycle;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/**
 * Adapter of the selectable second runtime behind the runtime-neutral {@link NarrationTaskPort} (P20.3-A, docs/33).
 *
 * <p>Admission and concurrency match the other adapters: submissions enter one bounded FIFO queue and a single dispatcher
 * thread runs one task at a time. A full queue rejects immediately ({@code queue-full}); while the runtime is unusable,
 * submissions and queued tasks end UNAVAILABLE with the readiness reason.
 *
 * <p>Readiness: the dispatcher reads the runtime's status at its start, at every {@code status-interval} and after every
 * uncertain outcome. READY means the pinned client, the installation's billing mode, a usable sign-in, no client process
 * left from earlier and no hold. It does not prove that the account can use a model, because the only proof is a task,
 * which would spend the owner's quota: a model that the account refuses is found by the first real task and is not offered
 * again until a restart.
 *
 * <p>Per task: {@link ProfileResolver} resolves the slot afresh to a pair that the runtime lists as qualified (and that is
 * in the owner's allowlist, when set). Model, effort and output schema are sent explicitly with every task. The output is
 * returned as untrusted text; the contract runner validates it as it validates any other adapter's.
 *
 * <p>Sessions: a logical session maps to one conversation that the client stores in the runtime's own volume. Only a
 * completed task leaves a conversation that is continued. After any other task that may have run, and when a session is
 * retired or forgotten, the dispatcher has the stored conversation deleted. Everything an earlier engine process left is
 * deleted once, before the first task, because no session outlives the process that opened it (P09.4).
 *
 * <p>Uncertainty: the runtime runs one client at a time, stops it when its connection closes, and confirms every end with
 * a closing line. A task without that line ends UNRESOLVED. {@link #status} then counts one active task until the runtime
 * reports that it is idle, which covers references handed over by {@link #reconcile} in the same way, whichever runtime
 * recorded them: the launcher runs the containers of one runtime only.
 *
 * <p>Holds: a usage limit, a refused account or a billing signal stops every later task (docs/33 section 9). A usage limit
 * ends at the reported time, a refused sign-in when the sign-in changes, and the others only with a restart, because only
 * the owner can settle them. The engine never fails over to another backend instead.
 */
final class ClaudeTaskAdapter implements NarrationTaskPort, SmartLifecycle {
    static final String RUNTIME = "claude";
    /** Prefix of this adapter's references in the write-ahead journal. */
    static final String REFERENCE_PREFIX = "claude:";
    /** Longest single wait of the dispatcher, so cancellation and shutdown are noticed promptly. */
    static final long POLL_SLICE_NANOS = TimeUnit.MILLISECONDS.toNanos(50);
    /** Attempts to delete one conversation before it is left to the deletion at the next start. */
    static final int RETIRE_ATTEMPTS = 3;
    private static final System.Logger LOG = System.getLogger(ClaudeTaskAdapter.class.getName());

    /** Opens one connection for each operation. */
    @FunctionalInterface
    interface Connector {
        /**
         * @return a new connection
         * @throws SupervisorException {@code runtime-unreachable}
         */
        SupervisorConnection open() throws SupervisorException;
    }

    /**
     * The client's conversation behind one logical session.
     *
     * @param id identity in the client's store
     * @param stored whether a completed task left it there, so that it can be continued
     */
    private record Conversation(UUID id, boolean stored) {
    }

    /** A hold and the sign-in it was seen with, null when none was known. */
    private record Held(ClaudeProtocol.Hold hold, ClaudeProtocol.RuntimeFacts signIn) {
    }

    private final ClaudeSettings settings;
    private final ProfileResolver profiles;
    private final Connector connector;
    private final Clock clock;
    private final ArrayBlockingQueue<Job> queue;
    private final Map<UUID, Job> live = new ConcurrentHashMap<>();
    private final Object admission = new Object();
    /** Bindings in order of use; guards itself and {@link #stale}. */
    private final Map<UUID, Conversation> sessions;
    /** Conversations to delete, each with its failed attempts. */
    private final Map<UUID, Integer> stale = new LinkedHashMap<>();
    /** References of an earlier process that nothing has confirmed idle yet. */
    private final Set<String> restartReferences = ConcurrentHashMap.newKeySet();
    /** Pairs whose model the account refused. */
    private final Set<EffectiveSettings> refusedPairs = ConcurrentHashMap.newKeySet();
    private final AtomicLong costMicroUsd = new AtomicLong();
    private volatile RuntimeStatus.State state = RuntimeStatus.State.STOPPED;
    private volatile String reason = "not-started";
    private volatile boolean stopping;
    private volatile Job active;
    private volatile Thread dispatcher;
    private volatile DispatchJournal journal = DispatchJournal.NONE;
    /** Last status the runtime gave, null while there is none; written by the dispatcher only. */
    private volatile ClaudeProtocol.RuntimeFacts facts;
    private volatile Held held;
    /** Whether a client process may still work on a task that ended UNRESOLVED. */
    private volatile boolean unconfirmed;

    // Dispatcher-confined state.
    private boolean recheck;
    private boolean purged;
    private long nextCheck;
    private long backoffMillis;

    /**
     * @param settings validated settings
     * @param profiles resolves each task's slot to explicit settings
     * @param connector opens the runtime's socket
     * @param clock time against which reported limits are read
     */
    ClaudeTaskAdapter(ClaudeSettings settings, ProfileResolver profiles, Connector connector, Clock clock) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.profiles = Objects.requireNonNull(profiles, "profiles");
        this.connector = Objects.requireNonNull(connector, "connector");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.queue = new ArrayBlockingQueue<>(settings.queueCapacity());
        int maxSessions = settings.maxSessions();
        this.sessions = new LinkedHashMap<>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<UUID, Conversation> eldest) {
                // Only costs continuity: the next task of that session starts afresh and says so.
                if (size() <= maxSessions) {
                    return false;
                }
                stale.putIfAbsent(eldest.getValue().id(), 0);
                return true;
            }
        };
    }

    // ---------------------------------------------------------------- port

    /** Admit a task without blocking; see the port's contract. */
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

    /** Forget the conversation of {@code sessionId} and have it deleted from the runtime; idempotent. */
    @Override
    public void retireSession(UUID sessionId) {
        Objects.requireNonNull(sessionId, "sessionId");
        synchronized (sessions) {
            Conversation forgotten = sessions.remove(sessionId);
            if (forgotten != null) {
                stale.putIfAbsent(forgotten.id(), 0);
            }
        }
    }

    /**
     * @return non-sensitive readiness and queue counts; {@code active} is 1 while a task runs, while an unresolved one may
     *         still run and while a handed-over reference is unconfirmed
     */
    @Override
    public RuntimeStatus status() {
        RuntimeStatus.State current = state;
        boolean busy = active != null || unconfirmed || !restartReferences.isEmpty();
        return new RuntimeStatus(RUNTIME, current, current == RuntimeStatus.State.READY ? null : reason, queue.size(),
                busy ? 1 : 0);
    }

    /**
     * @return the pinned client, the sign-in last reported, the end of a usage limit, and with a key the client's own
     *         estimate of the cost; under a plan that estimate is not a bill, so none is given
     */
    @Override
    public Optional<RuntimeDetails> detailsOf(String backend) {
        Objects.requireNonNull(backend, "backend");
        if (!backend.equals(RUNTIME)) {
            return Optional.empty();
        }
        ClaudeProtocol.RuntimeFacts last = facts;
        Held current = held;
        return Optional.of(new RuntimeDetails(ClaudeProtocol.CLIENT_VERSION, last == null ? null : last.signIn(),
                last == null ? null : last.loginExpiresAt(), current == null ? null : current.hold().until(),
                settings.billing() == SelectedRuntime.Billing.API_KEY ? costMicroUsd.get() : null));
    }

    /** @return whether a task could use {@code model} now, by the same test that resolves tasks */
    @Override
    public Optional<Boolean> listsModel(String backend, String model) {
        Objects.requireNonNull(backend, "backend");
        Objects.requireNonNull(model, "model");
        return offered(backend).map(pairs -> pairs.stream().anyMatch(pair -> pair.model().equals(model)));
    }

    /**
     * @return the qualified models in the runtime's order, each with its qualified efforts only: the client ignores an
     *         effort it does not support without saying so. A single effort is also the suggested one.
     */
    @Override
    public Optional<List<ModelOffer>> availableModels(String backend) {
        Objects.requireNonNull(backend, "backend");
        return offered(backend).map(pairs -> {
            Map<String, List<String>> efforts = new LinkedHashMap<>();
            pairs.forEach(pair -> efforts.computeIfAbsent(pair.model(), model -> new ArrayList<>()).add(pair.effort()));
            return efforts.entrySet().stream().map(model -> new ModelOffer(model.getKey(), model.getValue(),
                    model.getValue().size() == 1 ? model.getValue().getFirst() : null)).toList();
        });
    }

    /** @return the pairs a task can use now, empty for another backend or while the runtime is not ready */
    private Optional<List<EffectiveSettings>> offered(String backend) {
        ClaudeProtocol.RuntimeFacts last = facts;
        if (!backend.equals(RUNTIME) || state != RuntimeStatus.State.READY || last == null) {
            return Optional.empty();
        }
        return Optional.of(last.pairs().stream().filter(pair -> !refusedPairs.contains(pair)).toList());
    }

    /** Use {@code journal} for the write-ahead record of every later task. */
    @Override
    public void attachJournal(DispatchJournal journal) {
        this.journal = Objects.requireNonNull(journal, "journal");
    }

    /**
     * Treat references recorded by an earlier process as possibly still running until the runtime reports that it is
     * idle. Malformed references cannot have been recorded and are ignored.
     */
    @Override
    public void reconcile(Collection<String> references) {
        Objects.requireNonNull(references, "references");
        for (String reference : references) {
            if (reference != null && DispatchJournal.REFERENCE.matcher(reference).matches()) {
                restartReferences.add(reference);
            }
        }
    }

    // ---------------------------------------------------------------- lifecycle

    /** Start the dispatcher; tasks queue until the first status was read. */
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
            recheck = true;
            dispatcher = Thread.ofPlatform().daemon().name("claude-dispatcher").start(this::dispatch);
        }
    }

    /**
     * Stop admissions, cancel queued tasks and interrupt the running one. Bounded by the interrupt and request timeouts;
     * a client that is not confirmed by then is stopped by the runtime, because its connection closes.
     */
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
            worker.join(settings.interruptTimeout().plus(settings.requestTimeout()).toMillis() + 1000);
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
                if (recheck || !restartReferences.isEmpty() || System.nanoTime() - nextCheck >= 0) {
                    recheck = false;
                    String problem = inspect();
                    if (problem != null) {
                        recheck = true;
                        unavailable(problem);
                        continue;
                    }
                    nextCheck = System.nanoTime() + settings.statusInterval().toNanos();
                    ready();
                }
                if (!deleteStale()) {
                    recheck = true;
                    continue;
                }
                Job job = queue.poll(250, TimeUnit.MILLISECONDS);
                if (job != null) {
                    active = job;
                    try {
                        run(job);
                    } finally {
                        abandon(job);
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
            drainQueue(Status.CANCELLED, "shutdown");
        }
    }

    /**
     * Settle a task that {@link #run} left without a result: a stop that did not end in time interrupted it, or a
     * programming error ended it. Its closed connection stops the client, and nothing may continue its conversation.
     */
    private void abandon(Job job) {
        if (!job.future.isDone()) {
            unconfirmed = true;
            retireSession(job.request.sessionId());
            finish(job, TaskResult.withoutTurn(job.request.taskId(), Status.UNRESOLVED,
                    stopping ? "shutdown" : "adapter-failure"));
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

    /** Mark unavailable, end queued tasks with {@code code} and back off before the next attempt. */
    private void unavailable(String code) throws InterruptedException {
        synchronized (admission) {
            if (!stopping) {
                state = RuntimeStatus.State.UNAVAILABLE;
                reason = code;
            }
        }
        drainQueue(Status.UNAVAILABLE, code);
        long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(backoffMillis);
        while (!stopping && System.nanoTime() - until < 0) {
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

    /**
     * Read the runtime's status, confirm what it proves and delete what an earlier process left.
     *
     * @return null when the next task may run, otherwise the fixed reason it may not
     */
    private String inspect() throws InterruptedException {
        Set<String> handedOver = Set.copyOf(restartReferences);
        ClaudeProtocol.RuntimeFacts current;
        try {
            current = ClaudeProtocol.parseStatus(ask(ClaudeProtocol.statusRequest(), ClaudeProtocol.STATUS));
        } catch (SupervisorException failed) {
            facts = null;
            return failed.code();
        }
        facts = current;
        if (!current.authMode().equals(settings.billing().wire())) {
            return "auth-mode-mismatch";
        }
        if (current.busy()) {
            return "reconciliation-pending";
        }
        // One client runs at a time, so an idle runtime proves the end of everything started before.
        unconfirmed = false;
        restartReferences.removeAll(handedOver);
        if (!purged) {
            try {
                ask(ClaudeProtocol.purgeRequest(), ClaudeProtocol.DONE);
            } catch (SupervisorException failed) {
                if (!failed.code().equals("transcripts-left")) {
                    return failed.code();
                }
                LOG.log(System.Logger.Level.WARNING, "some conversations of an earlier run could not be deleted");
            }
            purged = true;
        }
        String signIn = signInProblem(current.signIn());
        return signIn != null ? signIn : heldBack(current);
    }

    private String signInProblem(String signIn) {
        String usable = settings.billing() == SelectedRuntime.Billing.API_KEY ? "api-key" : "signed-in";
        if (signIn.equals(usable)) {
            return null;
        }
        return switch (signIn) {
            case "signed-out" -> "sign-in-required";
            case "unsupported" -> "unsupported-auth";
            default -> "sign-in-unknown";
        };
    }

    /** Lift a hold that has ended. @return the code of one that has not, or null */
    private String heldBack(ClaudeProtocol.RuntimeFacts current) {
        Held standing = held;
        if (standing == null) {
            return null;
        }
        ClaudeProtocol.Hold hold = standing.hold();
        boolean expired = hold.until() != null && !clock.instant().isBefore(hold.until());
        boolean signedInAgain = hold.endsWithSignIn() && standing.signIn() != null && !current.sameSignIn(standing.signIn());
        if (expired || signedInAgain) {
            held = null;
            return null;
        }
        return hold.code();
    }

    /**
     * Carry out one short operation.
     *
     * @param request its request line
     * @param expected kind of its answer
     * @return the answer's object
     * @throws SupervisorException the code of a refusal, of a broken connection or {@code runtime-timeout}
     */
    private JsonNode ask(byte[] request, String expected) throws SupervisorException, InterruptedException {
        try (SupervisorConnection connection = connector.open()) {
            sent(connection, request);
            long deadline = System.nanoTime() + settings.requestTimeout().toNanos();
            while (!stopping && System.nanoTime() - deadline < 0) {
                SupervisorConnection.Line line = connection.poll(POLL_SLICE_NANOS);
                if (line == null) {
                    continue;
                }
                if (line.kind().equals(expected)) {
                    return line.body();
                }
                throw new SupervisorException(line.kind().equals(ClaudeProtocol.REFUSED)
                        ? ClaudeProtocol.refusal(line.body()) : "frame-invalid");
            }
            throw new SupervisorException(stopping ? "stopping" : "runtime-timeout");
        }
    }

    /** @return whether everything was written; a failure shows again, with any refusal before it, in the next poll */
    private static boolean sent(SupervisorConnection connection, byte[]... parts) {
        try {
            connection.send(parts);
            return true;
        } catch (SupervisorException broken) {
            return false;
        }
    }

    /**
     * Delete the conversations that nothing continues any more.
     *
     * @return false when one deletion failed, so the status must be read again first
     */
    private boolean deleteStale() throws InterruptedException {
        while (!stopping) {
            UUID conversation;
            synchronized (sessions) {
                if (stale.isEmpty()) {
                    return true;
                }
                conversation = stale.keySet().iterator().next();
            }
            try {
                ask(ClaudeProtocol.retireRequest(conversation), ClaudeProtocol.DONE);
                synchronized (sessions) {
                    stale.remove(conversation);
                }
            } catch (SupervisorException failed) {
                boolean given;
                synchronized (sessions) {
                    given = stale.merge(conversation, 1, Integer::sum) >= RETIRE_ATTEMPTS;
                    if (given) {
                        stale.remove(conversation);
                    }
                }
                if (given) {
                    LOG.log(System.Logger.Level.WARNING, "a conversation could not be deleted before the next start");
                }
                return false;
            }
        }
        return true;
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
        // Resolved afresh for every task: nothing is inherited from an earlier one.
        Set<EffectiveSettings> pairs = facts.pairs();
        ProfileResolver.Resolution resolution = profiles.resolve(request.slot(), RUNTIME,
                pair -> pairs.contains(pair) && !refusedPairs.contains(pair));
        if (!(resolution instanceof ProfileResolver.Resolved resolved)) {
            finish(job, TaskResult.withoutTurn(id, Status.FAILED, ((ProfileResolver.Refused) resolution).code()));
            return;
        }
        if (!isObject(request.outputSchema())) {
            finish(job, TaskResult.withoutTurn(id, Status.FAILED, "invalid-output-schema"));
            return;
        }
        Conversation conversation;
        synchronized (sessions) {
            conversation = sessions.computeIfAbsent(request.sessionId(),
                    session -> new Conversation(UUID.randomUUID(), false));
        }
        TaskResult result = recordStart(id, REFERENCE_PREFIX + conversation.id())
                ? converse(job, conversation, resolved)
                : TaskResult.withoutTurn(id, Status.FAILED, "dispatch-journal-unavailable");
        keepOrDrop(request.sessionId(), conversation, result);
        finish(job, result);
    }

    private static boolean isObject(String schema) {
        try {
            return ClaudeProtocol.JSON.readTree(schema).isObject();
        } catch (JacksonException malformed) {
            return false;
        }
    }

    /** @return true when the journal durably recorded the reference; a failing journal refuses the start */
    private boolean recordStart(UUID taskId, String reference) {
        try {
            return journal.recordStart(taskId, reference);
        } catch (RuntimeException failure) {
            return false;
        }
    }

    /** Continue a conversation only after a completed task, and keep an earlier one that this task never reached. */
    private void keepOrDrop(UUID sessionId, Conversation conversation, TaskResult result) {
        boolean ran = result.provenance() != null || result.status() == Status.UNRESOLVED;
        synchronized (sessions) {
            if (result.status() == Status.COMPLETED) {
                if (!sessions.replace(sessionId, conversation, new Conversation(conversation.id(), true))) {
                    // Retired while the task ran, and possibly deleted before the client stored it.
                    stale.putIfAbsent(conversation.id(), 0);
                }
            } else if (ran) {
                sessions.remove(sessionId, conversation);
                stale.putIfAbsent(conversation.id(), 0);
            } else if (!conversation.stored()) {
                sessions.remove(sessionId, conversation);
            }
        }
    }

    /** Send one task and follow it to its closing line, interrupting it when required. */
    private TaskResult converse(Job job, Conversation conversation, ProfileResolver.Resolved resolved)
            throws InterruptedException {
        TaskRequest request = job.request;
        UUID id = request.taskId();
        EffectiveSettings effective = resolved.settings();
        byte[] schema = request.outputSchema().getBytes(StandardCharsets.UTF_8);
        byte[] prompt = request.instructions().getBytes(StandardCharsets.UTF_8);
        byte[] header = ClaudeProtocol.runRequest(id, conversation.id(), conversation.stored(), effective, schema.length,
                prompt.length);
        TaskResult.Provenance provenance = new TaskResult.Provenance(RUNTIME, ClaudeProtocol.CLIENT_VERSION,
                effective.model(), effective.effort(), resolved.degradedFrom());
        boolean fresh = !conversation.stored();
        try (SupervisorConnection connection = connector.open()) {
            // The runtime starts nothing before it has read the whole request.
            boolean complete = sent(connection, header, schema, prompt);
            var turn = new ClaudeProtocol.TurnTracker(effective, settings.billing());
            String stopped = null;
            long stopDeadline = 0;
            while (true) {
                long now = System.nanoTime();
                if (stopped == null) {
                    stopped = stopReason(job, turn, now);
                    if (stopped != null) {
                        stopDeadline = now + settings.interruptTimeout().toNanos();
                        interrupt(connection);
                    }
                } else if (now - stopDeadline >= 0) {
                    return unresolved(id, "interrupt-unconfirmed", provenance, fresh);
                }
                SupervisorConnection.Line line;
                ClaudeProtocol.Exit exit = null;
                try {
                    line = connection.poll(POLL_SLICE_NANOS);
                    if (line == null) {
                        continue;
                    }
                    if (line.kind().equals(ClaudeProtocol.EXIT)) {
                        exit = ClaudeProtocol.parseExit(line.body());
                    }
                } catch (SupervisorException lost) {
                    if (complete) {
                        return unresolved(id, lost.code(), provenance, fresh);
                    }
                    recheck = true;
                    return TaskResult.withoutTurn(id, Status.UNAVAILABLE, "runtime-unreachable");
                }
                switch (line.kind()) {
                    case ClaudeProtocol.EVENT -> turn.accept(line.body());
                    case ClaudeProtocol.EXIT -> {
                        ClaudeProtocol.Outcome outcome = turn.settle(exit, stopped, clock.instant());
                        note(outcome, effective, turn.costMicroUsd());
                        return outcome.ran()
                                ? new TaskResult(id, outcome.status(), outcome.output(), outcome.code(), provenance, fresh)
                                : TaskResult.withoutTurn(id, outcome.status(), outcome.code());
                    }
                    case ClaudeProtocol.REFUSED -> {
                        return refused(id, ClaudeProtocol.refusal(line.body()));
                    }
                    default -> {
                        return unresolved(id, "frame-invalid", provenance, fresh);
                    }
                }
            }
        } catch (SupervisorException unreachable) {
            recheck = true;
            return TaskResult.withoutTurn(id, Status.UNAVAILABLE, unreachable.code());
        }
    }

    private String stopReason(Job job, ClaudeProtocol.TurnTracker turn, long now) {
        if (turn.violation() != null) {
            return turn.violation();
        }
        if (stopping) {
            return "shutdown";
        }
        if (job.cancelRequested) {
            return "cancelled";
        }
        return now - job.deadline >= 0 ? "timeout" : null;
    }

    private static void interrupt(SupervisorConnection connection) {
        try {
            connection.interrupt();
        } catch (SupervisorException lost) {
            // The closing line may already be here; if not, the next poll reports the lost connection.
        }
    }

    /** Take over what a finished task revealed, before its result is visible. */
    private void note(ClaudeProtocol.Outcome outcome, EffectiveSettings effective, long cost) {
        costMicroUsd.addAndGet(cost);
        if (outcome.pairRefused()) {
            refusedPairs.add(effective);
        }
        if (outcome.hold() != null) {
            held = new Held(outcome.hold(), facts);
            recheck = true;
        }
        if (outcome.status() == Status.UNRESOLVED) {
            unconfirmed = true;
            recheck = true;
        } else if (outcome.status() == Status.UNAVAILABLE) {
            recheck = true;
        }
    }

    private TaskResult unresolved(UUID id, String code, TaskResult.Provenance provenance, boolean fresh) {
        unconfirmed = true;
        recheck = true;
        return new TaskResult(id, Status.UNRESOLVED, null, code, provenance, fresh);
    }

    /** The runtime started nothing. When it is busy, something from earlier still runs in it. */
    private TaskResult refused(UUID id, String code) {
        if (code.equals("request-refused")) {
            return TaskResult.withoutTurn(id, Status.FAILED, "turn-rejected");
        }
        unconfirmed |= code.equals("runtime-busy");
        recheck = true;
        return TaskResult.withoutTurn(id, Status.UNAVAILABLE, code);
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
