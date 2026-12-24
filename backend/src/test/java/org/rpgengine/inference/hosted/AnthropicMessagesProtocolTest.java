package org.rpgengine.inference.hosted;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.rpgengine.inference.EffectiveSettings;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Exact requests and strict parsing of the Messages API; no provider has answered these shapes. */
class AnthropicMessagesProtocolTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String RECURSIVE = "{\"$ref\":\"#/$defs/node\",\"$defs\":{\"node\":{\"type\":\"object\",\"properties\":"
            + "{\"next\":{\"$ref\":\"#/$defs/node\"}}}}}";
    private final AnthropicMessagesProtocol protocol = new AnthropicMessagesProtocol();

    private static ObjectNode object(String text) {
        return (ObjectNode) JSON.readTree(text);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] reply(String stopReason, String... texts) {
        var blocks = JSON.createArrayNode();
        blocks.addObject().put("type", "thinking").put("thinking", "private thought");
        for (String text : texts) {
            blocks.addObject().put("type", "text").put("text", text);
        }
        return JSON.writeValueAsBytes(Map.of("stop_reason", stopReason, "content", blocks));
    }

    @Test
    void theRequestCarriesTheSchemaAndEffortAndNeverConfiguresThinkingOrSampling() {
        assertThat(protocol.body(new EffectiveSettings("model-a", "high"), List.of(new HostedProtocol.Message("user", "before"),
                new HostedProtocol.Message("assistant", "reply")), "now", object("{\"type\":\"object\"}"), 900))
                .isEqualTo(JSON.readTree("""
                        {"model":"model-a","max_tokens":900,"messages":[{"role":"user","content":"before"},
                         {"role":"assistant","content":"reply"},{"role":"user","content":"now"}],
                         "output_config":{"effort":"high","format":{"type":"json_schema","schema":{"type":"object"}}}}"""));
        assertThat(protocol.body(new EffectiveSettings("model-a", "default"), List.of(), "now",
                object("{\"type\":\"object\"}"), 900).path("output_config").has("effort")).isFalse();
    }

    @Test
    void aSchemaThatRefersToItselfIsWrittenIntoTheInstructions() {
        ObjectNode body = protocol.body(new EffectiveSettings("model-a", "default"), List.of(), "plan", object(RECURSIVE), 900);
        assertThat(body.has("output_config")).as("neither effort nor format is left to send").isFalse();
        String sent = body.path("messages").get(0).path("content").stringValue();
        assertThat(sent).startsWith("plan" + AnthropicMessagesProtocol.SCHEMA_IN_WORDS);
        assertThat(JSON.readTree(sent.substring(("plan" + AnthropicMessagesProtocol.SCHEMA_IN_WORDS).length())))
                .isEqualTo(object(RECURSIVE));
    }

    @Test
    void aCompletedReplyJoinsItsTextWithoutTheThoughtsOrACodeFence() throws Exception {
        assertThat(protocol.parseReply(reply("end_turn", "{\"a\":", "1}"))).isEqualTo("{\"a\":1}");
        assertThat(protocol.parseReply(reply("end_turn", "```json\n{\"a\":1}\n```"))).isEqualTo("{\"a\":1}");
        assertThat(protocol.parseReply(reply("end_turn", "```\n{\"a\":1}\n```\n"))).isEqualTo("{\"a\":1}");
        for (String kept : List.of("```", "``` ```", "text ```json\n{}\n```", "```json\n{}")) {
            assertThat(protocol.parseReply(reply("end_turn", kept))).as(kept).isEqualTo(kept);
        }
    }

    @Test
    void everyOtherEndingIsAFixedCode() {
        Map<String, String> endings = Map.of("max_tokens", "output-truncated", "model_context_window_exceeded",
                "output-truncated", "refusal", "provider-refused", "tool_use", "tool-call-refused", "pause_turn",
                "unexpected-finish", "schema_enforcement_failed", "unexpected-finish", "something_new", "unexpected-finish");
        endings.forEach((ending, code) -> refused(reply(ending, "private text"), code));
        refused(reply("end_turn"), "empty-output");
        refused(reply("end_turn", " "), "empty-output");
        for (String malformed : List.of("not json", "[]", "{\"content\":[]}", "{\"stop_reason\":\"end_turn\"}",
                "{\"stop_reason\":\"end_turn\",\"content\":[{\"type\":\"text\"}]}")) {
            refused(bytes(malformed), "malformed-completion");
        }
    }

    private void refused(byte[] body, String code) {
        assertThatThrownBy(() -> protocol.parseReply(body)).as(code).isInstanceOfSatisfying(HostedProtocol.Refused.class,
                failure -> assertThat(failure.code()).isEqualTo(code)).hasMessageNotContaining("private");
    }
}
