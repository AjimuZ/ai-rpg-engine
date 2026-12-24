package org.rpgengine.inference.slots;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.rpgengine.inference.SlotAssignment;

/**
 * Which protocol adapters may serve which slot, and the billing and privacy class each one fixes
 * (docs/34 section 4). The sets are closed: membership does not mean an adapter is installed, only
 * that ADR 0021 decision 1 names the protocol. Stateless.
 */
public final class SlotBackends {
    /** Every backend of {@link SlotAssignment#TEXT_BACKENDS}, in the order the settings panel lists them. */
    static final List<String> TEXT_IN_ORDER = List.of("codex", "claude", "local", "openai-compatible", "anthropic-api");
    /** Every image backend, in the same order as the panel. */
    static final List<String> IMAGE_IN_ORDER = List.of("local-image", "a1111-http", "openai-images");
    /** Backends that work only through a gateway destination of their own name. */
    static final Set<String> HOSTED = Set.of("openai-compatible", "anthropic-api", "a1111-http", "openai-images");
    /** Image protocol adapters of ADR 0021 decision 1. */
    public static final Set<String> IMAGE_BACKENDS = Set.copyOf(IMAGE_IN_ORDER);
    /** The one backend whose class the owner declares: an owner-run or hosted compatible endpoint. */
    public static final String DECLARED_CLASS_BACKEND = "openai-compatible";

    private SlotBackends() {
    }

    /**
     * @param slot a slot
     * @param backend protocol adapter name
     * @return whether the adapter protocol may serve the slot
     */
    public static boolean serves(ModelSlot slot, String backend) {
        return slot == ModelSlot.IMAGE ? IMAGE_BACKENDS.contains(backend) : SlotAssignment.TEXT_BACKENDS.contains(backend);
    }

    /**
     * @param backend protocol adapter name
     * @return the class the protocol fixes, or empty when the owner must declare it
     *         ({@value #DECLARED_CLASS_BACKEND}) or the backend is unknown
     */
    public static Optional<BackendClass> fixedClass(String backend) {
        return switch (backend) {
            case "codex", "claude" -> Optional.of(BackendClass.SUBSCRIPTION);
            case "local", "local-image", "a1111-http" -> Optional.of(BackendClass.LOCAL);
            case "anthropic-api", "openai-images" -> Optional.of(BackendClass.METERED);
            default -> Optional.empty();
        };
    }
}
