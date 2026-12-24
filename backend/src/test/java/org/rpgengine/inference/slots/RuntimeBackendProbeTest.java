package org.rpgengine.inference.slots;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.rpgengine.inference.BackendCheck;
import org.rpgengine.inference.EffectiveSettings;
import org.rpgengine.inference.ImageGenerationPort;
import org.rpgengine.inference.ImageHandle;
import org.rpgengine.inference.ImageRequest;
import org.rpgengine.inference.ModelAllowlist;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.RuntimeStatus;
import org.rpgengine.inference.TaskHandle;
import org.rpgengine.inference.TaskRequest;
import org.rpgengine.inference.UnavailableTaskPort;
import org.rpgengine.inference.catalog.ModelCatalog;

/** The probe answers from the task port's status and the owner's allowlist, and sends nothing. */
class RuntimeBackendProbeTest {
    private static final EffectiveSettings PAIR = new EffectiveSettings("model-a", "low");

    private static Supplier<NarrationTaskPort> port(RuntimeStatus status) {
        NarrationTaskPort port = new NarrationTaskPort() {
            @Override
            public TaskHandle submit(TaskRequest request) {
                throw new AssertionError("a probe never submits a task");
            }

            @Override
            public void retireSession(UUID sessionId) {
                throw new AssertionError("a probe never touches a session");
            }

            @Override
            public RuntimeStatus status() {
                return status;
            }
        };
        return () -> port;
    }

    private static RuntimeStatus status(RuntimeStatus.State state, String reason) {
        return new RuntimeStatus("codex", state, reason, 0, 0);
    }

    @Test
    void aReadyRuntimeWithNoAllowlistIsReady() {
        var probe = new RuntimeBackendProbe(port(status(RuntimeStatus.State.READY, null)), ModelAllowlist.empty());
        assertThat(probe.probe("codex", PAIR)).isEqualTo(BackendProbe.Outcome.ready());
    }

    @Test
    void aReadyRuntimeFailsAPairTheAllowlistDoesNotApprove() {
        var allowlist = ModelAllowlist.of(Map.of("codex", List.of(new EffectiveSettings("other", "low"))));
        var probe = new RuntimeBackendProbe(port(status(RuntimeStatus.State.READY, null)), allowlist);
        assertThat(probe.probe("codex", PAIR)).isEqualTo(BackendProbe.Outcome.failed("model-not-approved"));
        var approved = ModelAllowlist.of(Map.of("codex", List.of(PAIR)));
        assertThat(new RuntimeBackendProbe(port(status(RuntimeStatus.State.READY, null)), approved)
                .probe("codex", PAIR)).isEqualTo(BackendProbe.Outcome.ready());
    }

    @Test
    void anUnavailableRuntimeIsUnreachableWithItsFixedReason() {
        var probe = new RuntimeBackendProbe(port(status(RuntimeStatus.State.UNAVAILABLE, "not-signed-in")),
                ModelAllowlist.empty());
        assertThat(probe.probe("codex", PAIR)).isEqualTo(BackendProbe.Outcome.unreachable("not-signed-in"));
        var odd = new RuntimeBackendProbe(port(status(RuntimeStatus.State.UNAVAILABLE, "Not Signed In!")),
                ModelAllowlist.empty());
        assertThat(odd.probe("codex", PAIR)).isEqualTo(BackendProbe.Outcome.unreachable("runtime-unavailable"));
        var starting = new RuntimeBackendProbe(port(status(RuntimeStatus.State.STARTING, null)), ModelAllowlist.empty());
        assertThat(starting.probe("codex", PAIR)).isEqualTo(BackendProbe.Outcome.unreachable("runtime-starting"));
        var stopped = new RuntimeBackendProbe(port(status(RuntimeStatus.State.STOPPED, null)), ModelAllowlist.empty());
        assertThat(stopped.probe("codex", PAIR)).isEqualTo(BackendProbe.Outcome.unreachable("runtime-stopped"));
    }

    @Test
    void underRoutingEachBackendAnswersFromItsOwnAdapter() {
        NarrationTaskPort routed = new NarrationTaskPort() {
            @Override
            public TaskHandle submit(TaskRequest request) {
                throw new AssertionError("a probe never submits a task");
            }

            @Override
            public void retireSession(UUID sessionId) {
                throw new AssertionError("a probe never touches a session");
            }

            @Override
            public RuntimeStatus status() {
                return new RuntimeStatus("routed", RuntimeStatus.State.READY, null, 0, 0);
            }

            @Override
            public Optional<RuntimeStatus> statusOf(String backend) {
                return backend.equals("local")
                        ? Optional.of(new RuntimeStatus("local", RuntimeStatus.State.UNAVAILABLE, "model-server-starting", 0, 0))
                        : Optional.empty();
            }
        };
        var probe = new RuntimeBackendProbe(() -> routed, ModelAllowlist.empty());
        assertThat(probe.probe("local", PAIR)).isEqualTo(BackendProbe.Outcome.unreachable("model-server-starting"));
        assertThat(probe.probe("codex", PAIR)).isEqualTo(BackendProbe.Outcome.unreachable("adapter-not-installed"));
    }

    @Test
    void aReadyBackendThatDoesNotListTheModelFailsWithAVisibleCode() {
        NarrationTaskPort listing = new NarrationTaskPort() {
            @Override
            public TaskHandle submit(TaskRequest request) {
                throw new AssertionError("a probe never submits a task");
            }

            @Override
            public void retireSession(UUID sessionId) {
                throw new AssertionError("a probe never touches a session");
            }

            @Override
            public RuntimeStatus status() {
                return new RuntimeStatus("local", RuntimeStatus.State.READY, null, 0, 0);
            }

            @Override
            public Optional<Boolean> listsModel(String backend, String model) {
                return Optional.of(model.equals("Qwen3.5-9B-Q4_K_M"));
            }
        };
        var probe = new RuntimeBackendProbe(() -> listing, ModelAllowlist.empty());
        // A catalog ID that is not the router's file stem is refused, not reported ready.
        assertThat(probe.probe("local", new EffectiveSettings("qwen3.5-9b", "none")))
                .isEqualTo(BackendProbe.Outcome.failed("model-not-listed"));
        assertThat(probe.probe("local", new EffectiveSettings("Qwen3.5-9B-Q4_K_M", "none")))
                .isEqualTo(BackendProbe.Outcome.ready());
        // The allowlist is checked first, so its verdict is not hidden behind the listing.
        var narrowed = new RuntimeBackendProbe(() -> listing,
                ModelAllowlist.of(Map.of("local", List.of(new EffectiveSettings("other", "none")))));
        assertThat(narrowed.probe("local", new EffectiveSettings("Qwen3.5-9B-Q4_K_M", "none")))
                .isEqualTo(BackendProbe.Outcome.failed("model-not-approved"));
    }

    /** A backend with a check of its own, down in its last known status; it records what it was asked. */
    private static NarrationTaskPort checking(List<String> asked, BackendCheck answer) {
        return new NarrationTaskPort() {
            @Override
            public TaskHandle submit(TaskRequest request) {
                throw new AssertionError("a probe never submits a task");
            }

            @Override
            public void retireSession(UUID sessionId) {
                throw new AssertionError("a probe never touches a session");
            }

            @Override
            public RuntimeStatus status() {
                return new RuntimeStatus("openai-compatible", RuntimeStatus.State.UNAVAILABLE, "key-missing", 0, 0);
            }

            @Override
            public Optional<BackendCheck> check(String backend, EffectiveSettings settings, boolean live) {
                asked.add(backend + ":" + settings.model() + ":" + live);
                return Optional.of(answer);
            }
        };
    }

    @Test
    void aBackendWithItsOwnCheckGivesTheVerdictAndOnlyALiveProbeAsksForARequest() {
        List<String> asked = new ArrayList<>();
        var probe = new RuntimeBackendProbe(() -> checking(asked, BackendCheck.ready()), ModelAllowlist.empty());
        // The fresh answer wins over the status the adapter remembers.
        assertThat(probe.probe("openai-compatible", PAIR)).isEqualTo(BackendProbe.Outcome.ready());
        assertThat(probe.probeLive("openai-compatible", PAIR)).isEqualTo(BackendProbe.Outcome.ready());
        assertThat(asked).containsExactly("openai-compatible:model-a:false", "openai-compatible:model-a:true");
        assertThat(new RuntimeBackendProbe(() -> checking(asked, BackendCheck.failed("model-not-listed")),
                ModelAllowlist.empty()).probe("openai-compatible", PAIR))
                .isEqualTo(BackendProbe.Outcome.failed("model-not-listed"));
        assertThat(new RuntimeBackendProbe(() -> checking(asked, BackendCheck.unreachable("gateway-unreachable")),
                ModelAllowlist.empty()).probeLive("openai-compatible", PAIR))
                .isEqualTo(BackendProbe.Outcome.unreachable("gateway-unreachable"));
    }

    @Test
    void aPairTheOwnerDidNotApproveIsNeverSentNotEvenAsATest() {
        List<String> asked = new ArrayList<>();
        var probe = new RuntimeBackendProbe(() -> checking(asked, BackendCheck.ready()),
                ModelAllowlist.of(Map.of("openai-compatible", List.of(new EffectiveSettings("other", "low")))));
        assertThat(probe.probeLive("openai-compatible", PAIR)).isEqualTo(BackendProbe.Outcome.unreachable("key-missing"));
        assertThat(probe.probe("openai-compatible", PAIR)).isEqualTo(BackendProbe.Outcome.unreachable("key-missing"));
        assertThat(asked).isEmpty();
    }

    @Test
    void aLiveProbeOfABackendWithoutATestAnswersAsTheFreeOne() {
        var ready = new RuntimeBackendProbe(port(status(RuntimeStatus.State.READY, null)), ModelAllowlist.empty());
        assertThat(ready.probeLive("codex", PAIR)).isEqualTo(BackendProbe.Outcome.ready());
        assertThat(ready.probeLive("local", PAIR)).isEqualTo(BackendProbe.Outcome.unreachable("adapter-not-installed"));
        List<String> asked = new ArrayList<>();
        var image = new RuntimeBackendProbe(UnavailableTaskPort::new, ModelAllowlist.empty(),
                () -> List.of(images(asked, model -> Optional.of(BackendCheck.ready()))), ModelCatalog.bundled());
        assertThat(image.probeLive("local-image", new EffectiveSettings("any", "none")))
                .isEqualTo(BackendProbe.Outcome.ready());
        assertThat(asked).containsExactly("any");
    }

    /** An image backend with the given answers; it records what it was asked and refuses to generate. */
    private static ImageGenerationPort images(List<String> asked, Function<String, Optional<BackendCheck>> answers) {
        return new ImageGenerationPort() {
            @Override
            public String backend() {
                return "local-image";
            }

            @Override
            public ImageHandle submit(ImageRequest request) {
                throw new AssertionError("a probe never generates");
            }

            @Override
            public Optional<BackendCheck> check(String model) {
                asked.add(model);
                return answers.apply(model);
            }
        };
    }

    private static BackendProbe.Outcome probeImage(List<String> asked, String model,
            Function<String, Optional<BackendCheck>> answers) {
        return new RuntimeBackendProbe(UnavailableTaskPort::new, ModelAllowlist.empty(),
                () -> List.of(images(asked, answers)), ModelCatalog.bundled())
                .probe("local-image", new EffectiveSettings(model, "none"));
    }

    @Test
    void anImageBackendAnswersForItsOwnFilesAndForTheCatalogIdThatNamesOne() {
        Function<String, Optional<BackendCheck>> worker = model -> Optional.of(model.equals("NoobAI-XL-v1.1.safetensors")
                ? BackendCheck.ready() : BackendCheck.failed("model-not-listed"));
        List<String> asked = new ArrayList<>();
        assertThat(probeImage(asked, "NoobAI-XL-v1.1.safetensors", worker)).isEqualTo(BackendProbe.Outcome.ready());
        assertThat(asked).containsExactly("NoobAI-XL-v1.1.safetensors");

        asked.clear();
        assertThat(probeImage(asked, "noobai-xl-1.1", worker)).isEqualTo(BackendProbe.Outcome.ready());
        assertThat(asked).containsExactly("noobai-xl-1.1", "NoobAI-XL-v1.1.safetensors");

        // A catalog checkpoint that is not installed, a text model's ID and an unknown name.
        for (String missing : List.of("sdxl-base-1.0", "gemma-4-12b-it-qat-q4_0", "ownerMix_v2.safetensors")) {
            assertThat(probeImage(new ArrayList<>(), missing, worker)).as(missing)
                    .isEqualTo(BackendProbe.Outcome.failed("model-not-listed"));
        }
    }

    @Test
    void aCheckpointWithSeparatePartsIsReadyOnlyWithAllOfThem() {
        List<String> parts = List.of("anima-aesthetic-v1.1.safetensors", "qwen_3_06b_base.safetensors",
                "qwen_image_vae.safetensors");
        for (int installed = 0; installed <= parts.size(); installed++) {
            List<String> listed = parts.subList(0, installed);
            List<String> asked = new ArrayList<>();
            assertThat(probeImage(asked, "anima-aesthetic-v1.1", model -> Optional.of(listed.contains(model)
                    ? BackendCheck.ready() : BackendCheck.failed("model-not-listed")))).as("%d of 3", installed)
                    .isEqualTo(installed == parts.size() ? BackendProbe.Outcome.ready()
                            : BackendProbe.Outcome.failed("model-not-listed"));
            assertThat(asked).as("the first missing part ends the questions").hasSize(1 + Math.min(installed + 1, parts.size()));
        }
    }

    @Test
    void aSilentImageBackendIsUnreachableAndOneThatCannotTellIsReady() {
        List<String> asked = new ArrayList<>();
        assertThat(probeImage(asked, "noobai-xl-1.1", model -> Optional.of(BackendCheck.unreachable("runtime-unreachable"))))
                .isEqualTo(BackendProbe.Outcome.unreachable("runtime-unreachable"));
        assertThat(asked).as("no second question to a server that did not answer").containsExactly("noobai-xl-1.1");
        assertThat(probeImage(new ArrayList<>(), "any", model -> Optional.empty())).isEqualTo(BackendProbe.Outcome.ready());
    }

    @Test
    void aBackendWithoutAnAdapterIsUnreachable() {
        var probe = new RuntimeBackendProbe(port(status(RuntimeStatus.State.READY, null)), ModelAllowlist.empty());
        assertThat(probe.probe("local", PAIR)).isEqualTo(BackendProbe.Outcome.unreachable("adapter-not-installed"));
        assertThat(probe.probe("local-image", new EffectiveSettings("m", "none")))
                .isEqualTo(BackendProbe.Outcome.unreachable("adapter-not-installed"));
        var none = new RuntimeBackendProbe(UnavailableTaskPort::new, ModelAllowlist.empty());
        assertThat(none.probe("codex", PAIR)).isEqualTo(BackendProbe.Outcome.unreachable("adapter-not-installed"));
    }
}
