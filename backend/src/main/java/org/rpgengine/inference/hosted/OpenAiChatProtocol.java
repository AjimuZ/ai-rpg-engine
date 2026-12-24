package org.rpgengine.inference.hosted;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.rpgengine.inference.EffectiveSettings;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The chat completions API of OpenAI, which compatible servers share. Every request forbids storing the exchange at the
 * provider. The generic dialect leaves that field out and uses the older name of the output limit, because some
 * compatible servers refuse fields they do not know.
 *
 * <p>The shapes follow the provider's API reference of 24 December 2026; only a scripted server has answered them.
 */
final class OpenAiChatProtocol implements HostedProtocol {
    static final String BACKEND = "openai-compatible";
    static final String VERSION = "openai-chat-completions";
    private static final String MALFORMED = "malformed-completion";
    private final JsonMapper json = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private final boolean generic;

    /** @param generic whether to send only the fields that older compatible servers know */
    OpenAiChatProtocol(boolean generic) {
        this.generic = generic;
    }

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
        return "/v1/chat/completions";
    }

    @Override
    public String modelsRoute() {
        return "/v1/models";
    }

    /** A compatible server may not list its models. */
    @Override
    public boolean listOptional() {
        return true;
    }

    @Override
    public ObjectNode body(EffectiveSettings effective, List<Message> history, String instructions, ObjectNode schema,
            int maxTokens) {
        ObjectNode body = json.createObjectNode().put("model", effective.model()).put("stream", false);
        if (generic) {
            body.put("max_tokens", maxTokens);
        } else {
            body.put("store", false).put("max_completion_tokens", maxTokens);
        }
        if (!MODEL_DEFAULT_EFFORT.equals(effective.effort())) {
            body.put("reasoning_effort", effective.effort());
        }
        ArrayNode messages = body.putArray("messages");
        for (Message earlier : history) {
            messages.addObject().put("role", earlier.role()).put("content", earlier.content());
        }
        messages.addObject().put("role", "user").put("content", instructions);
        ObjectNode format = body.putObject("response_format").put("type", "json_schema");
        format.putObject("json_schema").put("name", "task_output").put("strict", true).set("schema", schema);
        return body;
    }

    @Override
    public Map<String, Model> parseModels(byte[] body) throws Refused {
        Map<String, Model> models = new HashMap<>();
        for (JsonNode model : HostedProtocol.listed(json, body)) {
            models.put(model.get("id").stringValue(), Model.UNDESCRIBED);
        }
        return Map.copyOf(models);
    }

    @Override
    public String parseReply(byte[] body) throws Refused {
        JsonNode choices = HostedProtocol.object(json, body, MALFORMED).path("choices");
        if (!choices.isArray() || choices.size() != 1 || !choices.get(0).path("message").isObject()
                || !choices.get(0).path("finish_reason").isString()) {
            throw new Refused(MALFORMED);
        }
        JsonNode message = choices.get(0).get("message");
        if (message.path("refusal").isString() && !message.get("refusal").stringValue().isEmpty()) {
            throw new Refused("provider-refused");
        }
        JsonNode toolCalls = message.path("tool_calls");
        if (toolCalls.isArray() && !toolCalls.isEmpty()) {
            throw new Refused("tool-call-refused");
        }
        switch (choices.get(0).get("finish_reason").stringValue()) {
            case "stop" -> { }
            case "length" -> throw new Refused("output-truncated");
            case "content_filter" -> throw new Refused("provider-refused");
            default -> throw new Refused("unexpected-finish");
        }
        JsonNode content = message.path("content");
        if (!content.isString() || content.stringValue().isBlank()) {
            throw new Refused("empty-output");
        }
        return content.stringValue();
    }
}
