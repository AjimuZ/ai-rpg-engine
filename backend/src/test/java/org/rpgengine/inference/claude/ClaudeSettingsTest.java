package org.rpgengine.inference.claude;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.rpgengine.inference.SelectedRuntime.Billing;
import org.springframework.mock.env.MockEnvironment;

/** Defaults, ranges and messages of the second runtime's settings. */
class ClaudeSettingsTest {
    private static final String PREFIX = "engine.inference.claude.";

    private static MockEnvironment environment() {
        return new MockEnvironment().withProperty(PREFIX + "socket-path", " /run/claude-ipc/runtime.sock ");
    }

    @Test
    void onlyTheSocketPathIsRequired() {
        assertThat(ClaudeSettings.from(environment(), Billing.API_KEY)).isEqualTo(new ClaudeSettings(
                Path.of("/run/claude-ipc/runtime.sock"), Billing.API_KEY, 16, 256, Duration.ofSeconds(10),
                Duration.ofSeconds(10), Duration.ofSeconds(1), Duration.ofSeconds(30), Duration.ofSeconds(15)));
        assertThatThrownBy(() -> ClaudeSettings.from(new MockEnvironment(), Billing.SUBSCRIPTION))
                .isInstanceOf(IllegalStateException.class).hasMessage(PREFIX + "socket-path must be an absolute path");
    }

    @Test
    void invalidValuesAreRefusedByNameWithoutBeingRepeated() {
        for (List<String> wrong : List.of(List.of("socket-path", "relative/private.sock"), List.of("queue-capacity", "257"),
                List.of("queue-capacity", "0"), List.of("max-sessions", "4097"), List.of("max-sessions", "many-private"),
                List.of("request-timeout", "0s"), List.of("interrupt-timeout", "6m"), List.of("reconnect-initial", "-1s"),
                List.of("reconnect-max", "soon-private"), List.of("status-interval", "301s"))) {
            MockEnvironment environment = environment().withProperty(PREFIX + wrong.get(0), wrong.get(1));
            assertThatThrownBy(() -> ClaudeSettings.from(environment, Billing.SUBSCRIPTION)).as(wrong.get(0))
                    .isInstanceOf(IllegalStateException.class).hasNoCause().hasMessageStartingWith(PREFIX + wrong.get(0))
                    .hasMessageNotContaining(wrong.get(1));
        }
    }
}
