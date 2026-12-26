package org.rpgengine.commands;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a compiled activity says: its words, its place, its hours and its limit (P22.10-C, ADR 0095). No database. */
class ActivitiesTest {
    /** Construct a stateless fixture. */
    ActivitiesTest() { }

    /** The activities of {@link ClockPack#busy()}, with one text of one file replaced. */
    private static Map<String, Activities.Activity> activities(String from, String to) throws Exception {
        var files = ClockPack.busy();
        String rules = new String(files.get("rules.json"), StandardCharsets.UTF_8);
        assertTrue(rules.contains(from), from);
        files.put("rules.json", rules.replace(from, to).getBytes(StandardCharsets.UTF_8));
        return CommandRuleCatalog.from(UUID.randomUUID(), CampaignPackSnapshot.local(new PackCompiler().compile(
                new PackParser().parse(files)))).activities();
    }

    /** Everything the author wrote reaches the rules; what has no translation says which language it is in. */
    @Test
    void readsWhatTheAuthorWrote() throws Exception {
        var activities = activities("Sweep the Yard", "Sweep the Yard");
        assertEquals(Set.of("sweep", "read-stars", "whistle"), activities.keySet());
        var sweep = activities.get("sweep");
        assertEquals(new TopicRules.Wording("Sweep the Yard", "en"), sweep.name().get("it"));
        assertEquals(new TopicRules.Wording("You sweep the yard by lantern light.", "en"), sweep.description().get("en"));
        assertEquals(WorldClock.HOUR, sweep.seconds());
        assertEquals("trailhead", sweep.place());
        assertEquals(new Activities.Limit(2, Activities.Every.DAY), sweep.limit());
        assertEquals(Map.of("vigor", 2), sweep.contract().costs());
        assertEquals(1, sweep.contract().effects().size());
        var stars = activities.get("read-stars");
        assertEquals(Map.of("coin", 5), stars.items());
        assertEquals(Map.of(), stars.description());
        assertEquals(new Activities.Limit(1, Activities.Every.CAMPAIGN), stars.limit());
        assertNull(activities.get("whistle").limit());
        assertEquals(List.of(new QuestPredicate.TimesDone("sweep")), activities.get("whistle").when().nodes()
                .filter(QuestPredicate.TimesDone.class::isInstance).toList());
    }

    /** One place, the places with a tag, or everywhere. */
    @Test
    void knowsItsPlaces() throws Exception {
        var activities = activities("Sweep the Yard", "Sweep the Yard");
        var wild = new CommandRuleCatalog.Location(true, Set.of(), Map.of(), Set.of("wild"));
        var plain = new CommandRuleCatalog.Location(true, Set.of(), Map.of(), Set.of());
        assertTrue(activities.get("sweep").at("trailhead", plain));
        assertFalse(activities.get("sweep").at("camp", wild));
        assertTrue(activities.get("read-stars").at("camp", wild));
        assertFalse(activities.get("read-stars").at("grove", plain));
        assertFalse(activities.get("read-stars").at("lost", null));
        assertTrue(activities.get("whistle").at("grove", plain));
    }

    /** An activity begins in its parts of the day and on its days; what is not named does not matter. Names keep the order of a day. */
    @Test
    void knowsItsHours() throws Exception {
        var hours = activities("\"partsOfDay\":[\"evening\"]", "\"partsOfDay\":[\"night\",\"evening\"]").get("sweep").hours();
        assertTrue(hours.open(18 * WorldClock.HOUR));
        assertTrue(hours.open(WorldClock.DAY + 4 * WorldClock.HOUR));
        assertFalse(hours.open(5 * WorldClock.HOUR));
        assertEquals(List.of("evening", "night"), hours.partNames().stream().map(name -> name.in("en").text()).toList());
        assertEquals(List.of(), hours.weekdayNames());
        var week = List.of(new WorldCalendar.Weekday("toil", name("Toil", "Fatica")),
                new WorldCalendar.Weekday("market-day", name("Market Day", "Giorno di mercato")));
        var market = new Activities.Hours(new WorldCalendar(0, WorldCalendar.STANDARD.parts(), week, 0, List.of(), 0, 1, null), Set.of(),
                Set.of("market-day"));
        assertFalse(market.open(0));
        assertTrue(market.open(WorldClock.DAY));
        assertEquals(List.of("Giorno di mercato"), market.weekdayNames().stream().map(name -> name.in("it").text()).toList());
    }

    private static WorldCalendar.Name name(String en, String it) {
        return new WorldCalendar.Name(new WorldCalendar.Word(en, "en"), new WorldCalendar.Word(it, "it"));
    }

    /** A limit allows something, and the authored word for its span is one of two. */
    @Test
    void refusesLimitsWithoutMeaning() {
        assertThrows(IllegalArgumentException.class, () -> new Activities.Limit(0, Activities.Every.DAY));
        assertThrows(NullPointerException.class, () -> new Activities.Limit(1, null));
        assertThrows(IllegalArgumentException.class, () -> Activities.Every.of("week"));
        for (var every : Activities.Every.values()) {
            assertEquals(every, Activities.Every.of(every.token()));
        }
    }
}
