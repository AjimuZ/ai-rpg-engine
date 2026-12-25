package org.rpgengine.inference.slots;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import jakarta.servlet.http.HttpServletRequest;
import org.rpgengine.identity.LocalHttpAdmission;
import org.rpgengine.inference.ConfiguredSlotAssignments;
import org.rpgengine.inference.EffectiveSettings;
import org.rpgengine.inference.ImageAssignments;
import org.rpgengine.inference.ImageGenerationPort;
import org.rpgengine.inference.ImageServerFacts;
import org.rpgengine.inference.ModelOffer;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.SelectedRuntime;
import org.rpgengine.inference.SlotAssignment;
import org.rpgengine.inference.catalog.AdviceReport;
import org.rpgengine.inference.catalog.CatalogEntry;
import org.rpgengine.inference.catalog.HardwareProfile;
import org.rpgengine.inference.catalog.ModelAdvisor;
import org.rpgengine.inference.catalog.ModelCatalog;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Owner HTTP adapter of the hardware advice (P21.3-F.4, docs/34 section 5): {@code GET /api/v1/models/advice}. It only
 * informs. Nothing here downloads, assigns or starts a model.
 *
 * <p>The launcher hands over the last hardware profile as the private setting {@value #PROFILE}. Catalog and profile
 * cannot change while the process runs, so the assessment is made once. Which models are installed, and which a backend
 * offers, is asked on every request.
 *
 * <p>The body never contains the profile document itself, a path, an address or a key. Admission is enforced by
 * {@link LocalHttpAdmission}; a request without the owner attribute is refused here as well.
 */
@RestController
public class ModelAdviceController {
    static final String PROFILE = "engine.inference.hardware-profile";
    private static final String LOCAL_TEXT = "local";
    private static final String LOCAL_IMAGE = ImageAssignments.DEFAULT_BACKEND;
    /** Effort of a local model in a preset: structured output with thinking is unproven (docs/34 section 7). */
    private static final String LOCAL_EFFORT = "none";

    private final AdviceReport report;
    private final ObjectProvider<NarrationTaskPort> port;
    private final ObjectProvider<ImageServerFacts> images;
    private final ObjectProvider<ImageGenerationPort> pictures;
    private final ConfiguredSlotAssignments startup;
    /** The backend a preset means by the agent runtime. */
    private final String runtime;

    /**
     * @param environment source of the hardware profile
     * @param port provider of the installation's task port
     * @param images provider of the facts of the local image servers, possibly none
     * @param pictures provider of the installed image backends, possibly none
     * @param startup the text slots as configured at startup, which name the runtime's models
     * @param selected the installation's narration runtime
     */
    public ModelAdviceController(Environment environment, ObjectProvider<NarrationTaskPort> port,
            ObjectProvider<ImageServerFacts> images, ObjectProvider<ImageGenerationPort> pictures,
            ConfiguredSlotAssignments startup, SelectedRuntime selected) {
        report = AdviceReport.of(ModelCatalog.bundled(), environment.getProperty(PROFILE));
        this.port = Objects.requireNonNull(port, "port");
        this.images = Objects.requireNonNull(images, "images");
        this.pictures = Objects.requireNonNull(pictures, "pictures");
        this.startup = Objects.requireNonNull(startup, "startup");
        runtime = selected.name();
    }

    /**
     * @param request admitted HTTP request
     * @return 200 with the catalog's revision, a summary of the profile, every entry's assessment, the presets and the
     *         models each backend offers. Without a usable profile the assessments and presets are empty
     */
    @GetMapping("/api/v1/models/advice")
    public ResponseEntity<?> advice(HttpServletRequest request) {
        if (!(request.getAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE) instanceof UUID)) {
            return ResponseEntity.status(403).body(Map.of("code", "LOCAL_ADMISSION_DENIED"));
        }
        NarrationTaskPort tasks = port.getObject();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("catalog", Map.of("revision", report.catalog().revision(), "reviewed", report.catalog().reviewed().toString()));
        body.put("profile", profile());
        boolean ready = report.state() == AdviceReport.ProfileState.READY;
        body.put("hostNotes", ready ? notes(report.advice().hostNotes()) : List.of());
        body.put("text", ready ? text(tasks) : List.of());
        body.put("image", ready ? images() : List.of());
        body.put("presets", ready ? presets() : List.of());
        body.put("offers", offers(tasks));
        return ResponseEntity.ok(body);
    }

    private Map<String, Object> profile() {
        HardwareProfile profile = report.profile();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("state", AdviceReport.wire(report.state()));
        summary.put("generatedAt", profile == null ? null : profile.generatedAt().toString());
        summary.put("gpu", profile == null ? null : profile.gpuName());
        summary.put("gpuTotalMiB", profile == null ? null : profile.gpuTotalMiB());
        summary.put("gpuFreeMiB", profile == null ? null : profile.gpuFreeMiB());
        summary.put("containerMemoryMiB", profile == null ? null : profile.containerEngine().memoryTotalMiB());
        return summary;
    }

    private List<Object> text(NarrationTaskPort tasks) {
        List<Object> entries = new ArrayList<>();
        for (ModelAdvisor.Assessment assessment : report.advice().text()) {
            String model = report.entry(assessment).slotModel();
            entries.add(render(assessment, LOCAL_TEXT, report.advice().recommendedText(),
                    tasks.listsModel(LOCAL_TEXT, model).orElse(null)));
        }
        return entries;
    }

    private List<Object> images() {
        Optional<Set<String>> files = images.orderedStream().filter(server -> server.backend().equals(LOCAL_IMAGE))
                .findFirst().flatMap(ImageServerFacts::checkpoints);
        List<Object> entries = new ArrayList<>();
        for (ModelAdvisor.Assessment assessment : report.advice().image()) {
            // The worker refuses a checkpoint whose separate decoder or text encoder is missing.
            Set<String> needed = report.entry(assessment).files().stream().map(CatalogEntry.ModelFile::name)
                    .collect(Collectors.toSet());
            entries.add(render(assessment, LOCAL_IMAGE, report.advice().recommendedImage(),
                    files.map(names -> names.containsAll(needed)).orElse(null)));
        }
        return entries;
    }

    /** @param installed whether the local server lists the model now, or null when it gives no answer */
    private Map<String, Object> render(ModelAdvisor.Assessment assessment, String backend, String recommended,
            Boolean installed) {
        CatalogEntry entry = report.entry(assessment);
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("id", entry.id());
        model.put("name", entry.displayName());
        model.put("backend", backend);
        model.put("model", entry.slotModel());
        model.put("fit", AdviceReport.wire(assessment.fit()));
        model.put("requiredMiB", AdviceReport.mib(assessment.requiredBytes()));
        model.put("context", assessment.context());
        model.put("recommended", entry.id().equals(recommended));
        model.put("installed", installed);
        model.put("license", entry.license().id());
        model.put("notes", notes(assessment.notes()));
        return model;
    }

    private static List<String> notes(List<ModelAdvisor.Note> notes) {
        return notes.stream().map(AdviceReport::wire).toList();
    }

    private List<Object> presets() {
        List<Object> presets = new ArrayList<>();
        for (ModelAdvisor.Preset preset : report.advice().presets()) {
            List<Object> slots = new ArrayList<>();
            preset.slots().forEach(slot -> assignment(slot).ifPresent(slots::add));
            Map<String, Object> rendered = new LinkedHashMap<>();
            rendered.put("name", AdviceReport.wire(preset.name()));
            rendered.put("available", preset.available());
            rendered.put("slots", slots);
            presets.add(rendered);
        }
        return presets;
    }

    /**
     * Turn a slot of a preset into what the owner would save.
     *
     * @return backend, model and effort, the latter two null when the runtime's model is not configured at startup; empty
     *         when the preset has nothing for the slot
     */
    private Optional<Map<String, Object>> assignment(ModelAdvisor.PresetSlot slot) {
        return switch (slot.backend()) {
            case "local" -> Optional.of(assignment(slot.slot(), LOCAL_TEXT, model(slot), LOCAL_EFFORT));
            case "local-image" -> Optional.of(assignment(slot.slot(), LOCAL_IMAGE, model(slot), null));
            case "runtime" -> {
                Optional<EffectiveSettings> settings = ModelSlot.parse(slot.slot()).flatMap(ModelSlot::text)
                        .flatMap(startup::resolve).filter(assigned -> assigned.backend().equals(runtime))
                        .map(SlotAssignment::primary);
                yield Optional.of(assignment(slot.slot(), runtime, settings.map(EffectiveSettings::model).orElse(null),
                        settings.map(EffectiveSettings::effort).orElse(null)));
            }
            default -> Optional.empty();
        };
    }

    private String model(ModelAdvisor.PresetSlot slot) {
        return report.catalog().entry(slot.entryId()).orElseThrow().slotModel();
    }

    private static Map<String, Object> assignment(String slot, String backend, String model, String effort) {
        Map<String, Object> assignment = new LinkedHashMap<>();
        assignment.put("slot", slot);
        assignment.put("backend", backend);
        assignment.put("model", model);
        assignment.put("effort", effort);
        return assignment;
    }

    /**
     * @return the models of every backend that says now which it has, text before images; one that does not say is left
     *         out. An image model has no effort
     */
    private List<Object> offers(NarrationTaskPort tasks) {
        List<Object> offers = new ArrayList<>();
        for (String backend : SlotBackends.TEXT_IN_ORDER) {
            tasks.availableModels(backend).ifPresent(models -> offers.add(offer(backend, models)));
        }
        for (String backend : SlotBackends.IMAGE_IN_ORDER) {
            pictures.stream().filter(one -> one.backend().equals(backend)).findFirst().flatMap(ImageGenerationPort::models)
                    .ifPresent(names -> offers.add(offer(backend,
                            names.stream().map(name -> new ModelOffer(name, List.of(), null)).toList())));
        }
        return offers;
    }

    private static Map<String, Object> offer(String backend, List<ModelOffer> models) {
        List<Object> rendered = new ArrayList<>();
        for (ModelOffer offer : models) {
            Map<String, Object> model = new LinkedHashMap<>();
            model.put("model", offer.model());
            model.put("efforts", offer.efforts());
            model.put("defaultEffort", offer.defaultEffort());
            rendered.add(model);
        }
        return Map.of("backend", backend, "models", rendered);
    }
}
