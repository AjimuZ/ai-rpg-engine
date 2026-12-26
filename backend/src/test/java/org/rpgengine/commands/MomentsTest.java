package org.rpgengine.commands;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.commands.Moments.Appointment;
import org.rpgengine.commands.Moments.Past;
import org.rpgengine.commands.Moments.Person;
import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.PackCompiler;
import org.rpgengine.content.PackParser;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentStatus;
import org.rpgengine.quests.QuestPredicate;
import org.rpgengine.quests.QuestStatus;
import org.rpgengine.quests.SocialFacts;
import org.rpgengine.rules.ClockPack;
import org.rpgengine.rules.WorldCalendar;
import org.rpgengine.rules.WorldClock;
import org.rpgengine.world.LifeStatus;
import org.rpgengine.world.NpcSchedule;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a compiled moment says, which one begins, and who is there for it (P22.11, ADR 0097). No database. */
class MomentsTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final long EVENING = 18 * WorldClock.HOUR;
    /**
     * The gate needs the warden at the trailhead in the evening, after the yard was swept. The howl asks too, in any sheltered place, and
     * the gust only tells, there as well.
     */
    private static final String MOMENTS = """
            {"schemaVersion":1,"definitions":[
            {"id":"howl","kind":"anchor","data":{"name":"A Howl","opening":"Something howls.","locationTag":"shelter",
              "choices":[{"id":"listen","text":"Listen.","outcome":"It is far away."}]}},
            {"id":"gust","kind":"anchor","data":{"name":"A Gust","opening":"The wind turns.","locationTag":"shelter"}},
            {"id":"gate","kind":"anchor","data":{"name":"At the Gate","opening":"The warden lifts a lantern.","with":["warden"],
              "place":"trailhead","partsOfDay":["evening"],"when":{"ge":[{"timesDone":"sweep"},1]},"priority":5,"offers":2,"exchanges":1,
              "otherwise":"The lantern goes out.","choices":[
                {"id":"light","text":"Light it.","outcome":"It burns.","when":{"visited":"grove"},"costs":[{"resource":"vigor","amount":1}],
                  "items":[{"item":"coin","quantity":2}],"effects":[{"type":"createItem","item":"coin","quantity":3}]},
                {"id":"leave","text":"Leave it.","outcome":"It stays dark."}]}}]}""";

    /** Construct a stateless fixture. */
    MomentsTest() { }

    /** The rules of {@link ClockPack#busy()} with the three moments. */
    private static CommandRuleCatalog catalog() throws Exception {
        return catalog(MOMENTS);
    }

    /** The rules of {@link ClockPack#busy()} with the moments of this file. */
    private static CommandRuleCatalog catalog(String moments) throws Exception {
        var files = ClockPack.busy();
        @SuppressWarnings("unchecked")
        Map<String, Object> manifest = JSON.readValue(files.get("adventure.json"), Map.class);
        var listed = new ArrayList<Object>((List<?>) manifest.get("files"));
        listed.add(Map.of("path", "moments.json", "category", "anchors"));
        manifest.put("files", listed);
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
        files.put("moments.json", moments.getBytes(StandardCharsets.UTF_8));
        return CommandRuleCatalog.from(UUID.randomUUID(), CampaignPackSnapshot.local(new PackCompiler().compile(
                new PackParser().parse(files))));
    }

    /** Everything the author wrote reaches the rules, and silence has its meaning. */
    @Test
    void readsWhatTheAuthorWrote() throws Exception {
        var catalog = catalog();
        assertEquals(Set.of("gate", "gust", "howl"), catalog.moments().keySet());
        assertTrue(catalog.remembersDeeds());
        var gate = catalog.moments().get("gate");
        assertEquals(new TopicRules.Wording("The warden lifts a lantern.", "en"), gate.opening().get("it"));
        assertEquals("The lantern goes out.", gate.otherwise().get("en").text());
        assertEquals(List.of(Set.of("warden"), "trailhead", 5, 2, 1), List.of(gate.with(), gate.place(), gate.priority(), gate.offers(),
                gate.exchanges()));
        assertEquals(List.of("light", "leave"), gate.choices().stream().map(Moments.Choice::id).toList());
        var light = gate.choice("light");
        assertEquals(List.of("Light it.", "It burns."), List.of(light.text().get("en").text(), light.outcome().get("en").text()));
        assertEquals(Map.of("vigor", 1), light.contract().costs());
        assertEquals(Map.of("coin", 2), light.items());
        assertEquals(1, light.contract().effects().size());
        assertNull(gate.choice(Moments.OTHERWISE), "nobody can choose the default way out");
        assertEquals(new SocialFacts.Needs(Set.of(), Set.of(), Set.of("sweep")),
                SocialFacts.Needs.of(gate.conditions().filter(Objects::nonNull)));

        var howl = catalog.moments().get("howl");
        assertEquals(List.of(0, PackCompiler.MOMENT_OFFERS_MAX, PackCompiler.MOMENT_EXCHANGES, Map.of()), List.of(howl.priority(),
                howl.offers(), howl.exchanges(), howl.otherwise()));
        assertTrue(howl.asks());
        assertFalse(catalog.moments().get("gust").asks());
        assertEquals(1, catalog.moments().get("gust").offers());
    }

    /** One moment begins: the one with the highest priority whose place, hour, people and condition are right, then the first by name. */
    @Test
    void choosesOneMoment() throws Exception {
        var catalog = catalog();
        var ready = Map.<String, Past>of();
        assertEquals("gate", next(catalog, ready, "trailhead", EVENING, Set.of("warden"), null, 1));
        assertEquals("gust", next(catalog, ready, "trailhead", EVENING, Set.of(), null, 1), "nobody to talk to");
        assertEquals("gust", next(catalog, ready, "trailhead", EVENING, Set.of("warden"), null, 0), "nothing was swept");
        assertEquals("gust", next(catalog, ready, "trailhead", 9 * WorldClock.HOUR, Set.of("warden"), null, 1), "not in the morning");
        assertEquals("howl", next(catalog, Map.of("gust", new Past(1, 1, true)), "trailhead", EVENING, Set.of(), null, 1));
        assertNull(next(catalog, ready, "grove", EVENING, Set.of("warden"), null, 1), "a place without shelter");
        assertNull(next(catalog, ready, "lost", EVENING, Set.of("warden"), null, 1), "a place the content does not have");
    }

    /** A moment nobody chose in comes back on a later day while it has offers, and never in the command that ended it. */
    @Test
    void comesBackOnALaterDay() throws Exception {
        var catalog = catalog();
        var others = Map.of("gust", new Past(1, 1, true), "howl", new Past(1, 1, true));
        var gate = new HashMap<>(others);
        gate.put("gate", new Past(1, 1, false));
        assertNull(next(catalog, gate, "trailhead", EVENING, Set.of("warden"), null, 1), "it was offered today");
        assertEquals("gate", next(catalog, gate, "trailhead", WorldClock.DAY + EVENING, Set.of("warden"), null, 1));
        assertNull(next(catalog, gate, "trailhead", WorldClock.DAY + EVENING, Set.of("warden"), "gate", 1));
        gate.put("gate", new Past(2, 1, false));
        assertNull(next(catalog, gate, "trailhead", WorldClock.DAY + EVENING, Set.of("warden"), null, 1), "both offers are used up");
        gate.put("gate", new Past(1, 1, true));
        assertNull(next(catalog, gate, "trailhead", WorldClock.DAY + EVENING, Set.of("warden"), null, 1), "the player chose");
    }

    /** A route comes to one ending, whichever it is; the other routes and every other moment are still open (P22.11-C). */
    @Test
    void aRouteEndsOnce() throws Exception {
        var catalog = catalog("""
                {"schemaVersion":1,"definitions":[
                {"id":"gust","kind":"anchor","data":{"name":"A Gust","opening":"The wind turns."}},
                {"id":"lamp","kind":"anchor","data":{"name":"The Last Lamp","opening":"The lamp is lit.","priority":9,
                  "ending":{"epilogue":"It burned until spring."}}},
                {"id":"fog","kind":"anchor","data":{"name":"The Fog","opening":"The lamp goes out.","priority":8,
                  "ending":{"route":"main","epilogue":"Nobody came back."}}},
                {"id":"river","kind":"anchor","data":{"name":"The River","opening":"The river rises.","priority":7,
                  "ending":{"route":"river","epilogue":"The bridge held."}}}]}""");
        var lamp = catalog.moments().get("lamp");
        assertEquals(List.of(PackCompiler.MAIN_ROUTE, "main", "river"), List.of(lamp.ending().route(), catalog.moments().get("fog").ending()
                .route(), catalog.moments().get("river").ending().route()));
        assertEquals(new TopicRules.Wording("It burned until spring.", "en"), lamp.ending().epilogue().get("it"));
        assertNull(catalog.moments().get("gust").ending());

        assertEquals("lamp", ends(catalog, Map.of(), Set.of()));
        var told = Map.of("lamp", new Past(1, 1, true));
        assertEquals("river", ends(catalog, told, Set.of("main")), "the fog closes the same route");
        assertEquals("gust", ends(catalog, told, Set.of("main", "river")));
        assertEquals("river", ends(catalog, Map.of(), Set.of("main")), "a route stays closed without the moment that closed it");
    }

    /** Whoever has a routine is where it says or at a meeting that still holds; a captive stays, and nobody is where they are gone from. */
    @Test
    void knowsWhereSomebodyWillBe() {
        var home = NpcSchedule.declared(List.of(Map.of("from", "00:00", "location", "grove"),
                Map.of("from", "12:00", "location", "camp")), place -> place);
        var meeting = new Appointment(UUID.randomUUID(), "trailhead", 1_000, 2_000);
        var person = person(LifeStatus.ACTIVE, "grove", home, false, meeting);
        assertEquals("grove", at(person, 999, Map.of()));
        assertEquals("trailhead", at(person, 1_000, Map.of()));
        assertEquals("trailhead", at(person, 2_000, Map.of(meeting.commitment(), CommitmentStatus.FULFILLED)));
        assertEquals("grove", at(person, 1_500, Map.of(meeting.commitment(), CommitmentStatus.RELEASED)), "called off with this command");
        assertEquals("grove", at(person, 2_001, Map.of()));
        assertEquals("camp", at(person, 12 * WorldClock.HOUR, Map.of()));
        var later = new Appointment(UUID.randomUUID(), "camp", 2_000, 3_000);
        assertEquals("camp", at(person(LifeStatus.ACTIVE, "grove", home, false, meeting, later), 2_000, Map.of()), "the later one counts");

        assertEquals("grove", at(person(LifeStatus.CAPTIVE, "grove", home, false, meeting), 13 * WorldClock.HOUR, Map.of()));
        assertEquals("grove", at(person(LifeStatus.ACTIVE, "grove", null, false), 13 * WorldClock.HOUR, Map.of()));
        for (var gone : List.of(LifeStatus.AWAY, LifeStatus.DEAD)) {
            assertNull(at(person(gone, null, home, false), 1_500, Map.of()));
        }
    }

    /** A companion goes where the player goes, if they were together, and somebody who was met comes along from there. */
    @Test
    void aCompanionGoesWithThePlayer() {
        var home = NpcSchedule.declared(List.of(Map.of("from", "00:00", "location", "grove")), place -> place);
        var meeting = new Appointment(UUID.randomUUID(), "trailhead", 1_000, 2_000);
        assertEquals("camp", person(LifeStatus.ACTIVE, "trailhead", home, true).place("trailhead", "camp", 0, Map.of()));
        assertEquals("grove", person(LifeStatus.ACTIVE, "grove", home, true).place("trailhead", "camp", 0, Map.of()));
        assertEquals("trailhead", person(LifeStatus.ACTIVE, "grove", home, true, meeting).place("trailhead", "trailhead", 1_500,
                Map.of(meeting.commitment(), CommitmentStatus.FULFILLED)));
        assertEquals("grove", person(LifeStatus.ACTIVE, "grove", home, true, meeting).place("trailhead", "trailhead", 1_500, Map.of()));
    }

    /** Who parts from the player with the command goes back to their routine, and who joins stays where they are or were met. */
    @Test
    void aCommandCanTurnACompanion() {
        var home = NpcSchedule.declared(List.of(Map.of("from", "00:00", "location", "grove")), place -> place);
        var meeting = new Appointment(UUID.randomUUID(), "trailhead", 1_000, 2_000);
        var kept = Map.of(meeting.commitment(), CommitmentStatus.FULFILLED);
        assertEquals("grove", person(LifeStatus.ACTIVE, "trailhead", home, true).turned("trailhead", "camp", 0, Map.of()));
        assertEquals("trailhead", person(LifeStatus.ACTIVE, "camp", home, true, meeting).turned("camp", "camp", 1_500, Map.of()));
        assertEquals("camp", person(LifeStatus.ACTIVE, "camp", home, false).turned("trailhead", "grove", 0, Map.of()));
        assertEquals("trailhead", person(LifeStatus.ACTIVE, "grove", home, false, meeting).turned("trailhead", "trailhead", 1_500, kept));
        assertEquals("camp", person(LifeStatus.ACTIVE, "trailhead", null, true).turned("trailhead", "camp", 0, Map.of()),
                "without a routine nothing changes");
        assertEquals("grove", person(LifeStatus.CAPTIVE, "grove", home, false, meeting).turned("grove", "camp", 1_500, kept));
        assertNull(person(LifeStatus.AWAY, null, home, false).turned("grove", "camp", 0, Map.of()));
    }

    /** What the compiler would refuse is a defect here and does not become a moment. */
    @Test
    void refusesWhatHasNoMeaning() {
        var words = Map.of("en", new TopicRules.Wording("Words.", "en"));
        var hours = new Activities.Hours(WorldCalendar.STANDARD, Set.of(), Set.of());
        var free = new CommandRuleCatalog.Ability("pack:a", List.of(), Set.of(), Map.of(), "self", 1, List.of());
        assertThrows(IllegalArgumentException.class, () -> new Moments.Choice(Moments.OTHERWISE, words, words, null, Map.of(), free));
        assertThrows(IllegalArgumentException.class, () -> new Moments.Choice("a", words, Map.of(), null, Map.of(), free));
        assertThrows(IllegalArgumentException.class, () -> new Moments.Moment(words, Map.of(), Set.of(), null, null, hours, null, 0, 1, 1,
                Map.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new Moments.Moment(words, words, Set.of(), "a", "b", hours, null, 0, 1, 1,
                Map.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new Moments.Moment(words, words, Set.of(), null, null, hours, null, 0, 0, 1,
                Map.of(), List.of()));
        var ending = new Moments.Ending("main", words);
        assertThrows(IllegalArgumentException.class, () -> new Moments.Ending("main", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new Moments.Moment(words, words, Set.of(), null, null, hours, null, 0, 1, 1,
                Map.of(), List.of(new Moments.Choice("a", words, words, null, Map.of(), free)), ending));
    }

    private static Person person(LifeStatus status, String location, NpcSchedule schedule, boolean along, Appointment... meetings) {
        return new Person(UUID.randomUUID(), status, location, schedule, along, List.of(meetings));
    }

    /** Where somebody who does not travel along is at that time, while the player waits at the trailhead. */
    private static String at(Person person, long now, Map<UUID, CommitmentStatus> ended) {
        return person.place("trailhead", "trailhead", now, ended);
    }

    /** The moment that begins for a player who swept the yard this often. */
    private static String next(CommandRuleCatalog catalog, Map<String, Past> past, String place, long now, Set<String> present,
            String ended, int swept) {
        return Moments.next(catalog, new Moments.Stage(9, past, null, Map.of()), place, now, present, ended, swept(swept));
    }

    /** The moment that begins at the trailhead in the evening, when these routes have ended. */
    private static String ends(CommandRuleCatalog catalog, Map<String, Past> past, Set<String> closed) {
        return Moments.next(catalog, new Moments.Stage(9, past, null, Map.of(), closed), "trailhead", EVENING, Set.of(), null, swept(0));
    }

    private static QuestPredicate.Facts swept(int times) {
        var social = new SocialFacts(Set.of(), Map.of(), Map.of("sweep", times));
        return new QuestPredicate.Facts() {
            @Override public boolean visited(String location) { return false; }

            @Override public long possessed(String item) { return 0; }

            @Override public QuestStatus status(String quest) { return QuestStatus.UNDISCOVERED; }

            @Override public boolean satisfied(String quest, String objective) { return false; }

            @Override public long worldTime() { return 0; }

            @Override public long reputation(String faction) { return 0; }

            @Override public long clock(String faction, String clock) { return 0; }

            @Override public SocialFacts social() { return social; }
        };
    }
}
