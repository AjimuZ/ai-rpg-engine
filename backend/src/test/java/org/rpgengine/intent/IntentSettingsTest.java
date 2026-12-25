package org.rpgengine.intent;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.rpgengine.inference.InferenceSlot;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Interpretation is on with small limits, and a wrong setting fails startup without being repeated. */
class IntentSettingsTest {
    private static final IntentSettings DEFAULTS = new IntentSettings(true, InferenceSlot.LIGHT, Duration.ofSeconds(60),
            Duration.ofSeconds(600), 64);

    /** Construct a stateless fixture. */
    IntentSettingsTest() { }

    /** Absent and blank settings, as Compose passes them, are the defaults. */
    @Test
    void theDefaultsApplyWithoutSettings() {
        assertEquals(DEFAULTS, IntentSettings.defaults());
        assertEquals(DEFAULTS, IntentSettings.from(new MockEnvironment()));
        var blank = new MockEnvironment();
        for (String name : List.of("enabled", "slot", "budget-seconds", "retention-seconds", "capacity")) {
            blank.setProperty("engine.intent." + name, " ");
        }
        assertEquals(DEFAULTS, IntentSettings.from(blank));
    }

    /** Every value can be chosen, up to its bounds. */
    @Test
    void settingsAreRead() {
        assertEquals(new IntentSettings(false, InferenceSlot.DELIBERATE, Duration.ofSeconds(180), Duration.ofSeconds(3600), 1024),
                IntentSettings.from(with(Map.of("enabled", "false", "slot", "deliberate", "budget-seconds", "180",
                        "retention-seconds", "3600", "capacity", "1024"))));
        assertEquals(new IntentSettings(true, InferenceSlot.STANDARD, Duration.ofSeconds(10), Duration.ofSeconds(60), 1),
                IntentSettings.from(with(Map.of("enabled", "TRUE", "slot", "standard", "budget-seconds", "10",
                        "retention-seconds", "60", "capacity", "1"))));
    }

    /** The failure names the property and never the value. */
    @Test
    void aWrongValueIsRefusedByName() {
        for (var wrong : Map.of("enabled", "maybe-7", "slot", "narration-7").entrySet()) {
            refused(wrong.getKey(), wrong.getValue(), " has an unknown value");
        }
        for (String name : List.of("budget-seconds", "retention-seconds", "capacity")) {
            for (String value : List.of("0", "-5", "3601000", "9223372036854775807", "half-7", "1.5")) {
                refused(name, value, " is out of range");
            }
        }
        refused("budget-seconds", "9", " is out of range");
        refused("budget-seconds", "181", " is out of range");
        refused("retention-seconds", "59", " is out of range");
        refused("retention-seconds", "3601", " is out of range");
        refused("capacity", "1025", " is out of range");
    }

    private static void refused(String name, String value, String reason) {
        var failure = assertThrows(IllegalArgumentException.class, () -> IntentSettings.from(with(Map.of(name, value))));
        assertEquals("engine.intent." + name + reason, failure.getMessage());
        assertNull(failure.getCause());
        assertFalse(failure.getMessage().contains(value));
    }

    private static MockEnvironment with(Map<String, String> settings) {
        var environment = new MockEnvironment();
        settings.forEach((name, value) -> environment.setProperty("engine.intent." + name, value));
        return environment;
    }
}
