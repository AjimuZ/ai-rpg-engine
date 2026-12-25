package org.rpgengine.inference;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.rpgengine.inference.TaskResult.Status;
import org.springframework.context.SmartLifecycle;

/**
 * What the engine sees of a narration runtime, whichever one the owner selected (QA-42, ADR 0020 decision 5). Each
 * runtime's adapter runs these same cases against its own scripted runtime, so an expectation written here holds for
 * both: the same status and code, the same provenance, the same number of started tasks.
 *
 * <p>Two outcomes may be named differently, because each protocol breaks in its own way: a lost answer and an action
 * outside the isolation profile. For those the cases compare the status and what follows, not the code.
 *
 * <p>The scripted runtimes prove the adapters, not the real clients behind them.
 */
public abstract class NarrationPortContract {
    /** What the scripted runtime does with a task. */
    protected enum Behaviour {
        /** Answers with {@link #OUTPUT}. */
        COMPLETES,
        /** Runs until the engine interrupts it, and confirms the interruption. */
        HOLDS,
        /** The owner's plan has no usage left. */
        USAGE_LIMIT,
        /** The provider is overloaded. */
        OVERLOADED,
        /** The provider refuses the stored sign-in. */
        SIGN_IN_REFUSED,
        /** The provider refuses the request itself. */
        REQUEST_REFUSED,
        /** The conversation no longer fits in the model's context. */
        TOO_LONG,
        /** The connection ends while the task runs. */
        LOSES_CONNECTION,
        /** The runtime uses a tool that no task may use. */
        USES_A_TOOL
    }

    /** The structured answer of every completed task. */
    protected static final String OUTPUT = "{\"text\":\"The marker is blue.\"}";
    /**
     * Text shaped like a key, which every scripted failure carries in its private diagnostic. It is assembled here so that
     * no file holds a key-shaped literal.
     */
    protected static final String SENTINEL = String.join("-", "sk", "parity", "0123456789".repeat(4));
    /** Queue bound that every adapter under test is created with. */
    protected static final int QUEUE_CAPACITY = 2;
    private static final String SCHEMA = "{\"type\":\"object\"}";
    private static final String PLAIN = "Narrate.";
    private static final Duration LONG = Duration.ofSeconds(30);

    private final Map<InferenceSlot, SlotAssignment> assigned = new EnumMap<>(InferenceSlot.class);
    private final List<NarrationTaskPort> created = new CopyOnWriteArrayList<>();

    /** @return the runtime's backend name */
    protected abstract String backend();

    /** @return the version that the adapter was written for */
    protected abstract String version();

    /** @return a pair that the scripted runtime offers */
    protected abstract EffectiveSettings pair();

    /** @return another offered pair, of another model */
    protected abstract EffectiveSettings otherPair();

    /** @return an offered model with an effort that is not offered for it */
    protected abstract EffectiveSettings unsupportedPair();

    /**
     * Create one engine process's adapter over this test's scripted runtime, without starting it. The adapter must also be
     * a {@link SmartLifecycle}, accept {@link #QUEUE_CAPACITY} waiting tasks and look again at an unusable runtime within
     * a second.
     */
    protected abstract NarrationTaskPort create(ProfileResolver profiles);

    /**
     * Prepare the runtime for one more task. Tasks are prepared in the order in which they will start.
     *
     * @return the instructions with which that task must be submitted
     */
    protected abstract String next(Behaviour behaviour);

    /** @return the settings that the runtime received with each task it was given, in order */
    protected abstract List<EffectiveSettings> given();

    /** Sign the owner in or out inside the runtime. */
    protected abstract void signedIn(boolean signedIn);

    /** Let the runtime report a version that the adapter was not written for. */
    protected abstract void reportAnotherVersion();

    /** Stop every adapter; a scripted runtime is closed by its own class. */
    @AfterEach
    void stopAdapters() {
        created.forEach(port -> ((SmartLifecycle) port).stop());
    }

    // ---------------------------------------------------------------- helpers

    private NarrationTaskPort process() {
        NarrationTaskPort port = create(new ProfileResolver(slot -> Optional.ofNullable(assigned.get(slot)),
                ModelAllowlist.empty(), Optional.empty()));
        created.add(port);
        return port;
    }

    private void assign(InferenceSlot slot, EffectiveSettings settings) {
        assigned.put(slot, SlotAssignment.of(backend(), settings));
    }

    /** A started and ready adapter with {@link #pair} on the standard slot. */
    private NarrationTaskPort ready() throws InterruptedException {
        assign(InferenceSlot.STANDARD, pair());
        NarrationTaskPort port = process();
        ((SmartLifecycle) port).start();
        awaitIdle(port);
        return port;
    }

    private static void until(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean() && System.nanoTime() - deadline < 0) {
            Thread.sleep(5);
        }
        assertThat(condition.getAsBoolean()).as(what).isTrue();
    }

    /** Wait until the port is ready and nothing may still run in the runtime. */
    private static void awaitIdle(NarrationTaskPort port) throws InterruptedException {
        until("ready and idle", () -> {
            RuntimeStatus status = port.status();
            return status.state() == RuntimeStatus.State.READY && status.active() == 0;
        });
    }

    private static void awaitReason(NarrationTaskPort port, String reason) throws InterruptedException {
        until(reason, () -> {
            RuntimeStatus status = port.status();
            return status.state() == RuntimeStatus.State.UNAVAILABLE && reason.equals(status.reasonCode());
        });
    }

    private void awaitGiven(int count) throws InterruptedException {
        until(count + " started tasks", () -> given().size() >= count);
    }

    private static TaskRequest request(UUID session, InferenceSlot slot, String instructions, Duration timeout) {
        return new TaskRequest(UUID.randomUUID(), session, slot, instructions, SCHEMA, timeout);
    }

    private static TaskRequest request(String instructions) {
        return request(UUID.randomUUID(), InferenceSlot.STANDARD, instructions, LONG);
    }

    private static TaskRequest light() {
        return request(UUID.randomUUID(), InferenceSlot.LIGHT, PLAIN, LONG);
    }

    private static TaskResult result(TaskHandle handle) throws Exception {
        return handle.result().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private static TaskResult run(NarrationTaskPort port, UUID session, String instructions) throws Exception {
        return result(port.submit(request(session, InferenceSlot.STANDARD, instructions, LONG)));
    }

    private TaskResult.Provenance provenance(EffectiveSettings settings) {
        return new TaskResult.Provenance(backend(), version(), settings.model(), settings.effort());
    }

    /** The result of a first task of its session that reached the runtime on {@link #pair}. */
    private TaskResult ended(TaskRequest request, Status status, String code) {
        return new TaskResult(request.taskId(), status, null, code, provenance(pair()), true);
    }

    private static void refused(NarrationTaskPort port, TaskRequest request, Status status, String code) throws Exception {
        assertThat(result(port.submit(request))).isEqualTo(TaskResult.withoutTurn(request.taskId(), status, code));
    }

    private String otherBackend() {
        return backend().equals(SelectedRuntime.CODEX) ? SelectedRuntime.CLAUDE : SelectedRuntime.CODEX;
    }

    // ---------------------------------------------------------------- tasks and sessions

    @Test
    void everyTaskCarriesItsOwnSettingsAndNamesThemInItsResult() throws Exception {
        assign(InferenceSlot.DELIBERATE, otherPair());
        NarrationTaskPort port = ready();
        UUID session = UUID.randomUUID();
        TaskRequest first = request(session, InferenceSlot.DELIBERATE, next(Behaviour.COMPLETES), LONG);
        assertThat(result(port.submit(first))).isEqualTo(new TaskResult(first.taskId(), Status.COMPLETED, OUTPUT, null,
                provenance(otherPair()), true));
        TaskRequest second = request(session, InferenceSlot.STANDARD, next(Behaviour.COMPLETES), LONG);
        assertThat(result(port.submit(second))).as("the same conversation with the other slot's settings")
                .isEqualTo(new TaskResult(second.taskId(), Status.COMPLETED, OUTPUT, null, provenance(pair()), false));
        assertThat(given()).containsExactly(otherPair(), pair());
    }

    @Test
    void anotherSessionAndARetiredOneStartWithoutEarlierContext() throws Exception {
        NarrationTaskPort port = ready();
        UUID session = UUID.randomUUID();
        assertThat(run(port, session, next(Behaviour.COMPLETES)).freshSession()).isTrue();
        assertThat(run(port, UUID.randomUUID(), next(Behaviour.COMPLETES)).freshSession()).isTrue();
        assertThat(run(port, session, next(Behaviour.COMPLETES)).freshSession()).isFalse();
        port.retireSession(session);
        port.retireSession(session);
        assertThat(run(port, session, next(Behaviour.COMPLETES)).freshSession()).isTrue();
    }

    @Test
    void anApprovedAlternativeRunsOnlyForAnUnsupportedPairAndIsRecorded() throws Exception {
        NarrationTaskPort port = ready();
        assigned.put(InferenceSlot.STANDARD, new SlotAssignment(backend(), unsupportedPair(), List.of(otherPair())));
        TaskResult result = run(port, UUID.randomUUID(), next(Behaviour.COMPLETES));
        assertThat(result.provenance()).isEqualTo(new TaskResult.Provenance(backend(), version(), otherPair().model(),
                otherPair().effort(), unsupportedPair()));
        assertThat(given()).containsExactly(otherPair());
    }

    @Test
    void theJournalKnowsATaskBeforeTheRuntimeDoes() throws Exception {
        NarrationTaskPort port = ready();
        List<String> recorded = new CopyOnWriteArrayList<>();
        AtomicBoolean durable = new AtomicBoolean(true);
        port.attachJournal((task, reference) -> {
            boolean opaque = DispatchJournal.REFERENCE.matcher(reference).matches();
            recorded.add(task + (opaque ? " after " : " with a refused reference after ") + given().size());
            return durable.get();
        });
        TaskRequest first = request(next(Behaviour.COMPLETES));
        assertThat(result(port.submit(first)).status()).isEqualTo(Status.COMPLETED);
        assertThat(recorded).containsExactly(first.taskId() + " after 0");

        durable.set(false);
        refused(port, request(PLAIN), Status.FAILED, "dispatch-journal-unavailable");
        port.attachJournal((task, reference) -> {
            throw new IllegalStateException("storage");
        });
        refused(port, request(PLAIN), Status.FAILED, "dispatch-journal-unavailable");
        assertThat(given()).hasSize(1);
    }

    // ---------------------------------------------------------------- refusals

    @Test
    void whatCannotRunIsRefusedBeforeTheRuntimeSeesIt() throws Exception {
        NarrationTaskPort port = ready();
        refused(port, light(), Status.FAILED, "slot-unassigned");
        assign(InferenceSlot.LIGHT, unsupportedPair());
        refused(port, light(), Status.FAILED, "slot-unsupported");
        assigned.put(InferenceSlot.LIGHT, SlotAssignment.of(otherBackend(), pair()));
        refused(port, light(), Status.FAILED, "slot-backend-mismatch");
        for (String schema : List.of("[1]", "{", "\"x\"")) {
            refused(port, new TaskRequest(UUID.randomUUID(), UUID.randomUUID(), InferenceSlot.STANDARD, PLAIN, schema, LONG),
                    Status.FAILED, "invalid-output-schema");
        }
        assertThat(given()).isEmpty();
        assertThat(port.status().state()).isEqualTo(RuntimeStatus.State.READY);
    }

    @Test
    void thePortSpeaksForItsOwnRuntimeOnly() throws Exception {
        NarrationTaskPort port = ready();
        assertThat(port.status()).isEqualTo(new RuntimeStatus(backend(), RuntimeStatus.State.READY, null, 0, 0));
        assertThat(port.statusOf(backend())).contains(port.status());
        assertThat(port.detailsOf(backend()).orElseThrow().version()).isEqualTo(version());
        assertThat(port.availableModels(backend()).orElseThrow()).extracting(ModelOffer::model)
                .contains(pair().model(), otherPair().model());

        assertThat(port.statusOf(otherBackend())).isEmpty();
        assertThat(port.detailsOf(otherBackend())).isEmpty();
        assertThat(port.availableModels(otherBackend())).isEmpty();
        assertThat(port.listsModel(otherBackend(), pair().model())).isEmpty();
    }

    @Test
    void theQueueIsBoundedAndCancellationIsConfirmed() throws Exception {
        NarrationTaskPort port = ready();
        TaskRequest running = request(next(Behaviour.HOLDS));
        TaskHandle held = port.submit(running);
        awaitGiven(1);
        TaskRequest dropped = request(PLAIN);
        TaskHandle first = port.submit(dropped);
        TaskHandle second = port.submit(request(next(Behaviour.COMPLETES)));
        refused(port, request(PLAIN), Status.REJECTED, "queue-full");
        refused(port, new TaskRequest(running.taskId(), UUID.randomUUID(), InferenceSlot.STANDARD, PLAIN, SCHEMA, LONG),
                Status.REJECTED, "duplicate-task");
        assertThat(port.status()).isEqualTo(new RuntimeStatus(backend(), RuntimeStatus.State.READY, null, 2, 1));

        assertThat(first.cancel()).isTrue();
        assertThat(result(first)).isEqualTo(TaskResult.withoutTurn(dropped.taskId(), Status.CANCELLED, "cancelled"));
        assertThat(held.cancel()).isTrue();
        assertThat(result(held)).isEqualTo(ended(running, Status.CANCELLED, "cancelled"));
        assertThat(held.cancel()).as("already over").isFalse();
        assertThat(result(second).status()).isEqualTo(Status.COMPLETED);
        assertThat(given()).hasSize(2);
    }

    // ---------------------------------------------------------------- failures

    @ParameterizedTest
    @CsvSource({"USAGE_LIMIT,usageLimitExceeded", "OVERLOADED,serverOverloaded", "SIGN_IN_REFUSED,unauthorized",
            "REQUEST_REFUSED,badRequest", "TOO_LONG,contextWindowExceeded"})
    void aFailureHasTheSameCodeAndKeepsTheRuntimesTextPrivate(Behaviour behaviour, String code) throws Exception {
        NarrationTaskPort port = ready();
        TaskRequest request = request(next(behaviour));
        TaskResult result = result(port.submit(request));
        assertThat(result).isEqualTo(ended(request, Status.FAILED, code));
        assertThat(List.of(result, port.status(), port.detailsOf(backend()), port.availableModels(backend())).toString())
                .doesNotContain(SENTINEL);
        assertThat(given()).as("no second attempt, here or on another model").containsExactly(pair());
    }

    @Test
    void aTaskBeyondItsBudgetIsInterrupted() throws Exception {
        NarrationTaskPort port = ready();
        TaskRequest request = request(UUID.randomUUID(), InferenceSlot.STANDARD, next(Behaviour.HOLDS),
                Duration.ofSeconds(1));
        assertThat(result(port.submit(request))).isEqualTo(ended(request, Status.TIMED_OUT, "timeout"));
        awaitIdle(port);
    }

    @Test
    void aLostAnswerIsUnresolvedAndNeverRepeated() throws Exception {
        NarrationTaskPort port = ready();
        UUID session = UUID.randomUUID();
        TaskRequest request = request(session, InferenceSlot.STANDARD, next(Behaviour.LOSES_CONNECTION), LONG);
        TaskResult lost = result(port.submit(request));
        assertThat(lost).isEqualTo(ended(request, Status.UNRESOLVED, lost.errorCode()));
        awaitIdle(port);
        assertThat(given()).as("the adapter looks at the runtime and does not ask again").hasSize(1);
        TaskResult after = run(port, session, next(Behaviour.COMPLETES));
        assertThat(after.status()).isEqualTo(Status.COMPLETED);
        assertThat(after.freshSession()).as("nothing continues an uncertain conversation").isTrue();
        assertThat(given()).hasSize(2);
    }

    @Test
    void aToolEndsTheTaskWithoutAnAnswer() throws Exception {
        NarrationTaskPort port = ready();
        UUID session = UUID.randomUUID();
        TaskRequest request = request(session, InferenceSlot.STANDARD, next(Behaviour.USES_A_TOOL), LONG);
        TaskResult violated = result(port.submit(request));
        assertThat(violated).isEqualTo(ended(request, Status.FAILED, violated.errorCode()));
        awaitIdle(port);
        assertThat(run(port, session, next(Behaviour.COMPLETES)).freshSession()).isTrue();
    }

    // ---------------------------------------------------------------- readiness, stop and restart

    @Test
    void aSignedOutRuntimeRefusesEveryTaskUntilTheOwnerSignsIn() throws Exception {
        signedIn(false);
        assign(InferenceSlot.STANDARD, pair());
        NarrationTaskPort port = process();
        ((SmartLifecycle) port).start();
        awaitReason(port, "sign-in-required");
        refused(port, request(PLAIN), Status.UNAVAILABLE, "sign-in-required");
        assertThat(port.availableModels(backend())).isEmpty();
        assertThat(given()).isEmpty();

        signedIn(true);
        awaitIdle(port);
        assertThat(run(port, UUID.randomUUID(), next(Behaviour.COMPLETES)).status()).isEqualTo(Status.COMPLETED);
    }

    @Test
    void anUnsupportedVersionIsNamedAndGetsNoTask() throws Exception {
        reportAnotherVersion();
        assign(InferenceSlot.STANDARD, pair());
        NarrationTaskPort port = process();
        ((SmartLifecycle) port).start();
        awaitReason(port, "unsupported-runtime-version");
        refused(port, request(PLAIN), Status.UNAVAILABLE, "unsupported-runtime-version");
        assertThat(port.detailsOf(backend()).orElseThrow().version()).as("the version the engine needs").isEqualTo(version());
        assertThat(given()).isEmpty();
    }

    @Test
    void stoppingEndsEveryTaskAndClosesAdmission() throws Exception {
        NarrationTaskPort port = ready();
        TaskRequest running = request(next(Behaviour.HOLDS));
        TaskHandle held = port.submit(running);
        awaitGiven(1);
        TaskRequest waiting = request(PLAIN);
        TaskHandle queued = port.submit(waiting);
        ((SmartLifecycle) port).stop();
        assertThat(result(held)).isEqualTo(ended(running, Status.CANCELLED, "shutdown"));
        assertThat(result(queued)).isEqualTo(TaskResult.withoutTurn(waiting.taskId(), Status.CANCELLED, "shutdown"));
        refused(port, request(PLAIN), Status.REJECTED, "not-running");
        assertThat(port.status().state()).isEqualTo(RuntimeStatus.State.STOPPED);
        assertThat(given()).hasSize(1);
    }

    /** A switch leaves references of the other runtime behind; they must not hold the new one for ever. */
    @Test
    void theNextProcessConfirmsWhatWasRecordedBeforeItWorks() throws Exception {
        List<String> references = new CopyOnWriteArrayList<>();
        NarrationTaskPort earlier = ready();
        earlier.attachJournal((task, reference) -> references.add(reference));
        UUID session = UUID.randomUUID();
        assertThat(run(earlier, session, next(Behaviour.COMPLETES)).status()).isEqualTo(Status.COMPLETED);
        ((SmartLifecycle) earlier).stop();
        assertThat(references).hasSize(1);
        references.add(otherBackend() + ":" + UUID.randomUUID());

        NarrationTaskPort port = process();
        port.reconcile(references);
        assertThat(port.status().active()).as("possibly still running").isEqualTo(1);
        ((SmartLifecycle) port).start();
        awaitIdle(port);
        assertThat(run(port, session, next(Behaviour.COMPLETES)).freshSession()).as("no conversation survives a restart")
                .isTrue();
        assertThat(given()).hasSize(2);
    }
}
