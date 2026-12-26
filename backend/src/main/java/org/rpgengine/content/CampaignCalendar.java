package org.rpgengine.content;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import org.rpgengine.rules.WorldCalendar;
import org.rpgengine.rules.WorldClock;

/**
 * Reads the calendar of a compiled pack or of a whole closure (P22.10, ADR 0094). A pack declares at most one, as a rule of type
 * {@value #RULE_TYPE}, and a campaign has at most one: two packs that both name the days would disagree about what day it is, so such a
 * closure starts no campaign. A pack without a calendar reads its own conditions with {@link WorldCalendar#STANDARD}.
 */
public final class CampaignCalendar {
    /** Rule type that declares a calendar. */
    static final String RULE_TYPE = "calendar";

    /** Static reads only. */
    private CampaignCalendar() {
    }

    /**
     * The calendar a campaign of this closure lives by.
     *
     * @param snapshot compiled closure
     * @return the one a pack of the closure declares, or {@link WorldCalendar#STANDARD}
     * @throws IllegalArgumentException when more than one pack declares one
     */
    public static WorldCalendar of(CampaignPackSnapshot snapshot) {
        WorldCalendar found = null;
        for (CompiledPack pack : snapshot.packs().values()) {
            Definition rule = rule(pack);
            if (rule == null) {
                continue;
            }
            if (found != null) {
                throw new IllegalArgumentException("a campaign lives by one calendar");
            }
            found = read(pack, rule, place -> disclosed(snapshot.resolve(pack, place, "location")));
        }
        return found == null ? WorldCalendar.STANDARD : found;
    }

    /**
     * Whether a pack of this closure declares a calendar, so that its days have more than a number.
     *
     * @param snapshot compiled closure
     * @return true when one does
     */
    public static boolean declared(CampaignPackSnapshot snapshot) {
        return snapshot.packs().values().stream().anyMatch(pack -> rule(pack) != null);
    }

    /**
     * The calendar the conditions of one pack are written against.
     *
     * @param pack compiled pack
     * @return its own calendar, without the places of its events, or {@link WorldCalendar#STANDARD}
     */
    public static WorldCalendar own(CompiledPack pack) {
        Definition rule = rule(pack);
        return rule == null ? WorldCalendar.STANDARD : read(pack, rule, place -> null);
    }

    /** The rule that declares the pack's calendar, or null. */
    private static Definition rule(CompiledPack pack) {
        return pack.definitions().stream().filter(CampaignCalendar::declares).findFirst().orElse(null);
    }

    /** Whether a definition declares a calendar; it may not have been validated yet. */
    static boolean declares(Definition definition) {
        return definition.kind().equals("rule") && RULE_TYPE.equals(definition.data().get("ruleType"));
    }

    /**
     * Read a time of day the compiler has checked.
     *
     * @param time {@code HH:MM}
     * @return its minute of the day
     */
    public static int minute(String time) {
        return Integer.parseInt(time.substring(0, 2)) * 60 + Integer.parseInt(time.substring(3));
    }

    /**
     * The moment a pack writes as a day of the campaign and a time.
     *
     * @param day day of the campaign, from 1
     * @param time validated {@code HH:MM}, or null for midnight
     * @return its world time
     */
    static long moment(int day, String time) {
        return (day - 1) * WorldClock.DAY + (time == null ? 0 : minute(time) * WorldClock.MINUTE);
    }

    /** Canonical ID of a place everybody may hear of, or null. */
    private static String disclosed(CampaignPackSnapshot.Resolved place) {
        return "secret".equals(place.definition().data().get("knowledge")) ? null : place.id();
    }

    /** Copy a validated rule with its names in both languages; {@code place} gives the canonical ID of a place that may be told. */
    private static WorldCalendar read(CompiledPack pack, Definition rule, UnaryOperator<String> place) {
        var data = rule.data();
        var start = data.get("start") instanceof Map<?, ?> declared ? declared : Map.of();
        var parts = new ArrayList<WorldCalendar.Part>();
        for (Map<?, ?> part : entries(data.get("partsOfDay"))) {
            parts.add(new WorldCalendar.Part((String) part.get("id"), name(pack, rule, "partsOfDay", part),
                    minute((String) part.get("from"))));
        }
        var weekdays = new ArrayList<WorldCalendar.Weekday>();
        for (Map<?, ?> day : entries(data.get("weekdays"))) {
            weekdays.add(new WorldCalendar.Weekday((String) day.get("id"), name(pack, rule, "weekdays", day)));
        }
        var months = new ArrayList<WorldCalendar.Month>();
        for (Map<?, ?> month : entries(data.get("months"))) {
            months.add(new WorldCalendar.Month((String) month.get("id"), name(pack, rule, "months", month), number(month.get("days"), 1)));
        }
        var events = new ArrayList<WorldCalendar.Event>();
        for (Map<?, ?> event : entries(data.get("events"))) {
            events.add(new WorldCalendar.Event((String) event.get("id"), moment(number(event.get("day"), 1), (String) event.get("time")),
                    WorldCalendar.Announce.of(event.get("announce") instanceof String told ? told : "before"),
                    name(pack, rule, "events", event), event.get("description") == null ? null
                            : text(pack, rule, "/events/" + event.get("id") + "/description"),
                    event.get("place") instanceof String at ? place.apply(at) : null));
        }
        // The author's order decides between events of the same moment.
        events.sort(Comparator.comparingLong(WorldCalendar.Event::at));
        return new WorldCalendar(start.get("time") instanceof String time ? minute(time) * WorldClock.MINUTE : 0,
                parts.isEmpty() ? WorldCalendar.STANDARD.parts() : parts, weekdays,
                index(weekdays.stream().map(WorldCalendar.Weekday::id).toList(), start.get("weekday")), months,
                index(months.stream().map(WorldCalendar.Month::id).toList(), start.get("month")), number(start.get("day"), 1),
                start.get("year") instanceof Number year ? Integer.valueOf(year.intValue()) : null, events);
    }

    /** Where a named entry is, or 0 for one that is not named. */
    private static int index(List<String> ids, Object id) {
        return id == null ? 0 : ids.indexOf(id);
    }

    /** The name of one entry as each reader is shown it. */
    private static WorldCalendar.Name name(CompiledPack pack, Definition rule, String group, Map<?, ?> entry) {
        return text(pack, rule, "/" + group + "/" + entry.get("id") + "/name");
    }

    /** One text of the rule as each reader is shown it. */
    private static WorldCalendar.Name text(CompiledPack pack, Definition rule, String field) {
        return new WorldCalendar.Name(word(pack, rule, field, "en"), word(pack, rule, field, "it"));
    }

    /** One text of the rule in the wanted language, or in the pack's own. */
    private static WorldCalendar.Word word(CompiledPack pack, Definition rule, String field, String locale) {
        var resolved = pack.localization().resolve(rule.id(), field, locale);
        return new WorldCalendar.Word(resolved.text().strip(), resolved.locale());
    }

    /** The objects of an optional validated list. */
    private static List<Map<?, ?>> entries(Object value) {
        return value instanceof List<?> list ? list.stream().<Map<?, ?>>map(entry -> (Map<?, ?>) entry).toList() : List.of();
    }

    /** A validated integer, or the compiler's default. */
    private static int number(Object value, int fallback) {
        return value instanceof Number number ? number.intValue() : fallback;
    }
}
