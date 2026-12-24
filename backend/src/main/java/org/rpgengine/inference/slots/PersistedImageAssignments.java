package org.rpgengine.inference.slots;

import java.util.Objects;
import java.util.Optional;
import org.rpgengine.inference.ImageAssignments;
import org.springframework.stereotype.Component;

/**
 * The {@link ImageAssignments} of the installation: the image slot saved in Settings, read from the settings cache, so a
 * change takes effect on the next image. The image slot has no startup setting. Its configured fallbacks are not used:
 * a picture that cannot be made is replaced by catalog art, never by another backend.
 */
@Component
public class PersistedImageAssignments implements ImageAssignments {
    private final SlotSettingsService settings;

    /** @param settings stored owner settings */
    public PersistedImageAssignments(SlotSettingsService settings) {
        this.settings = Objects.requireNonNull(settings, "settings");
    }

    @Override
    public Optional<Assignment> current() {
        return settings.setting(ModelSlot.IMAGE).map(saved -> new Assignment(saved.backend(), saved.model()));
    }
}
