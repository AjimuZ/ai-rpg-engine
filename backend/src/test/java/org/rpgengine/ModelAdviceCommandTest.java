package org.rpgengine;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

/** The command that the launcher runs in the engine image: when it applies, what it prints, and its exit status. */
class ModelAdviceCommandTest {
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private OptionalInt run(Map<String, String> environment, String... args) {
        return ModelAdviceCommand.run(args, environment, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private static String profile() throws IOException {
        try (InputStream in = ModelAdviceCommandTest.class.getClassLoader()
                .getResourceAsStream("inference/hardware-profiles/reference-host.json")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replaceAll("[\\r\\n]", "");
        }
    }

    @Test
    void anyOtherCommandLineStartsTheApplication() {
        assertThat(run(Map.of())).isEmpty();
        assertThat(run(Map.of(), "--server.port=0")).isEmpty();
        assertThat(run(Map.of(), "--server.port=0", ModelAdviceCommand.NAME)).isEmpty();
        assertThat(run(Map.of(), "MODELS-ADVISE")).isEmpty();
        assertThat(out.size() + err.size()).isZero();
    }

    @Test
    void aProfileIsRatedOnStandardOutput() throws IOException {
        assertThat(run(Map.of(ModelAdviceCommand.PROFILE, profile()), ModelAdviceCommand.NAME)).hasValue(0);
        assertThat(out.toString(StandardCharsets.UTF_8)).contains("NVIDIA GeForce RTX 4070",
                "* gemma-4-12b-it-qat-q4_0:", "* anima-aesthetic-v1.1:", "local-only: text.light=local/gemma-4-12b-it-qat-q4_0");
        assertThat(err.size()).isZero();
    }

    @Test
    void aMissingOrDamagedProfileNamesTheCommandThatWritesOne() {
        assertThat(run(Map.of(), ModelAdviceCommand.NAME)).hasValue(1);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("There is no hardware profile", "--models profile");
        err.reset();
        assertThat(run(Map.of(ModelAdviceCommand.PROFILE, "{"), ModelAdviceCommand.NAME)).hasValue(1);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("could not be read", "--models profile");
        assertThat(out.size()).isZero();
    }

    @Test
    void anArgumentTooManyIsAUsageError() throws IOException {
        assertThat(run(Map.of(ModelAdviceCommand.PROFILE, profile()), ModelAdviceCommand.NAME, "extra")).hasValue(2);
        assertThat(out.size()).isZero();
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("takes no argument");
    }
}
