package org.rpgengine.inference.hosted;

import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Rewrites an output schema of the engine into the subset that Anthropic's structured outputs accept, which refuse a
 * whole request for one keyword they do not know. The rewritten schema allows every reply the original allows and some
 * more; the engine's own validator still judges the reply by the original, so a dropped limit weakens only the guidance.
 *
 * <p>Changes: {@code maxItems} is dropped and {@code minItems} is capped at 1. A nullable type that also has
 * {@code enum}, {@code properties} or {@code items} becomes an {@code anyOf} of the typed schema and {@code null},
 * which stands alone in its object because {@code anyOf} beside {@code type} is refused too.
 */
final class AnthropicSchema {
    private AnthropicSchema() {
    }

    /**
     * @param json mapper
     * @param schema an output schema of the engine
     * @return the accepted form, or empty when the schema refers to itself or to another document, which has none
     */
    static Optional<ObjectNode> adapt(JsonMapper json, ObjectNode schema) {
        return refersToItself(schema, schema, new HashSet<>(), new HashSet<>()) ? Optional.empty()
                : Optional.of(rewrite(json, schema));
    }

    /** Follow every reference below {@code node}; {@code path} holds the ones being followed, {@code safe} the finished. */
    private static boolean refersToItself(JsonNode root, JsonNode node, Set<String> path, Set<String> safe) {
        JsonNode reference = node.path("$ref");
        if (reference.isString()) {
            String target = reference.stringValue();
            if (!target.startsWith("#/") || path.contains(target)) {
                return true;
            }
            if (!safe.contains(target)) {
                JsonNode found = root.at(target.substring(1));
                path.add(target);
                if (found.isMissingNode() || refersToItself(root, found, path, safe)) {
                    return true;
                }
                path.remove(target);
                safe.add(target);
            }
        }
        for (JsonNode child : node) {
            if (child.isContainer() && refersToItself(root, child, path, safe)) {
                return true;
            }
        }
        return false;
    }

    private static ObjectNode rewrite(JsonMapper json, JsonNode schema) {
        ObjectNode result = json.createObjectNode();
        for (Map.Entry<String, JsonNode> entry : schema.properties()) {
            String keyword = entry.getKey();
            JsonNode value = entry.getValue();
            switch (keyword) {
                case "maxItems" -> { }
                case "minItems" -> result.put(keyword, Math.min(1, value.intValue()));
                case "items" -> result.set(keyword, rewrite(json, value));
                case "properties", "$defs" -> {
                    // The keys of these two are names, not keywords.
                    ObjectNode named = result.putObject(keyword);
                    for (Map.Entry<String, JsonNode> member : value.properties()) {
                        named.set(member.getKey(), rewrite(json, member.getValue()));
                    }
                }
                case "anyOf" -> {
                    ArrayNode branches = result.putArray(keyword);
                    for (JsonNode branch : value) {
                        branches.add(rewrite(json, branch));
                    }
                }
                default -> result.set(keyword, value);
            }
        }
        return nullable(result) ? split(json, result) : result;
    }

    private static boolean nullable(ObjectNode schema) {
        if (!schema.path("type").isArray() || !(schema.has("enum") || schema.has("properties") || schema.has("items"))) {
            return false;
        }
        for (JsonNode type : schema.get("type")) {
            if (type.isString() && type.stringValue().equals("null")) {
                return true;
            }
        }
        return false;
    }

    private static ObjectNode split(JsonMapper json, ObjectNode schema) {
        ArrayNode types = json.createArrayNode();
        for (JsonNode type : schema.get("type")) {
            if (!type.stringValue().equals("null")) {
                types.add(type);
            }
        }
        schema.set("type", types.size() == 1 ? types.get(0) : types);
        if (schema.path("enum").isArray()) {
            ArrayNode values = json.createArrayNode();
            for (JsonNode value : schema.get("enum")) {
                if (!value.isNull()) {
                    values.add(value);
                }
            }
            schema.set("enum", values);
        }
        ObjectNode result = json.createObjectNode();
        result.putArray("anyOf").add(schema).addObject().put("type", "null");
        return result;
    }
}
