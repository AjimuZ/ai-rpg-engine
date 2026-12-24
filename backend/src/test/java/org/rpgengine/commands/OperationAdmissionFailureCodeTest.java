package org.rpgengine.commands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * {@link OperationAdmissionFailure.Kind#code()} names the code the HTTP adapter answers. The adapter keeps literal codes,
 * because the repository checks collect them from its source, so this test reads that source and compares the two.
 */
class OperationAdmissionFailureCodeTest {
    private static final Path ADAPTER = Path.of("src/main/java/org/rpgengine/campaign/CampaignCreationController.java");
    private static final Pattern MAPPING = Pattern.compile("case ([A-Z_]+) -> error\\(\\d{3}, \"(COMMAND_[A-Z_]+)\"\\);");

    /** Construct a stateless fixture. */
    OperationAdmissionFailureCodeTest() { }

    /** Every kind has exactly one literal mapping in the adapter, and both sides agree on the code. */
    @Test
    void codesEqualTheHttpMapping() throws Exception {
        var mapped = new HashMap<String, String>();
        var matcher = MAPPING.matcher(Files.readString(ADAPTER, StandardCharsets.UTF_8));
        while (matcher.find()) {
            assertNull(mapped.put(matcher.group(1), matcher.group(2)), matcher.group(1));
        }
        for (var kind : OperationAdmissionFailure.Kind.values()) {
            assertEquals(mapped.get(kind.name()), kind.code(), kind.name());
        }
        assertEquals("COMMAND_INVALID", OperationAdmissionFailure.Kind.INVALID_COMMAND.code());
    }
}
