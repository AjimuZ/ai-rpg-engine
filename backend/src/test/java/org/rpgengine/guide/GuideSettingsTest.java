package org.rpgengine.guide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.rpgengine.inference.InferenceSlot;
import org.springframework.mock.env.MockEnvironment;

/** The help needs no inference unless the owner asks for it, and a wrong setting fails startup without being repeated. */
class GuideSettingsTest {
    /** Construct a stateless fixture. */
    GuideSettingsTest() { }

    /** Without settings, and with blank ones as Compose passes them, the help is on and written answers are off. */
    @Test
    void theDefaultSendsNothing() {
        var defaults = new GuideSettings(GuideSettings.Mode.HELP, InferenceSlot.STANDARD, Duration.ofSeconds(30));
        assertEquals(defaults, GuideSettings.from(new MockEnvironment()));
        assertEquals(defaults, GuideSettings.from(new MockEnvironment().withProperty("engine.guide.mode", " ")
                .withProperty("engine.guide.slot", "").withProperty("engine.guide.budget-seconds", "")));
    }

    /** Every value can be chosen by its lowercase name. */
    @Test
    void settingsAreRead() {
        assertEquals(new GuideSettings(GuideSettings.Mode.AI, InferenceSlot.LIGHT, Duration.ofSeconds(60)),
                GuideSettings.from(new MockEnvironment().withProperty("engine.guide.mode", "ai")
                        .withProperty("engine.guide.slot", "light").withProperty("engine.guide.budget-seconds", "60")));
        assertEquals(GuideSettings.Mode.OFF, GuideSettings.from(new MockEnvironment().withProperty("engine.guide.mode", "off"))
                .mode());
        assertEquals("help", GuideSettings.Mode.HELP.wire());
    }

    /** The failure names the property and never the value. */
    @Test
    void aWrongValueIsRefusedByName() {
        for (var wrong : Map.of("mode", "Zebra-7", "slot", "narration-7").entrySet()) {
            var failure = assertThrows(IllegalArgumentException.class, () -> GuideSettings.from(new MockEnvironment()
                    .withProperty("engine.guide." + wrong.getKey(), wrong.getValue())));
            assertEquals("engine.guide." + wrong.getKey() + " has an unknown value", failure.getMessage());
        }
        for (String wrong : new String[] {"0", "61", "-5", "9223372036854775807", "half-7"}) {
            var failure = assertThrows(IllegalArgumentException.class, () -> GuideSettings.from(new MockEnvironment()
                    .withProperty("engine.guide.budget-seconds", wrong)));
            assertEquals("engine.guide.budget-seconds is out of range", failure.getMessage());
            assertFalse(String.valueOf(failure.getCause()).contains("half-7"));
        }
    }
}
