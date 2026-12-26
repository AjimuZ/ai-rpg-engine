package org.rpgengine.commands;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.exports.CampaignExports;
import org.rpgengine.exports.CampaignRestores;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.panels.Book;
import org.rpgengine.panels.Book.Section;
import org.rpgengine.panels.BookMarks;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real PostgreSQL proof that a decision can lead to an ending with the same command, that a route of the story ends once, that play goes
 * on, and that the in-game book keeps the endings reached and no other (P22.11-C, ADR 0098). The warden asks at the gate once the two have
 * spoken. Staying lights the last lamp; whoever leaves loses the way in the grove. Both close the main route, and the river is another one.
 */
@SpringBootTest
class EndingsInPlayTest extends NarrationCampaign {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypedCommand STAY = new TypedCommand.ChooseMoment("gate", "stay");
    private static final String LAMP = "The story reaches the ending \"The Last Lamp\": \"It burned until spring.\"";
    private static final String RIVER = "The story reaches the ending \"The River\": \"The bridge held.\"";
    @Autowired private CommandExecutionService service;
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private CampaignExports exports;
    @Autowired private CampaignRestores restores;
    @Autowired private Book book;
    @Autowired private BookMarks marks;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    EndingsInPlayTest() { }

    /** Write the question, three endings on two routes, and a quest that waits for one of them. */
    @Override
    void adjust(Map<String, byte[]> files) {
        put(files, "moments.json", List.of(
                moment("gate", Map.of("name", "At the Gate", "opening", "The warden lifts a lantern.", "with", List.of("warden"), "when",
                        Map.of("spokenWith", "warden"), "choices", List.of(Map.of("id", "stay", "text", "Stay", "outcome",
                                "The warden nods."), Map.of("id", "leave", "text", "Leave", "outcome", "The gate closes.")))),
                moment("lamp", Map.of("name", "The Last Lamp", "opening", "The warden hangs up the lantern.", "brief", "Quiet.", "with",
                        List.of("warden"), "when", chose("stay"), "ending", Map.of("epilogue", "It burned until spring."))),
                moment("fog", Map.of("name", "The Fog", "opening", "The path is gone.", "place", "grove", "priority", 9, "ending",
                        Map.of("route", "main", "epilogue", "Nobody saw you again."))),
                moment("river", Map.of("name", "The River", "opening", "The river rises.", "place", "grove", "ending", Map.of("route",
                        "river", "epilogue", "The bridge held.")))));
        var quests = definitions(files, "quests.json");
        quests.add(Map.of("id", "after", "kind", "quest", "data", Map.of("name", "After the Lamp", "summary", "Life goes on.",
                "initialStatus", "undiscovered", "availableWhen", Map.of("momentOver", "lamp"), "objectives", List.of(Map.of("id", "wait",
                        "description", "Wait for years.", "when", Map.of("ge", List.of(Map.of("worldTime", "days"), 900)))), "outcomes",
                List.of(Map.of("id", "waited", "kind", "success", "when", Map.of("objective", Map.of("quest", "after", "id",
                        "wait")))))));
        put(files, "quests.json", quests);
        @SuppressWarnings("unchecked")
        Map<String, Object> manifest = JSON.readValue(files.get("adventure.json"), Map.class);
        var listed = new ArrayList<Object>((List<?>) manifest.get("files"));
        listed.add(Map.of("path", "moments.json", "category", "anchors"));
        manifest.put("files", listed);
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
    }

    private static Map<String, Object> moment(String id, Map<String, Object> data) {
        return Map.of("id", id, "kind", "anchor", "data", data);
    }

    private static Map<String, Object> chose(String choice) {
        return Map.of("chose", Map.of("moment", "gate", "choice", choice));
    }

    /** The choice, the last scene and its epilogue come with one command; the narrator has the author's brief for the scene. */
    @Test
    void aDecisionLeadsToItsEnding() {
        execute(new TypedCommand.Speak(world.warden(), "Good evening."));
        assertEquals(List.of(), endings());
        var chosen = execute(STAY);
        var context = narrated(chosen);
        var told = context.events().stream().map(PublicFact::text).toList();
        assertEquals("In the scene \"At the Gate\" Player decides: \"Stay\". What follows: \"The warden nods.\"", told.getFirst());
        assertEquals(List.of("The scene \"The Last Lamp\" begins: \"The warden hangs up the lantern.\"", LAMP),
                told.subList(told.size() - 2, told.size()));
        assertEquals(List.of("scene.moment|The scene \"The Last Lamp\" leaves Player nothing to decide.",
                "scene.moment.brief|How the author wants it told: Quiet."), facts(context).stream()
                        .filter(fact -> fact.startsWith("scene.moment")).toList());
        assertEquals(List.of("main lamp"), endings());
    }

    /** The next command is one like any other: a quest that waited begins, and another route can still end, the closed one never again. */
    @Test
    void theStoryGoesOnAndARouteEndsOnce() {
        execute(new TypedCommand.Speak(world.warden(), "Good evening."));
        execute(STAY);
        execute(new TypedCommand.Wait(60));
        assertEquals(1, jdbc.queryForObject("select count(*) from campaign_event where campaign_id = ? and state_revision = ? and "
                + "event_type = 'QUEST_AVAILABLE' and payload ->> 'questId' = 'after'", Integer.class, world.campaign(), revision()));
        assertEquals(RIVER, told(new TypedCommand.Move("grove")).getLast(), "the fog is more urgent, but its route has ended");
        for (int wait = 0; wait < 7; wait++) {
            execute(new TypedCommand.Wait(14_400));
        }
        assertEquals(List.of("main lamp", "river river"), endings());
    }

    /** Whoever decides otherwise comes to the other ending of the same route, and then the first one is out of reach. */
    @Test
    void anotherDecisionHasAnotherEnding() {
        execute(new TypedCommand.Speak(world.warden(), "Good evening."));
        execute(new TypedCommand.ChooseMoment("gate", "leave"));
        assertEquals("The story reaches the ending \"The Fog\": \"Nobody saw you again.\"", told(new TypedCommand.Move("grove")).getLast());
        assertEquals(RIVER, told(new TypedCommand.Wait(60)).getLast(), "one ending with each command");
        assertEquals(List.of("main fog", "river river"), endings());
    }

    /** The same request answers the same and reaches the ending once. */
    @Test
    void aRetryChangesNothing() {
        execute(new TypedCommand.Speak(world.warden(), "Good evening."));
        var request = new OperationAdmissionService.Command(UUID.randomUUID().toString(), revision(), STAY.type(), STAY.payload());
        var first = service.execute(world.owner(), world.adventure(), world.campaign(), request).operation();
        var again = service.execute(world.owner(), world.adventure(), world.campaign(), request).operation();
        assertEquals(first.committedRevision(), again.committedRevision());
        assertEquals(List.of("main lamp"), endings());
    }

    /** The book lists the endings reached, the newest first, with their epilogue, and never says that there are others. */
    @Test
    void theBookKeepsWhatWasReached() {
        assertEquals(0, index(null).total());
        execute(new TypedCommand.Speak(world.warden(), "Good evening."));
        execute(STAY);
        execute(new TypedCommand.Move("grove"));
        var all = index(null);
        assertEquals(List.of("river The River reached", "lamp The Last Lamp reached"), all.entries().stream().map(entry -> entry.ref() + " "
                + entry.name().text() + " " + entry.state()).toList());
        assertEquals(2, all.fresh());
        assertEquals(List.of("lamp"), index("until spring").entries().stream().map(Book.Entry::ref).toList(),
                "the epilogue is searched too");
        assertEquals(0, index("fog").total());
        assertTrue(book.page(world.owner(), world.adventure(), world.campaign(), Section.ENDINGS, "fog", null, 25).isEmpty());
        assertTrue(book.page(world.owner(), world.adventure(), world.campaign(), Section.ENDINGS, "gate", null, 25).isEmpty(),
                "a moment that is no ending has no page here");

        var lamp = book.page(world.owner(), world.adventure(), world.campaign(), Section.ENDINGS, "lamp", null, 25).orElseThrow();
        assertEquals("It burned until spring.", lamp.text().text());
        assertEquals(List.of("The scene \"The Last Lamp\" begins: \"The warden hangs up the lantern.\""), lamp.events().stream()
                .map(Book.Event::statement).toList());

        marks.opened(world.owner(), world.adventure(), world.campaign(), Section.ENDINGS, "lamp", revision());
        assertEquals(1, index(null).fresh());
        marks.mark(world.owner(), world.adventure(), world.campaign(), Section.ENDINGS, "lamp", new BookMarks.Mark(true, "Worth it.", true,
                0)).orElseThrow();
        assertEquals("lamp", index(null).entries().getFirst().ref(), "bookmarks come first");
        assertEquals(List.of("note.1|Opinion of the player, not an established fact, about The Last Lamp: \"Worth it.\""),
                facts(narrated(execute(new TypedCommand.Wait(60)))).stream().filter(fact -> fact.startsWith("note.")).toList());
    }

    /** A copy of the playthrough has reached the same ending, so its route is closed there too. */
    @Test
    void aCopyHasTheSameEnding() {
        execute(new TypedCommand.Speak(world.warden(), "Good evening."));
        execute(STAY);
        var export = exports.export(world.owner(), world.adventure(), world.campaign(), CampaignExports.Audience.FULL_OWNER);
        UUID copy = restores.restore(world.owner(), world.adventure(), export.document(), export.sha256(),
                CampaignRestores.Identities.FRESH).campaignId();
        UUID player = jdbc.queryForObject("select actor_id from campaign_event where campaign_id = ? and event_type = 'ENDING_REACHED'",
                UUID.class, copy);
        long clock = Objects.requireNonNull(jdbc.queryForObject("select world_time_seconds from campaign where id = ?", Long.class, copy));
        var catalog = catalogs.pinned(world.owner(), world.adventure(), world.campaign()).catalog();
        assertEquals(Set.of("main"), Moments.read(jdbc, copy, player, catalog, clock).closed());
        assertEquals(1, book.index(world.owner(), world.adventure(), copy, Section.ENDINGS, null, null, 25).total());
    }

    private Book.Index index(String query) {
        return book.index(world.owner(), world.adventure(), world.campaign(), Section.ENDINGS, query, null, Book.MAX_PART);
    }

    /** Commit a command and read what the narrator is told about it. */
    private List<String> told(TypedCommand command) {
        return narrated(execute(command)).events().stream().map(PublicFact::text).toList();
    }

    /** The route and the moment of every ending, in their order. */
    private List<String> endings() {
        return jdbc.queryForList("select (payload ->> 'route') || ' ' || (payload ->> 'momentId') from campaign_event "
                + "where campaign_id = ? and event_type = 'ENDING_REACHED' order by sequence", String.class, world.campaign());
    }
}
