package org.rpgengine.encounters;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.rpgengine.combat.EncounterDifficulty;
import org.rpgengine.inference.InferenceSlot;
import org.springframework.mock.env.MockEnvironment;

/**
 * Encounter preparation is off unless the owner enables it, its contract budget fits the job lease, and a malformed or
 * out-of-range setting fails startup without its value.
 */
class EncounterPlanSettingsTest {
    @Test
    void defaultsAreDisabledAndBounded() {
        var defaults = EncounterPlanSettings.from(new MockEnvironment());
        assertThat(defaults).isEqualTo(EncounterPlanSettings.defaults());
        assertThat(defaults.enabled()).isFalse();
        assertThat(defaults.budget().plus(EncounterPlanSettings.WAIT_MARGIN)).isLessThan(defaults.lease());
        assertThat(defaults.withEnabled(true).enabled()).isTrue();
    }

    @Test
    void everySettingIsRead() {
        var environment = new MockEnvironment();
        Map.of("enabled", "true", "slot", "deliberate", "budget-seconds", "30", "lease-seconds", "90", "max-attempts", "1",
                "time-to-live-seconds", "120", "priority", "700", "difficulty", "hard")
                .forEach((name, value) -> environment.setProperty("engine.encounters." + name, value));
        assertThat(EncounterPlanSettings.from(environment)).isEqualTo(new EncounterPlanSettings(true, InferenceSlot.DELIBERATE,
                Duration.ofSeconds(30), Duration.ofSeconds(90), 1, Duration.ofSeconds(120), 700, EncounterDifficulty.HARD));
    }

    @Test
    void unusableValuesFailWithThePropertyNameOnly() {
        // 110 seconds and the wait margin reach the default lease of 120 seconds.
        Map.of("budget-seconds", "110", "lease-seconds", "20", "max-attempts", "6", "time-to-live-seconds", "30", "priority",
                "1001", "slot", "secret-slot", "difficulty", "secret-difficulty").forEach((name, value) ->
                        assertThatThrownBy(() -> EncounterPlanSettings.from(new MockEnvironment()
                                .withProperty("engine.encounters." + name, value))).as(name)
                                .isInstanceOf(IllegalArgumentException.class)
                                .hasMessage("engine.encounters." + name + " is out of range"));
        assertThatThrownBy(() -> EncounterPlanSettings.from(new MockEnvironment()
                .withProperty("engine.encounters.max-attempts", "secret-value"))).hasMessage(
                        "engine.encounters.* contains a malformed value");
    }
}
