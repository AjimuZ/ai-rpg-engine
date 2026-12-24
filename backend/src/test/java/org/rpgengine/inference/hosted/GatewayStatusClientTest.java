package org.rpgengine.inference.hosted;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.inference.HostedDestinations.Destination;
import org.rpgengine.inference.HostedDestinations.Key;
import org.rpgengine.inference.HostedDestinations.Usage;
import org.springframework.mock.env.MockEnvironment;

/** The gateway's status document as neutral facts; any other shape is no answer. */
class GatewayStatusClientTest {
    private ScriptedGateway gateway;
    private GatewayStatusClient client;

    @BeforeEach
    void setUp() throws Exception {
        gateway = new ScriptedGateway();
        client = new GatewayStatusClient(HostedSettings.from(new MockEnvironment()
                .withProperty(HostedSettings.GATEWAY_URL, gateway.url())));
    }

    @AfterEach
    void tearDown() {
        client.close();
        gateway.close();
    }

    @Test
    void everyDestinationIsReportedWithItsKeyStateAndBudget() {
        gateway.configures(ScriptedGateway.destination("openai-compatible", "openai-compatible", "ready"),
                "{\"id\":\"a1111-http\",\"protocol\":\"a1111-http\",\"key\":\"none\",\"budget\":null}",
                "{\"id\":\"plain\",\"protocol\":null,\"key\":\"missing\",\"budget\":{\"daily\":{\"cap\":1,\"used\":null},"
                        + "\"monthly\":{\"cap\":2,\"used\":null}}}");
        assertThat(client.read()).hasValue(List.of(
                new Destination("openai-compatible", "openai-compatible", Key.READY, new Usage(200, 3L), new Usage(2000, 41L)),
                new Destination("a1111-http", "a1111-http", Key.NONE, null, null),
                new Destination("plain", null, Key.MISSING, new Usage(1, null), new Usage(2, null))));
        gateway.configures();
        assertThat(client.read()).as("a gateway without destinations answers all the same").hasValue(List.of());
    }

    @Test
    void anyOtherShapeIsNoAnswer() {
        String valid = ScriptedGateway.destination("openai-images", "openai-images", "ready");
        for (String broken : List.of(valid.replace("openai-images\",\"key", "openai images\",\"key"),
                valid.replace("\"ready\"", "\"lost\""), valid.replace("\"ready\"", "7"), valid.replace("200", "\"200\""),
                valid.replace("\"used\":3", "\"used\":-3"), valid.replace(",\"monthly\":{\"cap\":2000,\"used\":41}", ""), "7")) {
            gateway.configures(broken);
            assertThat(client.read()).as(broken).isEmpty();
        }
        for (String document : List.of("", "not json", "[]", "{}", "{\"schema\":\"rpg-engine.gateway-status/2\",\"destinations\":[]}",
                "{\"schema\":\"rpg-engine.gateway-status/1\"}", "x".repeat(256 * 1024 + 1))) {
            gateway.reports(document);
            assertThat(client.read()).isEmpty();
        }
        gateway.close();
        assertThat(client.read()).as("nobody listens").isEmpty();
    }

    @Test
    void anInterruptedReadKeepsTheInterruptOfItsThread() {
        Thread.currentThread().interrupt();
        assertThat(client.read()).isEmpty();
        assertThat(Thread.interrupted()).isTrue();
    }
}
