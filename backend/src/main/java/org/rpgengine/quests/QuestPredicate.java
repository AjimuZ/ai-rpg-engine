package org.rpgengine.quests;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

import org.rpgengine.content.CampaignCalendar;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.knowledge.KnowledgeRefs;
import org.rpgengine.rules.WorldCalendar;
import org.rpgengine.rules.WorldClock;
import org.rpgengine.world.RelationshipRules;

/**
 * Closed, immutable tree of the pack expression language in world scope (docs/09 section 7) and its
 * evaluator (P10.3). The pack compiler has already type-checked every node (numbers and booleans
 * never mix), bounded depth and size and rejected division by zero, so {@link #compile} only copies
 * validated data and {@link #test}/{@link #value} only read committed facts through {@link Facts}.
 *
 * <p>Atoms: {@code visited} (a location the player has stood in), {@code possesses} (units of an item
 * definition the player holds), {@code questStatus} and {@code objective} (a satisfied objective of a
 * quest), {@code worldTime} (whole units of in-world time since the campaign began), {@code partOfDay} and {@code weekday}
 * (what the pack's calendar calls the hour and the day, P22.10), {@code happened} (a dated event of that calendar), {@code reputation}
 * (the player's standing with a faction, derived from ended quests, P15.2-A), {@code clock} (segments filled
 * on a faction clock by earlier commits, P15.2-B) and those of the social world ({@link SocialFacts}, P22.8): {@code met},
 * {@code spokenWith}, {@code companion}, {@code bond}, {@code bondStage}, {@code promise}, {@code knows}, {@code heard} and
 * {@code encounterEnded}, and {@code timesDone} (how often the player did an activity, P22.10-C), and {@code momentOver} and
 * {@code chose} (that a moment is over for good, and how it ended, P22.11), {@code succeeded} (that an attempt succeeded, P22.12-A) and
 * {@code contest} (how a contest with a person ended, P22.12-B). No atom rolls dice
 * or reads the wall clock, so evaluation is a pure function of the facts and never depends on randomness
 * or real time; the in-world clock moves only when a committed command resolves a duration.
 *
 * <p>{@code all} and {@code any} stop at the first deciding operand; with pure atoms this only saves
 * work.
 */
public sealed interface QuestPredicate {
    /** Operators accepted by the compiler in world scope. */
    Set<String> OPERATORS = Set.of("add", "mul", "min", "max", "sub", "div", "clamp", "eq", "ne", "lt", "le", "gt",
            "ge", "all", "any", "not");

    /**
     * Committed facts a predicate may read. Implementations answer from one consistent view; an
     * evaluation is therefore a pure function of it.
     */
    interface Facts {
        /** @return whether the player has been at the canonical location */
        boolean visited(String location);

        /** @return units of the canonical item definition the player holds, zero when none */
        long possessed(String item);

        /** @return the quest's current status; an unknown quest reads as undiscovered */
        QuestStatus status(String quest);

        /** @return whether the objective of the canonical quest has been satisfied (it stays satisfied) */
        boolean satisfied(String quest, String objective);

        /** @return the bounded world clock as it reads after this commit; a pack's calendar says where it began (P22.10) */
        long worldTime();

        /**
         * @return the player's standing with the canonical faction, {@link Reputation#MIN}..{@link Reputation#MAX},
         *         including quests that ended earlier in the same evaluation
         */
        long reputation(String faction);

        /**
         * @param faction canonical faction ID that owns the clock
         * @param clock clock identifier local to that faction
         * @return segments of the faction clock filled as committed before this command (P15.2-B), zero when none or
         *         when no such clock exists
         */
        long clock(String faction, String clock);

        /** @return what is so between the player's character and the world (P22.8) */
        SocialFacts social();
    }

    /** @return this node and every node below it */
    default Stream<QuestPredicate> nodes() {
        return Stream.of(this);
    }

    /**
     * Evaluate a boolean node.
     *
     * @param facts the committed facts
     * @return the truth value
     * @throws IllegalStateException if the node is numeric, which a compiled pack never produces
     */
    boolean test(Facts facts);

    /**
     * Evaluate a numeric node with exact long arithmetic.
     *
     * @param facts the committed facts
     * @return the value
     * @throws IllegalStateException if the node is boolean, or on arithmetic overflow (the compiler
     *         proved bounds, so this signals a defect)
     */
    long value(Facts facts);

    /**
     * Copy one validated world expression.
     *
     * @param value parsed expression
     * @param snapshot compiled closure used to canonicalize references
     * @param pack pack declaring the quest, which owns its unqualified references
     * @return the immutable tree
     * @throws IllegalArgumentException for a shape the compiler would have rejected
     */
    static QuestPredicate compile(Object value, CampaignPackSnapshot snapshot, CompiledPack pack) {
        if (value instanceof Boolean flag) {
            return new Flag(flag);
        }
        if (value instanceof BigInteger || value instanceof BigDecimal) {
            // The compiler accepts integral decimals such as 2.0 as integer constants.
            return new Constant(new BigDecimal(value.toString()).toBigIntegerExact().longValueExact());
        }
        if (!(value instanceof Map<?, ?> node) || node.size() != 1) {
            throw new IllegalArgumentException("compiled expression has an unexpected shape");
        }
        String name = (String) node.keySet().iterator().next();
        Object argument = node.get(name);
        if (OPERATORS.contains(name)) {
            List<?> operands = argument instanceof List<?> list ? list : List.of(argument);
            var compiled = new ArrayList<QuestPredicate>();
            for (Object operand : operands) {
                compiled.add(compile(operand, snapshot, pack));
            }
            return new Operation(name, compiled);
        }
        return switch (name) {
            case "visited" -> new Visited(snapshot.resolve(pack, (String) argument, "location").id());
            case "possesses" -> {
                var fields = (Map<?, ?>) argument;
                yield new Possesses(snapshot.resolve(pack, (String) fields.get("item"), "item").id(),
                        fields.get("quantity") instanceof Number quantity ? quantity.intValue() : 1);
            }
            case "questStatus" -> {
                var fields = (Map<?, ?>) argument;
                yield new Status(snapshot.resolve(pack, (String) fields.get("quest"), "quest").id(),
                        QuestStatus.parse((String) fields.get("status")).orElseThrow(
                                () -> new IllegalArgumentException("unknown quest status")));
            }
            case "worldTime" -> new WorldTime((String) argument, CampaignCalendar.of(snapshot).start());
            case "partOfDay" -> PartOfDay.of(CampaignCalendar.own(pack), (String) argument);
            case "weekday" -> Weekday.of(CampaignCalendar.own(pack), (String) argument);
            case "happened" -> Happened.of(CampaignCalendar.own(pack), (String) argument);
            case "timesDone" -> new TimesDone(activity(argument, snapshot, pack));
            case "reputation" -> new Standing(snapshot.resolve(pack, (String) argument, "faction").id());
            case "clock" -> {
                var fields = (Map<?, ?>) argument;
                yield new ClockValue(snapshot.resolve(pack, (String) fields.get("faction"), "faction").id(),
                        (String) fields.get("id"));
            }
            case "met" -> Social.of(new SocialFacts.Met(npc(argument, snapshot, pack)));
            case "spokenWith" -> Social.of(new SocialFacts.SpokenWith(npc(argument, snapshot, pack)));
            case "companion" -> Social.of(new SocialFacts.Companion(npc(argument, snapshot, pack)));
            case "bond" -> {
                var fields = (Map<?, ?>) argument;
                yield new BondValue(new SocialFacts.Bond(npc(fields.get("npc"), snapshot, pack), (String) fields.get("dimension")));
            }
            case "bondStage" -> {
                var fields = (Map<?, ?>) argument;
                yield Social.of(new SocialFacts.Stage(npc(fields.get("npc"), snapshot, pack), (String) fields.get("id")));
            }
            case "promise" -> {
                var fields = (Map<?, ?>) argument;
                yield Social.of(new SocialFacts.Promise(npc(fields.get("to"), snapshot, pack),
                        SocialFacts.PromiseState.of((String) fields.get("status"))));
            }
            case "knows" -> Social.of(new SocialFacts.Learned(fact(argument, snapshot, pack)));
            // Whoever knows a fact has also heard it.
            case "heard" -> Social.of(new SocialFacts.Heard(fact(argument, snapshot, pack)),
                    new SocialFacts.Learned(fact(argument, snapshot, pack)));
            case "encounterEnded" -> {
                var fields = (Map<?, ?>) argument;
                String encounter = snapshot.resolve(pack, (String) fields.get("encounter"), "encounter").id();
                List<?> verdicts = fields.get("verdicts") instanceof List<?> list ? list : List.of();
                yield verdicts.isEmpty() ? Social.of(new SocialFacts.Fight(encounter, null))
                        : Social.of(verdicts.stream().map(verdict -> new SocialFacts.Fight(encounter,
                                RelationshipRules.verdict((String) verdict))).toArray(SocialFacts.Fact[]::new));
            }
            case "momentOver" -> Social.of(new SocialFacts.MomentOver(snapshot.resolve(pack, (String) argument, "anchor").id()));
            case "chose" -> {
                var fields = (Map<?, ?>) argument;
                yield Social.of(new SocialFacts.Chose(snapshot.resolve(pack, (String) fields.get("moment"), "anchor").id(),
                        (String) fields.get("choice")));
            }
            case "succeeded" -> Social.of(new SocialFacts.Succeeded(activity(argument, snapshot, pack)));
            case "contest" -> {
                var fields = (Map<?, ?>) argument;
                yield Social.of(new SocialFacts.ContestOver(SocialFacts.ContestOver.key(npc(fields.get("npc"), snapshot, pack),
                        (String) fields.get("id")), (String) fields.get("result")));
            }
            case "objective" -> {
                var fields = (Map<?, ?>) argument;
                yield new Objective(snapshot.resolve(pack, (String) fields.get("quest"), "quest").id(),
                        (String) fields.get("id"));
            }
            default -> throw new IllegalArgumentException("expression atom is not readable in world scope");
        };
    }

    /** Canonical ID of an activity, which conditions name only in its own pack. */
    private static String activity(Object id, CampaignPackSnapshot snapshot, CompiledPack pack) {
        return pack == snapshot.root() ? (String) id : pack.parsed().manifest().id() + "#" + id;
    }

    /** Canonical ID of a referenced NPC. */
    private static String npc(Object reference, CampaignPackSnapshot snapshot, CompiledPack pack) {
        return snapshot.resolve(pack, (String) reference, "npc").id();
    }

    /** The reference a claim about a fact stores; its owner is a place or an NPC of the declaring pack. */
    private static String fact(Object argument, CampaignPackSnapshot snapshot, CompiledPack pack) {
        var fields = (Map<?, ?>) argument;
        String owner = (String) fields.get("of");
        boolean place = pack.definitions().stream().anyMatch(known -> known.id().equals(owner) && known.kind().equals("location"));
        return KnowledgeRefs.fact(snapshot.resolve(pack, owner, place ? "location" : "npc").id(), (String) fields.get("fact"));
    }

    /** Boolean literal. */
    record Flag(boolean value) implements QuestPredicate {
        @Override public boolean test(Facts facts) { return value; }
        @Override public long value(Facts facts) { throw numeric(); }
    }

    /** Integer literal. */
    record Constant(long value) implements QuestPredicate {
        @Override public boolean test(Facts facts) { throw boolean_(); }
        @Override public long value(Facts facts) { return value; }
    }

    /**
     * The player has been at a location.
     *
     * @param location canonical location ID
     */
    record Visited(String location) implements QuestPredicate {
        /** Require the reference. */
        public Visited { Objects.requireNonNull(location, "location"); }
        @Override public boolean test(Facts facts) { return facts.visited(location); }
        @Override public long value(Facts facts) { throw numeric(); }
    }

    /**
     * The player holds at least {@code quantity} units of an item definition, in any stacks, worn or not.
     *
     * @param item canonical item definition ID
     * @param quantity 1..9999 units
     */
    record Possesses(String item, int quantity) implements QuestPredicate {
        /** Require the reference and a bounded count. */
        public Possesses {
            Objects.requireNonNull(item, "item");
            if (quantity < 1 || quantity > 9999) {
                throw new IllegalArgumentException("possessed quantity must be 1..9999");
            }
        }
        @Override public boolean test(Facts facts) { return facts.possessed(item) >= quantity; }
        @Override public long value(Facts facts) { throw numeric(); }
    }

    /**
     * A quest currently has exactly this status.
     *
     * @param quest canonical quest ID
     * @param status the status compared against
     */
    record Status(String quest, QuestStatus status) implements QuestPredicate {
        /** Require both parts. */
        public Status {
            Objects.requireNonNull(quest, "quest");
            Objects.requireNonNull(status, "status");
        }
        @Override public boolean test(Facts facts) { return facts.status(quest) == status; }
        @Override public long value(Facts facts) { throw numeric(); }
    }

    /**
     * An objective of a quest has been satisfied. Satisfaction is sticky: giving the proof away later
     * does not undo it, because progress is derived from what happened, not from the present state.
     *
     * @param quest canonical quest ID
     * @param objective objective ID within that quest
     */
    record Objective(String quest, String objective) implements QuestPredicate {
        /** Require both parts. */
        public Objective {
            Objects.requireNonNull(quest, "quest");
            Objects.requireNonNull(objective, "objective");
        }
        @Override public boolean test(Facts facts) { return facts.satisfied(quest, objective); }
        @Override public long value(Facts facts) { throw numeric(); }
    }

    /**
     * How long the campaign has lasted in whole units, rounded down. Numeric; combine it with a
     * comparison, for example {@code {"ge": [{"worldTime": "hours"}, 8]}}.
     *
     * @param unit one of {@code seconds}, {@code minutes}, {@code hours}, {@code days}
     * @param start world time the campaign began at (P22.10), so that an hour of play stays an hour whatever the clock showed at first
     */
    record WorldTime(String unit, long start) implements QuestPredicate {
        /** Require a unit the clock can express. */
        public WorldTime {
            WorldClock.inUnits(0, Objects.requireNonNull(unit, "unit"));
        }

        /** The time of a campaign that began at midnight, as every campaign did before P22.10. */
        public WorldTime(String unit) {
            this(unit, 0);
        }
        @Override public boolean test(Facts facts) { throw boolean_(); }
        @Override public long value(Facts facts) { return WorldClock.inUnits(Math.max(0, facts.worldTime() - start), unit); }
    }

    /**
     * It is this part of the day (P22.10).
     *
     * @param from its first minute of the day
     * @param to first minute of the part that follows; not after {@code from} when midnight lies between the two
     */
    record PartOfDay(int from, int to) implements QuestPredicate {
        /** Find a part in the calendar its condition was written against. */
        static PartOfDay of(WorldCalendar calendar, String id) {
            var parts = calendar.parts();
            for (int index = 0; index < parts.size(); index++) {
                if (parts.get(index).id().equals(id)) {
                    return new PartOfDay(parts.get(index).from(), parts.get((index + 1) % parts.size()).from());
                }
            }
            throw new IllegalArgumentException("unknown part of the day");
        }

        @Override
        public boolean test(Facts facts) {
            long minute = facts.worldTime() % WorldClock.DAY / WorldClock.MINUTE;
            return from < to ? minute >= from && minute < to : minute >= from || minute < to;
        }
        @Override public long value(Facts facts) { throw numeric(); }
    }

    /**
     * It is this day of the week (P22.10); a day begins at midnight.
     *
     * @param offset days from campaign day 1 to the first such day, 0..{@code length} - 1
     * @param length days of a week
     */
    record Weekday(int offset, int length) implements QuestPredicate {
        /** Find a day in the calendar its condition was written against. */
        static Weekday of(WorldCalendar calendar, String id) {
            int length = calendar.weekdays().size();
            for (int index = 0; index < length; index++) {
                if (calendar.weekdays().get(index).id().equals(id)) {
                    return new Weekday(Math.floorMod(index - calendar.firstWeekday(), length), length);
                }
            }
            throw new IllegalArgumentException("unknown day of the week");
        }
        @Override public boolean test(Facts facts) { return facts.worldTime() / WorldClock.DAY % length == offset; }
        @Override public long value(Facts facts) { throw numeric(); }
    }

    /**
     * A dated event has happened (P22.10-B), whether or not the player was told. It stays so, because the clock never goes back.
     *
     * @param at world time it happens at
     */
    record Happened(long at) implements QuestPredicate {
        /** Find an event in the calendar its condition was written against. */
        static Happened of(WorldCalendar calendar, String id) {
            return new Happened(calendar.events().stream().filter(event -> event.id().equals(id)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("unknown dated event")).at());
        }
        @Override public boolean test(Facts facts) { return facts.worldTime() >= at; }
        @Override public long value(Facts facts) { throw numeric(); }
    }

    /**
     * The player's standing with a faction (P15.2-A), derived from ended quests by {@link Reputation}. Numeric
     * in {@link Reputation#MIN}..{@link Reputation#MAX}; combine it with a comparison, for example
     * {@code {"ge": [{"reputation": "guild"}, 10]}}.
     *
     * @param faction canonical faction ID
     */
    record Standing(String faction) implements QuestPredicate {
        /** Require the reference. */
        public Standing { Objects.requireNonNull(faction, "faction"); }
        @Override public boolean test(Facts facts) { throw boolean_(); }
        @Override public long value(Facts facts) { return facts.reputation(faction); }
    }

    /**
     * Segments filled on a faction clock (P15.2-B), as recorded by earlier commits. Numeric in 0..the clock's target;
     * combine it with a comparison, for example {@code {"ge": [{"clock": {"faction": "raiders", "id": "raid"}}, 4]}}.
     *
     * @param faction canonical faction ID that owns the clock
     * @param clock clock identifier local to that faction
     */
    record ClockValue(String faction, String clock) implements QuestPredicate {
        /** Require both parts. */
        public ClockValue {
            Objects.requireNonNull(faction, "faction");
            Objects.requireNonNull(clock, "clock");
        }
        @Override public boolean test(Facts facts) { throw boolean_(); }
        @Override public long value(Facts facts) { return facts.clock(faction, clock); }
    }

    /**
     * At least one of these things of the social world is so (P22.8).
     *
     * @param any the things, at least one
     */
    record Social(Set<SocialFacts.Fact> any) implements QuestPredicate {
        /** Require something to look for. */
        public Social {
            any = Set.copyOf(any);
            if (any.isEmpty()) {
                throw new IllegalArgumentException("a social condition names something");
            }
        }

        /** Look for any of these. */
        static Social of(SocialFacts.Fact... any) {
            return new Social(Set.of(any));
        }

        @Override public boolean test(Facts facts) { return any.stream().anyMatch(facts.social()::has); }
        @Override public long value(Facts facts) { throw numeric(); }
    }

    /**
     * The current value of one dimension of a bond (P22.8). Numeric within the bounds the pack gives that dimension; combine it with a
     * comparison, for example {@code {"ge": [{"bond": {"npc": "mara", "dimension": "trust"}}, 5]}}.
     *
     * @param bond whose bond, and which dimension
     */
    record BondValue(SocialFacts.Bond bond) implements QuestPredicate {
        /** Require the bond. */
        public BondValue { Objects.requireNonNull(bond, "bond"); }
        @Override public boolean test(Facts facts) { throw boolean_(); }
        @Override public long value(Facts facts) { return facts.social().bond(bond); }
    }

    /**
     * How often the player did an activity (P22.10-C). Numeric; combine it with a comparison, for example
     * {@code {"ge": [{"timesDone": "help-stall"}, 3]}}.
     *
     * @param activity canonical activity ID
     */
    record TimesDone(String activity) implements QuestPredicate {
        /** Require the reference. */
        public TimesDone { Objects.requireNonNull(activity, "activity"); }
        @Override public boolean test(Facts facts) { throw boolean_(); }
        @Override public long value(Facts facts) { return facts.social().times(activity); }
    }

    /**
     * Operator application in authored operand order.
     *
     * @param operator one of {@link #OPERATORS}
     * @param operands compiled operands; {@code not} has exactly one
     */
    record Operation(String operator, List<QuestPredicate> operands) implements QuestPredicate {
        /** Freeze the operands. */
        public Operation { operands = List.copyOf(operands); }

        @Override
        public Stream<QuestPredicate> nodes() {
            return Stream.concat(Stream.of(this), operands.stream().flatMap(QuestPredicate::nodes));
        }

        @Override
        public boolean test(Facts facts) {
            return switch (operator) {
                case "eq", "ne", "lt", "le", "gt", "ge" -> {
                    long left = operands.get(0).value(facts);
                    long right = operands.get(1).value(facts);
                    yield switch (operator) {
                        case "eq" -> left == right;
                        case "ne" -> left != right;
                        case "lt" -> left < right;
                        case "le" -> left <= right;
                        case "gt" -> left > right;
                        default -> left >= right;
                    };
                }
                case "all" -> {
                    for (var operand : operands) {
                        if (!operand.test(facts)) {
                            yield false;
                        }
                    }
                    yield true;
                }
                case "any" -> {
                    for (var operand : operands) {
                        if (operand.test(facts)) {
                            yield true;
                        }
                    }
                    yield false;
                }
                case "not" -> !operands.getFirst().test(facts);
                default -> throw boolean_();
            };
        }

        @Override
        public long value(Facts facts) {
            switch (operator) {
                case "add", "mul", "min", "max" -> {
                    long result = operands.getFirst().value(facts);
                    for (int index = 1; index < operands.size(); index++) {
                        long next = operands.get(index).value(facts);
                        result = switch (operator) {
                            case "add" -> Math.addExact(result, next);
                            case "mul" -> Math.multiplyExact(result, next);
                            case "min" -> Math.min(result, next);
                            default -> Math.max(result, next);
                        };
                    }
                    return result;
                }
                case "sub" -> {
                    return Math.subtractExact(operands.get(0).value(facts), operands.get(1).value(facts));
                }
                case "div" -> {
                    long dividend = operands.get(0).value(facts);
                    long divisor = operands.get(1).value(facts);
                    if (divisor == 0) {
                        throw new IllegalStateException("division by zero");
                    }
                    // Java long division truncates toward zero, matching the compiler's interval analysis.
                    return dividend / divisor;
                }
                case "clamp" -> {
                    long subject = operands.get(0).value(facts);
                    return Math.min(Math.max(subject, operands.get(1).value(facts)), operands.get(2).value(facts));
                }
                default -> throw numeric();
            }
        }
    }

    /** Defect: a boolean node was read as a number. */
    private static IllegalStateException numeric() {
        return new IllegalStateException("boolean used as a number");
    }

    /** Defect: a numeric node was read as a boolean. */
    private static IllegalStateException boolean_() {
        return new IllegalStateException("number used as a boolean");
    }
}
