package org.rpgengine.inference.catalog;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * The advisor's answer for the machine whose profile the launcher handed over, or the reason there is none. Pure: the
 * same catalog and document always give the same report.
 *
 * @param catalog the catalog that was assessed
 * @param state whether a usable profile exists
 * @param profile the profile, or null unless {@code state} is {@link ProfileState#READY}
 * @param advice the assessment of every catalog entry, or null unless {@code state} is {@link ProfileState#READY}
 */
public record AdviceReport(ModelCatalog catalog, ProfileState state, HardwareProfile profile, ModelAdvisor.Advice advice) {
    private static final long MIB = 1L << 20;

    /** What became of the launcher's document. */
    public enum ProfileState {
        /** It was read and the catalog was assessed against it. */
        READY,
        /** There is none: the owner has not run {@code ./start.sh --models profile} before this start. */
        MISSING,
        /** It is not a hardware profile of the supported format. */
        INVALID
    }

    /**
     * Read a profile and assess the catalog against it with the documented advisor settings. No document makes this
     * fail; the rule that a malformed one breaks is not kept, because the owner can only write a new profile.
     *
     * @param catalog the catalog to assess
     * @param document the profile as JSON text; null or blank when none exists
     * @return the report
     */
    public static AdviceReport of(ModelCatalog catalog, String document) {
        Objects.requireNonNull(catalog, "catalog");
        if (document == null || document.isBlank()) {
            return new AdviceReport(catalog, ProfileState.MISSING, null, null);
        }
        HardwareProfile profile;
        try {
            profile = HardwareProfile.parse(document.getBytes(StandardCharsets.UTF_8));
        } catch (CatalogException malformed) {
            return new AdviceReport(catalog, ProfileState.INVALID, null, null);
        }
        return new AdviceReport(catalog, ProfileState.READY, profile, new ModelAdvisor().advise(catalog, profile));
    }

    /**
     * @param assessment an assessment of this report
     * @return the catalog entry it is about
     */
    public CatalogEntry entry(ModelAdvisor.Assessment assessment) {
        return catalog.entry(assessment.entryId()).orElseThrow();
    }

    /**
     * Describe the advice for a terminal: the machine, every model of each kind in rank order, and the suggested sets.
     *
     * @return the lines, in printable ASCII
     * @throws IllegalStateException unless {@link #state()} is {@link ProfileState#READY}
     */
    public List<String> lines() {
        if (state != ProfileState.READY) {
            throw new IllegalStateException("no usable hardware profile");
        }
        List<String> lines = new ArrayList<>();
        // The name comes from the driver tool, so it is the one text here that could hold any character.
        lines.add("Hardware profile of " + profile.generatedAt() + ": " + (profile.gpuName() == null
                ? "no usable NVIDIA GPU" : profile.gpuName().replaceAll("[^\\x20-\\x7E]", "?")));
        lines.add("Memory for models, after the reserves: " + advice.gpuBudgetBytes() / MIB + " MiB on the GPU, "
                + advice.memoryBudgetBytes() / MIB + " MiB for the processor.");
        if (!advice.hostNotes().isEmpty()) {
            lines.add("Notes: " + notes(advice.hostNotes()));
        }
        describe(lines, "Text models (* recommended):", advice.text(), advice.recommendedText());
        describe(lines, "Image models (* recommended):", advice.image(), advice.recommendedImage());
        lines.add("Suggested sets:");
        for (ModelAdvisor.Preset preset : advice.presets()) {
            lines.add("  " + wire(preset.name()) + ": " + (preset.available()
                    ? preset.slots().stream().map(this::assignment).collect(Collectors.joining(", "))
                    : "not available, because no local text model fits"));
        }
        return List.copyOf(lines);
    }

    private void describe(List<String> lines, String title, List<ModelAdvisor.Assessment> models, String recommended) {
        lines.add(title);
        for (ModelAdvisor.Assessment model : models) {
            CatalogEntry entry = entry(model);
            String fit = switch (model.fit()) {
                case GPU -> "fits the GPU";
                case CPU -> "runs on the processor only";
                case TOO_LARGE -> "too large";
            };
            lines.add((entry.id().equals(recommended) ? "  * " : "    ") + entry.id() + ": " + fit + ", needs about "
                    + mib(model.requiredBytes()) + " MiB"
                    + (model.context() == null ? "" : " with a context of " + model.context() + " tokens"));
            lines.add("      name to assign: " + entry.slotModel() + "; license: " + entry.license().id());
            if (!model.notes().isEmpty()) {
                lines.add("      notes: " + notes(model.notes()));
            }
        }
    }

    private String assignment(ModelAdvisor.PresetSlot slot) {
        return slot.slot() + "=" + (slot.entryId() == null ? slot.backend()
                : slot.backend() + "/" + catalog.entry(slot.entryId()).orElseThrow().slotModel());
    }

    private static String notes(List<ModelAdvisor.Note> notes) {
        return notes.stream().map(AdviceReport::wire).collect(Collectors.joining(", "));
    }

    /**
     * @param value a constant of the advisor, such as a fit or a note
     * @return its public spelling: lower case with hyphens
     */
    public static String wire(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    /**
     * @param bytes a size, zero or more
     * @return whole MiB, rounded up so that a requirement never looks smaller than it is
     */
    public static long mib(long bytes) {
        return (bytes + MIB - 1) / MIB;
    }
}
