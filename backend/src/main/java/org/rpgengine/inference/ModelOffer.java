package org.rpgengine.inference;

import java.util.List;
import java.util.Objects;

/**
 * One model that a backend says it can run now, for showing the owner a choice. It is not an assignment: the backend
 * still checks a task's own settings, and an identifier that {@link EffectiveSettings} refuses cannot be assigned.
 *
 * @param model the identifier exactly as the backend lists it
 * @param efforts the efforts it accepts, in the backend's order; empty when the backend does not say
 * @param defaultEffort the effort the backend suggests, one of {@code efforts}; null when it suggests none
 */
public record ModelOffer(String model, List<String> efforts, String defaultEffort) {
    /** Require a model and a default that is on offer. */
    public ModelOffer {
        Objects.requireNonNull(model, "model");
        efforts = List.copyOf(efforts);
        if (model.isBlank() || defaultEffort != null && !efforts.contains(defaultEffort)) {
            throw new IllegalArgumentException("an offer needs a model and a default effort that it lists");
        }
    }
}
