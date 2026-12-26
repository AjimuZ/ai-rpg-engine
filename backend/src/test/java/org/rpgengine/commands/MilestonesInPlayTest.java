package org.rpgengine.commands;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.commands.TypedCommand.Promise;
import org.rpgengine.commands.TypedCommand.Promise.Kept;
import org.rpgengine.inference.session.AiRole;
import org.rpgengine.inference.session.Audience;
import org.rpgengine.knowledge.KnowledgeChange;
import org.rpgengine.knowledge.KnowledgeChange.Disclosure;
import org.rpgengine.knowledge.KnowledgeChange.Predicate;
import org.rpgengine.knowledge.KnowledgeChange.Supersession;
import org.rpgengine.knowledge.KnowledgeChange.Truth;
import org.rpgengine.memory.ContextAssembler;
import org.rpgengine.memory.ContextBudget;
import org.rpgengine.memory.ContextItem;
import org.rpgengine.memory.ContextItem.Standing;
import org.rpgengine.panels.Book;
import org.rpgengine.panels.Book.Section;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real PostgreSQL proof that the turning points of a playthrough come out of its events alone, in the words of the present, and that the
 * book and a model are given the same (P22.13-A, ADR 0104). The hermit lives in the grove, half an hour away, and dies two hours into the
 * story; whoever has spoken with them has to decide something, and one answer leads to an ending. A drifter leaves the grove an hour later.
 */
@SpringBootTest
class MilestonesInPlayTest extends NarrationCampaign {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String POLICY = "d".repeat(64);
    private static final String DIED = "The hermit closes the book and does not wake.";
    private static final String MOVER = "The warden moved the boundary stones.";
    private static final String STONES = "Who moved the stones?";
    private static final String GONE = "The drifter shoulders a bag and walks off.";
    private static final String OLD = "The shelter is older than the trail.";
    private static final Promise WORD = new Promise(Kept.WORD, null, null);
    @Autowired private Book book;
    @Autowired private ContextAssembler contexts;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    MilestonesInPlayTest() { }

    /** Write a quest that fails in the grove, one that asks a question, the hermit's end, a decision, and somebody who travels along. */
    @Override
    @SuppressWarnings("unchecked")
    void adjust(Map<String, byte[]> files) {
        var mover = Map.of("of", "trailhead", "fact", "mover");
        var quests = definitions(files, "quests.json");
        quests.add(Map.of("id", "watch", "kind", "quest", "data", Map.of("name", "Watch the gate", "summary", "Stay at the trailhead.",
                "initialStatus", "available", "objectives", List.of(Map.of("id", "stay", "description", "Watch from the tower.",
                        "when", Map.of("visited", "tower"))),
                "outcomes", List.of(Map.of("id", "watched", "kind", "success", "when", Map.of("visited", "tower")),
                        Map.of("id", "left", "kind", "failure", "when", Map.of("visited", "grove"))))));
        quests.add(Map.of("id", "stones", "kind", "quest", "data", Map.of("name", "The Boundary Stones", "summary",
                "Somebody moves the stones.", "initialStatus", "available", "objectives", List.of(
                        Map.of("id", "who", "description", STONES, "optional", true, "discovery", mover),
                        Map.of("id", "tell", "description", "Tell it in the tower.", "when", Map.of("visited", "tower"))),
                "outcomes", List.of(Map.of("id", "told", "kind", "success", "when", Map.of("all", List.of(
                        Map.of("objective", Map.of("quest", "stones", "id", "who")),
                        Map.of("objective", Map.of("quest", "stones", "id", "tell")))))))));
        put(files, "quests.json", quests);

        var places = definitions(files, "locations.json");
        data(places, "trailhead").put("facts", List.of(fact("mover", MOVER), fact("old", OLD)));
        put(files, "locations.json", places);

        var people = definitions(files, "npcs.json");
        data(people, "warden").put("topics", List.of(topic("stones", STONES, mover), topic("shelter", "Who built the shelter?",
                Map.of("of", "trailhead", "fact", "old")), topic("hermit", "How is the hermit?", Map.of("of", "hermit", "fact", "died"))));
        data(people, "hermit").put("facts", List.of(fact("died", DIED)));
        data(people, "hermit").put("life", Map.of("changes", List.of(Map.of("id", "dies", "to", "dead", "when",
                Map.of("ge", List.of(Map.of("worldTime", "hours"), 2)), "fact", "died"))));
        people.add(Map.of("id", "drifter", "kind", "npc", "data", Map.of("name", "Drifter", "role", "Traveller", "location", "grove",
                "facts", List.of(fact("gone", GONE)), "life", Map.of("changes", List.of(Map.of("id", "leaves", "to", "away", "when",
                        Map.of("ge", List.of(Map.of("worldTime", "hours"), 3)), "fact", "gone"))))));
        people.add(Map.of("id", "ranger", "kind", "npc", "data", Map.of("name", "Ranger", "role", "Scout", "location", "trailhead",
                "relationship", Map.of("dimensions", List.of(Map.of("id", "trust", "min", 0, "max", 10)), "causes", List.of(
                        Map.of("on", "spoken-to", "dimension", "trust", "delta", 4),
                        Map.of("on", "promise-broken", "dimension", "trust", "delta", -10)),
                        "companion", Map.of("dimension", "trust", "atLeast", 3)))));
        put(files, "npcs.json", people);

        put(files, "moments.json", List.of(
                Map.of("id", "gate", "kind", "anchor", "data", Map.of("name", "By the Fire", "opening", "The hermit lifts a lantern.",
                        "with", List.of("hermit"), "when", Map.of("spokenWith", "hermit"), "choices", List.of(
                                Map.of("id", "stay", "text", "Stay", "outcome", "The hermit nods."),
                                Map.of("id", "leave", "text", "Leave", "outcome", "The fire goes out.")))),
                Map.of("id", "lamp", "kind", "anchor", "data", Map.of("name", "The Last Lamp", "opening",
                        "The hermit hangs up the lantern.", "when", Map.of("chose", Map.of("moment", "gate", "choice", "stay")), "ending",
                        Map.of("epilogue", "It burned until spring.")))));
        Map<String, Object> manifest = JSON.readValue(files.get("adventure.json"), Map.class);
        manifest.put("modules", List.of(Map.of("id", "relationships")));
        var listed = new ArrayList<Object>((List<?>) manifest.get("files"));
        listed.add(Map.of("path", "moments.json", "category", "anchors"));
        manifest.put("files", listed);
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> data(List<Map<String, Object>> definitions, String id) {
        return (Map<String, Object>) definitions.stream().filter(known -> known.get("id").equals(id)).findFirst().orElseThrow().get("data");
    }

    private static Map<String, Object> fact(String id, String text) {
        return Map.of("id", id, "text", text, "visibility", "secret");
    }

    private static Map<String, Object> topic(String id, String ask, Map<String, String> reveals) {
        return Map.of("id", id, "ask", ask, "reveals", List.of(reveals));
    }

    /**
     * A whole small story, the newest first: the end of somebody, the ending, the decision, whom the player got to know, how two quests
     * and two promises ended with one journey, and what began it all. Walking, waiting and talk are none, and no event is told twice.
     */
    @Test
    void aStoryInItsTurningPoints() {
        execute(new TypedCommand.Speak(world.warden(), "Good evening."));
        execute(new TypedCommand.Speak(world.warden(), "A quiet night."));
        execute(new TypedCommand.AcceptQuest("survey"));
        execute(new TypedCommand.AcceptQuest("watch"));
        execute(promising(world.warden(), "I will find the waystone.", new Promise(Kept.QUEST, "survey", null)));
        execute(promising(world.warden(), "I will watch the gate.", new Promise(Kept.QUEST, "watch", null)));
        execute(new TypedCommand.Move("grove"));
        execute(new TypedCommand.Speak(hermit, "Good evening."));
        execute(new TypedCommand.ChooseMoment("gate", "stay"));
        execute(new TypedCommand.Wait(5_400));

        var told = told(null);
        assertEquals(List.of("Hermit dies. This is what happens: \"" + DIED + "\"",
                "The story reaches the ending \"The Last Lamp\": \"It burned until spring.\"",
                "In the scene \"By the Fire\" Player decides: \"Stay\". What follows: \"The hermit nods.\"",
                "Player gets to know Hermit."), told.subList(0, 4));
        assertEquals(Set.of("Quest Find the Waystone is completed (outcome surveyed).", "Quest Watch the gate has failed (outcome left).",
                "Player keeps this promise to Warden, because the quest is completed: \"I will find the waystone.\"",
                "The quest has failed and Player cannot keep this promise to Warden: \"I will watch the gate.\""),
                Set.copyOf(told.subList(4, 8)));
        assertEquals(List.of("Player promises Warden: \"I will watch the gate.\"", "Player promises Warden: \"I will find the waystone.\"",
                "Player accepts the quest Watch the gate.", "Player accepts the quest Find the Waystone.", "Player gets to know Warden."),
                told.subList(8, told.size()));

        var all = turning(null, null, Book.MAX_PART);
        assertNull(all.next());
        assertNull(all.total(), "the chronicle counts nothing");
        assertEquals("chronicle", all.section());
        for (var event : all.events()) {
            assertEquals("PUBLIC", jdbc.queryForObject("select visibility from campaign_event where campaign_id = ? and sequence = ?",
                    String.class, world.campaign(), event.sequence()));
        }
        // The same events stand in the whole chronicle, where every other one is too.
        var whole = book.index(world.owner(), world.adventure(), world.campaign(), Section.CHRONICLE, null, null, Book.MAX_PART).events()
                .stream().map(Book.Event::sequence).toList();
        assertTrue(whole.containsAll(all.events().stream().map(Book.Event::sequence).toList()));
        assertTrue(whole.size() > all.events().size());

        // Parts follow each other without a gap, and a search looks at the sentence and the place.
        var parted = new ArrayList<String>();
        Long cursor = null;
        do {
            var part = turning(null, cursor, 3);
            part.events().forEach(event -> parted.add(event.statement()));
            cursor = part.next();
        } while (cursor != null);
        assertEquals(told, parted);
        assertEquals(List.of("Player gets to know Hermit."), told("grove know"));
        assertEquals(List.of(), told("quiet night"));
    }

    /** Whoever begins to travel along and stops is one, and one event that is a turning point twice is one line. */
    @Test
    void somebodyTravelsAlongAndStops() {
        UUID ranger = jdbc.queryForObject("select id from actor where campaign_id = ? and definition_id = 'ranger'", UUID.class,
                world.campaign());
        execute(promising(ranger, "I will be quick.", new Promise(Kept.WORD, null, 600L)));
        assertEquals(List.of("Player promises Ranger: \"I will be quick.\"",
                "Player gets to know Ranger. Ranger now travels with Player."), told(null));
        execute(new TypedCommand.Wait(601));
        assertEquals("The time is over and Player breaks this promise to Ranger: \"I will be quick.\" Ranger no longer travels with "
                + "Player.", told(null).getFirst());
    }

    /** What answers a quest is one, other news is not, and an answer the world has corrected since is none any more. */
    @Test
    void anAnswerIsOneUntilItIsCorrected() {
        execute(new TypedCommand.AcceptQuest("stones"));
        execute(new TypedCommand.Speak(world.warden(), "Who built the shelter?", "shelter"));
        execute(new TypedCommand.Speak(world.warden(), STONES, "stones"));
        String answer = "Warden tells Player: \"" + MOVER + "\"";
        assertEquals(List.of(answer, "Player gets to know Warden.", "Player accepts the quest The Boundary Stones."), told(null));

        UUID old = jdbc.queryForObject("select id from knowledge_claim where campaign_id = ? and fact_ref = 'trailhead/mover'", UUID.class,
                world.campaign());
        long version = Objects.requireNonNull(jdbc.queryForObject("select row_version from knowledge_claim where id = ?", Long.class,
                old));
        internal(new KnowledgeChange.Claim(UUID.randomUUID(), "location:trailhead", Predicate.STATEMENT, null, null, null,
                "The river moved the boundary stones.", "en", Disclosure.HOLDERS, Truth.TRUE, new Supersession(old, version), 0));
        assertEquals(List.of("Player gets to know Warden.", "Player accepts the quest The Boundary Stones."), told(null));
        assertEquals(List.of(), told("boundary moved"));
    }

    /**
     * A death nobody told the player about is none, in the book and for a model; once they are told, the news is. The one who tells it is
     * met with these words, so the two are one line.
     */
    @Test
    void aDeathCountsOnceItIsKnown() {
        execute(new TypedCommand.Wait(7_200));
        assertEquals(List.of(), told(null));
        for (var audience : List.of(Audience.PUBLIC, Audience.PRIVILEGED)) {
            assertEquals(List.of(), given(audience, true));
        }
        execute(new TypedCommand.Speak(world.warden(), "How is the hermit?", "hermit"));
        assertEquals(List.of("Warden tells Player: \"" + DIED + "\" Player gets to know Warden."), told(null));
    }

    /** Whoever only leaves before the character's eyes is not met by it, and a death stays one when its words were corrected since. */
    @Test
    void whatBecomesOfSomebodyIsNoMeeting() {
        execute(new TypedCommand.Move("grove"));
        execute(new TypedCommand.Wait(5_400));
        assertEquals(List.of("Hermit dies. This is what happens: \"" + DIED + "\""), told(null));
        execute(new TypedCommand.Wait(3_600));
        String left = "Drifter leaves these parts. This is what happens: \"" + GONE + "\"";
        assertEquals(List.of(left, "Hermit dies. This is what happens: \"" + DIED + "\""), told(null));

        UUID old = jdbc.queryForObject("select id from knowledge_claim where campaign_id = ? and fact_ref = 'hermit/died'", UUID.class,
                world.campaign());
        long version = Objects.requireNonNull(jdbc.queryForObject("select row_version from knowledge_claim where id = ?", Long.class,
                old));
        internal(new KnowledgeChange.Claim(UUID.randomUUID(), "actor:" + hermit, Predicate.STATEMENT, null, null, null,
                "The hermit was poisoned.", "en", Disclosure.HOLDERS, Truth.TRUE, new Supersession(old, version), 0));
        assertEquals(List.of(left, "Hermit dies."), told(null));
        assertFalse(given(Audience.PUBLIC, true).getFirst().fields().toString().contains(DIED));
    }

    /** In a playthrough older than people's memories, somebody known for long is not met again at the next talk. */
    @Test
    void somebodyKnownBeforeTheMemoriesIsNotMetAgain() {
        execute(new TypedCommand.Speak(world.warden(), "Good evening."));
        jdbc.execute("truncate table actor_episode");
        execute(new TypedCommand.Speak(world.warden(), "A quiet night."));
        execute(promising(world.warden(), "I will feed the dog.", WORD));
        assertEquals(List.of("Player promises Warden: \"I will feed the dog.\""), told(null));
    }

    /** What makes a long line a turning point stands at its end, and a model is given that end; the book has the whole line. */
    @Test
    void aLongLineKeepsItsEnd() {
        UUID ranger = jdbc.queryForObject("select id from actor where campaign_id = ? and definition_id = 'ranger'", UUID.class,
                world.campaign());
        String words = "I will be back before the lamps are lit. ".repeat(8).strip();
        execute(promising(ranger, words, new Promise(Kept.WORD, null, 600L)));
        execute(new TypedCommand.Wait(601));
        assertEquals("The time is over and Player breaks this promise to Ranger: \"" + words + "\" Ranger no longer travels with Player.",
                told(null).getFirst());
        var points = (List<?>) given(Audience.PUBLIC, true).getFirst().fields().get("list");
        String last = (String) ((Map<?, ?>) points.getLast()).get("what");
        assertTrue(last.length() <= 240, last);
        assertTrue(last.startsWith("The time is over and Player breaks this promise to Ranger: \"I will be back"), last);
        assertTrue(last.endsWith("…\" Ranger no longer travels with Player."), last);
    }

    /** The sentences are in the language of the playthrough, the player's words in their own. */
    @Test
    void anItalianPlaythroughHasThemInItalian() {
        jdbc.update("update presentation_campaign_settings set narrative_locale = 'it', locale_revision = locale_revision + 1, "
                + "updated_at = now(), row_version = row_version + 1 where campaign_id = ?", world.campaign());
        UUID ranger = jdbc.queryForObject("select id from actor where campaign_id = ? and definition_id = 'ranger'", UUID.class,
                world.campaign());
        execute(new TypedCommand.AcceptQuest("survey"));
        execute(promising(ranger, "Torno presto.", WORD));
        assertEquals(List.of("Player promette a Ranger: \"Torno presto.\"",
                "Player fa conoscenza con Ranger. Ranger ora viaggia con Player.",
                "Player accetta la missione Trova la pietra segnavia."), told(null));
        var item = given(Audience.PUBLIC, true).getFirst();
        assertEquals("it", item.language());
        assertTrue(item.fields().toString().contains("Player fa conoscenza con Ranger."));
    }

    /**
     * A model that may know the story is given the same turning points as one optional item, the oldest first, each with its event and its
     * moment. A character is given none, and neither is whoever summarizes the events themselves.
     */
    @Test
    void aModelIsGivenThemOldestFirst() {
        execute(new TypedCommand.AcceptQuest("survey"));
        execute(new TypedCommand.Wait(3_600));
        execute(new TypedCommand.Speak(world.warden(), "Good evening."));
        execute(promising(world.warden(), "I will feed the dog.", WORD));
        var expected = turning(null, null, Book.MAX_PART).events().reversed();
        assertEquals(3, expected.size());
        for (var audience : List.of(Audience.PUBLIC, Audience.PRIVILEGED)) {
            var item = given(audience, true);
            assertEquals(1, item.size(), audience.wire());
            assertEquals("milestones:" + expected.getLast().sequence(), item.getFirst().ref());
            assertEquals(List.of(point(expected.get(0), "00:00 on day 1"), point(expected.get(1), "01:00 on day 1"),
                    point(expected.get(2), "01:00 on day 1")), item.getFirst().fields().get("list"));
            assertEquals(0, item.getFirst().fields().get("leftOut"));
            assertEquals(List.of(), given(audience, false));
        }
        assertEquals(List.of(), given(Audience.character("actor:" + world.warden()), true));
    }

    private static Map<String, Object> point(Book.Event event, String at) {
        return Map.of("event", "event:" + event.sequence(), "at", at, "what", event.statement());
    }

    /** When there are too many, what weighs least and lies furthest back is left out and counted; the order stays that of the story. */
    @Test
    void whatWeighsLeastIsLeftOut() {
        for (int word = 0; word < 14; word++) {
            execute(promising(world.warden(), "Word " + word + ".", WORD));
            execute(new TypedCommand.KeepPromise(jdbc.queryForObject("select id from actor_commitment where campaign_id = ? and status = "
                    + "'OPEN'", UUID.class, world.campaign())));
        }
        var item = given(Audience.PUBLIC, true).getFirst();
        // Fourteen promises made and fourteen kept; the first meeting came with the first of them.
        assertEquals(28, told(null).size());
        assertEquals(4, item.fields().get("leftOut"));
        var told = ((List<?>) item.fields().get("list")).stream().map(point -> (String) ((Map<?, ?>) point).get("what")).toList();
        assertEquals(24, told.size());
        assertEquals(14, told.stream().filter(what -> what.contains("is kept")).count());
        assertTrue(told.getFirst().endsWith("\"Word 0.\"") && told.getFirst().contains("is kept"), told.getFirst());
        assertEquals("Player promises Warden: \"Word 4.\"", told.get(4));
        assertTrue(told.getLast().endsWith("\"Word 13.\""), told.getLast());
    }

    private static TypedCommand promising(UUID person, String words, Promise promise) {
        return new TypedCommand.Speak(person, words, null, promise);
    }

    private Book.Index turning(String query, Long cursor, int limit) {
        return book.turningPoints(world.owner(), world.adventure(), world.campaign(), query, cursor, limit);
    }

    /** The sentences of the book's turning points, the newest first. */
    private List<String> told(String query) {
        return turning(query, null, Book.MAX_PART).events().stream().map(Book.Event::statement).toList();
    }

    /** The item a context has for the turning points, if any. */
    private List<ContextItem> given(Audience audience, boolean story) {
        var role = switch (audience.kind()) {
            case PUBLIC -> AiRole.NARRATOR;
            case PRIVILEGED -> AiRole.QUEST_PLANNER;
            case CHARACTER -> AiRole.GUIDE;
        };
        return assertInstanceOf(ContextAssembler.Assembled.class, contexts.assemble(new ContextAssembler.Request(world.adventure(),
                world.campaign(), role, audience, null, List.of(), null, 1_000, ContextBudget.standard(role == AiRole.QUEST_PLANNER),
                POLICY, story))).envelope().all().stream().filter(item -> item.standing() == Standing.MILESTONE).toList();
    }
}
