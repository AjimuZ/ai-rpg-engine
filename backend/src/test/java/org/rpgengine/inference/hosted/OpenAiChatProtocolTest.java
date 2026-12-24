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

/** Exact requests and strict parsing of the chat completions API; no provider has answered these shapes. */
class OpenAiChatProtocolTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<HostedProtocol.Message> HISTORY = List.of(new HostedProtocol.Message("user", "before"),
            new HostedProtocol.Message("assistant", "reply"));
    private final OpenAiChatProtocol protocol = new OpenAiChatProtocol(false);

    private static ObjectNode schema() {
        return (ObjectNode) JSON.readTree("{\"type\":\"object\"}");
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void theRequestNamesEverySettingForbidsStorageAndOffersNoTool() {
        assertThat(protocol.body(new EffectiveSettings("model-a", "medium"), HISTORY, "now", schema(), 900))
                .isEqualTo(JSON.readTree("""
                        {"model":"model-a","stream":false,"store":false,"max_completion_tokens":900,
                         "reasoning_effort":"medium","messages":[{"role":"user","content":"before"},
                         {"role":"assistant","content":"reply"},{"role":"user","content":"now"}],
                         "response_format":{"type":"json_schema","json_schema":{"name":"task_output","strict":true,
                         "schema":{"type":"object"}}}}"""));
    }

    @Test
    void theDefaultEffortSendsNoneAndTheGenericDialectKeepsToOlderFields() {
        assertThat(protocol.body(new EffectiveSettings("model-a", "default"), List.of(), "now", schema(), 900)
                .has("reasoning_effort")).isFalse();
        ObjectNode generic = new OpenAiChatProtocol(true).body(new EffectiveSettings("model-a", "default"), List.of(), "now",
                schema(), 900);
        assertThat(generic.path("max_tokens").intValue()).isEqualTo(900);
        assertThat(generic.has("max_completion_tokens")).isFalse();
        assertThat(generic.has("store")).isFalse();
        assertThat(generic.path("response_format").path("type").stringValue()).isEqualTo("json_schema");
    }

    @Test
    void aCompletedReplyGivesItsTextAndEveryOtherEndingAFixedCode() throws Exception {
        assertThat(protocol.parseReply(bytes(ScriptedGateway.completion("{\"a\":1}", "stop")))).isEqualTo("{\"a\":1}");
        assertThat(protocol.parseReply(bytes("{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"x\","
                + "\"refusal\":null,\"tool_calls\":[]}}]}"))).isEqualTo("x");
        Map<String, String> refused = Map.ofEntries(
                Map.entry("not json", "malformed-completion"),
                Map.entry("[]", "malformed-completion"),
                Map.entry("{\"choices\":[]}", "malformed-completion"),
                Map.entry("{\"choices\":[{\"finish_reason\":null,\"message\":{\"content\":\"x\"}}]}", "malformed-completion"),
                Map.entry("{\"choices\":[],\"choices\":[]}", "malformed-completion"),
                Map.entry(ScriptedGateway.completion("cut", "length"), "output-truncated"),
                Map.entry(ScriptedGateway.completion("x", "content_filter"), "provider-refused"),
                Map.entry(ScriptedGateway.completion("x", "function_call"), "unexpected-finish"),
                Map.entry(ScriptedGateway.completion("  ", "stop"), "empty-output"),
                Map.entry("{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":null,\"refusal\":\"no\"}}]}",
                        "provider-refused"),
                Map.entry("{\"choices\":[{\"finish_reason\":\"tool_calls\",\"message\":{\"content\":\"x\",\"tool_calls\":"
                        + "[{\"id\":\"1\"}]}}]}", "tool-call-refused"));
        refused.forEach((body, code) -> assertThatThrownBy(() -> protocol.parseReply(bytes(body))).as(body)
                .isInstanceOfSatisfying(HostedProtocol.Refused.class, failure -> assertThat(failure.code()).isEqualTo(code)));
    }

    @Test
    void theListGivesNamesAndNothingAboutThem() throws Exception {
        assertThat(protocol.parseModels(bytes("{\"object\":\"list\",\"data\":[{\"id\":\"b\"},{\"id\":\"a\",\"owned_by\":\"x\"}]}")))
                .isEqualTo(Map.of("a", HostedProtocol.Model.UNDESCRIBED, "b", HostedProtocol.Model.UNDESCRIBED));
        for (String malformed : List.of("[]", "{}", "{\"data\":{}}", "{\"data\":[{\"id\":7}]}", "{\"data\":[{\"id\":\" \"}]}")) {
            assertThatThrownBy(() -> protocol.parseModels(bytes(malformed))).as(malformed)
                    .isInstanceOfSatisfying(HostedProtocol.Refused.class,
                            failure -> assertThat(failure.code()).isEqualTo("catalog-malformed"));
        }
    }
}
