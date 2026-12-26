package org.rpgengine.rules;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * What an adventure calls the days and hours of the {@link WorldClock} (P22.10, ADR 0094): the parts of a day, the days of a week, the
 * months, the moment a playthrough begins at, and what happens on a date. It is a pure reading of the clock and holds no time of its own,
 * so nothing here can move the clock or disagree with it. A day begins at midnight; the last part of a day lasts past midnight until the
 * first one begins.
 *
 * @param start world time a campaign begins at, within its first day
 * @param parts the parts of a day, 2..{@value #MAX_PARTS} in strictly increasing order of their first minute
 * @param weekdays the days of a week in their order, or none
 * @param firstWeekday index in {@code weekdays} of campaign day 1; 0 without weekdays
 * @param months the months of a year in their order, or none
 * @param firstMonth index in {@code months} of campaign day 1; 0 without months
 * @param firstDay day of that month, from 1; 1 without months
 * @param firstYear year of campaign day 1, or null when years are not counted
 * @param events what happens once on a date, in the order it happens; at most {@value #MAX_EVENTS}
 */
public record WorldCalendar(long start, List<Part> parts, List<Weekday> weekdays, int firstWeekday, List<Month> months, int firstMonth,
        int firstDay, Integer firstYear, List<Event> events) {
    /** Most parts of a day, days of a week, months of a year and days of a month; equal to the pack compiler's bounds. */
    public static final int MAX_PARTS = 8;
    public static final int MAX_WEEKDAYS = 14;
    public static final int MAX_MONTHS = 24;
    public static final int MAX_MONTH_DAYS = 400;
    /** Latest year a campaign can begin in. */
    public static final int MAX_YEAR = 99_999;
    /** Longest name of a part, a day or a month. */
    public static final int NAME_MAX = 40;
    /** Most dated events, and the longest name and description of one. */
    public static final int MAX_EVENTS = 64;
    public static final int EVENT_NAME_MAX = 80;
    public static final int EVENT_TEXT_MAX = 400;
    private static final int DAY_MINUTES = (int) (WorldClock.DAY / WorldClock.MINUTE);
    /** The calendar of an adventure that declares none: four parts of the day, days that are only numbered, and a start at midnight. */
    public static final WorldCalendar STANDARD = new WorldCalendar(0, List.of(
            new Part("morning", Name.of("morning", "mattina"), 5 * 60), new Part("afternoon", Name.of("afternoon", "pomeriggio"), 12 * 60),
            new Part("evening", Name.of("evening", "sera"), 18 * 60), new Part("night", Name.of("night", "notte"), 22 * 60)),
            List.of(), 0, List.of(), 0, 1, null);

    /** A calendar on which nothing is written, the shape used before P22.10-B. */
    public WorldCalendar(long start, List<Part> parts, List<Weekday> weekdays, int firstWeekday, List<Month> months, int firstMonth,
            int firstDay, Integer firstYear) {
        this(start, parts, weekdays, firstWeekday, months, firstMonth, firstDay, firstYear, List.of());
    }

    /**
     * Words in one language.
     *
     * @param text the words
     * @param locale the language they are written in, {@code en} or {@code it}
     */
    public record Word(String text, String locale) {
        /** Require both. */
        public Word {
            Objects.requireNonNull(text, "text");
            Objects.requireNonNull(locale, "locale");
        }
    }

    /**
     * A name in both languages; where the author wrote only one, both hold it and say which one it is.
     *
     * @param en what an English reader is shown
     * @param it what an Italian reader is shown
     */
    public record Name(Word en, Word it) {
        /** Require both. */
        public Name {
            Objects.requireNonNull(en, "en");
            Objects.requireNonNull(it, "it");
        }

        /** A name written in both languages. */
        static Name of(String en, String it) {
            return new Name(new Word(en, "en"), new Word(it, "it"));
        }

        /**
         * @param locale {@code en} or {@code it}
         * @return the words for a reader of that language
         */
        public Word in(String locale) {
            return switch (locale) {
                case "en" -> en;
                case "it" -> it;
                default -> throw new IllegalArgumentException("a calendar speaks en or it");
            };
        }
    }

    /**
     * A part of a day.
     *
     * @param id identity in its pack
     * @param name what it is called
     * @param from its first minute of the day, 0..1439
     */
    public record Part(String id, Name name, int from) {
        /** Require a minute of one day. */
        public Part {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            if (from < 0 || from >= DAY_MINUTES) {
                throw new IllegalArgumentException("a part of a day begins within the day");
            }
        }
    }

    /** A day of the week. */
    public record Weekday(String id, Name name) {
        /** Require both. */
        public Weekday {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
        }
    }

    /**
     * A month.
     *
     * @param id identity in its pack
     * @param name what it is called
     * @param days how many days it has, 1..{@value #MAX_MONTH_DAYS}
     */
    public record Month(String id, Name name, int days) {
        /** Require at least a day. */
        public Month {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            if (days < 1 || days > MAX_MONTH_DAYS) {
                throw new IllegalArgumentException("a month has 1.." + MAX_MONTH_DAYS + " days");
            }
        }
    }

    /**
     * A day of the year.
     *
     * @param day day of the month, from 1
     * @param month the month
     * @param year the year, or null when years are not counted
     */
    public record Date(int day, Month month, Integer year) {
    }

    /** When the player is told of a dated event. */
    public enum Announce {
        /** Everybody knows of it: it is listed among what is coming, and told when it happens. */
        BEFORE,
        /** It is told when it happens and not before. */
        THEN,
        /** It is never told; only conditions see that it happened. */
        NEVER;

        /**
         * Read the pack's spelling.
         *
         * @param wire a validated word
         * @return the constant
         */
        public static Announce of(String wire) {
            return valueOf(wire.toUpperCase(Locale.ROOT));
        }
    }

    /**
     * Something that happens once, at a fixed moment, whatever the player does.
     *
     * @param id identity in its pack
     * @param at world time it happens at, after the campaign has begun
     * @param announce when the player is told
     * @param name what it is called
     * @param description what happens, in the author's words, or null
     * @param place canonical ID of the public place where it happens, or null
     */
    public record Event(String id, long at, Announce announce, Name name, Name description, String place) {
        /** Require a moment of the clock and everything but the description and the place. */
        public Event {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(announce, "announce");
            Objects.requireNonNull(name, "name");
            WorldClock.read(at);
        }
    }

    /** Freeze the lists and require a calendar that names every moment in exactly one way. */
    public WorldCalendar {
        parts = List.copyOf(parts);
        weekdays = List.copyOf(weekdays);
        months = List.copyOf(months);
        events = List.copyOf(events);
        if (start < 0 || start >= WorldClock.DAY) {
            throw new IllegalArgumentException("a campaign begins within its first day");
        }
        if (parts.size() < 2 || parts.size() > MAX_PARTS || weekdays.size() > MAX_WEEKDAYS || months.size() > MAX_MONTHS
                || events.size() > MAX_EVENTS) {
            throw new IllegalArgumentException("a calendar is out of bounds");
        }
        for (int index = 1; index < parts.size(); index++) {
            if (parts.get(index).from() <= parts.get(index - 1).from()) {
                throw new IllegalArgumentException("parts of a day begin in strictly increasing order");
            }
        }
        distinct(parts.stream().map(Part::id).toList());
        distinct(weekdays.stream().map(Weekday::id).toList());
        distinct(months.stream().map(Month::id).toList());
        distinct(events.stream().map(Event::id).toList());
        long previous = start + 1;
        for (Event event : events) {
            if (event.at() < previous) {
                throw new IllegalArgumentException("dated events happen after the start and are listed in order");
            }
            previous = event.at();
        }
        if (firstWeekday < 0 || firstWeekday >= Math.max(1, weekdays.size()) || firstMonth < 0
                || firstMonth >= Math.max(1, months.size()) || firstDay < 1
                || firstDay > (months.isEmpty() ? 1 : months.get(firstMonth).days())
                || firstYear != null && (months.isEmpty() || firstYear < 0 || firstYear > MAX_YEAR)) {
            throw new IllegalArgumentException("the first day is not in the calendar");
        }
    }

    /** An identity names one thing. */
    private static void distinct(List<String> ids) {
        if (new HashSet<>(ids).size() != ids.size()) {
            throw new IllegalArgumentException("a calendar names one thing twice");
        }
    }

    /**
     * Which part of the day it is.
     *
     * @param seconds world time
     * @return the part in force
     */
    public Part part(long seconds) {
        int minute = (int) (WorldClock.read(seconds).seconds() % WorldClock.DAY / WorldClock.MINUTE);
        // Before the first part of today begins, the last one of yesterday still lasts.
        Part now = parts.getLast();
        for (Part part : parts) {
            if (part.from() > minute) {
                break;
            }
            now = part;
        }
        return now;
    }

    /**
     * Which day of the week it is.
     *
     * @param seconds world time
     * @return the day, or null when the calendar has no week
     */
    public Weekday weekday(long seconds) {
        return weekdays.isEmpty() ? null
                : weekdays.get((int) ((firstWeekday + WorldClock.read(seconds).day() - 1) % weekdays.size()));
    }

    /**
     * Which day of the year it is.
     *
     * @param seconds world time
     * @return the date, or null when the calendar has no months
     */
    public Date date(long seconds) {
        if (months.isEmpty()) {
            return null;
        }
        long length = months.stream().mapToLong(Month::days).sum();
        long passed = WorldClock.read(seconds).day() - 1 + firstDay - 1;
        for (int index = 0; index < firstMonth; index++) {
            passed += months.get(index).days();
        }
        long left = passed % length;
        int month = 0;
        while (left >= months.get(month).days()) {
            left -= months.get(month++).days();
        }
        return new Date((int) left + 1, months.get(month), firstYear == null ? null : Math.toIntExact(firstYear + passed / length));
    }

    /**
     * Time a campaign has lasted.
     *
     * @param seconds world time
     * @return seconds since the campaign began, 0 before
     */
    public long elapsed(long seconds) {
        return Math.max(0, seconds - start);
    }

    /**
     * What has happened and still has to be told.
     *
     * @param seconds world time
     * @param told identities of the events already told
     * @return the events in the order they happened, without those nobody is ever told of
     */
    public List<Event> due(long seconds, Set<String> told) {
        return events.stream().filter(event -> event.at() <= seconds && event.announce() != Announce.NEVER && !told.contains(event.id()))
                .toList();
    }

    /**
     * What everybody knows to be coming.
     *
     * @param seconds world time
     * @return the events announced beforehand that have not happened yet, the next one first
     */
    public List<Event> ahead(long seconds) {
        return events.stream().filter(event -> event.at() > seconds && event.announce() == Announce.BEFORE).toList();
    }
}
