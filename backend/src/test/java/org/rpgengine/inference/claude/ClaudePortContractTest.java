package org.rpgengine.inference.claude;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.rpgengine.inference.EffectiveSettings;
import org.rpgengine.inference.NarrationPortContract;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.ProfileResolver;
import org.rpgengine.inference.SelectedRuntime.Billing;
import org.springframework.mock.env.MockEnvironment;

/** The shared contract through the second runtime's adapter and a scripted runtime over a real Unix socket. */
class ClaudePortContractTest extends NarrationPortContract {
    @TempDir
    Path directory;
    private ScriptedClaudeRuntime runtime;

    @BeforeEach
    void open() throws Exception {
        runtime = new ScriptedClaudeRuntime(directory);
    }

    @AfterEach
    void close() throws Exception {
        runtime.close();
        assertThat(runtime.problems()).as("requests that the protocol does not allow").isEmpty();
    }

    @Override
    protected String backend() {
        return "claude";
    }

    @Override
    protected String version() {
        return "2.1.323";
    }

    @Override
    protected EffectiveSettings pair() {
        return new EffectiveSettings(ScriptedClaudeRuntime.MODEL, "high");
    }

    @Override
    protected EffectiveSettings otherPair() {
        return new EffectiveSettings("claude-opus-5-5", "max");
    }

    @Override
    protected EffectiveSettings unsupportedPair() {
        return new EffectiveSettings(ScriptedClaudeRuntime.MODEL, "low");
    }

    @Override
    protected NarrationTaskPort create(ProfileResolver profiles) {
        ClaudeSettings settings = ClaudeSettings.from(new MockEnvironment()
                .withProperty(ClaudeSettings.PREFIX + "socket-path", runtime.socket().toString())
                .withProperty(ClaudeSettings.PREFIX + "queue-capacity", Integer.toString(QUEUE_CAPACITY))
                .withProperty(ClaudeSettings.PREFIX + "reconnect-initial", "20ms")
                .withProperty(ClaudeSettings.PREFIX + "reconnect-max", "50ms")
                .withProperty(ClaudeSettings.PREFIX + "status-interval", "50ms")
                .withProperty(ClaudeSettings.PREFIX + "request-timeout", "2s")
                .withProperty(ClaudeSettings.PREFIX + "interrupt-timeout", "2s"), Billing.SUBSCRIPTION);
        return new ClaudeTaskAdapter(settings, profiles, settings.connector(), Clock.systemUTC());
    }

    /**
     * The scripted runtime plays its scripts in order, whatever the instructions say. The words of the failures are those
     * recorded for the pinned client (docs/33 section 9), which reports an overloaded provider as a server error.
     */
    @Override
    protected String next(Behaviour behaviour) {
        switch (behaviour) {
            case COMPLETES -> runtime.completes(OUTPUT);
            case HOLDS -> runtime.then((engine, run) -> {
                opens(engine, run);
                if (engine.interrupted()) {
                    engine.exit(130, "interrupted");
                }
            });
            case USAGE_LIMIT -> fails("rate_limit", "api_error", 429);
            case OVERLOADED -> fails("server_error", "api_error", 529);
            case SIGN_IN_REFUSED -> fails("authentication_failed", "api_error", 401);
            case REQUEST_REFUSED -> fails("unknown", "api_error", 400);
            case TOO_LONG -> fails("invalid_request", "prompt_too_long", 400);
            // Returning without a closing line closes the connection.
            case LOSES_CONNECTION -> runtime.then(ClaudePortContractTest::opens);
            case USES_A_TOOL -> runtime.then((engine, run) -> {
                engine.event(ScriptedClaudeRuntime.init(run.header().path("model").stringValue(), "none")
                        .replace("\"StructuredOutput\"", "\"Bash\""));
                if (engine.interrupted()) {
                    engine.exit(130, "interrupted");
                }
            });
        }
        return "Narrate.";
    }

    private static void opens(ScriptedClaudeRuntime.Peer engine, ScriptedClaudeRuntime.Run run) throws IOException {
        engine.event(ScriptedClaudeRuntime.init(run.header().path("model").stringValue(), "none"));
    }

    private void fails(String error, String terminal, int status) {
        runtime.then((engine, run) -> {
            opens(engine, run);
            engine.event(ScriptedClaudeRuntime.errorMessage(error).replace("private client diagnostic", SENTINEL));
            engine.event(ScriptedClaudeRuntime.failed(terminal, status));
            engine.exit(1, null);
        });
    }

    @Override
    protected List<EffectiveSettings> given() {
        return runtime.runs().stream().map(run -> new EffectiveSettings(run.header().path("model").stringValue(),
                run.header().path("effort").stringValue())).toList();
    }

    @Override
    protected void signedIn(boolean signedIn) {
        runtime.signIn = signedIn ? "signed-in" : "signed-out";
    }

    @Override
    protected void reportAnotherVersion() {
        runtime.client = "2.1.324";
    }
}
