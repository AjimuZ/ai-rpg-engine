package org.rpgengine.inference.selection;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/** Durable record of the installation's narration runtime and of its changes. */
public interface RuntimeSelectionStore {
    /**
     * The runtime of the latest start that had one.
     *
     * @param runtime backend name, {@code codex} or {@code claude}
     * @param version runtime version the adapter was written for
     * @param billing {@code subscription} or {@code api-key}
     * @param at when this combination was first recorded
     */
    record Selection(String runtime, String version, String billing, Instant at) {
        /** Require every field. */
        public Selection {
            Objects.requireNonNull(runtime, "runtime");
            Objects.requireNonNull(version, "version");
            Objects.requireNonNull(billing, "billing");
            Objects.requireNonNull(at, "at");
        }
    }

    /**
     * One change of runtime, version or billing.
     *
     * @param fromRuntime earlier runtime, or null when none was recorded
     * @param fromVersion earlier version, null exactly when {@code fromRuntime} is
     * @param toRuntime runtime from now on
     * @param toVersion its version
     * @param billing its billing
     * @param at when the engine noticed the change
     */
    record Change(String fromRuntime, String fromVersion, String toRuntime, String toVersion, String billing,
            Instant at) {
        /** Require the new values, and both or neither of the earlier ones. */
        public Change {
            if ((fromRuntime == null) != (fromVersion == null)) {
                throw new IllegalArgumentException("an earlier runtime needs its version");
            }
            Objects.requireNonNull(toRuntime, "toRuntime");
            Objects.requireNonNull(toVersion, "toVersion");
            Objects.requireNonNull(billing, "billing");
            Objects.requireNonNull(at, "at");
        }
    }

    /** @return the recorded runtime, or empty before the first start with one */
    Optional<Selection> current();

    /**
     * Replace the recorded runtime and append its change, both or neither.
     *
     * @param next the runtime of this start
     * @param change the audit entry, or null when the first recorded runtime is the default one
     */
    void save(Selection next, Change change);

    /** @return the latest change, or empty when none was recorded */
    Optional<Change> lastChange();
}
