package org.rpgengine.health;

import java.util.Arrays;
import java.util.Objects;

import org.rpgengine.inference.InferenceSlot;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.ProfileResolver;
import org.rpgengine.inference.RuntimeStatus;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Gameplay-readiness component "narrationRuntime", deliberately separate from storage readiness.
 * It reads the runtime-neutral task port's cached status, so it performs no inference, consumes
 * no turn and never blocks on the runtime (docs/22 section 5). UP only when every text slot has a
 * model and the backend of each is connected, compatible and signed in. A slot without a model, or
 * a backend in any other state (not configured, connecting, sign-in required, reconciling,
 * stopping), is UNKNOWN, because a task of that slot would end without a result; an installed
 * backend that no slot uses does not count. UNKNOWN is the lowest-ranked status, so
 * the root aggregate stays UP (storage health only), while the "gameplay" group maps UNKNOWN to
 * HTTP 503 (application.properties) so launchers never mistake it for ready. No reason code or
 * other detail is exposed. Saved-data inspection and the storage readiness group are unaffected.
 */
@Component("narrationRuntime")
public class GameplayHealthIndicator implements HealthIndicator {
    private final NarrationTaskPort tasks;
    private final ProfileResolver profiles;

    /**
     * @param tasks the installation's task port
     * @param profiles the resolver every task goes through, so a {@code fixed-quality} slot counts for all
     */
    public GameplayHealthIndicator(NarrationTaskPort tasks, ProfileResolver profiles) {
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.profiles = Objects.requireNonNull(profiles, "profiles");
    }

    /** @return UP when the backend of every text slot is READY, otherwise UNKNOWN; never fails */
    @Override
    public Health health() {
        return Arrays.stream(InferenceSlot.values()).allMatch(this::ready) ? Health.up().build() : Health.unknown().build();
    }

    /** Whether the slot has a model on a backend that runs tasks now; an unreadable assignment counts as none. */
    private boolean ready(InferenceSlot slot) {
        return profiles.assignedBackend(slot).flatMap(tasks::statusOf)
                .filter(status -> status.state() == RuntimeStatus.State.READY).isPresent();
    }
}
