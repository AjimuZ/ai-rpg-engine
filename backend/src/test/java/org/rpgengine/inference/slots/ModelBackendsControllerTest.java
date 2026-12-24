package org.rpgengine.inference.slots;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.identity.LocalHttpAdmission;
import org.rpgengine.inference.HostedDestinations;
import org.rpgengine.inference.HostedDestinations.Destination;
import org.rpgengine.inference.HostedDestinations.Key;
import org.rpgengine.inference.HostedDestinations.Usage;
import org.rpgengine.inference.ImageGenerationPort;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.RuntimeStatus;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The body of the backends route over a scripted task port, scripted image backends and a scripted gateway status. */
class ModelBackendsControllerTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private final NarrationTaskPort port = mock(NarrationTaskPort.class);
    private final HostedDestinations gateway = mock(HostedDestinations.class);
    private final List<ImageGenerationPort> images = new ArrayList<>();

    @BeforeEach
    void installNothing() {
        when(port.statusOf(anyString())).thenReturn(Optional.empty());
        when(gateway.read()).thenReturn(Optional.of(List.of()));
    }

    private ModelBackendsController controller(boolean withGateway) {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerSingleton("port", port);
        images.forEach(one -> beans.registerSingleton(one.backend(), one));
        if (withGateway) {
            beans.registerSingleton("gateway", gateway);
        }
        return new ModelBackendsController(beans.getBeanProvider(NarrationTaskPort.class),
                beans.getBeanProvider(ImageGenerationPort.class), beans.getBeanProvider(HostedDestinations.class));
    }

    private JsonNode body(boolean withGateway) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE, UUID.randomUUID());
        ResponseEntity<?> answer = controller(withGateway).backends(request);
        assertThat(answer.getStatusCode().value()).isEqualTo(200);
        return json.readTree(json.writeValueAsString(answer.getBody()));
    }

    private static JsonNode backend(JsonNode body, String name) {
        for (JsonNode candidate : body.get("backends")) {
            if (candidate.get("backend").stringValue().equals(name)) {
                return candidate;
            }
        }
        throw new AssertionError("backend missing: " + name);
    }

    private void text(String backend, RuntimeStatus.State state, String code) {
        when(port.statusOf(backend)).thenReturn(Optional.of(new RuntimeStatus(backend, state, code, 0, 0)));
    }

    private void image(String backend) {
        ImageGenerationPort one = mock(ImageGenerationPort.class);
        when(one.backend()).thenReturn(backend);
        images.add(one);
    }

    @Test
    void aRequestWithoutTheOwnerIsRefusedAndReadsNothing() {
        assertThat(controller(true).backends(new MockHttpServletRequest()).getStatusCode().value()).isEqualTo(403);
        verifyNoInteractions(port, gateway);
    }

    @Test
    void everyBackendIsListedInTheOrderOfThePanelEvenWithNothingInstalled() {
        JsonNode body = body(false);
        assertThat(body.get("gateway").stringValue()).isEqualTo("not-configured");
        List<String> names = new ArrayList<>();
        body.get("backends").forEach(one -> names.add(one.get("backend").stringValue()));
        assertThat(names).containsExactly("codex", "claude", "local", "openai-compatible", "anthropic-api", "local-image",
                "a1111-http", "openai-images");
        assertThat(backend(body, "codex")).isEqualTo(json.readTree("""
                {"backend":"codex","state":"not-installed","code":null,"key":null,"budget":null}"""));
    }

    @Test
    void aHostedBackendShowsItsKeyAndItsCalls() {
        text("openai-compatible", RuntimeStatus.State.READY, null);
        text("anthropic-api", RuntimeStatus.State.UNAVAILABLE, "key-missing");
        image("openai-images");
        image("a1111-http");
        when(gateway.read()).thenReturn(Optional.of(List.of(
                new Destination("openai-compatible", "openai-compatible", Key.READY, new Usage(200, 3L), new Usage(2000, 41L)),
                new Destination("anthropic-api", "anthropic-api", Key.MISSING, new Usage(200, null), new Usage(2000, null)),
                new Destination("openai-images", "openai-images", Key.MISSING, new Usage(20, 0L), new Usage(200, 0L)),
                new Destination("a1111-http", "a1111-http", Key.NONE, null, null),
                new Destination("something-else", null, Key.READY, null, null))));
        JsonNode body = body(true);
        assertThat(body.get("gateway").stringValue()).isEqualTo("ready");
        assertThat(backend(body, "openai-compatible")).isEqualTo(json.readTree("""
                {"backend":"openai-compatible","state":"ready","code":null,"key":"ready",
                 "budget":{"daily":{"cap":200,"used":3},"monthly":{"cap":2000,"used":41}}}"""));
        assertThat(backend(body, "anthropic-api")).as("a count the gateway cannot read is not a zero").isEqualTo(json.readTree("""
                {"backend":"anthropic-api","state":"unavailable","code":"key-missing","key":"missing",
                 "budget":{"daily":{"cap":200,"used":null},"monthly":{"cap":2000,"used":null}}}"""));
        assertThat(backend(body, "openai-images").get("state").stringValue()).isEqualTo("unavailable");
        assertThat(backend(body, "openai-images").get("code").stringValue()).isEqualTo("key-missing");
        assertThat(backend(body, "a1111-http")).isEqualTo(json.readTree("""
                {"backend":"a1111-http","state":"installed","code":null,"key":"none","budget":null}"""));
        assertThat(body.toString()).doesNotContain("something-else");
        verify(gateway, times(1)).read();
        verify(port, never()).check(any(), any(), anyBoolean());
        images.forEach(one -> verify(one, never()).submit(any()));
    }

    @Test
    void aSilentOrWronglyConfiguredGatewayIsNamedAndNeverHidesTheWorker() {
        image("local-image");
        image("openai-images");
        when(gateway.read()).thenReturn(Optional.empty());
        JsonNode silent = body(true);
        assertThat(silent.get("gateway").stringValue()).isEqualTo("unreachable");
        assertThat(backend(silent, "openai-images").get("code").stringValue()).isEqualTo("gateway-unreachable");
        assertThat(backend(silent, "local-image").get("state").stringValue()).isEqualTo("installed");

        when(gateway.read()).thenReturn(Optional.of(List.of(
                new Destination("openai-images", "openai-compatible", Key.READY, null, null))));
        JsonNode wrong = backend(body(true), "openai-images");
        assertThat(wrong.get("code").stringValue()).isEqualTo("destination-protocol-mismatch");
        assertThat(wrong.get("key").isNull()).as("that destination is not this backend's").isTrue();
    }

    @Test
    void eachRuntimeStateHasOnePublicWord() {
        for (RuntimeStatus.State state : RuntimeStatus.State.values()) {
            text("local", state, state == RuntimeStatus.State.READY ? null : "some-reason");
            JsonNode local = backend(body(false), "local");
            assertThat(local.get("state").stringValue()).as(state.name()).isEqualTo(switch (state) {
                case READY -> "ready";
                case STARTING -> "starting";
                case DISABLED -> "not-installed";
                case UNAVAILABLE, STOPPING, STOPPED -> "unavailable";
            });
        }
    }
}
