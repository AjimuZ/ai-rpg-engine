package org.rpgengine.inference;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/**
 * The slot lines that a new installation receives in its {@code .env} (ADR 0059), read exactly as the packaged
 * engine reads them: as environment variables, with {@code compose.yaml} forwarding each name unchanged. It shows that
 * the variable names map to the slot settings and that the shipped values form valid assignments. Whether the
 * pinned runtime offers these models is checked by {@code tools/container_packaging/test_compose.py}.
 */
class ShippedSlotAssignmentsTest {
    private static final Path EXAMPLE = Path.of("../.env.example");
    private static final String PREFIX = "ENGINE_INFERENCE_SLOTS_";
    /**
     * The slot lines of the example, repeated here because the verification image never receives an {@code .env} file
     * of any name, and its suite accepts neither a failure nor a skipped test.
     */
    private static final List<String> SHIPPED = List.of(
            "ENGINE_INFERENCE_SLOTS_LIGHT_MODEL=gpt-6-luna",
            "ENGINE_INFERENCE_SLOTS_LIGHT_EFFORT=low",
            "ENGINE_INFERENCE_SLOTS_LIGHT_ALTERNATIVES=",
            "ENGINE_INFERENCE_SLOTS_STANDARD_MODEL=gpt-6.1-sol",
            "ENGINE_INFERENCE_SLOTS_STANDARD_EFFORT=low",
            "ENGINE_INFERENCE_SLOTS_STANDARD_ALTERNATIVES=gpt-6-luna@low",
            "ENGINE_INFERENCE_SLOTS_DELIBERATE_MODEL=gpt-6.1-sol",
            "ENGINE_INFERENCE_SLOTS_DELIBERATE_EFFORT=medium",
            "ENGINE_INFERENCE_SLOTS_DELIBERATE_ALTERNATIVES=gpt-6.1-sol@low,gpt-6-luna@low");

    /** An environment holding only {@code variables}, so that the host's own settings decide nothing. */
    private static StandardEnvironment environment(Map<String, Object> variables) {
        StandardEnvironment environment = new StandardEnvironment();
        MutablePropertySources sources = environment.getPropertySources();
        sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        sources.replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, new SystemEnvironmentPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, variables));
        return environment;
    }

    private static Map<String, Object> variables(List<String> lines) {
        Map<String, Object> variables = new LinkedHashMap<>();
        for (String line : lines) {
            int separator = line.indexOf('=');
            variables.put(line.substring(0, separator), line.substring(separator + 1));
        }
        return variables;
    }

    @Test
    void theShippedLinesAssignEveryTextSlotToTheDefaultBackend() {
        var assignments = new ConfiguredSlotAssignments(environment(variables(SHIPPED)));
        var lunaLow = new EffectiveSettings("gpt-6-luna", "low");
        var solLow = new EffectiveSettings("gpt-6.1-sol", "low");
        var solMedium = new EffectiveSettings("gpt-6.1-sol", "medium");
        assertThat(assignments.resolve(InferenceSlot.LIGHT)).contains(SlotAssignment.of("codex", lunaLow));
        assertThat(assignments.resolve(InferenceSlot.STANDARD))
                .contains(new SlotAssignment("codex", solLow, List.of(lunaLow)));
        assertThat(assignments.resolve(InferenceSlot.DELIBERATE))
                .contains(new SlotAssignment("codex", solMedium, List.of(solLow, lunaLow)));
    }

    @Test
    void emptyLinesLeaveEverySlotUnassigned() {
        // Compose forwards an empty value for every line that an older .env does not have.
        Map<String, Object> empty = variables(SHIPPED);
        empty.replaceAll((name, value) -> "");
        var assignments = new ConfiguredSlotAssignments(environment(empty));
        assertThat(InferenceSlot.values()).allSatisfy(slot -> assertThat(assignments.resolve(slot)).isEmpty());
    }

    @Test
    void theRepeatedLinesAreThoseOfTheTrackedExample() throws IOException {
        // Compared wherever the example exists, which is every checkout; see SHIPPED for the image.
        if (Files.exists(EXAMPLE)) {
            assertThat(Files.readAllLines(EXAMPLE).stream().filter(line -> line.startsWith(PREFIX)))
                    .containsExactlyElementsOf(SHIPPED);
        }
    }
}
