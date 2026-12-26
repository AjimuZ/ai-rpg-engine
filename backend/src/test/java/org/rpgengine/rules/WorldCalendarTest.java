package org.rpgengine.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Set;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;

/** Pure reading of the world clock in the words of a calendar (P22.10, ADR 0094). */
class WorldCalendarTest {
    private static final long HOUR = WorldClock.HOUR;
    private static final long DAY = WorldClock.DAY;
    /** Two parts of a day, a week of three days that begins with its second one, and a year of 5 days that begins on 2 Frost 7. */
    private static final WorldCalendar FORD = new WorldCalendar(18 * HOUR, List.of(part("light", 6), part("dark", 20)),
            List.of(day("market"), day("rest"), day("toil")), 1, List.of(month("thaw", 3), month("frost", 2)), 1, 2, 7);

    /** Construct the stateless fixture. */
    WorldCalendarTest() { }

    private static WorldCalendar.Part part(String id, int hour) {
        return new WorldCalendar.Part(id, WorldCalendar.Name.of(id, id), hour * 60);
    }

    private static WorldCalendar.Weekday day(String id) {
        return new WorldCalendar.Weekday(id, WorldCalendar.Name.of(id, id));
    }

    private static WorldCalendar.Month month(String id, int days) {
        return new WorldCalendar.Month(id, WorldCalendar.Name.of(id, id), days);
    }

    /** Without a calendar an hour has the four parts the narration always used, and a day has only its number. */
    @Test
    void theStandardCalendarNamesOnlyPartsOfTheDay() {
        assertEquals(List.of("night", "night", "morning", "morning", "afternoon", "evening", "night"), LongStream.of(0, 5 * HOUR - 1,
                5 * HOUR, 12 * HOUR - 1, 12 * HOUR, 18 * HOUR, 22 * HOUR).mapToObj(at -> WorldCalendar.STANDARD.part(at).id()).toList());
        assertNull(WorldCalendar.STANDARD.weekday(9 * DAY));
        assertNull(WorldCalendar.STANDARD.date(9 * DAY));
        assertEquals(0, WorldCalendar.STANDARD.start());
        assertEquals("pomeriggio", WorldCalendar.STANDARD.part(13 * HOUR).name().in("it").text());
        assertThrows(IllegalArgumentException.class, () -> WorldCalendar.STANDARD.part(0).name().in("fr"));
    }

    /** The last part of a day lasts past midnight until the first one begins. */
    @Test
    void theLastPartWrapsPastMidnight() {
        assertEquals(List.of("dark", "light", "light", "dark"), LongStream.of(DAY, DAY + 6 * HOUR, DAY + 20 * HOUR - 1, DAY + 20 * HOUR)
                .mapToObj(at -> FORD.part(at).id()).toList());
    }

    /** The week and the year go round from the day the campaign began on, and a new year begins after the last month. */
    @Test
    void daysAndDatesGoRound() {
        assertEquals(List.of("rest", "toil", "market", "rest"),
                LongStream.range(0, 4).mapToObj(day -> FORD.weekday(day * DAY).id()).toList());
        assertEquals(List.of("2 frost 7", "1 thaw 8", "2 thaw 8", "3 thaw 8", "1 frost 8", "2 frost 8", "1 thaw 9"),
                LongStream.range(0, 7).mapToObj(day -> FORD.date(day * DAY + 23 * HOUR))
                        .map(date -> date.day() + " " + date.month().id() + " " + date.year()).toList());
        var uncounted = new WorldCalendar(0, FORD.parts(), List.of(), 0, FORD.months(), 0, 1, null);
        assertNull(uncounted.date(DAY).year());
        assertEquals("thaw", uncounted.date(DAY).month().id());
        assertEquals(new WorldCalendar.Date(2, FORD.months().get(1), 7_312), FORD.date(WorldClock.END_SECONDS),
                "the far end of the clock has a date too");
    }

    /** Time played is counted from the start; the hours before it never happened. */
    @Test
    void playedTimeBeginsAtTheStart() {
        assertEquals(List.of(0L, 0L, HOUR), LongStream.of(0, 18 * HOUR, 19 * HOUR).mapToObj(FORD::elapsed).toList());
    }

    private static WorldCalendar.Event event(String id, long at, WorldCalendar.Announce announce) {
        return new WorldCalendar.Event(id, at, announce, WorldCalendar.Name.of(id, id), null, null);
    }

    private static WorldCalendar dated(WorldCalendar.Event... events) {
        return new WorldCalendar(18 * HOUR, FORD.parts(), List.of(), 0, List.of(), 0, 1, null, List.of(events));
    }

    private static List<String> ids(List<WorldCalendar.Event> events) {
        return events.stream().map(WorldCalendar.Event::id).toList();
    }

    /**
     * What happened and was not told is due, however late it is; only what everybody knows of is ahead. What is never told is neither
     * (P22.10-B).
     */
    @Test
    void datedEventsAreAheadAndThenDue() {
        var calendar = dated(event("bell", 20 * HOUR, WorldCalendar.Announce.BEFORE), event("tide", DAY, WorldCalendar.Announce.NEVER),
                event("comet", DAY, WorldCalendar.Announce.THEN), event("feast", 3 * DAY, WorldCalendar.Announce.BEFORE));
        assertEquals(List.of(), calendar.due(20 * HOUR - 1, Set.of()));
        assertEquals(List.of("bell"), ids(calendar.due(20 * HOUR, Set.of())));
        assertEquals(List.of("bell", "comet", "feast"), ids(calendar.due(400 * DAY, Set.of())));
        assertEquals(List.of("comet"), ids(calendar.due(DAY, Set.of("bell"))));
        assertEquals(List.of("bell", "feast"), ids(calendar.ahead(18 * HOUR)));
        assertEquals(List.of("feast"), ids(calendar.ahead(20 * HOUR)), "what happens now is not ahead any more");
        assertEquals(List.of(), calendar.ahead(3 * DAY));
        assertEquals(List.of(), WorldCalendar.STANDARD.due(WorldClock.END_SECONDS, Set.of()));
    }

    /** A date has to come after the start, and the list is in the order things happen. */
    @Test
    void refusesDatesThatDoNotHold() {
        var then = WorldCalendar.Announce.THEN;
        assertThrows(IllegalArgumentException.class, () -> dated(event("bell", 18 * HOUR, then)));
        assertThrows(IllegalArgumentException.class, () -> dated(event("bell", DAY, then), event("tide", DAY - 1, then)));
        assertThrows(IllegalArgumentException.class, () -> dated(event("bell", DAY, then), event("bell", DAY, then)));
        assertThrows(IllegalArgumentException.class, () -> event("bell", WorldClock.END_SECONDS + 1, then));
        assertThrows(IllegalArgumentException.class, () -> dated(LongStream.rangeClosed(0, WorldCalendar.MAX_EVENTS)
                .mapToObj(index -> event("bell-" + index, DAY + index, then)).toArray(WorldCalendar.Event[]::new)));
    }

    /** A calendar that could name a moment in two ways, or a first day it does not have, is refused. */
    @Test
    void refusesAnAmbiguousCalendar() {
        var parts = FORD.parts();
        List<Runnable> broken = List.of(
                () -> new WorldCalendar(DAY, parts, List.of(), 0, List.of(), 0, 1, null),
                () -> new WorldCalendar(0, parts.subList(0, 1), List.of(), 0, List.of(), 0, 1, null),
                () -> new WorldCalendar(0, parts.reversed(), List.of(), 0, List.of(), 0, 1, null),
                () -> new WorldCalendar(0, List.of(part("a", 1), part("a", 2)), List.of(), 0, List.of(), 0, 1, null),
                () -> new WorldCalendar(0, parts, List.of(day("a"), day("b")), 2, List.of(), 0, 1, null),
                () -> new WorldCalendar(0, parts, List.of(), 1, List.of(), 0, 1, null),
                () -> new WorldCalendar(0, parts, List.of(), 0, List.of(month("a", 3)), 0, 4, null),
                () -> new WorldCalendar(0, parts, List.of(), 0, List.of(), 0, 2, null),
                () -> new WorldCalendar(0, parts, List.of(), 0, List.of(), 0, 1, 7),
                () -> month("a", 0), () -> part("a", 24));
        for (int index = 0; index < broken.size(); index++) {
            assertThrows(IllegalArgumentException.class, broken.get(index)::run, "calendar " + index);
        }
    }
}
