package org.rpgengine.commands;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Stream;

import org.rpgengine.content.CampaignCalendar;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.quests.QuestPredicate;
import org.rpgengine.rules.WorldCalendar;
import org.rpgengine.rules.WorldClock;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * What the player can spend time on at a place (P22.10-C, ADR 0095), such as helping at a stall or studying by a lamp: where and when it
 * can begin, how long it lasts, what it takes and what comes of it. Everything is authored; {@link CommandRules} decides whether an
 * activity can begin and {@link LocalActionResolver} what it changes, with the effects of an item's use. One with a check may fail
 * ({@link Attempts}).
 *
 * <p>How often something was done is counted from the public event {@code ACTIVITY_DONE} of each time, so nothing else is stored.
 */
final class Activities {
    /** Static reads only. */
    private Activities() {
    }

    /** What a limit counts over. */
    enum Every {
        /** One day of the world, from midnight; an activity belongs to the day it began on. */
        DAY,
        /** The whole campaign. */
        CAMPAIGN;

        /** @return the authored spelling */
        String token() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** @return the value with that spelling; an unknown one is a defect of the compiler */
        static Every of(String token) {
            return Arrays.stream(values()).filter(every -> every.token().equals(token)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("unknown limit"));
        }
    }

    /**
     * How often an activity can be done.
     *
     * @param times at least once
     * @param every over what
     */
    record Limit(int times, Every every) {
        /** Require at least one time. */
        Limit {
            Objects.requireNonNull(every, "every");
            if (times < 1) {
                throw new IllegalArgumentException("a limit allows an activity at least once");
            }
        }
    }

    /**
     * When an activity, a meeting (P22.10-D) or a moment (P22.11) can begin, in the calendar its pack was written against.
     *
     * @param calendar that calendar
     * @param parts parts of the day it can begin in, or none for all of them
     * @param weekdays days of the week it can begin on, or none for all of them
     */
    record Hours(WorldCalendar calendar, Set<String> parts, Set<String> weekdays) {
        /** Freeze the sets. */
        Hours {
            Objects.requireNonNull(calendar, "calendar");
            parts = Set.copyOf(parts);
            weekdays = Set.copyOf(weekdays);
        }

        /**
         * @param seconds world time
         * @return whether the activity can begin then
         */
        boolean open(long seconds) {
            return (parts.isEmpty() || parts.contains(calendar.part(seconds).id()))
                    && (weekdays.isEmpty() || weekdays.contains(calendar.weekday(seconds).id()));
        }

        /** @return what its parts of the day are called, in the order of a day; empty when it can always begin */
        List<WorldCalendar.Name> partNames() {
            return calendar.parts().stream().filter(part -> parts.contains(part.id())).map(WorldCalendar.Part::name).toList();
        }

        /** @return what its days are called, in the order of a week; empty when it can begin on every day */
        List<WorldCalendar.Name> weekdayNames() {
            return calendar.weekdays().stream().filter(day -> weekdays.contains(day.id())).map(WorldCalendar.Weekday::name).toList();
        }
    }

    /**
     * One activity.
     *
     * @param name what it is called, by language
     * @param description what the character does, by language; empty without one
     * @param seconds how long it lasts
     * @param place canonical ID of the only place where it can be done, or null
     * @param tag tag a place needs for it, or null; never beside {@code place}
     * @param hours when it can begin
     * @param when condition over what the player did and has, or null
     * @param items units it uses up by canonical item ID, in that order
     * @param limit how often it can be done, or null without a limit
     * @param contract what it costs and what comes of it, for the character alone, in the vocabulary of its pack
     * @param check how it can fail, and then nothing comes of it; null when it cannot (P22.12-A)
     * @param reveals what the character finds out by it, in the author's order (P22.12-C)
     */
    record Activity(Map<String, TopicRules.Wording> name, Map<String, TopicRules.Wording> description, long seconds, String place,
            String tag, Hours hours, QuestPredicate when, Map<String, Integer> items, Limit limit,
            CommandRuleCatalog.Ability contract, Attempts.Check check, List<TopicRules.Fact> reveals) {
        /** Require a name, a duration and a contract that aims at nobody else, and freeze the parts. */
        Activity {
            name = Map.copyOf(name);
            description = Map.copyOf(description);
            Objects.requireNonNull(hours, "hours");
            reveals = List.copyOf(reveals);
            items = Collections.unmodifiableMap(new TreeMap<>(items));
            if (name.isEmpty() || seconds < WorldClock.MINUTE || seconds > WorldClock.MAX_STEP_SECONDS || place != null && tag != null
                    || !contract.targetPolicy().equals("self")) {
                throw new IllegalArgumentException("an activity is out of bounds");
            }
        }

        /**
         * @param location canonical ID of a place
         * @param facts its rules, or null when the content does not know it
         * @return whether the activity can be done there
         */
        boolean at(String location, CommandRuleCatalog.Location facts) {
            return there(place, tag, location, facts);
        }

        /** @return every condition it reads: the one it waits for, and those of its check */
        Stream<QuestPredicate> conditions() {
            return Stream.concat(Stream.ofNullable(when), check == null ? Stream.of() : check.conditions());
        }
    }

    /**
     * Whether a place is the one the author means.
     *
     * @param place canonical ID of the only place, or null
     * @param tag tag the place needs, or null; without either every place will do
     * @param location canonical ID of the place in question
     * @param facts its rules, or null when the content does not know it
     * @return true when it is
     */
    static boolean there(String place, String tag, String location, CommandRuleCatalog.Location facts) {
        return place != null ? place.equals(location) : tag == null || facts != null && facts.tags().contains(tag);
    }

    /**
     * Read the validated activities of one rule.
     *
     * @param snapshot compiled closure, for canonical identities
     * @param pack pack that declares the rule
     * @param rule local definition ID of the rule, which owns the texts
     * @param declared its {@code activities} list
     * @return the activities by the ID they have in the pack, in the author's order
     */
    static Map<String, Activity> compile(CampaignPackSnapshot snapshot, CompiledPack pack, String rule, List<Map<?, ?>> declared) {
        var calendar = CampaignCalendar.own(pack);
        var activities = new java.util.LinkedHashMap<String, Activity>();
        for (Map<?, ?> activity : declared) {
            String id = (String) activity.get("id");
            String field = "/activities/" + id;
            var limit = activity.get("limit") instanceof Map<?, ?> bound
                    ? new Limit(((Number) bound.get("times")).intValue(), Every.of((String) bound.get("every"))) : null;
            activities.put(id, new Activity(TopicRules.wordings(pack.localization(), rule, field + "/name"),
                    activity.get("description") == null ? Map.of()
                            : TopicRules.wordings(pack.localization(), rule, field + "/description"),
                    WorldClock.seconds(((Number) activity.get("minutes")).intValue()),
                    activity.get("place") instanceof String place ? snapshot.resolve(pack, place, "location").id() : null,
                    (String) activity.get("locationTag"), new Hours(calendar, words(activity.get("partsOfDay")),
                            words(activity.get("weekdays"))),
                    condition(activity, snapshot, pack), items(activity, snapshot, pack), limit, contract(activity, snapshot, pack),
                    Attempts.compile(snapshot, pack, rule, field, (Map<?, ?>) activity.get("check")),
                    entries(activity.get("reveals")).stream().map(reveal -> TopicRules.fact(snapshot, pack, (String) reveal.get("of"),
                            (String) reveal.get("fact"))).toList()));
        }
        return activities;
    }

    /** The condition of an activity, a moment or a choice, or null without one. */
    static QuestPredicate condition(Map<?, ?> owner, CampaignPackSnapshot snapshot, CompiledPack pack) {
        return owner.get("when") == null ? null : QuestPredicate.compile(owner.get("when"), snapshot, pack);
    }

    /** The units an activity or a choice uses up, by canonical item ID. */
    static Map<String, Integer> items(Map<?, ?> owner, CampaignPackSnapshot snapshot, CompiledPack pack) {
        var items = new HashMap<String, Integer>();
        for (Map<?, ?> item : entries(owner.get("items"))) {
            items.put(snapshot.resolve(pack, (String) item.get("item"), "item").id(),
                    item.get("quantity") instanceof Number units ? units.intValue() : 1);
        }
        return items;
    }

    /** What an activity or a choice costs and what comes of it, for the character alone, in the vocabulary of its pack. */
    static CommandRuleCatalog.Ability contract(Map<?, ?> owner, CampaignPackSnapshot snapshot, CompiledPack pack) {
        var costs = new HashMap<String, Integer>();
        for (Map<?, ?> cost : entries(owner.get("costs"))) {
            costs.put((String) cost.get("resource"), ((Number) cost.get("amount")).intValue());
        }
        return new CommandRuleCatalog.Ability(pack.parsed().manifest().id(), List.of(), Set.of(), costs, "self", 1,
                EffectProgram.compile(owner.get("effects"), snapshot, pack, null));
    }

    /**
     * How often the player can still do a limited activity.
     *
     * @param jdbc JDBC access joined to the caller's transaction, which gives one consistent view
     * @param campaign campaign already authorized by the caller
     * @param player the player's actor
     * @param id canonical activity ID
     * @param limit its limit
     * @param now world time
     * @return the times left, 0 when it cannot be done again for now
     */
    static int left(JdbcTemplate jdbc, UUID campaign, UUID player, String id, Limit limit, long now) {
        long done = Objects.requireNonNull(jdbc.queryForObject("select count(*) from campaign_event where campaign_id = ? and actor_id = ? "
                + "and event_type = 'ACTIVITY_DONE' and payload ->> 'activityId' = ? and (? or payload ->> 'day' = ?)", Long.class,
                campaign, player, id, limit.every() == Every.CAMPAIGN, String.valueOf(WorldClock.read(now).day())));
        return (int) Math.max(0, limit.times() - done);
    }

    /** The entries of an optional validated list; an absent one is empty. */
    static List<Map<?, ?>> entries(Object value) {
        return value instanceof List<?> list ? list.stream().<Map<?, ?>>map(entry -> (Map<?, ?>) entry).toList() : List.of();
    }

    /** A validated list of identifiers as a set; an absent one is empty. */
    static Set<String> words(Object value) {
        return value instanceof List<?> list ? list.stream().map(String.class::cast).collect(java.util.stream.Collectors.toSet())
                : Set.of();
    }
}
