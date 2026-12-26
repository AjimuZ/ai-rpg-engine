package org.rpgengine.commands;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.PackCompiler;
import org.rpgengine.content.PackParser;
import org.rpgengine.quests.QuestPredicate;
import org.rpgengine.rules.ClockPack;
import org.rpgengine.rules.WorldCalendar;
import org.rpgengine.rules.WorldClock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Where and when somebody can be met, and what is written down about it (P22.10-D, ADR 0096). No database. */
class MeetingsTest {
    private static final UUID PLAYER = new UUID(0, 10);
    private static final Activities.Hours ALWAYS = new Activities.Hours(WorldCalendar.STANDARD, Set.of(), Set.of());
    /** The standard day with a week of two days, which begins with the first of them. */
    private static final WorldCalendar WEEK = new WorldCalendar(0, WorldCalendar.STANDARD.parts(), List.of(
            new WorldCalendar.Weekday("toil", name("Toil", "Fatica")),
            new WorldCalendar.Weekday("market-day", name("Market Day", "Giorno di mercato"))), 0, List.of(), 0, 1, null);

    /** Construct a stateless fixture. */
    MeetingsTest() { }

    private static WorldCalendar.Name name(String en, String it) {
        return new WorldCalendar.Name(new WorldCalendar.Word(en, "en"), new WorldCalendar.Word(it, "it"));
    }

    private static Meetings.Place place(String name, Activities.Hours hours) {
        var wording = new TopicRules.Wording(name, "en");
        return new Meetings.Place("grove", Map.of("en", wording, "it", wording), hours, null);
    }

    /** Moments as {@code day part}. */
    private static List<String> read(List<Meetings.Slot> slots) {
        return slots.stream().map(slot -> slot.day() + " " + slot.part().id()).toList();
    }

    /** Everything the author wrote reaches the rules, in the author's order. */
    @Test
    void readsWhatTheAuthorWrote() throws Exception {
        var files = ClockPack.dated();
        String npcs = new String(files.get("npcs.json"), StandardCharsets.UTF_8);
        String home = "\"location\":\"trailhead\"";
        assertTrue(npcs.contains(home), "mutation target missing");
        files.put("npcs.json", npcs.replace(home, "\"schedule\":[{\"from\":\"00:00\",\"location\":\"trailhead\"}],\"meetings\":["
                + "{\"place\":\"grove\",\"partsOfDay\":[\"evening\"]},{\"place\":\"camp\",\"when\":{\"visited\":\"camp\"}}]," + home)
                .getBytes(StandardCharsets.UTF_8));
        var meetings = CommandRuleCatalog.from(UUID.randomUUID(), CampaignPackSnapshot.local(new PackCompiler().compile(
                new PackParser().parse(files)))).meetings();
        assertEquals(Set.of("warden"), meetings.keySet());
        var grove = meetings.get("warden").getFirst();
        var camp = meetings.get("warden").getLast();
        assertEquals(List.of("grove", "camp"), List.of(grove.location(), camp.location()));
        assertEquals(new TopicRules.Wording("Lantern Grove", "en"), grove.name().get("it"));
        assertEquals(Set.of("evening"), grove.hours().parts());
        assertNull(grove.when());
        assertInstanceOf(QuestPredicate.class, camp.when());
        assertEquals(Set.of(), camp.hours().parts());

        // The next evening is that of tomorrow, because the one of today has begun.
        long now = 18 * WorldClock.HOUR;
        UUID warden = UUID.randomUUID();
        assertNull(Meetings.slot(grove, new TypedCommand.ArrangeMeeting(warden, "grove", 1, "evening"), now));
        assertEquals(new Meetings.Slot(2, WorldCalendar.STANDARD.parts().get(2), null, WorldClock.DAY + now, WorldClock.DAY + now + 14_400),
                Meetings.slot(grove, new TypedCommand.ArrangeMeeting(warden, "grove", 2, "evening"), now));
        assertNull(Meetings.slot(grove, new TypedCommand.ArrangeMeeting(warden, "grove", 2, "night"), now));
        assertEquals(camp, Meetings.place(meetings.get("warden"), new TypedCommand.ArrangeMeeting(warden, "camp", 2, "evening")));
        assertNull(Meetings.place(meetings.get("warden"), new TypedCommand.ArrangeMeeting(warden, "trailhead", 2, "evening")));
        assertNull(Meetings.place(null, new TypedCommand.ArrangeMeeting(warden, "grove", 2, "evening")));
    }

    /** What has begun is not offered, and neither is what is more than seven days away. The night ends on the next day. */
    @Test
    void offersWhatBeginsWithinAWeek() {
        var slots = Meetings.slots(ALWAYS, 18 * WorldClock.HOUR);
        assertEquals(Meetings.MAX_SLOTS, slots.size());
        assertEquals(List.of("1 night", "2 morning", "2 afternoon", "2 evening", "2 night"), read(slots.subList(0, 5)));
        assertEquals("8 evening", read(slots).getLast(), "exactly seven days ahead");
        assertEquals(new Meetings.Slot(1, WorldCalendar.STANDARD.parts().getLast(), null, 22 * WorldClock.HOUR, 29 * WorldClock.HOUR),
                slots.getFirst());
        assertEquals("1 morning", read(Meetings.slots(ALWAYS, 0)).getFirst(), "the night before has begun");
        assertEquals("7 night", read(Meetings.slots(ALWAYS, 0)).getLast());
    }

    /** A calendar with more parts offers the next ones only. */
    @Test
    void offersABoundedNumber() {
        var parts = IntStream.range(0, 6).mapToObj(index -> new WorldCalendar.Part("p" + index, name("P" + index, "P" + index),
                index * 240)).toList();
        var hours = new Activities.Hours(new WorldCalendar(0, parts, List.of(), 0, List.of(), 0, 1, null), Set.of(), Set.of());
        var slots = Meetings.slots(hours, 0);
        assertEquals(Meetings.MAX_SLOTS, slots.size());
        assertEquals("1 p1", read(slots).getFirst());
        assertEquals("5 p4", read(slots).getLast());
    }

    /** The hours of the author choose the part and the day; a night belongs to the day it begins on. */
    @Test
    void keepsToTheHours() {
        var hours = new Activities.Hours(WEEK, Set.of("night"), Set.of("market-day"));
        var slots = Meetings.slots(hours, 0);
        assertEquals(List.of("2 night", "4 night", "6 night"), read(slots));
        assertEquals("market-day", slots.getFirst().weekday().id());
        assertEquals(2 * WorldClock.DAY + 5 * WorldClock.HOUR, slots.getFirst().until());
    }

    /** Nothing is offered that the clock cannot reach. */
    @Test
    void endsWithTheClock() {
        assertEquals(List.of(), Meetings.slots(ALWAYS, WorldClock.END_SECONDS));
        assertTrue(Meetings.slots(ALWAYS, WorldClock.END_SECONDS - WorldClock.DAY).stream()
                .allMatch(slot -> slot.until() <= WorldClock.END_SECONDS));
    }

    /** The terms say where and when in one line of the campaign's language; a very long name is cut. */
    @Test
    void writesThePlaceAndTheTime() {
        var hours = new Activities.Hours(WEEK, Set.of(), Set.of());
        var night = Meetings.slots(hours, 0).get(7);
        var proposal = new Meetings.Proposal("warden", place("Lantern\nGrove", hours), night, true);
        assertEquals("Meeting: Lantern Grove, day 2 (Market Day), night, from 22:00 to 05:00.", proposal.terms("en"));
        assertEquals("Incontro: Lantern Grove, giorno 2 (Giorno di mercato), notte, dalle 22:00 alle 05:00.", proposal.terms("it"));
        var plain = new Meetings.Proposal("warden", place("\ud83c\udf32".repeat(300), ALWAYS), Meetings.slots(ALWAYS, 0).getFirst(), true);
        assertEquals("Meeting: " + "\ud83c\udf32".repeat(200) + ", day 1, morning, from 05:00 to 12:00.", plain.terms("en"));
        assertEquals("\ud83c\udf32".repeat(200), plain.place().label("it").text(), "the list of actions shows the same name");
    }

    /** Three meetings ahead in all and one with each person; what is promised otherwise takes room only as any promise does. */
    @Test
    void leavesRoomForAFewMeetings() {
        UUID warden = new UUID(0, 11);
        var others = IntStream.range(0, 3).mapToObj(index -> meeting(PLAYER, new UUID(1, index))).toList();
        assertTrue(Meetings.room(List.of(), PLAYER, warden));
        assertTrue(Meetings.room(others.subList(0, 2), PLAYER, warden));
        assertFalse(Meetings.room(others, PLAYER, warden));
        assertFalse(Meetings.room(List.of(meeting(PLAYER, warden)), PLAYER, warden));
        var word = new Promises.Open(UUID.randomUUID(), 0, PLAYER, warden, null, "I will.", "en", null, false);
        assertTrue(Meetings.room(List.of(word, word), PLAYER, warden));
        assertFalse(Meetings.room(List.of(word, word, word), PLAYER, warden), "nobody is promised more than three things");
    }

    private static Promises.Open meeting(UUID debtor, UUID creditor) {
        return new Promises.Open(UUID.randomUUID(), 0, debtor, creditor, "location:grove", "Meeting.", "en", 200L, false,
                new Meetings.Arranged("grove", 100, 200, true));
    }

    /** A meeting is a place with a beginning before its end, and nothing the player says keeps it. */
    @Test
    void isAPromiseTheEngineKeeps() {
        assertThrows(IllegalArgumentException.class, () -> new Meetings.Arranged("grove", 200, 200, true));
        assertEquals("location:far:pack#dock", Meetings.subject("far:pack#dock"));
        assertEquals("far:pack#dock", Meetings.location("location:far:pack#dock"));
        assertEquals(TypedCommand.Promise.Kept.MEETING, meeting(PLAYER, new UUID(0, 11)).kept(Map.of()));
        assertEquals(TypedCommand.Promise.Kept.WORD, Promises.kept(new UUID(0, 11), "location:grove", false, List.of()));
    }
}
