package org.rpgengine.inference.claude;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.rpgengine.inference.EffectiveSettings;
import org.rpgengine.inference.InferenceSlot;
import org.rpgengine.inference.ModelAllowlist;
import org.rpgengine.inference.ModelOffer;
import org.rpgengine.inference.ProfileResolver;
import org.rpgengine.inference.RuntimeStatus;
import org.rpgengine.inference.SelectedRuntime.Billing;
import org.rpgengine.inference.SlotAssignment;
import org.rpgengine.inference.TaskHandle;
import org.rpgengine.inference.TaskRequest;
import org.rpgengine.inference.TaskResult;
import org.rpgengine.inference.TaskResult.Status;
import org.springframework.mock.env.MockEnvironment;

/**
 * The second runtime's adapter against a scripted runtime over a real Unix socket, never a real client: explicit settings
 * on every task, conversations and their deletion, readiness, holds, interruption, reconciliation and admission.
 */
class ClaudeTaskAdapterTest {
    private static final String SCHEMA = "{\"type\":\"object\"}";
    private static final String MODEL = ScriptedClaudeRuntime.MODEL;

    @TempDir
    Path directory;
    private final Map<InferenceSlot, SlotAssignment> assigned = new EnumMap<>(InferenceSlot.class);
    private final List<ClaudeTaskAdapter> started = new ArrayList<>();
    private final ProfileResolver profiles = new ProfileResolver(slot -> Optional.ofNullable(assigned.get(slot)),
            ModelAllowlist.empty(), Optional.empty());
    private final SettableClock clock = new SettableClock();
    private ScriptedClaudeRuntime runtime;

    /** A clock that moves only when a test moves it. */
    private static final class SettableClock extends Clock {
        private volatile Instant now = Instant.parse("2026-12-25T10:00:00Z");

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        runtime = new ScriptedClaudeRuntime(directory);
        assigned.put(InferenceSlot.STANDARD, SlotAssignment.of("claude", new EffectiveSettings(MODEL, "high")));
        assigned.put(InferenceSlot.DELIBERATE,
                SlotAssignment.of("claude", new EffectiveSettings("claude-opus-5-5", "max")));
    }

    @AfterEach
    void tearDown() throws Exception {
        started.forEach(ClaudeTaskAdapter::stop);
        runtime.close();
        assertThat(runtime.problems()).as("requests that the protocol does not allow").isEmpty();
    }

    private MockEnvironment environment() {
        return new MockEnvironment().withProperty(ClaudeSettings.PREFIX + "socket-path", runtime.socket().toString())
                .withProperty(ClaudeSettings.PREFIX + "reconnect-initial", "20ms")
                .withProperty(ClaudeSettings.PREFIX + "reconnect-max", "50ms")
                .withProperty(ClaudeSettings.PREFIX + "status-interval", "50ms")
                .withProperty(ClaudeSettings.PREFIX + "request-timeout", "2s")
                .withProperty(ClaudeSettings.PREFIX + "interrupt-timeout", "2s");
    }

    private ClaudeTaskAdapter created(MockEnvironment environment, Billing billing) {
        ClaudeSettings settings = ClaudeSettings.from(environment, billing);
        ClaudeTaskAdapter adapter = new ClaudeTaskAdapter(settings, profiles, settings.connector(), clock);
        started.add(adapter);
        return adapter;
    }

    private ClaudeTaskAdapter ready() throws InterruptedException {
        ClaudeTaskAdapter adapter = created(environment(), Billing.SUBSCRIPTION);
        adapter.start();
        awaitReady(adapter);
        return adapter;
    }

    private static void until(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() - deadline < 0) {
            Thread.sleep(5);
        }
        assertThat(condition.getAsBoolean()).as(what).isTrue();
    }

    private static void awaitReady(ClaudeTaskAdapter adapter) throws InterruptedException {
        until("ready", () -> adapter.status().state() == RuntimeStatus.State.READY);
    }

    private static void awaitReason(ClaudeTaskAdapter adapter, String reason) throws InterruptedException {
        until(reason, () -> adapter.status().state() == RuntimeStatus.State.UNAVAILABLE
                && reason.equals(adapter.status().reasonCode()));
    }

    private static TaskRequest request(UUID session, InferenceSlot slot, String schema, Duration timeout) {
        return new TaskRequest(UUID.randomUUID(), session, slot, "Tell è.", schema, timeout);
    }

    private static TaskHandle submit(ClaudeTaskAdapter adapter, UUID session) {
        return adapter.submit(request(session, InferenceSlot.STANDARD, SCHEMA, Duration.ofSeconds(30)));
    }

    private static TaskResult result(TaskHandle handle) throws Exception {
        return handle.result().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    private static TaskResult run(ClaudeTaskAdapter adapter, UUID session) throws Exception {
        return result(submit(adapter, session));
    }

    private static void ended(TaskResult result, Status status, String code) {
        assertThat(result.status()).as(code).isEqualTo(status);
        assertThat(result.errorCode()).isEqualTo(code);
    }

    /** A script that opens normally, reports that it runs, and ends only when the engine interrupts it. */
    private static ScriptedClaudeRuntime.Script untilInterrupted(CountDownLatch running) {
        return (engine, run) -> {
            engine.event(ScriptedClaudeRuntime.init(MODEL, "none"));
            running.countDown();
            if (engine.interrupted()) {
                engine.exit(130, "interrupted");
            }
        };
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
    }

    // ---------------------------------------------------------------- tasks and conversations

    @Test
    void everyTaskNamesItsSettingsAndReturnsItsStructuredOutput() throws Exception {
        runtime.completes("{\"text\":\"è\"}").completes("{}");
        List<String> journal = new CopyOnWriteArrayList<>();
        ClaudeTaskAdapter adapter = ready();
        adapter.attachJournal((task, reference) -> journal.add(task + " " + reference));
        UUID session = UUID.randomUUID();
        TaskRequest standard = request(session, InferenceSlot.STANDARD, SCHEMA, Duration.ofSeconds(30));

        TaskResult first = result(adapter.submit(standard));
        TaskResult second = result(adapter.submit(request(session, InferenceSlot.DELIBERATE, SCHEMA, Duration.ofSeconds(30))));

        assertThat(first).isEqualTo(new TaskResult(standard.taskId(), Status.COMPLETED, "{\"text\":\"è\"}", null,
                new TaskResult.Provenance("claude", "2.1.323", MODEL, "high"), true));
        ScriptedClaudeRuntime.Run sent = runtime.runs().getFirst();
        assertThat(sent.header().path("task").stringValue()).isEqualTo(standard.taskId().toString());
        assertThat(sent.header().path("model").stringValue()).isEqualTo(MODEL);
        assertThat(sent.header().path("effort").stringValue()).isEqualTo("high");
        assertThat(sent.schema()).isEqualTo(SCHEMA);
        assertThat(sent.prompt()).isEqualTo("Tell è.");
        assertThat(journal).first().isEqualTo(standard.taskId() + " claude:" + sent.conversation());
        // The second task inherits nothing but its conversation.
        assertThat(second.provenance()).isEqualTo(new TaskResult.Provenance("claude", "2.1.323", "claude-opus-5-5", "max"));
        assertThat(runtime.runs().get(1).header().path("effort").stringValue()).isEqualTo("max");
    }

    @Test
    void aSessionContinuesItsConversationUntilItIsRetired() throws Exception {
        runtime.completes("{}").completes("{}").completes("{}").completes("{}");
        ClaudeTaskAdapter adapter = ready();
        UUID session = UUID.randomUUID();

        assertThat(run(adapter, session).freshSession()).isTrue();
        assertThat(run(adapter, UUID.randomUUID()).freshSession()).as("another session").isTrue();
        assertThat(run(adapter, session).freshSession()).isFalse();
        String conversation = runtime.runs().getFirst().conversation();
        assertThat(runtime.runs()).extracting(ScriptedClaudeRuntime.Run::session).startsWith("new:" + conversation)
                .endsWith("resume:" + conversation);
        assertThat(runtime.runs().get(1).conversation()).isNotEqualTo(conversation);

        adapter.retireSession(session);
        adapter.retireSession(session);
        until("the conversation is deleted", () -> runtime.retired().contains(conversation));
        assertThat(run(adapter, session).freshSession()).isTrue();
        assertThat(runtime.runs().getLast().session()).startsWith("new:").doesNotContain(conversation);
        assertThat(runtime.retired()).containsExactly(conversation);
    }

    @Test
    void aFailedTaskEndsItsConversation() throws Exception {
        runtime.completes("{}").fails("invalid_request", "prompt_too_long", 400).completes("{}");
        ClaudeTaskAdapter adapter = ready();
        UUID session = UUID.randomUUID();
        run(adapter, session);

        TaskResult failed = run(adapter, session);

        ended(failed, Status.FAILED, "contextWindowExceeded");
        assertThat(failed.provenance()).isNotNull();
        assertThat(failed.freshSession()).isFalse();
        String conversation = runtime.runs().getFirst().conversation();
        until("the conversation is deleted", () -> runtime.retired().contains(conversation));
        assertThat(run(adapter, session).freshSession()).isTrue();
        assertThat(runtime.runs().getLast().conversation()).isNotEqualTo(conversation);
    }

    @Test
    void aSessionRetiredDuringItsTaskIsStillDeleted() throws Exception {
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch retired = new CountDownLatch(1);
        runtime.then((engine, run) -> {
            engine.event(ScriptedClaudeRuntime.init(MODEL, "none"));
            running.countDown();
            await(retired);
            engine.event(ScriptedClaudeRuntime.completed("{}", "0"));
            engine.exit(0, null);
        }).completes("{}");
        ClaudeTaskAdapter adapter = ready();
        UUID session = UUID.randomUUID();
        TaskHandle handle = submit(adapter, session);
        await(running);
        adapter.retireSession(session);
        retired.countDown();

        assertThat(result(handle).status()).as("the running task keeps its conversation").isEqualTo(Status.COMPLETED);
        until("the conversation is deleted",
                () -> runtime.retired().equals(List.of(runtime.runs().getFirst().conversation())));
        assertThat(run(adapter, session).freshSession()).isTrue();
    }

    @Test
    void theLeastRecentlyUsedSessionIsForgottenBeyondTheBound() throws Exception {
        runtime.completes("{}").completes("{}").completes("{}");
        ClaudeTaskAdapter adapter = created(environment().withProperty(ClaudeSettings.PREFIX + "max-sessions", "1"),
                Billing.SUBSCRIPTION);
        adapter.start();
        awaitReady(adapter);
        UUID session = UUID.randomUUID();
        run(adapter, session);
        run(adapter, UUID.randomUUID());
        until("the first conversation is deleted",
                () -> runtime.retired().contains(runtime.runs().getFirst().conversation()));
        assertThat(run(adapter, session).freshSession()).isTrue();
    }

    @Test
    void refusalsSendNothing() throws Exception {
        ClaudeTaskAdapter adapter = ready();
        UUID session = UUID.randomUUID();
        ended(result(adapter.submit(request(session, InferenceSlot.LIGHT, SCHEMA, Duration.ofSeconds(5)))), Status.FAILED,
                "slot-unassigned");
        assigned.put(InferenceSlot.LIGHT, SlotAssignment.of("claude", new EffectiveSettings(MODEL, "low")));
        ended(result(adapter.submit(request(session, InferenceSlot.LIGHT, SCHEMA, Duration.ofSeconds(5)))), Status.FAILED,
                "slot-unsupported");
        assigned.put(InferenceSlot.LIGHT, SlotAssignment.of("local", new EffectiveSettings(MODEL, "high")));
        ended(result(adapter.submit(request(session, InferenceSlot.LIGHT, SCHEMA, Duration.ofSeconds(5)))), Status.FAILED,
                "slot-backend-mismatch");
        for (String schema : List.of("[]", "{", "\"x\"")) {
            ended(result(adapter.submit(request(session, InferenceSlot.STANDARD, schema, Duration.ofSeconds(5)))),
                    Status.FAILED, "invalid-output-schema");
        }
        adapter.attachJournal((task, reference) -> false);
        ended(run(adapter, session), Status.FAILED, "dispatch-journal-unavailable");
        adapter.attachJournal((task, reference) -> {
            throw new IllegalStateException("storage");
        });
        ended(run(adapter, session), Status.FAILED, "dispatch-journal-unavailable");
        assertThat(runtime.runs()).isEmpty();
        assertThat(runtime.retired()).as("no conversation began").isEmpty();
    }

    @Test
    void aTaskTheRuntimeNeverStartedKeepsTheConversation() throws Exception {
        runtime.completes("{}").then((engine, run) -> engine.line("refused {\"reason\":\"header\"}"))
                .then((engine, run) -> engine.exit(64, "refused-model")).then((engine, run) -> engine.exit(-1, "not-started"))
                .then((engine, run) -> engine.line("refused {\"reason\":\"busy\"}")).completes("{}");
        ClaudeTaskAdapter adapter = ready();
        UUID session = UUID.randomUUID();
        run(adapter, session);
        ended(run(adapter, session), Status.FAILED, "turn-rejected");
        ended(run(adapter, session), Status.FAILED, "turn-rejected");
        ended(run(adapter, session), Status.UNAVAILABLE, "runtime-not-started");
        TaskResult busy = run(adapter, session);
        ended(busy, Status.UNAVAILABLE, "runtime-busy");
        assertThat(busy.provenance()).isNull();
        until("idle again", () -> adapter.status().active() == 0);
        assertThat(run(adapter, session).freshSession()).isFalse();
        assertThat(runtime.retired()).isEmpty();
    }

    // ---------------------------------------------------------------- readiness

    @Test
    void readinessNamesTheFirstProblemAndQueuedTasksEndWithIt() throws Exception {
        runtime.client = "2.1.324";
        ClaudeTaskAdapter adapter = created(environment(), Billing.SUBSCRIPTION);
        assertThat(adapter.status().state()).isEqualTo(RuntimeStatus.State.STOPPED);
        ended(run(adapter, UUID.randomUUID()), Status.REJECTED, "not-running");
        adapter.start();
        awaitReason(adapter, "unsupported-runtime-version");
        ended(run(adapter, UUID.randomUUID()), Status.UNAVAILABLE, "unsupported-runtime-version");
        assertThat(adapter.availableModels("claude")).isEmpty();
        assertThat(adapter.detailsOf("claude").orElseThrow().signIn()).isNull();
        runtime.client = "2.1.323";
        awaitReady(adapter);
        runtime.version = 2;
        awaitReason(adapter, "unsupported-runtime-version");
        runtime.version = 1;
        runtime.authMode = "api-key";
        awaitReason(adapter, "auth-mode-mismatch");
        runtime.authMode = "subscription";
        for (List<String> word : List.of(List.of("signed-out", "sign-in-required"), List.of("unsupported", "unsupported-auth"),
                List.of("unknown", "sign-in-unknown"), List.of("api-key", "sign-in-unknown"))) {
            runtime.signIn = word.get(0);
            awaitReason(adapter, word.get(1));
        }
        until("the last word", () -> "api-key".equals(adapter.detailsOf("claude").orElseThrow().signIn()));
        runtime.signIn = "signed-in";
        runtime.pairs = List.of("other@high");
        awaitReason(adapter, "status-invalid");
        runtime.pairs = List.of(MODEL + "@high");
        awaitReady(adapter);
        runtime.close();
        awaitReason(adapter, "runtime-unreachable");
    }

    @Test
    void theModelsOnOfferAreTheQualifiedPairs() throws Exception {
        ClaudeTaskAdapter adapter = ready();
        assertThat(adapter.availableModels("claude")).contains(List.of(new ModelOffer(MODEL, List.of("high"), "high"),
                new ModelOffer("claude-opus-5-5", List.of("max", "high"), null)));
        assertThat(adapter.listsModel("claude", MODEL)).contains(true);
        assertThat(adapter.listsModel("claude", "claude-other")).contains(false);
        assertThat(adapter.availableModels("codex")).isEmpty();
        assertThat(adapter.listsModel("codex", MODEL)).isEmpty();
        assertThat(adapter.detailsOf("codex")).isEmpty();
    }

    @Test
    void aModelTheAccountCannotUseIsNoLongerOffered() throws Exception {
        runtime.fails("model_not_found", "api_error", 404);
        ClaudeTaskAdapter adapter = ready();
        ended(run(adapter, UUID.randomUUID()), Status.FAILED, "model-unavailable");
        assertThat(adapter.listsModel("claude", MODEL)).contains(false);
        ended(run(adapter, UUID.randomUUID()), Status.FAILED, "slot-unsupported");
        assertThat(runtime.runs()).hasSize(1);
    }

    @Test
    void whatAnEarlierProcessStoredIsDeletedOnceBeforeTheFirstTask() throws Exception {
        runtime.completes("{}");
        ClaudeTaskAdapter adapter = ready();
        assertThat(runtime.purges()).isEqualTo(1);
        run(adapter, UUID.randomUUID());
        runtime.signIn = "signed-out";
        awaitReason(adapter, "sign-in-required");
        runtime.signIn = "signed-in";
        awaitReady(adapter);
        assertThat(runtime.purges()).as("conversations of this process stay").isEqualTo(1);
    }

    @Test
    void anIncompleteDeletionDoesNotKeepTheRuntimeFromWorking() throws Exception {
        runtime.completes("{}").completes("{}");
        runtime.deletionRefusal = "left";
        ClaudeTaskAdapter adapter = ready();
        UUID session = UUID.randomUUID();
        run(adapter, session);
        adapter.retireSession(session);
        assertThat(run(adapter, session).freshSession()).isTrue();
        assertThat(runtime.purges()).isZero();
        assertThat(runtime.retired()).isEmpty();
    }

    // ---------------------------------------------------------------- holds

    @Test
    void aUsageLimitHoldsEveryTaskUntilItsEnd() throws Exception {
        Instant end = clock.instant().plus(Duration.ofHours(2));
        runtime.then((engine, run) -> {
            engine.event(ScriptedClaudeRuntime.init(MODEL, "none"));
            engine.event(ScriptedClaudeRuntime.limit("rejected", end.getEpochSecond(), false));
            engine.event(ScriptedClaudeRuntime.errorMessage("rate_limit"));
            engine.event(ScriptedClaudeRuntime.failed("api_error", 429));
            engine.exit(1, null);
        }).completes("{}");
        ClaudeTaskAdapter adapter = ready();
        ended(run(adapter, UUID.randomUUID()), Status.FAILED, "usageLimitExceeded");
        awaitReason(adapter, "account-usage-limit");
        assertThat(adapter.detailsOf("claude").orElseThrow().unavailableUntil()).isEqualTo(end.plusSeconds(60));
        ended(run(adapter, UUID.randomUUID()), Status.UNAVAILABLE, "account-usage-limit");

        clock.now = end.plusSeconds(60);
        awaitReady(adapter);
        assertThat(adapter.detailsOf("claude").orElseThrow().unavailableUntil()).isNull();
        assertThat(run(adapter, UUID.randomUUID()).status()).isEqualTo(Status.COMPLETED);
    }

    @Test
    void aRefusedSignInHoldsUntilTheSignInChanges() throws Exception {
        runtime.loginExpiresAt = "2027-01-01T00:00:00Z";
        runtime.fails("authentication_failed", "api_error", 401);
        ClaudeTaskAdapter adapter = ready();
        ended(run(adapter, UUID.randomUUID()), Status.FAILED, "unauthorized");
        awaitReason(adapter, "account-action-required");
        clock.now = clock.instant().plus(Duration.ofDays(30));
        Thread.sleep(200);
        assertThat(adapter.status().reasonCode()).as("time alone changes nothing").isEqualTo("account-action-required");
        runtime.loginExpiresAt = "2027-02-01T00:00:00Z";
        awaitReady(adapter);
        assertThat(adapter.detailsOf("claude").orElseThrow().loginExpiresAt()).isEqualTo(Instant.parse("2027-02-01T00:00:00Z"));
    }

    @Test
    void aBillingSignalStopsEveryLaterTaskWhateverTheSignInDoes() throws Exception {
        runtime.then((engine, run) -> {
            engine.event(ScriptedClaudeRuntime.init(MODEL, "none"));
            engine.event(ScriptedClaudeRuntime.completed("{}", "0.5"));
            engine.event(ScriptedClaudeRuntime.limit("rejected", 4_102_444_800L, true));
            engine.exit(0, null);
        });
        ClaudeTaskAdapter adapter = ready();
        assertThat(run(adapter, UUID.randomUUID()).status()).as("the paid answer is kept").isEqualTo(Status.COMPLETED);
        awaitReason(adapter, "billing-action-required");
        runtime.signIn = "signed-out";
        awaitReason(adapter, "sign-in-required");
        runtime.signIn = "signed-in";
        awaitReason(adapter, "billing-action-required");
        assertThat(adapter.detailsOf("claude").orElseThrow().unavailableUntil()).isNull();
        assertThat(adapter.detailsOf("claude").orElseThrow().estimatedCostMicroUsd()).as("a plan has no bill").isNull();
        assertThat(runtime.runs()).hasSize(1);
    }

    @Test
    void aKeyIsBilledPerTokenAndItsLimitsAreLeftToTheScheduler() throws Exception {
        runtime.authMode = "api-key";
        runtime.signIn = "api-key";
        runtime.then((engine, run) -> {
            engine.event(ScriptedClaudeRuntime.init(MODEL, "ANTHROPIC_API_KEY"));
            engine.event(ScriptedClaudeRuntime.completed("{}", "0.0125"));
            engine.exit(0, null);
        }).then((engine, run) -> {
            engine.event(ScriptedClaudeRuntime.init(MODEL, "ANTHROPIC_API_KEY"));
            engine.event(ScriptedClaudeRuntime.errorMessage("rate_limit"));
            engine.event(ScriptedClaudeRuntime.failed("api_error", 429));
            engine.exit(1, null);
        });
        ClaudeTaskAdapter adapter = created(environment(), Billing.API_KEY);
        adapter.start();
        awaitReady(adapter);
        assertThat(run(adapter, UUID.randomUUID()).status()).isEqualTo(Status.COMPLETED);
        ended(run(adapter, UUID.randomUUID()), Status.FAILED, "rateLimitExceeded");
        assertThat(adapter.detailsOf("claude").orElseThrow().estimatedCostMicroUsd()).isEqualTo(12_500);
        Thread.sleep(200);
        assertThat(adapter.status().state()).isEqualTo(RuntimeStatus.State.READY);
    }

    // ---------------------------------------------------------------- interruption and uncertainty

    @Test
    void aCancelledTaskIsInterruptedAndConfirmed() throws Exception {
        CountDownLatch running = new CountDownLatch(1);
        runtime.then(untilInterrupted(running)).completes("{}");
        ClaudeTaskAdapter adapter = ready();
        TaskHandle handle = submit(adapter, UUID.randomUUID());
        await(running);
        TaskHandle waiting = submit(adapter, UUID.randomUUID());
        assertThat(adapter.status().active()).isEqualTo(1);
        assertThat(handle.cancel()).isTrue();
        TaskResult cancelled = result(handle);
        ended(cancelled, Status.CANCELLED, "cancelled");
        assertThat(cancelled.provenance()).isNotNull();
        assertThat(result(waiting).status()).isEqualTo(Status.COMPLETED);
        assertThat(handle.cancel()).isFalse();
    }

    @Test
    void aWaitingTaskIsCancelledWithoutBeingSent() throws Exception {
        CountDownLatch running = new CountDownLatch(1);
        runtime.then(untilInterrupted(running));
        ClaudeTaskAdapter adapter = created(environment().withProperty(ClaudeSettings.PREFIX + "queue-capacity", "1"),
                Billing.SUBSCRIPTION);
        adapter.start();
        awaitReady(adapter);
        TaskRequest first = request(UUID.randomUUID(), InferenceSlot.STANDARD, SCHEMA, Duration.ofSeconds(30));
        TaskHandle handle = adapter.submit(first);
        await(running);
        ended(result(adapter.submit(first)), Status.REJECTED, "duplicate-task");
        TaskHandle waiting = submit(adapter, UUID.randomUUID());
        ended(run(adapter, UUID.randomUUID()), Status.REJECTED, "queue-full");
        assertThat(waiting.cancel()).isTrue();
        ended(result(waiting), Status.CANCELLED, "cancelled");
        handle.cancel();
        result(handle);
        assertThat(runtime.runs()).hasSize(1);
    }

    @Test
    void aTaskBeyondItsBudgetTimesOut() throws Exception {
        runtime.then(untilInterrupted(new CountDownLatch(1)));
        ClaudeTaskAdapter adapter = ready();
        ended(result(adapter.submit(request(UUID.randomUUID(), InferenceSlot.STANDARD, SCHEMA, Duration.ofSeconds(1)))),
                Status.TIMED_OUT, "timeout");
    }

    @Test
    void aForeignToolStopsTheClient() throws Exception {
        CountDownLatch interrupted = new CountDownLatch(1);
        runtime.then((engine, run) -> {
            engine.event(ScriptedClaudeRuntime.init(MODEL, "none").replace("\"StructuredOutput\"", "\"Bash\""));
            if (engine.interrupted()) {
                interrupted.countDown();
                engine.exit(130, "interrupted");
            }
        });
        TaskResult result = run(ready(), UUID.randomUUID());
        ended(result, Status.FAILED, "isolation-violation");
        assertThat(result.provenance()).isNotNull();
        await(interrupted);
    }

    @Test
    void anUnconfirmedStopCountsAsActiveUntilTheRuntimeIsIdle() throws Exception {
        CountDownLatch running = new CountDownLatch(1);
        runtime.then((engine, run) -> {
            engine.event(ScriptedClaudeRuntime.init(MODEL, "none"));
            runtime.busy = true;
            running.countDown();
            engine.interrupted();
            // It never answers, and the engine closes the connection.
            engine.interrupted();
        }).completes("{}");
        ClaudeTaskAdapter adapter = created(environment().withProperty(ClaudeSettings.PREFIX + "interrupt-timeout", "200ms"),
                Billing.SUBSCRIPTION);
        adapter.start();
        awaitReady(adapter);
        TaskHandle handle = submit(adapter, UUID.randomUUID());
        await(running);
        handle.cancel();
        ended(result(handle), Status.UNRESOLVED, "interrupt-unconfirmed");
        awaitReason(adapter, "reconciliation-pending");
        assertThat(adapter.status().active()).isEqualTo(1);
        ended(run(adapter, UUID.randomUUID()), Status.UNAVAILABLE, "reconciliation-pending");
        runtime.busy = false;
        awaitReady(adapter);
        until("nothing is active", () -> adapter.status().active() == 0);
        assertThat(run(adapter, UUID.randomUUID()).status()).isEqualTo(Status.COMPLETED);
    }

    @Test
    void aTaskWithoutItsClosingLineIsUnresolved() throws Exception {
        runtime.then((engine, run) -> engine.event(ScriptedClaudeRuntime.init(MODEL, "none")))
                .then((engine, run) -> engine.line("event no JSON")).then((engine, run) -> engine.line("exit {\"code\":0}"))
                .then((engine, run) -> engine.line("news {}")).then((engine, run) -> engine.line("done {\"removed\":0}"))
                .then((engine, run) -> engine.line("event " + "x".repeat(SupervisorConnection.MAX_LINE)))
                .then((engine, run) -> engine.exit(1, null));
        ClaudeTaskAdapter adapter = ready();
        for (String code : List.of("connection-lost", "frame-invalid", "frame-invalid", "frame-invalid", "frame-invalid",
                "frame-too-large", "result-missing")) {
            UUID session = UUID.randomUUID();
            TaskResult result = run(adapter, session);
            ended(result, Status.UNRESOLVED, code);
            assertThat(result.provenance()).isNotNull();
            until("reconciled", () -> adapter.status().active() == 0);
        }
        until("no such conversation is kept", () -> runtime.retired().size() == 7);
    }

    @Test
    void referencesOfAnEarlierProcessHoldTheRuntimeUntilItIsIdle() throws Exception {
        runtime.busy = true;
        ClaudeTaskAdapter adapter = created(environment(), Billing.SUBSCRIPTION);
        adapter.reconcile(List.of("claude:" + UUID.randomUUID(), "a-thread-of-the-other-runtime"));
        assertThat(adapter.status().active()).isEqualTo(1);
        adapter.start();
        awaitReason(adapter, "reconciliation-pending");
        assertThat(adapter.status().active()).isEqualTo(1);
        assertThat(runtime.purges()).as("nothing is deleted under a running client").isZero();
        runtime.busy = false;
        awaitReady(adapter);
        assertThat(adapter.status().active()).isZero();
        adapter.reconcile(List.of("not a reference", ""));
        assertThat(adapter.status().active()).as("cannot have been recorded").isZero();
    }

    @Test
    void stoppingInterruptsTheRunningTaskAndEndsTheWaitingOnes() throws Exception {
        CountDownLatch running = new CountDownLatch(1);
        runtime.then(untilInterrupted(running));
        ClaudeTaskAdapter adapter = ready();
        TaskHandle handle = submit(adapter, UUID.randomUUID());
        await(running);
        TaskHandle waiting = submit(adapter, UUID.randomUUID());
        adapter.stop();
        ended(result(handle), Status.CANCELLED, "shutdown");
        ended(result(waiting), Status.CANCELLED, "shutdown");
        ended(run(adapter, UUID.randomUUID()), Status.REJECTED, "not-running");
        assertThat(adapter.isRunning()).isFalse();
        assertThat(adapter.status().state()).isEqualTo(RuntimeStatus.State.STOPPED);
    }

    @Test
    void anErrorInTheEngineItselfStillEndsTheTask() throws Exception {
        ClaudeSettings settings = ClaudeSettings.from(environment(), Billing.SUBSCRIPTION);
        ClaudeTaskAdapter adapter = new ClaudeTaskAdapter(settings, new ProfileResolver(slot -> {
            throw new IllegalStateException("storage");
        }, ModelAllowlist.empty(), Optional.empty()), settings.connector(), clock);
        started.add(adapter);
        adapter.start();
        awaitReady(adapter);
        ended(run(adapter, UUID.randomUUID()), Status.UNRESOLVED, "adapter-failure");
        awaitReason(adapter, "adapter-failure");
    }
}
