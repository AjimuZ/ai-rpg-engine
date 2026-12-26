package org.rpgengine.content;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.rpgengine.quests.QuestPredicate;
import org.rpgengine.quests.QuestRules;
import org.rpgengine.rules.WorldCalendar;
import org.rpgengine.rules.WorldClock;

/** The calendar a pack declares and the conditions written against it (P22.10, ADR 0094). */
class CalendarPackTest {
    private static final String START =
            "\"start\":{\"time\":\"18:30\",\"weekday\":\"market-day\",\"month\":\"frost\",\"day\":3,\"year\":412}";
    private static final String PARTS = "\"partsOfDay\":[{\"id\":\"day\",\"name\":\"Day\",\"from\":\"06:00\"},"
            + "{\"id\":\"dusk\",\"name\":\"Dusk\",\"from\":\"18:00\"},{\"id\":\"dark\",\"name\":\"Dark\",\"from\":\"21:00\"}]";
    private static final String WEEK = "\"weekdays\":[{\"id\":\"toil\",\"name\":\"Toil\"},{\"id\":\"market-day\",\"name\":\"Market Day\"}]";
    private static final String MONTHS = "\"months\":[{\"id\":\"thaw\",\"name\":\"Thaw\",\"days\":30},"
            + "{\"id\":\"frost\",\"name\":\"Frost\",\"days\":28}]";
    private static final String FULL = START + "," + PARTS + "," + WEEK + "," + MONTHS;
    private static final String EVENTS = "\"events\":[{\"id\":\"tide\",\"name\":\"Low Tide\",\"day\":2,\"announce\":\"never\"},"
            + "{\"id\":\"night-market\",\"name\":\"Night Market\",\"description\":\"Stalls open by lantern light.\",\"day\":1,"
            + "\"time\":\"20:00\",\"place\":\"market\"},{\"id\":\"comet\",\"name\":\"The Comet\",\"day\":2,\"announce\":\"then\"}]";

    /** Construct the stateless fixture. */
    CalendarPackTest() { }

    /** The reference pack with this calendar rule, a quest that waits for a condition when there is one, and an Italian overlay. */
    private static Map<String, String> files(String calendar, String condition, String overlay) {
        var files = new LinkedHashMap<>(PackCompilerTest.sources());
        String rules = files.get("rules.json");
        if (calendar != null) {
            files.put("rules.json", rules.substring(0, rules.lastIndexOf("]}")) + ",{\"id\":\"rules.calendar\",\"kind\":\"rule\",\"data\":"
                    + "{\"ruleType\":\"calendar\"" + (calendar.isEmpty() ? "" : "," + calendar) + "}}]}");
        }
        String manifest = files.get("adventure.json");
        String added = "";
        if (condition != null) {
            added += "{\"path\":\"quests.json\",\"category\":\"quests\"},";
            files.put("quests.json", PackCompilerTest.envelope("""
                    {"id":"ferry","kind":"quest","data":{"name":"Ferry","summary":"Cross the bay.","issuer":"keeper",
                    "availableWhen":%s,"objectives":[{"id":"rope","description":"Get rope.","when":{"possesses":{"item":"rope"}}}],
                    "outcomes":[{"id":"done","kind":"success","when":{"objective":{"quest":"ferry","id":"rope"}}}]}}"""
                    .formatted(condition)));
        }
        if (overlay != null) {
            added += "{\"path\":\"it.json\",\"category\":\"localization\"},";
            files.put("it.json", "{\"schemaVersion\":1,\"entries\":[" + overlay + "]}");
            manifest = manifest.replace("\"modules\":[]", "\"modules\":[],\"localizations\":{\"it\":[\"it.json\"]}");
        }
        files.put("adventure.json", manifest.replace("{\"path\":\"generation.json\"", added + "{\"path\":\"generation.json\""));
        return files;
    }

    private static CompiledPack compile(Map<String, String> files) {
        var bytes = new LinkedHashMap<String, byte[]>();
        files.forEach((path, text) -> bytes.put(path, text.replace("__DEPENDENCIES__", "").getBytes(StandardCharsets.UTF_8)));
        return new PackCompiler().compile(new PackParser().parse(bytes));
    }

    private static CompiledPack calendar(String calendar) {
        return compile(files(calendar, null, null));
    }

    private static String refused(String calendar) {
        return assertThrows(PackException.class, () -> calendar(calendar), calendar).code();
    }

    private static String condition(String calendar, String condition) {
        return assertThrows(PackException.class, () -> compile(files(calendar, condition, null)), condition).code();
    }

    /** The whole calendar reaches the campaign, in the language of each reader; a name nobody translated says which language it is in. */
    @Test
    void readsADeclaredCalendar() {
        var pack = compile(files(FULL, null, "{\"id\":\"rules.calendar\",\"field\":\"/partsOfDay/dusk/name\",\"text\":\"Imbrunire\"}"));
        var snapshot = CampaignPackSnapshot.local(pack);
        var calendar = CampaignCalendar.of(snapshot);
        assertTrue(CampaignCalendar.declared(snapshot));
        assertEquals(18 * WorldClock.HOUR + 30 * WorldClock.MINUTE, calendar.start());
        assertEquals("dusk", calendar.part(calendar.start()).id());
        assertEquals(new WorldCalendar.Word("Imbrunire", "it"), calendar.part(calendar.start()).name().in("it"));
        assertEquals(new WorldCalendar.Word("Market Day", "en"), calendar.weekday(calendar.start()).name().in("it"));
        assertEquals("market-day", calendar.weekday(0).id());
        var date = calendar.date(0);
        assertEquals("3 frost 412", date.day() + " " + date.month().id() + " " + date.year());
        assertEquals("1 thaw 413", calendar.date(26 * WorldClock.DAY).day() + " " + calendar.date(26 * WorldClock.DAY).month().id() + " "
                + calendar.date(26 * WorldClock.DAY).year());
    }

    /** Every part of a calendar is optional; what is left out keeps the engine's reading, and a pack without one is as before. */
    @Test
    void whatIsLeftOutKeepsTheEnginesReading() {
        assertSame(WorldCalendar.STANDARD, CampaignCalendar.of(CampaignPackSnapshot.local(calendar(null))));
        assertFalse(CampaignCalendar.declared(CampaignPackSnapshot.local(calendar(null))));
        var late = CampaignCalendar.of(CampaignPackSnapshot.local(calendar("\"start\":{\"time\":\"22:00\"}")));
        assertEquals(22 * WorldClock.HOUR, late.start());
        assertEquals(WorldCalendar.STANDARD.parts(), late.parts());
        assertEquals("toil", CampaignCalendar.own(calendar(WEEK)).weekday(0).id(),
                "a week begins with its first day unless it says otherwise");
        assertEquals("thaw", CampaignCalendar.own(calendar(MONTHS)).date(0).month().id());
        for (String part : List.of(PARTS, WEEK, MONTHS, "\"start\":{\"time\":\"18:30\"}")) {
            assertNotNull(calendar(part), part);
        }
    }

    /** A calendar says each thing once, in order and within bounds, and begins on a day it has. */
    @Test
    void refusesACalendarThatDoesNotHold() {
        assertEquals("SCHEMA", refused(""));
        assertEquals("SCHEMA", refused("\"partsOfDay\":[{\"id\":\"day\",\"name\":\"Day\",\"from\":\"06:00\"}]"));
        assertEquals("SCHEMA", refused(PARTS.replace("21:00", "24:00")));
        assertEquals("SCHEMA", refused(PARTS.replace("\"Dusk\"", "\"" + "d".repeat(WorldCalendar.NAME_MAX + 1) + "\"")));
        assertEquals("SCHEMA", refused(MONTHS.replace("28", "401")));
        assertEquals("SCHEMA", refused(FULL.replace("\"day\":3", "\"day\":29")));
        assertEquals("SCHEMA", refused(FULL.replace("\"year\":412", "\"year\":-1")));
        assertEquals("SCHEMA", refused(FULL.replace("\"year\":412", "\"era\":412")));
        assertEquals("DUPLICATE", refused(PARTS.replace("\"id\":\"dark\"", "\"id\":\"dusk\"")));
        assertEquals("DUPLICATE", refused(WEEK.replace("market-day", "toil")));
        assertEquals("DUPLICATE", refused(MONTHS.replace("frost", "thaw")));
        assertEquals("CONSTRAINT_CONFLICT", refused(PARTS.replace("21:00", "18:00")));
        assertEquals("CONSTRAINT_CONFLICT", refused("\"start\":{\"day\":2}"));
        assertEquals("CONSTRAINT_CONFLICT", refused("\"start\":{\"year\":412}"));
        assertEquals("SCHEMA", refused("\"start\":{}"), "a start that names nothing says nothing");
        assertEquals("SCHEMA", refused(WEEK + ",\"start\":{}"));
        assertEquals("REFERENCE_UNKNOWN", refused(FULL.replace("\"weekday\":\"market-day\"", "\"weekday\":\"feast\"")));
        assertEquals("REFERENCE_UNKNOWN", refused(FULL.replace("\"month\":\"frost\"", "\"month\":\"harvest\"")));
        assertEquals("REFERENCE_UNKNOWN", refused("\"start\":{\"weekday\":\"toil\"}"));
        var twice = files(WEEK, null, null);
        String rules = twice.get("rules.json");
        twice.put("rules.json", rules.substring(0, rules.lastIndexOf("]}")) + ",{\"id\":\"rules.other\",\"kind\":\"rule\",\"data\":"
                + "{\"ruleType\":\"calendar\"," + MONTHS + "}}]}");
        assertEquals("DUPLICATE", assertThrows(PackException.class, () -> compile(twice)).code());
        assertEquals("SCHEMA", assertThrows(PackException.class, () -> compile(files(WEEK, null, "{\"id\":\"rules.calendar\",\"field\":"
                + "\"/weekdays/toil/name\",\"text\":\"" + "d".repeat(WorldCalendar.NAME_MAX + 1) + "\"}"))).code());
    }

    /** Dated events reach the campaign in the order they happen, with their words in both languages and a place by its canonical ID. */
    @Test
    void readsDatedEvents() {
        var pack = compile(files("\"start\":{\"time\":\"18:30\"}," + EVENTS, null,
                "{\"id\":\"rules.calendar\",\"field\":\"/events/night-market/name\",\"text\":\"Mercato notturno\"}"));
        var events = CampaignCalendar.of(CampaignPackSnapshot.local(pack)).events();
        assertEquals(List.of("night-market", "tide", "comet"), events.stream().map(WorldCalendar.Event::id).toList(),
                "the author's order decides between events of one moment");
        var words = new WorldCalendar.Word("Stalls open by lantern light.", "en");
        assertEquals(new WorldCalendar.Event("night-market", 20 * WorldClock.HOUR, WorldCalendar.Announce.BEFORE,
                new WorldCalendar.Name(new WorldCalendar.Word("Night Market", "en"), new WorldCalendar.Word("Mercato notturno", "it")),
                new WorldCalendar.Name(words, words), "market"), events.getFirst());
        assertEquals(List.of(WorldClock.DAY, WorldClock.DAY), events.stream().skip(1).map(WorldCalendar.Event::at).toList());
        assertEquals(List.of(WorldCalendar.Announce.NEVER, WorldCalendar.Announce.THEN),
                events.stream().skip(1).map(WorldCalendar.Event::announce).toList());
        assertNull(CampaignCalendar.own(pack).events().getFirst().place(), "a pack alone does not know the canonical ID");
        // Only what is announced beforehand is public text; the rest is known when it happens, or never.
        assertEquals(List.of("public", "secret", "secret"), events.stream().map(event -> pack.localization().resolve("rules.calendar",
                "/events/" + event.id() + "/name", "en").visibility()).toList());
        assertNotNull(calendar(EVENTS), "dates alone are a calendar");
    }

    /** A date names one thing, after the start, within the clock, and the player is never told of a secret place. */
    @Test
    void refusesDatedEventsThatDoNotHold() {
        assertEquals("SCHEMA", refused("\"events\":[]"));
        assertEquals("SCHEMA", refused(EVENTS.replace("\"day\":1", "\"day\":0")));
        assertEquals("SCHEMA", refused(EVENTS.replace("\"day\":1", "\"day\":36526")));
        assertEquals("SCHEMA", refused(EVENTS.replace("20:00", "24:00")));
        assertEquals("SCHEMA", refused(EVENTS.replace("\"then\"", "\"later\"")));
        assertEquals("SCHEMA", refused(EVENTS.replace("The Comet", "c".repeat(WorldCalendar.EVENT_NAME_MAX + 1))));
        assertEquals("SCHEMA", refused(EVENTS.replace("Stalls open", "s".repeat(WorldCalendar.EVENT_TEXT_MAX))));
        assertEquals("DUPLICATE", refused(EVENTS.replace("\"comet\"", "\"tide\"")));
        assertEquals("REFERENCE_UNKNOWN", refused(EVENTS.replace("\"market\"", "\"nowhere\"")));
        assertEquals("CONSTRAINT_CONFLICT", refused("\"start\":{\"time\":\"20:00\"}," + EVENTS));
        assertEquals("CONSTRAINT_CONFLICT", refused("\"events\":[{\"id\":\"dawn\",\"name\":\"Dawn\",\"day\":1}]"));
        assertEquals("SCHEMA", assertThrows(PackException.class, () -> compile(files(EVENTS, null, "{\"id\":\"rules.calendar\",\"field\":"
                + "\"/events/comet/name\",\"text\":\"" + "c".repeat(WorldCalendar.EVENT_NAME_MAX + 1) + "\"}"))).code());
        for (String announce : List.of("before", "then", "never")) {
            var files = files(EVENTS.replace("\"place\"", "\"announce\":\"" + announce + "\",\"place\""), null, null);
            files.put("world.json", files.get("world.json").replace("\"description\":\"Stalls.\"",
                    "\"description\":\"Stalls.\",\"knowledge\":\"secret\""));
            if (announce.equals("never")) {
                assertNull(CampaignCalendar.of(CampaignPackSnapshot.local(compile(files))).events().getFirst().place());
            } else {
                assertEquals("CONSTRAINT_CONFLICT", assertThrows(PackException.class, () -> compile(files), announce).code());
            }
        }
    }

    /** A condition can only name what the pack's own calendar has; the engine's parts of the day need no calendar. */
    @Test
    void conditionsNameTheOwnCalendar() {
        assertNotNull(compile(files(null, "{\"partOfDay\":\"evening\"}", null)));
        assertNotNull(compile(files(FULL, "{\"all\":[{\"partOfDay\":\"dusk\"},{\"weekday\":\"toil\"}]}", null)));
        assertNotNull(compile(files(WEEK, "{\"partOfDay\":\"night\"}", null)));
        assertEquals("REFERENCE_UNKNOWN", condition(FULL, "{\"partOfDay\":\"evening\"}"));
        assertEquals("REFERENCE_UNKNOWN", condition(FULL, "{\"weekday\":\"feast\"}"));
        assertEquals("REFERENCE_UNKNOWN", condition(null, "{\"weekday\":\"toil\"}"));
        assertNotNull(compile(files(EVENTS, "{\"happened\":\"tide\"}", null)));
        assertEquals("REFERENCE_UNKNOWN", condition(EVENTS, "{\"happened\":\"flood\"}"));
        assertEquals("REFERENCE_UNKNOWN", condition(FULL, "{\"happened\":\"tide\"}"));
        assertEquals("SCHEMA", condition(FULL, "{\"partOfDay\":3}"));
        assertEquals("SCHEMA", condition(FULL, "{\"ge\":[{\"weekday\":\"toil\"},1]}"));
    }

    /** What the ferry quest waits for, as the campaign reads it. */
    private static QuestPredicate when(String calendar, String condition) {
        return QuestRules.from(CampaignPackSnapshot.local(compile(files(calendar, condition, null)))).quests().get("ferry").availableWhen();
    }

    /** Elapsed time is counted from the start the calendar sets, and the names of hours and days read the clock itself. */
    @Test
    void conditionsReadTheClock() {
        assertEquals(new QuestPredicate.WorldTime("hours", 66_600), when(FULL, "{\"ge\":[{\"worldTime\":\"hours\"},8]}").nodes()
                .filter(node -> node instanceof QuestPredicate.WorldTime).findFirst().orElseThrow());
        assertEquals(new QuestPredicate.PartOfDay(18 * 60, 21 * 60), when(FULL, "{\"partOfDay\":\"dusk\"}"));
        assertEquals(new QuestPredicate.PartOfDay(21 * 60, 6 * 60), when(FULL, "{\"partOfDay\":\"dark\"}"));
        assertEquals(new QuestPredicate.PartOfDay(22 * 60, 5 * 60), when(null, "{\"partOfDay\":\"night\"}"));
        assertEquals(new QuestPredicate.Weekday(1, 2), when(FULL, "{\"weekday\":\"toil\"}"));
        assertEquals(new QuestPredicate.Weekday(0, 2), when(FULL, "{\"weekday\":\"market-day\"}"));
        assertEquals(new QuestPredicate.Happened(WorldClock.DAY), when(EVENTS, "{\"happened\":\"tide\"}"));
    }
}
