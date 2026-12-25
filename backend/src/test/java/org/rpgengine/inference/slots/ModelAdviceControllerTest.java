package org.rpgengine.inference.slots;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.identity.LocalHttpAdmission;
import org.rpgengine.inference.ConfiguredSlotAssignments;
import org.rpgengine.inference.ImageGenerationPort;
import org.rpgengine.inference.ImageServerFacts;
import org.rpgengine.inference.ModelOffer;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.SelectedRuntime;
import org.rpgengine.inference.SlotAssignment;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The body of the advice route over a launcher fixture, a scripted task port and a scripted image server. */
class ModelAdviceControllerTest {
    private static final String G12 = "gemma-4-12b-it-qat-q4_0";
    private static final String NOOBAI = "noobai-xl-1.1";
    private static final String ANIMA = "anima-aesthetic-v1.1";
    private final JsonMapper json = JsonMapper.builder().build();
    private final MockEnvironment environment = new MockEnvironment();
    private final NarrationTaskPort port = mock(NarrationTaskPort.class);
    private final List<ImageGenerationPort> pictures = new ArrayList<>();
    private Optional<Set<String>> checkpoints = Optional.empty();

    @BeforeEach
    void answerNothing() {
        when(port.listsModel(anyString(), anyString())).thenReturn(Optional.empty());
        when(port.availableModels(anyString())).thenReturn(Optional.empty());
    }

    /** @param servers image backends whose server answers {@link #checkpoints} */
    private ModelAdviceController controller(String... servers) {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerSingleton("port", port);
        pictures.forEach(one -> beans.registerSingleton("pictures of " + one.backend(), one));
        for (String server : servers) {
            beans.registerSingleton(server, new ImageServerFacts() {
                @Override
                public String backend() {
                    return server;
                }

                @Override
                public OptionalLong freeGpuBytes() {
                    return OptionalLong.empty();
                }

                @Override
                public Optional<Set<String>> checkpoints() {
                    return checkpoints;
                }
            });
        }
        return new ModelAdviceController(environment, beans.getBeanProvider(NarrationTaskPort.class),
                beans.getBeanProvider(ImageServerFacts.class), beans.getBeanProvider(ImageGenerationPort.class),
                new ConfiguredSlotAssignments(environment), new SelectedRuntime(environment));
    }

    private void profile(String fixture) throws IOException {
        try (InputStream in = getClass().getClassLoader()
                .getResourceAsStream("inference/hardware-profiles/" + fixture + ".json")) {
            environment.setProperty(ModelAdviceController.PROFILE,
                    new String(in.readAllBytes(), StandardCharsets.UTF_8).replaceAll("[\\r\\n]", ""));
        }
    }

    private String body(ModelAdviceController controller) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE, UUID.randomUUID());
        ResponseEntity<?> answer = controller.advice(request);
        assertThat(answer.getStatusCode().value()).isEqualTo(200);
        return json.writeValueAsString(answer.getBody());
    }

    private JsonNode advice(String... servers) {
        return json.readTree(body(controller(servers)));
    }

    private static JsonNode model(JsonNode advice, String kind, String id) {
        for (JsonNode candidate : advice.get(kind)) {
            if (candidate.get("id").stringValue().equals(id)) {
                return candidate;
            }
        }
        throw new AssertionError("model missing: " + id);
    }

    @Test
    void aRequestWithoutTheOwnerIsRefusedAndAsksNoBackend() throws IOException {
        profile("reference-host");
        ModelAdviceController controller = controller();
        assertThat(controller.advice(new MockHttpServletRequest()).getStatusCode().value()).isEqualTo(403);
        verifyNoInteractions(port);
    }

    @Test
    void aProfileGivesTheAssessmentOfEveryModelWithTheNameToAssign() throws IOException {
        profile("reference-host");
        JsonNode advice = advice();
        assertThat(advice.get("profile")).isEqualTo(json.readTree("""
                {"state":"ready","generatedAt":"2026-10-28T12:00:00Z","gpu":"NVIDIA GeForce RTX 4070","gpuTotalMiB":12282,
                 "gpuFreeMiB":11012,"containerMemoryMiB":7823}"""));
        assertThat(advice.get("catalog").get("revision").intValue()).isPositive();
        assertThat(advice.get("hostNotes")).isEqualTo(json.readTree("[\"container-gpu-unverified\",\"single-memory-module\"]"));
        assertThat(advice.get("text")).hasSize(5);
        assertThat(advice.get("image")).hasSize(6);
        assertThat(model(advice, "text", G12)).isEqualTo(json.readTree("""
                {"id":"gemma-4-12b-it-qat-q4_0","name":%s,"backend":"local","model":"gemma-4-12b-it-qat-q4_0","fit":"gpu",
                 "requiredMiB":8413,"context":32768,"recommended":true,"installed":null,"license":"apache-2.0",
                 "notes":["container-gpu-unverified","estimate-only","italian-unconfirmed"]}"""
                .formatted(model(advice, "text", G12).get("name"))));
        assertThat(model(advice, "text", "qwen3.5-9b-q4_k_m").get("model").stringValue())
                .as("the server names a model by its file").isEqualTo("Qwen3.5-9B-Q4_K_M");
        JsonNode picture = model(advice, "image", ANIMA);
        assertThat(picture.get("backend").stringValue()).isEqualTo("local-image");
        assertThat(picture.get("model").stringValue()).isEqualTo(ANIMA);
        assertThat(picture.get("requiredMiB").intValue()).isEqualTo(7928);
        assertThat(picture.get("context").isNull()).isTrue();
        assertThat(picture.get("recommended").booleanValue()).isTrue();
        assertThat(picture.get("notes").get(0).stringValue()).as("the style leads").isEqualTo("style-anime");
        assertThat(model(advice, "image", "realvisxl-v5.0").get("notes").get(0).stringValue())
                .isEqualTo("style-photorealistic");
    }

    @Test
    void withoutAUsableProfileOnlyTheOffersRemain() {
        when(port.availableModels("codex")).thenReturn(Optional.of(List.of(new ModelOffer("m", List.of("low"), "low"))));
        for (String[] each : new String[][] {{"", "missing"}, {"{\"private\":\"words\"}", "invalid"}}) {
            environment.setProperty(ModelAdviceController.PROFILE, each[0]);
            String body = body(controller("local-image"));
            assertThat(body).doesNotContain("private").doesNotContain("words");
            JsonNode advice = json.readTree(body);
            assertThat(advice.get("profile")).isEqualTo(json.readTree("""
                    {"state":"%s","generatedAt":null,"gpu":null,"gpuTotalMiB":null,"gpuFreeMiB":null,
                     "containerMemoryMiB":null}""".formatted(each[1])));
            for (String empty : List.of("hostNotes", "text", "image", "presets")) {
                assertThat(advice.get(empty)).as(empty).isEmpty();
            }
            assertThat(advice.get("offers")).hasSize(1);
        }
    }

    @Test
    void theBodyHoldsNoOtherPartOfTheProfile() throws IOException {
        profile("reference-host");
        assertThat(body(controller())).doesNotContain("617.42").doesNotContain("i5-14600KF").doesNotContain("Docker Desktop")
                .doesNotContain("llama.cpp");
    }

    @Test
    void installedIsWhatTheLocalServersListNowAndUnknownWithoutThem() throws IOException {
        profile("reference-host");
        when(port.listsModel("local", G12)).thenReturn(Optional.of(true));
        when(port.listsModel("local", "Qwen3.5-9B-Q4_K_M")).thenReturn(Optional.of(false));
        checkpoints = Optional.of(Set.of("NoobAI-XL-v1.1.safetensors"));
        JsonNode advice = advice("another-server", "local-image");
        assertThat(model(advice, "text", G12).get("installed").booleanValue()).isTrue();
        assertThat(model(advice, "text", "qwen3.5-9b-q4_k_m").get("installed").booleanValue()).isFalse();
        assertThat(model(advice, "image", NOOBAI).get("installed").booleanValue()).isTrue();
        assertThat(model(advice, "image", "sdxl-base-1.0").get("installed").booleanValue()).isFalse();
        checkpoints = Optional.of(Set.of("anima-aesthetic-v1.1.safetensors", "qwen_image_vae.safetensors"));
        assertThat(model(advice("local-image"), "image", ANIMA).get("installed").booleanValue())
                .as("a load would fail without the text encoder").isFalse();
        checkpoints = Optional.of(Set.of("anima-aesthetic-v1.1.safetensors", "qwen_image_vae.safetensors",
                "qwen_3_06b_base.safetensors"));
        assertThat(model(advice("local-image"), "image", ANIMA).get("installed").booleanValue()).isTrue();

        assertThat(model(advice("another-server"), "image", NOOBAI).get("installed").isNull())
                .as("another backend's server says nothing about the worker").isTrue();
        checkpoints = Optional.empty();
        assertThat(model(advice("local-image"), "image", NOOBAI).get("installed").isNull()).isTrue();
    }

    @Test
    void presetsAreWhatTheOwnerWouldSaveAndTakeTheRuntimeModelsFromTheStartupSlots() throws IOException {
        profile("reference-host");
        environment.setProperty("engine.inference.slots.deliberate.model", "model-d");
        environment.setProperty("engine.inference.slots.deliberate.effort", "medium");
        environment.setProperty("engine.inference.slots.light.model", "model-l");
        environment.setProperty("engine.inference.slots.light.effort", "low");
        environment.setProperty("engine.inference.slots.light.backend", "local");
        JsonNode presets = advice().get("presets");
        assertThat(presets.get(1)).isEqualTo(json.readTree("""
                {"name":"hybrid","available":true,"slots":[
                 {"slot":"text.light","backend":"local","model":"gemma-4-12b-it-qat-q4_0","effort":"none"},
                 {"slot":"text.standard","backend":"local","model":"gemma-4-12b-it-qat-q4_0","effort":"none"},
                 {"slot":"text.deliberate","backend":"codex","model":"model-d","effort":"medium"},
                 {"slot":"image","backend":"local-image","model":"anima-aesthetic-v1.1","effort":null}]}"""));
        assertThat(presets.get(0).get("name").stringValue()).isEqualTo("local-only");
        JsonNode cloud = presets.get(2);
        assertThat(cloud.get("name").stringValue()).isEqualTo("cloud-first");
        assertThat(cloud.get("slots").get(0)).as("a startup slot on another backend names no model of the runtime")
                .isEqualTo(json.readTree("{\"slot\":\"text.light\",\"backend\":\"codex\",\"model\":null,\"effort\":null}"));

        profile("no-gpu");
        assertThat(advice().get("presets").get(2).get("slots")).as("no local picture, so the slot is left out").hasSize(3);
    }

    @Test
    void presetsNameTheSelectedRuntime() throws IOException {
        profile("reference-host");
        environment.setProperty(SelectedRuntime.PROPERTY, "claude");
        assertThat(advice().get("presets").get(2).get("slots").get(2)).as("the owner still chooses its model")
                .isEqualTo(json.readTree("{\"slot\":\"text.deliberate\",\"backend\":\"claude\",\"model\":null,\"effort\":null}"));
    }

    @Test
    void offersComeFromEveryBackendThatAnswersInTheOrderOfThePanel() {
        when(port.availableModels("anthropic-api")).thenReturn(Optional.of(List.of(new ModelOffer("b", List.of("high"), null))));
        when(port.availableModels("openai-compatible")).thenReturn(Optional.of(List.of(new ModelOffer("a", List.of(), null))));
        when(port.availableModels("local")).thenReturn(Optional.of(List.of()));
        assertThat(advice().get("offers")).isEqualTo(json.readTree("""
                [{"backend":"local","models":[]},
                 {"backend":"openai-compatible","models":[{"model":"a","efforts":[],"defaultEffort":null}]},
                 {"backend":"anthropic-api","models":[{"model":"b","efforts":["high"],"defaultEffort":null}]}]"""));
        assertThat(SlotBackends.TEXT_IN_ORDER).containsExactlyInAnyOrderElementsOf(SlotAssignment.TEXT_BACKENDS);
        verify(port, never()).check(any(), any(), anyBoolean());
    }

    @Test
    void imageBackendsOfferTheirNamesWithoutEffortsAfterTheTextBackends() {
        when(port.availableModels("local")).thenReturn(Optional.of(List.of()));
        offering("openai-images", Optional.of(List.of("image-a", "image-b")));
        offering("a1111-http", Optional.empty());
        offering("local-image", Optional.of(List.of("one.safetensors")));
        JsonNode offers = advice().get("offers");
        assertThat(offers).hasSize(3);
        assertThat(offers.get(1)).isEqualTo(json.readTree("""
                {"backend":"local-image","models":[{"model":"one.safetensors","efforts":[],"defaultEffort":null}]}"""));
        assertThat(offers.get(2).get("backend").stringValue()).isEqualTo("openai-images");
        assertThat(offers.get(2).get("models")).hasSize(2);
        pictures.forEach(one -> {
            verify(one, never()).submit(any());
            verify(one, never()).check(any());
        });
    }

    private void offering(String backend, Optional<List<String>> models) {
        ImageGenerationPort one = mock(ImageGenerationPort.class);
        when(one.backend()).thenReturn(backend);
        when(one.models()).thenReturn(models);
        pictures.add(one);
    }
}
