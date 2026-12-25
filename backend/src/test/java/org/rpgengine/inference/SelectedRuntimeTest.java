package org.rpgengine.inference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/**
 * The one runtime of an installation: Codex by default, Claude only when it is named, and a start refused by
 * every contradiction with a message that names settings and never values.
 */
class SelectedRuntimeTest {
    private static final String TRANSPORT = "engine.inference.codex.transport";
    private static final String AUTH_MODE = "engine.inference.claude.auth-mode";

    private static SelectedRuntime runtime(String... settings) {
        MockEnvironment environment = new MockEnvironment();
        for (int i = 0; i < settings.length; i += 2) {
            environment.setProperty(settings[i], settings[i + 1]);
        }
        return new SelectedRuntime(environment);
    }

    @Test
    void codexIsTheDefaultAndCountsAsConfiguredOnlyWithATransport() {
        for (String blank : new String[] {"", "  ", "codex", " Codex "}) {
            SelectedRuntime off = runtime(SelectedRuntime.PROPERTY, blank);
            assertThat(off.name()).isEqualTo("codex");
            assertThat(off.configured()).isFalse();
            assertThat(off.experimental()).isFalse();
            assertThat(off.billing()).isEqualTo(SelectedRuntime.Billing.SUBSCRIPTION);
        }
        assertThat(runtime(TRANSPORT, "Disabled").configured()).isFalse();
        assertThat(runtime(TRANSPORT, "unix").configured()).isTrue();
        assertThat(runtime(TRANSPORT, "stdio").configured()).isTrue();
    }

    @Test
    void claudeIsConfiguredExperimentalAndBilledAsItsSettingSays() {
        SelectedRuntime plan = runtime(SelectedRuntime.PROPERTY, " Claude ", TRANSPORT, "disabled");
        assertThat(plan.name()).isEqualTo("claude");
        assertThat(plan.configured()).isTrue();
        assertThat(plan.experimental()).as("until the terms review is recorded").isTrue();
        assertThat(plan.billing().wire()).isEqualTo("subscription");
        assertThat(runtime(SelectedRuntime.PROPERTY, "claude", AUTH_MODE, "API-key").billing().wire()).isEqualTo("api-key");
    }

    @Test
    void theOtherRuntimesBillingIsIgnoredWhileCodexIsSelected() {
        assertThat(runtime(AUTH_MODE, "private-value").billing()).isEqualTo(SelectedRuntime.Billing.SUBSCRIPTION);
    }

    @Test
    void contradictionsStopTheStartAndNameSettingsOnly() {
        assertThatThrownBy(() -> runtime(SelectedRuntime.PROPERTY, "private-value")).isInstanceOf(IllegalStateException.class)
                .hasMessage("engine.inference.runtime must be codex or claude");
        assertThatThrownBy(() -> runtime(SelectedRuntime.PROPERTY, "local")).as("a model server is no agent runtime")
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> runtime(SelectedRuntime.PROPERTY, "claude", TRANSPORT, "unix"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("engine.inference.runtime is claude, so engine.inference.codex.transport must be disabled");
        assertThatThrownBy(() -> runtime(SelectedRuntime.PROPERTY, "claude", AUTH_MODE, "private-value"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("engine.inference.claude.auth-mode must be subscription or api-key");
    }

    @Test
    void theDetailsHoldOnlyKnownSignInWordsAndNoNegativeEstimate() {
        assertThat(new RuntimeDetails("1", "signed-in", Instant.EPOCH, null, 0L).signIn()).isEqualTo("signed-in");
        assertThatThrownBy(() -> new RuntimeDetails("1", "account-name", null, null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("unknown sign-in state");
        assertThatThrownBy(() -> new RuntimeDetails("1", null, null, null, -1L)).isInstanceOf(IllegalArgumentException.class);
    }
}
