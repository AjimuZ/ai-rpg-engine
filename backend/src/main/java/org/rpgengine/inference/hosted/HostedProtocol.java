package org.rpgengine.inference.hosted;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.rpgengine.inference.EffectiveSettings;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * What differs between the hosted text APIs: their routes, the request of one task and the strict parsers of their
 * answers. Implementations are stateless. An answer that breaks the expected shape fails with a fixed code; the
 * provider's text never reaches a caller except as the reply of a completed task, which is still untrusted.
 */
interface HostedProtocol {
    /** Effort name that sends no effort at all, for a model that accepts none or should use its own default. */
    String MODEL_DEFAULT_EFFORT = "default";
    /** Most models accepted in one list. */
    int MAX_MODELS = 4096;

    /** One earlier message of a conversation. */
    record Message(String role, String content) {
        /** @return the UTF-8 size of the content */
        long bytes() {
            return content.getBytes(StandardCharsets.UTF_8).length;
        }
    }

    /**
     * What the provider's list says about one model.
     *
     * @param structured whether it accepts an output schema, or null when the list does not say
     * @param efforts efforts it accepts, lowest first and possibly none, or null when the list does not say
     */
    record Model(Boolean structured, List<String> efforts) {
        /** The list gives a name and nothing else. */
        static final Model UNDESCRIBED = new Model(null, null);

        /** Copy the efforts. */
        public Model {
            efforts = efforts == null ? null : List.copyOf(efforts);
        }
    }

    /** An answer that breaks the expected shape or that the engine refuses. */
    final class Refused extends Exception {
        private static final long serialVersionUID = 1L;
        private final String code;

        /** @param code fixed lowercase task error code */
        Refused(String code) {
            super(code);
            this.code = code;
        }

        /** @return the fixed code */
        String code() {
            return code;
        }
    }

    /** @return the backend's name, which is also the name of its gateway destination and of its protocol there */
    String backend();

    /** @return the name of the API, recorded as the version of every result */
    String version();

    /** @return the route that runs one task, as the gateway names it */
    String taskRoute();

    /** @return the route that lists the models, with its query */
    String modelsRoute();

    /** @return whether a server may lack the list and still work, so that a missing one is not a fault */
    boolean listOptional();

    /**
     * Build the request of one task with every setting explicit. No tool is ever offered.
     *
     * @param effective model and effort of this task
     * @param history earlier messages of the conversation
     * @param instructions this task's text
     * @param schema JSON Schema object that the reply must match
     * @param maxTokens output limit, which includes what the model thinks
     * @return the request body
     */
    ObjectNode body(EffectiveSettings effective, List<Message> history, String instructions, ObjectNode schema,
            int maxTokens);

    /**
     * @param body a list answer with status 200
     * @return the listed models by name
     * @throws Refused with {@code catalog-malformed} for any other shape
     */
    Map<String, Model> parseModels(byte[] body) throws Refused;

    /**
     * @param body a task answer with status 200
     * @return the reply text of a completed answer
     * @throws Refused with {@code malformed-completion} for any other shape, {@code provider-refused} when the model
     *         or the provider's filter declined, {@code tool-call-refused}, {@code output-truncated} when a limit cut
     *         the reply, {@code unexpected-finish} for any other ending and {@code empty-output}
     */
    String parseReply(byte[] body) throws Refused;

    /** @return the JSON object in {@code body}, or {@link Refused} with {@code code} */
    static JsonNode object(JsonMapper json, byte[] body, String code) throws Refused {
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (JacksonException malformed) {
            throw new Refused(code);
        }
        if (root == null || !root.isObject()) {
            throw new Refused(code);
        }
        return root;
    }

    /** @return the {@code data} array of a model list, or {@link Refused} with {@code catalog-malformed} */
    static JsonNode listed(JsonMapper json, byte[] body) throws Refused {
        JsonNode data = object(json, body, "catalog-malformed").path("data");
        if (!data.isArray() || data.size() > MAX_MODELS) {
            throw new Refused("catalog-malformed");
        }
        for (JsonNode model : data) {
            if (!model.path("id").isString() || model.path("id").stringValue().isBlank()) {
                throw new Refused("catalog-malformed");
            }
        }
        return data;
    }
}
