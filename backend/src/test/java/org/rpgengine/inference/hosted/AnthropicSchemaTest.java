package org.rpgengine.inference.hosted;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** The rewriting of output schemas, on small cases and on every contract the engine ships. */
class AnthropicSchemaTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path CONTRACTS = Path.of("src/main/resources/ai-contract/1");

    private static ObjectNode object(String text) {
        return (ObjectNode) JSON.readTree(text);
    }

    private static Optional<ObjectNode> adapt(String schema) {
        return AnthropicSchema.adapt(JSON, object(schema));
    }

    @Test
    void limitsOfArraysAreDroppedAndPlainNullableTypesStay() {
        assertThat(adapt("""
                {"type":"object","properties":{"maxItems":{"type":["string","null"],"maxLength":5},
                 "list":{"type":"array","minItems":2,"maxItems":4,"items":{"type":"array","minItems":0,"maxItems":1,
                 "items":{"type":"string"}}}},"required":["maxItems","list"],"additionalProperties":false}"""))
                .contains(object("""
                {"type":"object","properties":{"maxItems":{"type":["string","null"],"maxLength":5},
                 "list":{"type":"array","minItems":1,"items":{"type":"array","minItems":0,"items":{"type":"string"}}}},
                 "required":["maxItems","list"],"additionalProperties":false}"""));
    }

    @Test
    void aNullableEnumObjectOrArrayBecomesTwoBranchesThatStandAlone() {
        assertThat(adapt("{\"type\":[\"string\",\"null\"],\"enum\":[\"a\",\"b\",null]}"))
                .contains(object("{\"anyOf\":[{\"type\":\"string\",\"enum\":[\"a\",\"b\"]},{\"type\":\"null\"}]}"));
        assertThat(adapt("{\"type\":[\"object\",\"null\"],\"properties\":{\"x\":{\"type\":[\"integer\",\"null\"],\"enum\":[1,null]}}}"))
                .contains(object("{\"anyOf\":[{\"type\":\"object\",\"properties\":{\"x\":{\"anyOf\":[{\"type\":\"integer\","
                        + "\"enum\":[1]},{\"type\":\"null\"}]}}},{\"type\":\"null\"}]}"));
        assertThat(adapt("{\"type\":[\"array\",\"null\"],\"maxItems\":3,\"items\":{\"type\":\"string\"}}"))
                .contains(object("{\"anyOf\":[{\"type\":\"array\",\"items\":{\"type\":\"string\"}},{\"type\":\"null\"}]}"));
        assertThat(adapt("{\"type\":\"string\",\"enum\":[\"a\"]}")).contains(object("{\"type\":\"string\",\"enum\":[\"a\"]}"));
    }

    @Test
    void sharedDefinitionsAreAcceptedAndLoopsAreNot() {
        assertThat(adapt("{\"properties\":{\"a\":{\"$ref\":\"#/$defs/x\"},\"b\":{\"$ref\":\"#/$defs/x\"}},\"$defs\":{\"x\":"
                + "{\"type\":\"array\",\"maxItems\":2}}}")).contains(object("{\"properties\":{\"a\":{\"$ref\":\"#/$defs/x\"},"
                + "\"b\":{\"$ref\":\"#/$defs/x\"}},\"$defs\":{\"x\":{\"type\":\"array\"}}}"));
        for (String refused : List.of("{\"items\":{\"$ref\":\"#\"}}", "{\"$ref\":\"other.json\"}", "{\"$ref\":\"#/$defs/none\"}",
                "{\"$ref\":\"#/$defs/a\",\"$defs\":{\"a\":{\"items\":{\"$ref\":\"#/$defs/b\"}},\"b\":{\"anyOf\":[{\"$ref\":"
                        + "\"#/$defs/a\"}]}}}")) {
            assertThat(adapt(refused)).as(refused).isEmpty();
        }
    }

    @Test
    void everyShippedContractIsAcceptedExceptTheQuestPlanWhichRefersToItself() throws Exception {
        List<Path> contracts;
        try (Stream<Path> files = Files.list(CONTRACTS)) {
            contracts = files.filter(file -> file.toString().endsWith(".schema.json")).sorted().toList();
        }
        assertThat(contracts).hasSizeGreaterThanOrEqualTo(8);
        List<String> inWords = new ArrayList<>();
        for (Path file : contracts) {
            ObjectNode original = object(Files.readString(file));
            ObjectNode untouched = original.deepCopy();
            Optional<ObjectNode> accepted = AnthropicSchema.adapt(JSON, original);
            assertThat(original).as("the validator's own schema is not changed").isEqualTo(untouched);
            if (accepted.isEmpty()) {
                inWords.add(file.getFileName().toString());
                continue;
            }
            List<String> faults = new ArrayList<>();
            inspect(accepted.get(), "", faults);
            assertThat(faults).as(file.toString()).isEmpty();
        }
        assertThat(inWords).containsExactly("quest-plan.schema.json");
    }

    /** Collect every use of a keyword that structured outputs refuse. */
    private static void inspect(JsonNode schema, String at, List<String> faults) {
        for (String refused : List.of("maxItems", "oneOf", "not", "minimum", "maximum", "multipleOf")) {
            if (schema.has(refused)) {
                faults.add(at + " has " + refused);
            }
        }
        if (schema.path("minItems").asInt(0) > 1) {
            faults.add(at + " has minItems above 1");
        }
        if (schema.has("anyOf") && (schema.has("type") || schema.has("properties"))) {
            faults.add(at + " has anyOf beside type or properties");
        }
        if (schema.path("type").isArray() && (schema.has("enum") || schema.has("properties") || schema.has("items"))) {
            faults.add(at + " has a type list beside enum, properties or items");
        }
        if (schema.has("properties") && schema.path("additionalProperties").asBoolean(true)) {
            faults.add(at + " allows other properties");
        }
        for (Map.Entry<String, JsonNode> entry : schema.path("properties").properties()) {
            inspect(entry.getValue(), at + "/" + entry.getKey(), faults);
        }
        if (schema.has("items")) {
            inspect(schema.get("items"), at + "/items", faults);
        }
        for (JsonNode branch : schema.path("anyOf")) {
            inspect(branch, at + "/anyOf", faults);
        }
    }
}
