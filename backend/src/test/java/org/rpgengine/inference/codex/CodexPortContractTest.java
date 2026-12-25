package org.rpgengine.inference.codex;

import java.util.List;
import org.rpgengine.inference.EffectiveSettings;
import org.rpgengine.inference.NarrationPortContract;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.ProfileResolver;

/** The shared contract through the default runtime's adapter and the scripted app-server, in memory. */
class CodexPortContractTest extends NarrationPortContract {
    private final ScriptedAppServer server = new ScriptedAppServer();

    @Override
    protected String backend() {
        return "codex";
    }

    @Override
    protected String version() {
        return "0.164.0";
    }

    @Override
    protected EffectiveSettings pair() {
        return new EffectiveSettings("model-a", "medium");
    }

    @Override
    protected EffectiveSettings otherPair() {
        return new EffectiveSettings("model-b", "high");
    }

    @Override
    protected EffectiveSettings unsupportedPair() {
        return new EffectiveSettings("model-b", "low");
    }

    @Override
    protected NarrationTaskPort create(ProfileResolver profiles) {
        return new CodexTaskAdapter(CodexTaskAdapterTest.settings(QUEUE_CAPACITY), profiles, server::memoryWire);
    }

    /** The scripted server reads the scenario from the instructions; a failure takes its words from the fields. */
    @Override
    protected String next(Behaviour behaviour) {
        server.diagnostic = SENTINEL;
        return "Narrate. " + switch (behaviour) {
            case COMPLETES -> "scenario-complete";
            case HOLDS -> "scenario-hold";
            case USAGE_LIMIT -> failing("usageLimitExceeded");
            case OVERLOADED -> failing("serverOverloaded");
            case SIGN_IN_REFUSED -> failing("unauthorized");
            case REQUEST_REFUSED -> failing("badRequest");
            case TOO_LONG -> failing("contextWindowExceeded");
            case LOSES_CONNECTION -> "scenario-eof";
            case USES_A_TOOL -> "scenario-tool";
        };
    }

    private String failing(String failure) {
        server.failure = failure;
        return "scenario-fail";
    }

    @Override
    protected List<EffectiveSettings> given() {
        return server.received("turn/start").stream().map(turn -> new EffectiveSettings(
                turn.params().path("model").stringValue(), turn.params().path("effort").stringValue())).toList();
    }

    @Override
    protected void signedIn(boolean signedIn) {
        server.account = ScriptedAppServer.JSON.readTree(signedIn
                ? "{\"account\":{\"type\":\"chatgpt\"},\"requiresOpenaiAuth\":true}"
                : "{\"account\":null,\"requiresOpenaiAuth\":true}");
    }

    @Override
    protected void reportAnotherVersion() {
        server.userAgent = "codex/0.165.0";
    }
}
