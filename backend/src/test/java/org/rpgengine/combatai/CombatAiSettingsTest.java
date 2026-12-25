package org.rpgengine.combatai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.rpgengine.commands.OperationAdmissionService;
import org.rpgengine.inference.InferenceSlot;
import org.springframework.mock.env.MockEnvironment;

/**
 * Runtime assistance in a fight is off unless the owner enables it, its longest wait stays far below the mutation lease, and a
 * malformed or out-of-range setting fails startup without its value.
 */
class CombatAiSettingsTest {
    private static final String PREFIX = "engine.combat.ai.";

    @Test
    void defaultsAreDisabledAndFarBelowTheLease() {
        var defaults = CombatAiSettings.from(new MockEnvironment());
        assertThat(defaults).isEqualTo(CombatAiSettings.defaults());
        assertThat(defaults.tactics()).isFalse();
        assertThat(defaults.replies()).isFalse();
        assertThat(defaults.withTactics(true).tactics()).isTrue();
        assertThat(defaults.withTactics(true).replies()).isFalse();
        assertThat(defaults.withReplies(true)).isEqualTo(new CombatAiSettings(false, InferenceSlot.LIGHT, Duration.ofSeconds(15),
                Duration.ofSeconds(30), true, InferenceSlot.STANDARD, Duration.ofSeconds(30)));
        // The longest configurable operation wait, with the advisor's margin, against the lease nothing renews.
        assertThat(Duration.ofSeconds(60).plus(TacticAdvisor.WAIT_MARGIN)).isLessThan(OperationAdmissionService.LEASE.dividedBy(2));
    }

    @Test
    void everySettingIsRead() {
        var environment = new MockEnvironment();
        Map.of("tactics.enabled", "true", "tactics.slot", "deliberate", "tactics.decision-seconds", "20",
                "tactics.operation-seconds", "45", "replies.enabled", "true", "replies.slot", "light",
                "replies.budget-seconds", "60").forEach((name, value) -> environment.setProperty(PREFIX + name, value));
        assertThat(CombatAiSettings.from(environment)).isEqualTo(new CombatAiSettings(true, InferenceSlot.DELIBERATE,
                Duration.ofSeconds(20), Duration.ofSeconds(45), true, InferenceSlot.LIGHT, Duration.ofSeconds(60)));
    }

    @Test
    void theBoundsAreIncluded() {
        assertThat(read("1", "1").tacticDecision()).isEqualTo(Duration.ofSeconds(1));
        assertThat(read("30", "60").tacticOperation()).isEqualTo(Duration.ofSeconds(60));
    }

    @Test
    void unusableValuesFailWithThePropertyNameOnly() {
        for (String decision : List.of("0", "-1", "31")) {
            assertThatThrownBy(() -> read(decision, "60")).as(decision).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(PREFIX + "tactics.decision-seconds is out of range");
        }
        // Fourteen seconds for all the choices would not hold one decision of fifteen.
        for (String operation : List.of("0", "14", "61")) {
            assertThatThrownBy(() -> read("15", operation)).as(operation).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(PREFIX + "tactics.operation-seconds is out of range");
        }
        for (String part : List.of("tactics.slot", "replies.slot")) {
            assertThatThrownBy(() -> CombatAiSettings.from(new MockEnvironment().withProperty(PREFIX + part, "secret-slot")))
                    .hasMessage(PREFIX + part + " is out of range");
        }
        for (String budget : List.of("0", "61")) {
            assertThatThrownBy(() -> CombatAiSettings.from(new MockEnvironment().withProperty(PREFIX + "replies.budget-seconds",
                    budget))).as(budget).hasMessage(PREFIX + "replies.budget-seconds is out of range");
        }
        assertThatThrownBy(() -> read("secret-value", "30")).hasMessage(PREFIX + "* contains a malformed value");
    }

    private static CombatAiSettings read(String decision, String operation) {
        return CombatAiSettings.from(new MockEnvironment().withProperty(PREFIX + "tactics.decision-seconds", decision)
                .withProperty(PREFIX + "tactics.operation-seconds", operation));
    }
}
