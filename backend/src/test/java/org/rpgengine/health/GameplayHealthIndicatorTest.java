package org.rpgengine.health;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.inference.EffectiveSettings;
import org.rpgengine.inference.InferenceSlot;
import org.rpgengine.inference.ModelAllowlist;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.ProfileResolver;
import org.rpgengine.inference.RuntimeStatus;
import org.rpgengine.inference.SlotAssignment;
import org.rpgengine.inference.TaskHandle;
import org.rpgengine.inference.TaskRequest;
import org.springframework.boot.health.contributor.Status;

/** Gameplay is ready only when each text slot has a model on a backend that runs tasks now; it never starts a task. */
class GameplayHealthIndicatorTest {
    private final Map<InferenceSlot, SlotAssignment> assignments = new HashMap<>();
    private final Map<String, RuntimeStatus.State> backends = new HashMap<>();

    @Test
    void everySlotOnAReadyBackendIsUp() {
        assignAll("codex");
        backends.put("codex", RuntimeStatus.State.READY);
        assertThat(status(Optional.empty())).isEqualTo(Status.UP);
    }

    @Test
    void aSlotWithoutAModelIsUnknownEvenWhenTheRuntimeIsReady() {
        assignAll("codex");
        backends.put("codex", RuntimeStatus.State.READY);
        assignments.remove(InferenceSlot.DELIBERATE);
        assertThat(status(Optional.empty())).isEqualTo(Status.UNKNOWN);
    }

    @Test
    void anyOtherRuntimeStateIsUnknown() {
        assignAll("codex");
        for (RuntimeStatus.State state : RuntimeStatus.State.values()) {
            backends.put("codex", state);
            assertThat(status(Optional.empty())).as(state.name())
                    .isEqualTo(state == RuntimeStatus.State.READY ? Status.UP : Status.UNKNOWN);
        }
    }

    @Test
    void aReadyBackendCountsOnlyForTheSlotsThatUseIt() {
        assignAll("codex");
        backends.put("local", RuntimeStatus.State.READY);
        backends.put("codex", RuntimeStatus.State.UNAVAILABLE);
        assertThat(status(Optional.empty())).as("an unused backend is ready").isEqualTo(Status.UNKNOWN);
        backends.put("codex", RuntimeStatus.State.READY);
        assign(InferenceSlot.LIGHT, "local");
        assertThat(status(Optional.empty())).as("two backends, both ready").isEqualTo(Status.UP);
        backends.remove("local");
        assertThat(status(Optional.empty())).as("a slot on a backend that is not installed").isEqualTo(Status.UNKNOWN);
    }

    @Test
    void aFixedQualitySlotStandsForAllOfThem() {
        assign(InferenceSlot.STANDARD, "codex");
        backends.put("codex", RuntimeStatus.State.READY);
        assertThat(status(Optional.of(InferenceSlot.STANDARD))).isEqualTo(Status.UP);
        assertThat(status(Optional.of(InferenceSlot.LIGHT))).isEqualTo(Status.UNKNOWN);
    }

    private void assignAll(String backend) {
        for (InferenceSlot slot : InferenceSlot.values()) {
            assign(slot, backend);
        }
    }

    private void assign(InferenceSlot slot, String backend) {
        assignments.put(slot, SlotAssignment.of(backend, new EffectiveSettings("model-a", "low")));
    }

    private Status status(Optional<InferenceSlot> fixedQuality) {
        var profiles = new ProfileResolver(slot -> Optional.ofNullable(assignments.get(slot)), ModelAllowlist.empty(),
                fixedQuality);
        return new GameplayHealthIndicator(new StatusOnlyPort(), profiles).health().getStatus();
    }

    /** Port that only reports states; a health read that submitted a task would fail the test. */
    private final class StatusOnlyPort implements NarrationTaskPort {
        @Override
        public TaskHandle submit(TaskRequest request) {
            throw new AssertionError("a health check must not start a task");
        }

        @Override
        public void retireSession(UUID sessionId) {
            throw new AssertionError("a health check must not retire a session");
        }

        @Override
        public RuntimeStatus status() {
            throw new AssertionError("readiness is per backend");
        }

        @Override
        public Optional<RuntimeStatus> statusOf(String backend) {
            return Optional.ofNullable(backends.get(backend)).map(state -> new RuntimeStatus(backend, state, null, 0, 0));
        }
    }
}
