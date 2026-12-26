package org.rpgengine.content;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.rpgengine.rules.ContestRules;
import org.rpgengine.rules.WorldClock;
import org.rpgengine.world.RelationshipRules;

/**
 * Static analyzer for the closed, data-only expression language used by formulas, effect amounts,
 * conditional effects and quest predicates (docs/09 section 7).
 *
 * <p>An expression is an integer constant, a boolean constant or a single-key object whose key is
 * an operator or an atom. Nothing is evaluated here: the analyzer type-checks every node, enforces
 * the depth/node/dice limits and derives a conservative integer interval for numeric results so
 * the compiler can prove that no division by zero or intermediate overflow is possible and that
 * effect amounts stay within their bounds. Runtime evaluation belongs to the rules engine (P11).
 *
 * <p>Scopes keep evaluation deterministic and side-effect free: {@link Scope#ACTOR} expressions
 * read an acting character (attributes, resources, skill ranks, dice); {@link Scope#WORLD}
 * predicates read canonical world state (visited locations, possessions, quest status, objectives, the bounded world clock and, since
 * P22.10, what the pack's calendar calls the hour and the day, standings, faction clocks and, since P22.8, whom the player met and spoke with, bonds, companions, promises, facts and how fights
 * ended) and may not roll dice, so quest progress never depends on randomness.
 *
 * <p>Failure behavior: the first violation throws a located {@link PackException} with code
 * {@code LIMIT} (depth or node count), {@code COST} (dice budget), {@code DIVISION_BY_ZERO},
 * {@code OVERFLOW}, {@code RANGE} (inverted clamp bounds), {@code REFERENCE_UNKNOWN}/{@code
 * REFERENCE_KIND} (atoms), {@code CONSTRAINT_CONFLICT} (something that can never be so) or {@code SCHEMA} (shape, type or
 * scope errors).
 */
final class Expressions {
    /** Maximum nesting depth, counting the root as 1 (docs/09 section 7). */
    static final int MAX_DEPTH = 12;
    /** Maximum nodes per expression, counting constants and atoms (docs/09 section 7). */
    static final int MAX_NODES = 200;
    /** Maximum total dice rolled by one expression; bounds evaluation cost and randomness draws. */
    static final int MAX_DICE = 40;
    /** Maximum operands of a variadic operator. */
    static final int MAX_OPERANDS = 8;
    /** Bound on every intermediate result, far inside long arithmetic, so products of bounds cannot wrap. */
    static final long INTERMEDIATE_MAX = 1_000_000_000L;
    /** Bound on literal constants, matching the compiler's general value bound. */
    static final long CONSTANT_MAX = 1_000_000L;

    /** Quest statuses of the docs/10 section 5 lifecycle. */
    /** Units a {@code worldTime} atom can read the clock in. */
    static final Set<String> CLOCK_UNITS = Set.of("seconds", "minutes", "hours", "days");
    static final Set<String> QUEST_STATUSES = Set.of("undiscovered", "available", "active", "completed", "failed",
            "suspended");

    /** Atoms of the social world (P22.8). */
    private static final Set<String> SOCIAL = Set.of("met", "spokenWith", "companion", "bond", "bondStage", "promise", "knows", "heard",
            "encounterEnded", "momentOver", "chose", "succeeded", "contest");
    /** Authored spellings of where a promise stands; {@code SocialFacts.PromiseState} reads them. */
    static final Set<String> PROMISE_STATES = Set.of("open", "kept", "broken", "released");
    /** Authored spellings of how a contest ends (P22.12-B). */
    static final Set<String> CONTEST_RESULTS = Set.of(ContestRules.Result.WON.token(), ContestRules.Result.LOST.token());

    private static final Set<String> VARIADIC = Set.of("add", "mul", "min", "max");
    private static final Set<String> BINARY = Set.of("sub", "div");
    private static final Set<String> COMPARISONS = Set.of("eq", "ne", "lt", "le", "gt", "ge");
    private static final Set<String> LOGIC = Set.of("all", "any");
    private static final Set<String> NPC = Set.of("npc");
    private static final Set<String> MOMENT = Set.of("anchor");

    private Expressions() {
    }

    /** Which state an expression may read. */
    enum Scope {
        /** Acting character: attributes, resources, skill ranks and dice. */
        ACTOR,
        /** Canonical world: visited locations, possessions, quest status, objectives and the world clock. */
        WORLD
    }

    /** Result type of an expression; booleans are not numbers and cannot be mixed with them. */
    enum Type {
        NUMBER,
        BOOLEAN
    }

    /**
     * A quest the expression requires to have progressed, found through conjunctions only.
     * The compiler adds these as dependency-graph edges for cycle detection.
     *
     * @param quest the referenced quest ID (local or {@code pack#id})
     * @param pointer source pointer of the atom, for the cycle diagnostic
     */
    record QuestRequirement(String quest, String pointer) {
    }

    /**
     * Analysis outcome.
     *
     * @param type result type
     * @param min inclusive lower bound (0 for booleans)
     * @param max inclusive upper bound (1 for booleans)
     * @param nodes total node count
     * @param dice total dice rolled
     * @param requirements quests whose progress this expression unconditionally requires
     */
    record Result(Type type, long min, long max, int nodes, int dice, List<QuestRequirement> requirements) {
    }

    /** Pack facts the analyzer needs; implemented by the compiler run over already validated rules. */
    interface Context extends Fields.Resolver {
        /** Inclusive {min, max} of an attribute, or null when the attribute is not defined. */
        int[] attributeRange(String id);

        /** Maximum of a resource, or null when the resource is not defined. */
        Integer resourceMax(String id);

        /** Maximum rank of an already resolved skill reference (a conservative bound for external skills). */
        int skillMax(String ref);

        /** Objective IDs of an already resolved quest reference, or null when the quest is not local. */
        Set<String> objectives(String questRef);

        /**
         * Faction clocks of an already resolved faction reference (P15.2-B): target segments by clock identifier, or
         * null when the faction is not local.
         */
        Map<String, Integer> clocks(String factionRef);

        /**
         * Raw data of an already resolved reference (P22.8), or null when the definition is not local. It may be compiled later, so a
         * malformed part is read as missing here and reported where it is declared.
         */
        Map<?, ?> data(String ref);

        /** Identities of the parts of the day this pack's conditions can name (P22.10); never empty. */
        Set<String> partsOfDay();

        /** Identities of the days of the week this pack's calendar names (P22.10); empty without a week. */
        Set<String> weekdays();

        /** Identities of the dated events of this pack's calendar (P22.10); empty without any. */
        Set<String> datedEvents();

        /** Identities of the activities this pack declares (P22.10-C). */
        Set<String> activities();

        /** Identities of those activities that have a check, so that they can succeed (P22.12-A). */
        Set<String> attempts();

        /**
         * Told of every fact of this pack that a condition asks to be known (P22.12-C), so that the compiler can say when nothing teaches
         * it.
         *
         * @param owner the place or NPC that declares it
         * @param fact its identity there
         * @param at where the condition asks for it
         */
        void asksFor(String owner, String fact, SourceLocation at);

        /**
         * How an already resolved moment can end (P22.11): the identities of its choices and {@link PackCompiler#OTHERWISE}, none when it
         * only tells something, or null when the moment is not local.
         */
        Set<String> choices(String momentRef);
    }

    /**
     * Analyze one expression and require its result type.
     *
     * @param document owning document, for locations
     * @param pointer pointer of the expression value
     * @param value parsed JSON value of the expression
     * @param scope readable state
     * @param expected required result type
     * @param context pack facts and reference resolver
     * @return type, bounds, cost and quest requirements
     * @throws PackException on the first violation, located at the offending node
     */
    static Result analyze(PackDocument document, String pointer, Object value, Scope scope, Type expected,
            Context context) {
        var walker = new Walker(document, scope, context);
        Interval interval = walker.walk(value, pointer, 1, true);
        if (interval.type != expected) {
            throw new PackException("SCHEMA", document.location(pointer),
                    "Expected a " + expected.name().toLowerCase() + " expression");
        }
        return new Result(interval.type, interval.min, interval.max, walker.nodes, walker.dice,
                List.copyOf(walker.requirements));
    }

    /** Typed interval of one subexpression. */
    private record Interval(Type type, long min, long max) {
        static Interval bool() {
            return new Interval(Type.BOOLEAN, 0, 1);
        }
    }

    /** Single-use recursive walker holding the running node and dice counters. */
    private static final class Walker {
        private final PackDocument document;
        private final Scope scope;
        private final Context context;
        private final List<QuestRequirement> requirements = new ArrayList<>();
        private int nodes;
        private int dice;

        Walker(PackDocument document, Scope scope, Context context) {
            this.document = document;
            this.scope = scope;
            this.context = context;
        }

        /**
         * Analyze one node.
         *
         * @param required true while the node is reached only through conjunctions, so a quest atom
         *                 here is an unconditional requirement for the cycle graph
         */
        Interval walk(Object value, String pointer, int depth, boolean required) {
            // Limits are checked before descending so hostile nesting cannot exhaust the stack.
            if (depth > MAX_DEPTH) {
                throw error("LIMIT", pointer, "Expression nesting exceeds depth " + MAX_DEPTH);
            }
            if (++nodes > MAX_NODES) {
                throw error("LIMIT", pointer, "Expression exceeds " + MAX_NODES + " nodes");
            }
            if (value instanceof Boolean) {
                return Interval.bool();
            }
            if (value instanceof BigInteger || value instanceof BigDecimal) {
                long constant = constant(value, pointer);
                return new Interval(Type.NUMBER, constant, constant);
            }
            if (!(value instanceof Map<?, ?> node) || node.size() != 1) {
                throw error("SCHEMA", pointer, "Expected an integer, a boolean or a single-key operator object");
            }
            String operator = (String) node.keySet().iterator().next();
            Object argument = node.get(operator);
            String at = PackDocument.child(pointer, operator);
            if (VARIADIC.contains(operator)) {
                return variadic(operator, operands(argument, at, 2, MAX_OPERANDS), at, depth);
            }
            if (BINARY.contains(operator)) {
                List<?> pair = operands(argument, at, 2, 2);
                Interval left = number(pair.get(0), element(at, 0), depth);
                Interval right = number(pair.get(1), element(at, 1), depth);
                return operator.equals("sub")
                        ? checked(left.min - right.max, left.max - right.min, at)
                        : divide(left, right, at);
            }
            if (operator.equals("clamp")) {
                List<?> triple = operands(argument, at, 3, 3);
                Interval subject = number(triple.get(0), element(at, 0), depth);
                Interval low = number(triple.get(1), element(at, 1), depth);
                Interval high = number(triple.get(2), element(at, 2), depth);
                if (low.max > high.min) {
                    throw error("RANGE", at, "Clamp lower bound can exceed its upper bound");
                }
                // clamp(v, lo, hi) = min(max(v, lo), hi), applied to interval bounds.
                long floorMin = Math.max(subject.min, low.min);
                long floorMax = Math.max(subject.max, low.max);
                return checked(Math.min(floorMin, high.min), Math.min(floorMax, high.max), at);
            }
            if (COMPARISONS.contains(operator)) {
                List<?> pair = operands(argument, at, 2, 2);
                number(pair.get(0), element(at, 0), depth);
                number(pair.get(1), element(at, 1), depth);
                return Interval.bool();
            }
            if (LOGIC.contains(operator)) {
                List<?> list = operands(argument, at, 1, MAX_OPERANDS);
                // "all" keeps requirements unconditional; one alternative of a multi-way "any" does not.
                boolean pass = required && (operator.equals("all") || list.size() == 1);
                for (int index = 0; index < list.size(); index++) {
                    bool(list.get(index), element(at, index), depth, pass);
                }
                return Interval.bool();
            }
            if (operator.equals("not")) {
                // A negated quest status is not a progress requirement, so it adds no graph edge.
                bool(argument, at, depth, false);
                return Interval.bool();
            }
            return atom(operator, argument, at, required);
        }

        /** Analyze a numeric operand; a boolean is a type error. */
        private Interval number(Object value, String pointer, int depth) {
            Interval interval = walk(value, pointer, depth + 1, false);
            if (interval.type != Type.NUMBER) {
                throw error("SCHEMA", pointer, "Expected a numeric expression");
            }
            return interval;
        }

        /** Analyze a boolean operand; a number is a type error. */
        private void bool(Object value, String pointer, int depth, boolean required) {
            if (walk(value, pointer, depth + 1, required).type != Type.BOOLEAN) {
                throw error("SCHEMA", pointer, "Expected a boolean expression");
            }
        }

        /** Fold add/mul/min/max over 2..8 numeric operands, checking overflow after every step. */
        private Interval variadic(String operator, List<?> list, String at, int depth) {
            Interval result = number(list.get(0), element(at, 0), depth);
            for (int index = 1; index < list.size(); index++) {
                Interval next = number(list.get(index), element(at, index), depth);
                result = switch (operator) {
                    case "add" -> checked(result.min + next.min, result.max + next.max, at);
                    case "mul" -> {
                        // Both factors are within 1e9, so every corner product fits in a long.
                        long a = result.min * next.min;
                        long b = result.min * next.max;
                        long c = result.max * next.min;
                        long d = result.max * next.max;
                        yield checked(Math.min(Math.min(a, b), Math.min(c, d)), Math.max(Math.max(a, b), Math.max(c, d)), at);
                    }
                    case "min" -> new Interval(Type.NUMBER, Math.min(result.min, next.min), Math.min(result.max, next.max));
                    default -> new Interval(Type.NUMBER, Math.max(result.min, next.min), Math.max(result.max, next.max));
                };
            }
            return result;
        }

        /**
         * Truncating integer division. A divisor interval containing zero is rejected; otherwise the
         * divisor has one sign and the quotient is monotone in each operand, so corners bound it.
         */
        private Interval divide(Interval dividend, Interval divisor, String at) {
            if (divisor.min <= 0 && divisor.max >= 0) {
                throw error("DIVISION_BY_ZERO", at, "Divisor range " + divisor.min + ".." + divisor.max + " includes zero");
            }
            long a = dividend.min / divisor.min;
            long b = dividend.min / divisor.max;
            long c = dividend.max / divisor.min;
            long d = dividend.max / divisor.max;
            return checked(Math.min(Math.min(a, b), Math.min(c, d)), Math.max(Math.max(a, b), Math.max(c, d)), at);
        }

        /** Build a numeric interval, rejecting bounds beyond the intermediate limit. */
        private Interval checked(long min, long max, String at) {
            if (min < -INTERMEDIATE_MAX || max > INTERMEDIATE_MAX) {
                throw error("OVERFLOW", at, "Intermediate result can reach " + (max > INTERMEDIATE_MAX ? max : min)
                        + "; the limit is +/-" + INTERMEDIATE_MAX);
            }
            return new Interval(Type.NUMBER, min, max);
        }

        /** Analyze a state-reading atom after checking it is readable in this scope. */
        private Interval atom(String name, Object argument, String at, boolean required) {
            boolean actor = Set.of("attribute", "resource", "skill", "dice").contains(name);
            boolean world = SOCIAL.contains(name) || Set.of("visited", "possesses", "questStatus", "objective", "worldTime",
                    "partOfDay", "weekday", "happened", "timesDone", "reputation", "clock").contains(name);
            if (!actor && !world) {
                throw error("SCHEMA", at, "Unknown operator or atom '" + name + "'");
            }
            if (actor != (scope == Scope.ACTOR)) {
                throw error("SCHEMA", at, "'" + name + "' is not readable in " + scope.name().toLowerCase() + " expressions");
            }
            if (SOCIAL.contains(name)) {
                return social(name, argument, at);
            }
            switch (name) {
                case "attribute" -> {
                    int[] range = context.attributeRange(identifier(argument, at));
                    if (range == null) {
                        throw error("REFERENCE_UNKNOWN", at, "Unknown attribute '" + argument + "'");
                    }
                    return new Interval(Type.NUMBER, range[0], range[1]);
                }
                case "resource" -> {
                    Integer max = context.resourceMax(identifier(argument, at));
                    if (max == null) {
                        throw error("REFERENCE_UNKNOWN", at, "Unknown resource '" + argument + "'");
                    }
                    return new Interval(Type.NUMBER, 0, max);
                }
                case "skill" -> {
                    String skill = reference(argument, at, Set.of("skill"));
                    return new Interval(Type.NUMBER, 0, context.skillMax(skill));
                }
                case "dice" -> {
                    var f = new Fields(document, at, argument, context);
                    int count = f.integer("count", 1, 20, null);
                    int sides = f.integer("sides", 2, 100, null);
                    f.close();
                    dice += count;
                    if (dice > MAX_DICE) {
                        throw error("COST", at, "Expression rolls more than " + MAX_DICE + " dice");
                    }
                    return new Interval(Type.NUMBER, count, (long) count * sides);
                }
                case "visited" -> {
                    reference(argument, at, Set.of("location"));
                    return Interval.bool();
                }
                case "worldTime" -> {
                    // Whole elapsed units of the bounded world clock; the proven interval is the clock's own.
                    if (!(argument instanceof String unit) || !CLOCK_UNITS.contains(unit)) {
                        throw error("SCHEMA", at, "Expected one of the clock units " + CLOCK_UNITS);
                    }
                    return new Interval(Type.NUMBER, 0, WorldClock.maxUnits(unit));
                }
                case "partOfDay", "weekday", "happened" -> {
                    // What this pack calls the hour and the day and what it writes on a date (P22.10); only the parts of the day have
                    // names without a calendar.
                    Set<String> known = name.equals("weekday") ? context.weekdays()
                            : name.equals("happened") ? context.datedEvents() : context.partsOfDay();
                    if (!known.contains(identifier(argument, at))) {
                        String what = name.equals("weekday") ? "weekday" : name.equals("happened") ? "dated event" : "part of the day";
                        throw error("REFERENCE_UNKNOWN", at, known.isEmpty() ? "This pack's calendar has no " + what
                                : "Unknown " + what + " '" + argument + "'; this pack has " + new TreeSet<>(known));
                    }
                    return Interval.bool();
                }
                case "timesDone" -> {
                    // How often the player did an activity of this pack (P22.10-C); each time takes at least a minute of the clock.
                    if (!context.activities().contains(identifier(argument, at))) {
                        throw error("REFERENCE_UNKNOWN", at, "Unknown activity '" + argument + "'; this pack has "
                                + new TreeSet<>(context.activities()));
                    }
                    return new Interval(Type.NUMBER, 0, WorldClock.maxUnits("minutes"));
                }
                case "reputation" -> {
                    // The player's standing with a faction, derived from ended quests and clamped (P15.2-A).
                    reference(argument, at, Set.of("faction"));
                    return new Interval(Type.NUMBER, -PackCompiler.MAX_REPUTATION, PackCompiler.MAX_REPUTATION);
                }
                case "clock" -> {
                    // Segments filled on a faction clock of this pack (P15.2-B); the proven interval is 0..its target.
                    var f = new Fields(document, at, argument, context);
                    String faction = f.ref("faction", Set.of("faction"), true);
                    String clock = f.id("id", true);
                    f.close();
                    Map<String, Integer> known = context.clocks(faction);
                    if (known == null) {
                        throw error("SCHEMA", PackDocument.child(at, "faction"),
                                "Clock atoms may only name factions defined in this pack");
                    }
                    Integer segments = known.get(clock);
                    if (segments == null) {
                        throw error("REFERENCE_UNKNOWN", PackDocument.child(at, "id"),
                                "Faction '" + faction + "' has no clock '" + clock + "'");
                    }
                    return new Interval(Type.NUMBER, 0, segments);
                }
                case "possesses" -> {
                    var f = new Fields(document, at, argument, context);
                    f.ref("item", Set.of("item"), true);
                    f.integer("quantity", 1, 9999, 1);
                    f.close();
                    return Interval.bool();
                }
                case "questStatus" -> {
                    var f = new Fields(document, at, argument, context);
                    String quest = f.ref("quest", Set.of("quest"), true);
                    String status = f.choice("status", QUEST_STATUSES, null);
                    f.close();
                    // Requiring "still undiscovered" never waits on the other quest, so it is no edge.
                    if (required && !status.equals("undiscovered")) {
                        requirements.add(new QuestRequirement(quest, at));
                    }
                    return Interval.bool();
                }
                default -> {
                    var f = new Fields(document, at, argument, context);
                    String quest = f.ref("quest", Set.of("quest"), true);
                    String objective = f.id("id", true);
                    f.close();
                    Set<String> known = context.objectives(quest);
                    if (known == null) {
                        throw error("SCHEMA", PackDocument.child(at, "quest"),
                                "Objective atoms may only name quests defined in this pack");
                    }
                    if (!known.contains(objective)) {
                        throw error("REFERENCE_UNKNOWN", PackDocument.child(at, "id"),
                                "Quest '" + quest + "' has no objective '" + objective + "'");
                    }
                    if (required) {
                        requirements.add(new QuestRequirement(quest, at));
                    }
                    return Interval.bool();
                }
            }
        }

        /**
         * Analyze an atom of the social world (P22.8, ADR 0086). Whom the player met, spoke with or promised something, how a fight
         * ended and that a moment is over (P22.11) can be asked of a dependency too. A bond, a companion, a fact, a contest (P22.12-B) and
         * a choice are read from the raw data of this pack, so that a name nobody declares fails here and not in a campaign.
         */
        private Interval social(String name, Object argument, String at) {
            switch (name) {
                case "met", "spokenWith" -> reference(argument, at, NPC);
                case "companion" -> {
                    if (!(relationship(reference(argument, at, NPC), at).get("companion") instanceof Map<?, ?>)) {
                        throw error("CONSTRAINT_CONFLICT", at, "'" + argument + "' never travels along: its relationship has no companion rule");
                    }
                }
                case "bond" -> {
                    var f = new Fields(document, at, argument, context);
                    String npc = f.ref("npc", NPC, true);
                    String dimension = f.id("dimension", true);
                    f.close();
                    Map<?, ?> declared = entry(relationship(npc, PackDocument.child(at, "npc")).get("dimensions"), dimension);
                    if (declared == null) {
                        throw error("REFERENCE_UNKNOWN", PackDocument.child(at, "dimension"),
                                "The relationship of '" + npc + "' has no dimension '" + dimension + "'");
                    }
                    // A malformed bound is reported at the NPC; here it can only widen the interval to what every dimension keeps.
                    int limit = RelationshipRules.VALUE_LIMIT;
                    long min = declared.get("min") instanceof Number low ? Math.max(-limit, low.intValue()) : -limit;
                    long max = declared.get("max") instanceof Number high ? Math.min(limit, high.intValue()) : limit;
                    return new Interval(Type.NUMBER, Math.min(min, max), Math.max(min, max));
                }
                case "bondStage" -> {
                    var f = new Fields(document, at, argument, context);
                    String npc = f.ref("npc", NPC, true);
                    String stage = f.id("id", true);
                    f.close();
                    if (!(relationship(npc, PackDocument.child(at, "npc")).get("stages") instanceof Map<?, ?> stages)
                            || entry(stages.get("steps"), stage) == null) {
                        throw error("REFERENCE_UNKNOWN", PackDocument.child(at, "id"),
                                "The relationship of '" + npc + "' has no stage '" + stage + "'");
                    }
                }
                case "promise" -> {
                    var f = new Fields(document, at, argument, context);
                    f.ref("to", NPC, true);
                    f.choice("status", PROMISE_STATES, null);
                    f.close();
                }
                case "knows", "heard" -> {
                    var f = new Fields(document, at, argument, context);
                    String owner = f.ref("of", Set.of("location", "npc"), true);
                    String fact = f.id("fact", true);
                    f.close();
                    Map<?, ?> data = context.data(owner);
                    if (data == null) {
                        throw error("SCHEMA", PackDocument.child(at, "of"), "Fact atoms may only name places and NPCs defined in this pack");
                    }
                    Map<?, ?> declared = entry(data.get("facts"), fact);
                    if (declared == null) {
                        throw error("REFERENCE_UNKNOWN", PackDocument.child(at, "fact"), "'" + owner + "' declares no fact '" + fact + "'");
                    }
                    if (name.equals("knows") && declared.get("rumor") instanceof Map<?, ?> rumor && !"true".equals(rumor.get("truth"))) {
                        throw error("CONSTRAINT_CONFLICT", PackDocument.child(at, "fact"),
                                "Nobody can know '" + fact + "': as a rumor it is not marked true. Use 'heard'");
                    }
                    if (name.equals("knows")) {
                        context.asksFor(owner, fact, document.location(at));
                    }
                }
                case "momentOver" -> reference(argument, at, MOMENT);
                case "succeeded" -> {
                    if (!context.attempts().contains(identifier(argument, at))) {
                        throw error("REFERENCE_UNKNOWN", at, "'" + argument + "' is no activity with a check; this pack has "
                                + new TreeSet<>(context.attempts()));
                    }
                }
                case "contest" -> {
                    var f = new Fields(document, at, argument, context);
                    String npc = f.ref("npc", NPC, true);
                    String contest = f.id("id", true);
                    f.choice("result", CONTEST_RESULTS, null);
                    f.close();
                    Map<?, ?> data = context.data(npc);
                    if (data == null) {
                        throw error("SCHEMA", PackDocument.child(at, "npc"), "Contest atoms may only name NPCs defined in this pack");
                    }
                    if (entry(data.get("contests"), contest) == null) {
                        throw error("REFERENCE_UNKNOWN", PackDocument.child(at, "id"),
                                "'" + npc + "' declares no contest '" + contest + "'");
                    }
                }
                case "chose" -> {
                    var f = new Fields(document, at, argument, context);
                    String moment = f.ref("moment", MOMENT, true);
                    String choice = f.id("choice", true);
                    f.close();
                    Set<String> known = context.choices(moment);
                    if (known == null) {
                        throw error("SCHEMA", PackDocument.child(at, "moment"), "Choice atoms may only name moments defined in this pack");
                    }
                    if (!known.contains(choice)) {
                        throw error("REFERENCE_UNKNOWN", PackDocument.child(at, "choice"), "Moment '" + moment + "' has no choice '"
                                + choice + "'; it can end with " + new TreeSet<>(known));
                    }
                }
                default -> {
                    var f = new Fields(document, at, argument, context);
                    f.ref("encounter", Set.of("encounter"), true);
                    if (f.has("verdicts")) {
                        List<String> verdicts = f.matchingAll("verdicts", PackCompiler.EARNING_WORD, PackCompiler.VERDICTS.size(),
                                "Expected a verdict of a fight");
                        if (verdicts.isEmpty() || !PackCompiler.VERDICTS.containsAll(verdicts)) {
                            throw f.fail("verdicts", "Unsupported value; expected some of " + new TreeSet<>(PackCompiler.VERDICTS));
                        }
                    }
                    f.close();
                }
            }
            return Interval.bool();
        }

        /** Raw relationship of an NPC of this pack; the reference was resolved. */
        private Map<?, ?> relationship(String npc, String at) {
            Map<?, ?> data = context.data(npc);
            if (data == null) {
                throw error("SCHEMA", at, "Bond atoms may only name NPCs defined in this pack");
            }
            if (!(data.get("relationship") instanceof Map<?, ?> relationship)) {
                throw error("CONSTRAINT_CONFLICT", at, "'" + npc + "' declares no relationship");
            }
            return relationship;
        }

        /** The raw entry of a list that has this ID, or null. */
        private static Map<?, ?> entry(Object list, String id) {
            if (list instanceof List<?> entries) {
                for (Object entry : entries) {
                    if (entry instanceof Map<?, ?> declared && id.equals(declared.get("id"))) {
                        return declared;
                    }
                }
            }
            return null;
        }

        /** Read an identifier-valued atom argument. */
        private String identifier(Object argument, String at) {
            if (!(argument instanceof String text) || !Fields.ID.matcher(text).matches()) {
                throw error("SCHEMA", at, "Expected a lowercase stable identifier");
            }
            return text;
        }

        /** Read and resolve a reference-valued atom argument. */
        private String reference(Object argument, String at, Set<String> kinds) {
            if (!(argument instanceof String text) || text.isBlank() || text.length() > 300) {
                throw error("SCHEMA", at, "Expected a reference string");
            }
            context.resolve(document, at, text, kinds);
            return text;
        }

        /** Read an integer literal within the constant bound. */
        private long constant(Object value, String pointer) {
            BigInteger whole = null;
            if (value instanceof BigInteger integer) {
                whole = integer;
            } else if (value instanceof BigDecimal decimal && decimal.stripTrailingZeros().scale() <= 0
                    && decimal.precision() - decimal.scale() < 20) {
                whole = decimal.toBigIntegerExact();
            }
            if (whole == null || whole.abs().compareTo(BigInteger.valueOf(CONSTANT_MAX)) > 0) {
                throw error("SCHEMA", pointer, "Expected an integer constant within +/-" + CONSTANT_MAX);
            }
            return whole.longValueExact();
        }

        /** Require an operand array of the given size. */
        private List<?> operands(Object argument, String at, int min, int max) {
            if (!(argument instanceof List<?> list) || list.size() < min || list.size() > max) {
                throw error("SCHEMA", at, "Expected an operand array with " + min + ".." + max + " entries");
            }
            return list;
        }

        private static String element(String pointer, int index) {
            return PackDocument.child(pointer, Integer.toString(index));
        }

        private PackException error(String code, String pointer, String message) {
            return new PackException(code, document.location(pointer), message);
        }
    }
}
