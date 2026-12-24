package org.rpgengine.inference.catalog;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;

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
