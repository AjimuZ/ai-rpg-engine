package org.rpgengine.inference.hosted;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.rpgengine.inference.EffectiveSettings;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The Messages API of Anthropic. The version header is a fixed header of the gateway destination, because it goes with
 * the owner's key file and not with a task. Thinking is never configured here: each model keeps its own rule for it.
 *
 * <p>One contract schema, the quest plan, refers to itself, which structured outputs refuse. It is then written into the
 * instructions instead, and the reply is judged by the engine's validator like every other one.
 *
 * <p>The shapes follow the provider's documentation of 24 December 2026; only a scripted server has answered them.
 */
final class AnthropicMessagesProtocol implements HostedProtocol {
    static final String BACKEND = "anthropic-api";
    static final String VERSION = "anthropic-messages";
    static final String SCHEMA_IN_WORDS = "\n\nReply with one JSON object and nothing else. It must match this JSON Schema:\n";
    /** Efforts the API names, lowest first. */
    private static final List<String> EFFORTS = List.of("low", "medium", "high", "xhigh", "max");
    private static final String MALFORMED = "malformed-completion";
    private static final String FENCE = "```";
    private final JsonMapper json = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

    @Override
    public String backend() {
        return BACKEND;
    }

    @Override
    public String version() {
        return VERSION;
    }

    @Override
    public String taskRoute() {
        return "/v1/messages";
    }

    /** The largest page, so that one read lists every model. */
    @Override
    public String modelsRoute() {
        return "/v1/models?limit=1000";
    }

    @Override
    public boolean listOptional() {
        return false;
    }

    @Override
    public ObjectNode body(EffectiveSettings effective, List<Message> history, String instructions, ObjectNode schema,
            int maxTokens) {
        ObjectNode body = json.createObjectNode().put("model", effective.model()).put("max_tokens", maxTokens);
        Optional<ObjectNode> accepted = AnthropicSchema.adapt(json, schema);
        ArrayNode messages = body.putArray("messages");
        for (Message earlier : history) {
            messages.addObject().put("role", earlier.role()).put("content", earlier.content());
        }
        messages.addObject().put("role", "user").put("content", accepted.isPresent() ? instructions
                : instructions + SCHEMA_IN_WORDS + json.writeValueAsString(schema));
        ObjectNode output = json.createObjectNode();
        if (!MODEL_DEFAULT_EFFORT.equals(effective.effort())) {
            output.put("effort", effective.effort());
        }
        accepted.ifPresent(form -> output.putObject("format").put("type", "json_schema").set("schema", form));
        if (!output.isEmpty()) {
            body.set("output_config", output);
        }
        return body;
    }

    @Override
    public Map<String, Model> parseModels(byte[] body) throws Refused {
        Map<String, Model> models = new HashMap<>();
        for (JsonNode model : HostedProtocol.listed(json, body)) {
            JsonNode capabilities = model.path("capabilities");
            JsonNode structured = capabilities.path("structured_outputs").path("supported");
            JsonNode effort = capabilities.path("effort");
            List<String> efforts = null;
            if (effort.isObject()) {
                efforts = new ArrayList<>();
                for (String level : EFFORTS) {
                    if (effort.path(level).path("supported").asBoolean(false)) {
                        efforts.add(level);
                    }
                }
            }
            models.put(model.get("id").stringValue(), new Model(structured.isBoolean() ? structured.booleanValue() : null,
                    efforts));
        }
        return Map.copyOf(models);
    }

    @Override
    public String parseReply(byte[] body) throws Refused {
        JsonNode root = HostedProtocol.object(json, body, MALFORMED);
        JsonNode content = root.path("content");
        if (!content.isArray() || !root.path("stop_reason").isString()) {
            throw new Refused(MALFORMED);
        }
        switch (root.get("stop_reason").stringValue()) {
            case "end_turn" -> { }
            case "max_tokens", "model_context_window_exceeded" -> throw new Refused("output-truncated");
            case "refusal" -> throw new Refused("provider-refused");
            case "tool_use" -> throw new Refused("tool-call-refused");
            default -> throw new Refused("unexpected-finish");
        }
        StringBuilder text = new StringBuilder();
        for (JsonNode block : content) {
            // Blocks of other types are the model's thinking, which is never output.
            if (block.path("type").asString("").equals("text")) {
                if (!block.path("text").isString()) {
                    throw new Refused(MALFORMED);
                }
                text.append(block.get("text").stringValue());
            }
        }
        if (text.toString().isBlank()) {
            throw new Refused("empty-output");
        }
        return unfenced(text.toString());
    }

    /** @return the text without one surrounding code fence, which a model can add when the schema was given in words */
    private static String unfenced(String text) {
        String bare = text.strip();
        int firstLine = bare.indexOf('\n');
        if (!bare.startsWith(FENCE) || !bare.endsWith(FENCE) || firstLine < 0 || bare.length() - FENCE.length() <= firstLine) {
            return text;
        }
        return bare.substring(firstLine + 1, bare.length() - FENCE.length()).strip();
    }
}
