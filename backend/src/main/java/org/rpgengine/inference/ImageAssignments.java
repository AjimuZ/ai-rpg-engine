package org.rpgengine.inference;

import java.util.Objects;
import java.util.Optional;

/** The owner's assignment of the image slot, for the code that builds image requests. */
@FunctionalInterface
public interface ImageAssignments {
    /**
     * The backend that serves an unassigned slot: the packaged image worker, with its own current checkpoint. It is the
     * only one, because it sends nothing off this computer and costs nothing.
     */
    String DEFAULT_BACKEND = "local-image";

    /**
     * One saved assignment.
     *
     * @param backend protocol adapter name, as in {@link ImageGenerationPort#backend()}
     * @param model checkpoint or model name exactly as the owner saved it. A slot accepts names that
     *        {@link ImageRequest#isModel} refuses, so the caller checks it before it builds a request
     */
    record Assignment(String backend, String model) {
        /** Require both names. */
        public Assignment {
            Objects.requireNonNull(backend, "backend");
            Objects.requireNonNull(model, "model");
        }
    }

    /**
     * @return the saved assignment, or empty when the slot is unassigned
     * @throws RuntimeException when storage is unreadable; the caller must generate nothing then, because any
     *         substitute could be a backend the owner did not choose
     */
    Optional<Assignment> current();

    /** @return assignments of an installation that stores none */
    static ImageAssignments none() {
        return Optional::empty;
    }
}
