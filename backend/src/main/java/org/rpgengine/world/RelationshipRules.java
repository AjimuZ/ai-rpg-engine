package org.rpgengine.world;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.UnaryOperator;

/**
 * Prose-free relationship rules of one NPC definition (P15.1-B), compiled only from a pack that enables the
 * {@code relationships} module and keyed by the NPC's canonical definition ID in the pinned rule catalog. Every
 * campaign actor created from that definition holds one bounded value per dimension toward each other actor; a
 * value changes only through a declared cause, and an optional companion threshold makes the NPC travel with the
 * player while its value toward that player is at least the threshold.
 *
 * <p>Bonds follow what the player does, not how often (P22.7-A, ADR 0083). The same cause counts in full the first time in a world day,
 * then less ({@link #share}), and may have a limit. Besides what is done to the person, the end of a quest or of a fight is a cause, by
 * name or by the deed the author sees in it.
 *
 * @param dimensions bounded dimensions by local identifier, for example {@code trust}; 1..{@value #MAX_DIMENSIONS}
 * @param causes how typed committed facts change those dimensions; 1..{@value #MAX_CAUSES}, one per trigger, target and
 *        dimension
 * @param companion threshold that makes the NPC a companion, or null when it never joins the party
 */
public record RelationshipRules(Map<String, Dimension> dimensions, List<Cause> causes, Companion companion) {
    /** Most dimensions one NPC declares; equal to the pack compiler's bound. */
    public static final int MAX_DIMENSIONS = 4;
    /** Most causes one NPC declares; equal to the pack compiler's bound. */
    public static final int MAX_CAUSES = 16;
    /** Largest magnitude of a dimension bound; the database checks stored values against it too. */
    public static final int VALUE_LIMIT = 100;
    /** Largest magnitude of one cause's change. */
    public static final int DELTA_LIMIT = 10;
    /** Largest limit of one cause: the whole width of a dimension. */
    public static final int CAUSE_LIMIT = 2 * VALUE_LIMIT;
    /** Percent of a change that counts the first, second and third time in a world day; after that nothing does. */
    private static final int[] SHARES = {100, 60, 30};
    /** Stands for whichever way a quest or a fight ends. */
    private static final String ANY = "*";

    /**
     * Typed committed facts that can cause a change. Each names the NPC that holds the relationship and the
     * actor it is held toward; nothing here reads speech text, item names or any other prose.
     */
    public enum Trigger {
        /** The acting player addressed the NPC ({@code SPEECH_DELIVERED}); held toward the speaker. */
        SPOKEN_TO("spoken-to"),
        /** The acting player gave the NPC units of an item ({@code ITEM_TRANSFERRED}); held toward the giver. */
        GIFT("gift"),
        /** The acting player completed a trade with the NPC ({@code ITEM_TRADED}); held toward the trader. */
        TRADE("trade"),
        /** A commitment owed to the NPC was resolved FULFILLED; held toward the debtor. */
        PROMISE_KEPT("promise-kept"),
        /** A commitment owed to the NPC was resolved BROKEN; held toward the debtor. */
        PROMISE_BROKEN("promise-broken"),
        /** A quest the author names ended ({@code QUEST_COMPLETED}, {@code QUEST_FAILED}), wherever the NPC is. */
        QUEST_ENDED("quest-ended"),
        /** A fight the author names ended ({@code ENCOUNTER_SETTLED}), wherever the NPC is. */
        ENCOUNTER_ENDED("encounter-ended"),
        /** A quest or a fight ended in a way the author marked with this deed, before the eyes of the NPC. */
        DEED("deed");

        private final String token;

        Trigger(String token) {
            this.token = token;
        }

        /** @return the authored spelling used in pack files */
        public String token() {
            return token;
        }

        /** @return whether the cause is the end of something and not something done to the NPC */
        public boolean ends() {
            return this == QUEST_ENDED || this == ENCOUNTER_ENDED || this == DEED;
        }

        /**
         * @param token authored spelling
         * @return the trigger it names
         * @throws IllegalArgumentException for any other spelling; the compiler refuses those first
         */
        public static Trigger of(String token) {
            for (Trigger trigger : values()) {
                if (trigger.token.equals(token)) {
                    return trigger;
                }
            }
            throw new IllegalArgumentException("unknown relationship trigger");
        }
    }

    /**
     * One bounded dimension.
     *
     * @param min lowest value, at least {@code -VALUE_LIMIT}
     * @param max highest value, above {@code min} and at most {@code VALUE_LIMIT}
     * @param initial value before any recorded change, within the bounds
     */
    public record Dimension(int min, int max, int initial) {
        /** Require ordered bounds within the stored range and an initial value between them. */
        public Dimension {
            if (min < -VALUE_LIMIT || max > VALUE_LIMIT || min >= max || initial < min || initial > max) {
                throw new IllegalArgumentException("dimension bounds must satisfy -100 <= min <= initial <= max <= 100, "
                        + "min < max");
            }
        }

        /** @return {@code value} limited to the bounds */
        public int clamp(long value) {
            return (int) Math.max(min, Math.min(max, value));
        }
    }

    /**
     * One declared cause.
     *
     * @param on the typed fact that causes the change
     * @param dimension local identifier of a declared dimension
     * @param delta signed change before pacing and clamping, non-zero and at most {@code DELTA_LIMIT} in magnitude
     * @param about canonical ID of the quest or fight, or the deed, exactly when the trigger {@link Trigger#ends}
     * @param endings the endings that count ({@link #ending}); a deed that nothing of the closure is marked with has none
     * @param limit most this cause moves the value in all, 1..{@value #CAUSE_LIMIT}, or 0 without a limit
     */
    public record Cause(Trigger on, String dimension, int delta, String about, Set<String> endings, int limit) {
        /** Require a trigger, a dimension, a bounded non-zero change and a target exactly for an ending. */
        public Cause {
            Objects.requireNonNull(on, "on");
            Objects.requireNonNull(dimension, "dimension");
            endings = Set.copyOf(endings);
            if (delta == 0 || Math.abs(delta) > DELTA_LIMIT) {
                throw new IllegalArgumentException("a cause changes a value by 1.." + DELTA_LIMIT + " in either direction");
            }
            if (on.ends() != (about != null) || !on.ends() && !endings.isEmpty()) {
                throw new IllegalArgumentException("a cause names a target exactly when it is an ending");
            }
            if (limit < 0 || limit > CAUSE_LIMIT) {
                throw new IllegalArgumentException("a cause has a limit of 1.." + CAUSE_LIMIT + " or none");
            }
        }

        /** Something done to the NPC, without a limit. */
        public Cause(Trigger on, String dimension, int delta) {
            this(on, dimension, delta, null, Set.of(), 0);
        }
    }

    /**
     * Companion threshold.
     *
     * @param dimension local identifier of a declared dimension
     * @param atLeast value toward the player from which the NPC is a companion; above the dimension's initial value,
     *        so joining is always a recorded change
     */
    public record Companion(String dimension, int atLeast) {
        /** Require the dimension. */
        public Companion {
            Objects.requireNonNull(dimension, "dimension");
        }

        /** @return true when {@code value} makes the NPC a companion */
        public boolean holds(int value) {
            return value >= atLeast;
        }
    }

    /** Freeze the rules; an unknown dimension, a repeated cause or an unreachable threshold is a construction defect. */
    public RelationshipRules {
        dimensions = Map.copyOf(dimensions);
        causes = List.copyOf(causes);
        if (dimensions.isEmpty() || dimensions.size() > MAX_DIMENSIONS || causes.isEmpty()
                || causes.size() > MAX_CAUSES) {
            throw new IllegalArgumentException("relationship rules need 1.." + MAX_DIMENSIONS + " dimensions and 1.."
                    + MAX_CAUSES + " causes");
        }
        var pairs = new HashSet<String>();
        for (Cause cause : causes) {
            if (!dimensions.containsKey(cause.dimension()) || !pairs.add(cause.on() + "|" + cause.dimension() + "|" + cause.about()
                    + "|" + (cause.on() == Trigger.DEED ? "" : new TreeSet<>(cause.endings())))) {
                throw new IllegalArgumentException("each cause names a declared dimension, once per trigger and target");
            }
        }
        if (companion != null) {
            Dimension bound = dimensions.get(companion.dimension());
            if (bound == null || companion.atLeast() <= bound.initial() || companion.atLeast() > bound.max()) {
                throw new IllegalArgumentException("a companion threshold lies above the initial value, within bounds");
            }
        }
    }

    /** @return the causes of one trigger, in authored order */
    public List<Cause> causesOf(Trigger trigger) {
        return causes.stream().filter(cause -> cause.on() == trigger).toList();
    }

    /**
     * Find what the end of a quest or of a fight causes.
     *
     * @param trigger {@link Trigger#QUEST_ENDED} or {@link Trigger#ENCOUNTER_ENDED}
     * @param id canonical ID of what ended
     * @param how the outcome of the quest, or the verdict of the fight by its enum name
     * @return the causes that name it and the deeds it is marked with, in authored order
     */
    public List<Cause> causesOf(Trigger trigger, String id, String how) {
        return causes.stream().filter(cause -> cause.endings().contains(ending(trigger, id, how))
                || cause.endings().contains(ending(trigger, id, ANY))).toList();
    }

    /**
     * Name one ending.
     *
     * @param trigger {@link Trigger#QUEST_ENDED} or {@link Trigger#ENCOUNTER_ENDED}
     * @param id canonical ID of the quest or fight
     * @param how the outcome of the quest, the verdict of the fight by its enum name, or null for any
     * @return the key a cause stores
     */
    public static String ending(Trigger trigger, String id, String how) {
        return trigger + " " + id + " " + (how == null ? ANY : how);
    }

    /**
     * Turn the authored word of a verdict into its enum name, for example {@code hostileSurrender} into {@code HOSTILE_SURRENDER}.
     *
     * @param word validated word, or null
     * @return the name, or null
     */
    public static String verdict(String word) {
        return word == null ? null : word.replaceAll("([A-Z])", "_$1").toUpperCase(Locale.ROOT);
    }

    /**
     * Pace a change: what is done again and again on one day counts less and less. A broken promise always counts in full, because
     * breaking more of them must not become cheaper.
     *
     * @param cause the cause
     * @param times how often it already counted for the same person on the same world day
     * @param moved how much it has moved this value in all, without a sign
     * @return the signed change before clamping, 0 when nothing is left
     */
    public static int share(Cause cause, int times, int moved) {
        int percent = cause.on() == Trigger.PROMISE_BROKEN ? 100 : times < SHARES.length ? SHARES[times] : 0;
        int size = Math.round(Math.abs(cause.delta()) * percent / 100f);
        if (cause.limit() > 0) {
            size = Math.min(size, Math.max(0, cause.limit() - moved));
        }
        return cause.delta() < 0 ? -size : size;
    }

    /**
     * Read the validated rules of one NPC definition. Dimension identifiers are local to the NPC and stay unqualified; the compiler
     * has already checked bounds, references, uniqueness and the companion threshold, and that the pack enables the module.
     *
     * @param declared the definition's {@code relationship} value
     * @return the rules, for a definition of the root pack; what deeds stand for is left out, because only a commit asks
     */
    public static RelationshipRules of(Map<?, ?> declared) {
        return of(declared, UnaryOperator.identity(), Map.of());
    }

    /**
     * Read the validated rules of one NPC definition for the commits of a campaign.
     *
     * @param declared the definition's {@code relationship} value
     * @param canonical turns an ID local to the declaring pack into the canonical one
     * @param deeds the endings of the whole closure by the deed the author marked them with ({@link #ending})
     * @return the rules
     */
    public static RelationshipRules of(Map<?, ?> declared, UnaryOperator<String> canonical, Map<String, Set<String>> deeds) {
        var dimensions = new HashMap<String, Dimension>();
        for (Map<?, ?> dimension : objects(declared.get("dimensions"))) {
            dimensions.put((String) dimension.get("id"), new Dimension(number(dimension.get("min")), number(dimension.get("max")),
                    number(dimension.get("initial"))));
        }
        var causes = new ArrayList<Cause>();
        for (Map<?, ?> cause : objects(declared.get("causes"))) {
            var on = Trigger.of((String) cause.get("on"));
            String about = switch (on) {
                case QUEST_ENDED -> canonical.apply((String) cause.get("quest"));
                case ENCOUNTER_ENDED -> canonical.apply((String) cause.get("encounter"));
                case DEED -> (String) cause.get("deed");
                default -> null;
            };
            Set<String> endings = switch (on) {
                case QUEST_ENDED -> Set.of(ending(on, about, (String) cause.get("outcome")));
                case ENCOUNTER_ENDED -> Set.of(ending(on, about, verdict((String) cause.get("verdict"))));
                case DEED -> deeds.getOrDefault(about, Set.of());
                default -> Set.of();
            };
            causes.add(new Cause(on, (String) cause.get("dimension"), number(cause.get("delta")), about, endings,
                    number(cause.get("limit"))));
        }
        Companion companion = declared.get("companion") instanceof Map<?, ?> threshold
                ? new Companion((String) threshold.get("dimension"), number(threshold.get("atLeast"))) : null;
        return new RelationshipRules(dimensions, causes, companion);
    }

    /**
     * Which way a bond leans from where it began (P22.6-C, ADR 0082). The dimension that has used the largest part of its room
     * decides, and only when that is at least a third; of two equal ones, the worse. A dimension that kept promises and gifts lower,
     * or broken promises raise, measures something bad, so it counts the other way round.
     *
     * @param values current values by dimension; a missing one has its initial value
     * @return 1 for better than at the start, -1 for worse, 0 for about the same
     */
    public int leaning(Map<String, Integer> values) {
        double strongest = 0;
        for (var entry : dimensions.entrySet()) {
            Dimension dimension = entry.getValue();
            int moved = values.getOrDefault(entry.getKey(), dimension.initial()) - dimension.initial();
            if (moved != 0) {
                int room = moved > 0 ? dimension.max() - dimension.initial() : dimension.initial() - dimension.min();
                double part = (double) moved / room * (harmful(entry.getKey()) ? -1 : 1);
                if (Math.abs(part) > Math.abs(strongest) || Math.abs(part) == Math.abs(strongest) && part < 0) {
                    strongest = part;
                }
            }
        }
        // Three times the part against one, with room for the rounding of an exact third.
        return Math.abs(strongest) * 3 < 1 - 1e-9 ? 0 : strongest > 0 ? 1 : -1;
    }

    /** @return whether what is good for the other person lowers the dimension; how an ending is meant is not known, so it does not count */
    private boolean harmful(String dimension) {
        return causes.stream().filter(cause -> cause.dimension().equals(dimension) && !cause.on().ends())
                .mapToInt(cause -> cause.on() == Trigger.PROMISE_BROKEN ? -cause.delta() : cause.delta()).sum() < 0;
    }

    /** @return the maps of a validated list, or none when it is absent */
    private static List<Map<?, ?>> objects(Object value) {
        var maps = new ArrayList<Map<?, ?>>();
        if (value instanceof List<?> list) {
            list.forEach(entry -> maps.add((Map<?, ?>) entry));
        }
        return maps;
    }

    /** @return a validated integer, zero when it is absent */
    private static int number(Object value) {
        return value == null ? 0 : ((Number) value).intValue();
    }
}
