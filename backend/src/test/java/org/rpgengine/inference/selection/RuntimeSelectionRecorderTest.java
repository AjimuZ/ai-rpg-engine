package org.rpgengine.inference.selection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.RuntimeDetails;
import org.rpgengine.inference.SelectedRuntime;
import org.rpgengine.inference.UnavailableTaskPort;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.rpgengine.inference.scheduling.MemoryTaskLedger;
import org.rpgengine.inference.scheduling.SchedulerSettings;
import org.rpgengine.inference.scheduling.TaskLedger;
import org.rpgengine.inference.session.ScopedSessions;
import org.rpgengine.memory.MemoryStartupReconciliation;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.mock.env.MockEnvironment;

/**
 * What each start records about the narration runtime: nothing without one, the first one, nothing for the same one, and
 * every change of runtime, version or billing, with the account backoff forgotten only when another account pays.
 */
class RuntimeSelectionRecorderTest {
    private static final Instant NOW = Instant.parse("2026-12-25T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final TaskLedger.Suspension LIMIT = new TaskLedger.Suspension(NOW.plusSeconds(600),
            "account-usage-limit", 3);

    private final MemoryRuntimeSelectionStore store = new MemoryRuntimeSelectionStore();
    private MemoryTaskLedger ledger;
    private InferenceScheduler scheduler;

    /** Start every case with an account backoff left by an earlier process. */
    @BeforeEach
    void suspend() {
        ledger = new MemoryTaskLedger();
        ledger.saveSuspension(LIMIT, NOW);
        scheduler = scheduler(ledger);
        scheduler.recover();
        assertThat(scheduler.status().suspension()).isEqualTo("account-usage-limit");
    }

    private static InferenceScheduler scheduler(TaskLedger ledger) {
        NarrationTaskPort port = new UnavailableTaskPort();
        return new InferenceScheduler(new ScopedSessions(port, 4), port, ledger, SchedulerSettings.defaults(), CLOCK,
                () -> 0.5);
    }

    private static SelectedRuntime runtime(String... settings) {
        MockEnvironment environment = new MockEnvironment();
        for (int i = 0; i < settings.length; i += 2) {
            environment.setProperty(settings[i], settings[i + 1]);
        }
        return new SelectedRuntime(environment);
    }

    private static SelectedRuntime codex() {
        return runtime("engine.inference.codex.transport", "unix");
    }

    private static SelectedRuntime claude(String billing) {
        return runtime(SelectedRuntime.PROPERTY, "claude", "engine.inference.claude.auth-mode", billing);
    }

    /** A port whose adapter knows only its version, or nothing when {@code version} is null. */
    private static NarrationTaskPort port(String version) {
        return new UnavailableTaskPort() {
            @Override
            public Optional<RuntimeDetails> detailsOf(String backend) {
                return Optional.ofNullable(version).map(RuntimeDetails::ofVersion);
            }
        };
    }

    private RuntimeSelectionRecorder recorder(SelectedRuntime runtime, String version) {
        return new RuntimeSelectionRecorder(runtime, port(version), scheduler, store, CLOCK);
    }

    private void start(SelectedRuntime runtime, String version) {
        recorder(runtime, version).start();
    }

    private void assertBackoffKept() {
        assertThat(ledger.suspension()).isEqualTo(LIMIT);
        assertThat(scheduler.status().suspension()).isEqualTo("account-usage-limit");
    }

    private void assertBackoffForgotten() {
        assertThat(ledger.suspension()).isEqualTo(TaskLedger.Suspension.NONE);
        assertThat(scheduler.status().suspension()).isNull();
    }

    @Test
    void runsAfterRecoveryAndBeforeTheMemoryPassAndTheWebServer() {
        RuntimeSelectionRecorder recorder = recorder(codex(), "1.2.3");
        assertThat(recorder.getPhase()).isEqualTo(RuntimeSelectionRecorder.PHASE)
                .isLessThan(MemoryStartupReconciliation.PHASE)
                .isLessThan(WebServerApplicationContext.START_STOP_LIFECYCLE_PHASE);
    }

    @Test
    void anInstallationWithoutARuntimeRecordsNothingAndKeepsTheEarlierRecord() {
        start(runtime(), null);
        assertThat(store.current()).isEmpty();
        start(codex(), "1.2.3");
        start(runtime(), null);
        assertThat(store.current().orElseThrow().runtime()).isEqualTo("codex");
        assertThat(store.saves).isEqualTo(1);
        assertBackoffKept();
    }

    @Test
    void theFirstStartWithTheDefaultRuntimeIsNoChange() {
        start(codex(), "1.2.3");
        assertThat(store.current()).contains(new RuntimeSelectionStore.Selection("codex", "1.2.3", "subscription", NOW));
        assertThat(store.changes).isEmpty();
        assertBackoffKept();
    }

    @Test
    void theFirstStartWithTheSecondRuntimeIsAChangeFromNothingRecorded() {
        start(claude("subscription"), "2.1.323");
        assertThat(store.changes).containsExactly(
                new RuntimeSelectionStore.Change(null, null, "claude", "2.1.323", "subscription", NOW));
        assertBackoffForgotten();
    }

    @Test
    void theSameRuntimeWritesNothingAgain() {
        start(claude("api-key"), "2.1.323");
        ledger.saveSuspension(LIMIT, NOW);
        start(claude("api-key"), "2.1.323");
        assertThat(store.saves).isEqualTo(1);
        assertThat(ledger.suspension()).isEqualTo(LIMIT);
    }

    @Test
    void anotherVersionIsRecordedAndKeepsTheBackoffOfTheSameAccount() {
        start(codex(), "1.2.3");
        start(codex(), "1.3.0");
        assertThat(store.current().orElseThrow().version()).isEqualTo("1.3.0");
        assertThat(store.changes).containsExactly(
                new RuntimeSelectionStore.Change("codex", "1.2.3", "codex", "1.3.0", "subscription", NOW));
        assertBackoffKept();
    }

    @Test
    void aSwitchRecordsBothRuntimesInBothDirectionsAndForgetsTheBackoff() {
        start(codex(), "1.2.3");
        start(claude("subscription"), "2.1.323");
        assertBackoffForgotten();
        start(codex(), "1.2.3");
        assertThat(store.changes).containsExactly(
                new RuntimeSelectionStore.Change("codex", "1.2.3", "claude", "2.1.323", "subscription", NOW),
                new RuntimeSelectionStore.Change("claude", "2.1.323", "codex", "1.2.3", "subscription", NOW));
        assertThat(store.current().orElseThrow().runtime()).isEqualTo("codex");
    }

    @Test
    void anotherBillingOfTheSameRuntimeIsAChangeOfAccount() {
        start(claude("subscription"), "2.1.323");
        ledger.saveSuspension(LIMIT, NOW);
        start(claude("api-key"), "2.1.323");
        assertThat(store.lastChange()).contains(
                new RuntimeSelectionStore.Change("claude", "2.1.323", "claude", "2.1.323", "api-key", NOW));
        assertBackoffForgotten();
    }

    @Test
    void aStorageFailureStopsTheStartAndTheNextStartRecordsTheChange() {
        start(codex(), "1.2.3");
        store.failure = new IllegalStateException("storage unavailable");
        RuntimeSelectionRecorder recorder = recorder(claude("subscription"), "2.1.323");
        assertThatThrownBy(recorder::start).isSameAs(store.failure);
        assertThat(recorder.isRunning()).isFalse();
        assertThat(store.current().orElseThrow().runtime()).isEqualTo("codex");
        store.failure = null;
        recorder.start();
        assertThat(recorder.isRunning()).isTrue();
        assertThat(store.changes).hasSize(1);
    }

    @Test
    void aBackoffThatCannotBeForgottenLeavesTheChangeUnrecorded() {
        TaskLedger broken = mock(TaskLedger.class);
        doThrow(new IllegalStateException("storage unavailable")).when(broken).saveSuspension(any(), any());
        RuntimeSelectionRecorder recorder = new RuntimeSelectionRecorder(claude("subscription"), port("2.1.323"),
                scheduler(broken), store, CLOCK);
        assertThatThrownBy(recorder::start).hasMessage("storage unavailable");
        assertThat(store.current()).isEmpty();
    }

    @Test
    void aRuntimeWithoutAVersionStopsTheStart() {
        assertThatThrownBy(() -> start(codex(), null)).isInstanceOf(IllegalStateException.class)
                .hasMessage("the selected narration runtime reports no version");
        assertThat(store.saves).isZero();
    }

    @Test
    void onePassPerStart() {
        RuntimeSelectionRecorder recorder = recorder(codex(), "1.2.3");
        recorder.start();
        recorder.start();
        assertThat(store.saves).isEqualTo(1);
        recorder.stop();
        assertThat(recorder.isRunning()).isFalse();
        recorder.start();
        assertThat(store.saves).as("the same runtime again").isEqualTo(1);
    }

    @Test
    void aChangeNamesBothOrNeitherOfTheEarlierValues() {
        assertThatThrownBy(() -> new RuntimeSelectionStore.Change("codex", null, "claude", "2.1.323", "subscription", NOW))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
