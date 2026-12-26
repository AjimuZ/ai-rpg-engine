package org.rpgengine.commands;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.exports.CampaignExports;
import org.rpgengine.exports.CampaignRestores;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.knowledge.KnowledgeChange;
import org.rpgengine.knowledge.KnowledgeChange.Disclosure;
import org.rpgengine.knowledge.KnowledgeChange.Predicate;
import org.rpgengine.knowledge.KnowledgeChange.Supersession;
import org.rpgengine.knowledge.KnowledgeChange.Truth;
import org.rpgengine.panels.Book;
import org.rpgengine.panels.PlayPanels;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real PostgreSQL proof that an activity finds out what its author wrote, only when it succeeds and once, and that a quest can ask a
 * question which that answers (P22.12-C, ADR 0101). The warden, the hermit in the grove and a search at the trailhead can all tell who
 * moved the stones; only who found the tracks can follow them to the reason.
 */
@SpringBootTest
class InvestigationsInPlayTest extends NarrationCampaign {
    private static final String MOVER = "The lurker moved the boundary stones.";
    private static final String TRACKS = "A sledge was dragged from the stones by night.";
    private static final String MOTIVE = "The lurker is paid to keep travellers away.";
    private static final String LIGHT = "A lantern burns in the grove every night.";
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private PlayPanels panels;
    @Autowired private Book book;
    @Autowired private CampaignExports exports;
    @Autowired private CampaignRestores restores;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    InvestigationsInPlayTest() { }

    /** Hide four facts, give each its ways, and ask for two of them in a quest that is over when the player tells it in the grove. */
    @Override
    void adjust(Map<String, byte[]> files) {
        var places = definitions(files, "locations.json");
        data(places, "trailhead").put("facts", List.of(fact("mover", MOVER), fact("tracks", TRACKS)));
        data(places, "grove").put("facts", List.of(fact("light", LIGHT)));
        put(files, "locations.json", places);
        var people = definitions(files, "npcs.json");
        var mover = reveal("trailhead", "mover");
        data(people, "warden").put("topics", List.of(Map.of("id", "stones", "ask", "Who moved the stones?", "reveals", List.of(mover))));
        data(people, "hermit").put("topics", List.of(Map.of("id", "news", "ask", "Any news of the stones?", "reveals", List.of(mover))));
        data(people, "lurker").put("facts", List.of(fact("motive", MOTIVE)));
        put(files, "npcs.json", people);

        var rules = definitions(files, "rules.json");
        var always = Map.of("id", "daylight", "when", Map.of("ge", List.of(Map.of("worldTime", "days"), 0)), "amount", 3, "why",
                "The tracks are fresh");
        rules.add(Map.of("id", "rules.activities", "kind", "rule", "data", Map.of("ruleType", "activities", "activities", List.of(
                Map.of("id", "search", "name", "Search the Ground", "minutes", 30, "place", "trailhead", "check", Map.of("attribute",
                        "awareness", "skill", "fieldwork", "difficulty", "routine", "modifiers", List.of(always), "success",
                        "The grass is pressed down.", "failure", "The rain washed it all away."), "reveals",
                        List.of(mover, reveal("trailhead", "tracks"))),
                Map.of("id", "follow", "name", "Follow the Tracks", "minutes", 60, "place", "trailhead", "when", Map.of("knows",
                        reveal("trailhead", "tracks")), "reveals", List.of(reveal("lurker", "motive"))),
                Map.of("id", "listen", "name", "Listen to the Night", "minutes", 1, "place", "trailhead", "check", Map.of("attribute",
                        "awareness", "skill", "fieldwork", "difficulty", "difficult", "success", "You see a light.", "failure",
                        "You see nothing."), "reveals", List.of(reveal("grove", "light"))),
                Map.of("id", "sit", "name", "Sit Down", "minutes", 1, "place", "trailhead")))));
        put(files, "rules.json", rules);

        var quests = definitions(files, "quests.json");
        quests.add(Map.of("id", "stones", "kind", "quest", "data", Map.of("name", "The Boundary Stones", "summary",
                "Somebody moves the stones.", "initialStatus", "available", "objectives", List.of(
                        Map.of("id", "who", "description", "Who moved the stones?", "discovery", mover),
                        Map.of("id", "why", "description", "What for?", "optional", true, "discovery", reveal("lurker", "motive")),
                        Map.of("id", "tell", "description", "Tell it in the grove.", "when", Map.of("visited", "grove"))),
                "outcomes", List.of(Map.of("id", "told", "kind", "success", "when", Map.of("all", List.of(
                        Map.of("objective", Map.of("quest", "stones", "id", "who")),
                        Map.of("objective", Map.of("quest", "stones", "id", "tell")))))))));
        put(files, "quests.json", quests);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> data(List<Map<String, Object>> definitions, String id) {
        return (Map<String, Object>) definitions.stream().filter(known -> known.get("id").equals(id)).findFirst().orElseThrow().get("data");
    }

    private static Map<String, Object> fact(String id, String text) {
        return Map.of("id", id, "text", text, "visibility", "secret");
    }

    private static Map<String, Object> reveal(String owner, String fact) {
        return Map.of("of", owner, "fact", fact);
    }

    /**
     * The page says that there is something to find out and not what. Once it is found it is told, known without an informant, and the
     * answer in the quest; what it opens is offered then, and doing the same again finds nothing.
     */
    @Test
    void whatIsFoundOutAnswersTheQuestion() {
        execute(new TypedCommand.AcceptQuest("stones"));
        assertEquals(List.of("listen true", "search true", "sit null"), offered());
        assertEquals(List.of("who false null", "why false null", "tell false null"), questions());
        for (String secret : List.of(MOVER, TRACKS, MOTIVE, LIGHT)) {
            assertFalse((shown() + " " + options() + narrated(execute(new TypedCommand.Wait(60)))).contains(secret), secret);
        }

        assertEquals(List.of("Player finds out: \"" + MOVER + "\"", "Player finds out: \"" + TRACKS + "\""), found("search"));
        assertEquals(List.of("KNOWS OBSERVED null " + TRACKS, "KNOWS OBSERVED null " + MOVER), known());
        assertEquals(List.of("who true " + MOVER, "why false null", "tell false null"), questions());
        assertEquals(List.of("follow true", "listen true", "search false", "sit null"), offered());
        assertEquals(List.of(), topics(), "the warden has nothing new to say");

        assertEquals(List.of(), found("search"));
        assertEquals(List.of("Player finds out: \"" + MOTIVE + "\""), found("follow"));
        assertEquals(List.of("who true " + MOVER, "why true " + MOTIVE, "tell false null"), questions());
        assertEquals("location:trailhead definition:lurker", String.join(" ", jdbc.queryForList("select distinct subject_ref from "
                + "knowledge_claim where campaign_id = ? order by 1 desc", String.class, world.campaign())),
                "a hidden person stays unnamed");

        execute(new TypedCommand.Move("grove"));
        assertEquals("completed", quest().status());
        assertEquals(List.of("who true " + MOVER, "why true " + MOTIVE, "tell true null"), questions(), "the answers stay");
        var pages = book.index(world.owner(), world.adventure(), world.campaign(), Book.Section.QUESTS, "paid to keep", null, 20);
        assertEquals(List.of("stones"), pages.entries().stream().map(Book.Entry::ref).toList(), "the book is searched for answers too");
    }

    /** One fact is one record, whichever way led to it: what somebody told is not found again, and it answers a quest taken up later. */
    @Test
    void whatSomebodyToldIsNotFoundAgain() {
        execute(new TypedCommand.Speak(world.warden(), "Who moved the stones?", "stones"));
        assertEquals(List.of("KNOWS TOLD Warden " + MOVER), known());
        execute(new TypedCommand.AcceptQuest("stones"));
        assertEquals("who true " + MOVER, questions().getFirst());
        assertEquals(List.of("listen true", "search true", "sit null"), offered(), "the tracks are still new");
        assertEquals(List.of("Player finds out: \"" + TRACKS + "\""), found("search"));
        assertEquals(List.of("KNOWS OBSERVED null " + TRACKS, "KNOWS TOLD Warden " + MOVER), known());
    }

    /** A quest that was set aside follows nothing, so its question stays open without an answer until it is taken up again. */
    @Test
    void aQuestSetAsideShowsNoAnswer() {
        execute(new TypedCommand.AcceptQuest("stones"));
        execute(new TypedCommand.SuspendQuest("stones"));
        assertEquals(2, found("search").size());
        assertEquals("who false null", questions().getFirst());
        execute(new TypedCommand.ResumeQuest("stones"));
        assertEquals("who true " + MOVER, questions().getFirst());
    }

    /** The dice stand between the character and the fact: until an attempt succeeds there is nothing to know, and it can be tried again. */
    @Test
    void aFailedAttemptFindsNothing() {
        List<String> told;
        do {
            assertTrue(offered().contains("listen true"));
            assertEquals(List.of(), known());
            var events = narrated(execute(new TypedCommand.DoActivity("listen"))).events().stream().map(PublicFact::text).toList();
            boolean succeeded = events.getFirst().contains("The attempt succeeds: \"You see a light.\"");
            assertEquals(succeeded ? 2 : 1, events.size(), events.toString());
            told = events.subList(1, events.size());
        } while (told.isEmpty());
        assertEquals(List.of("Player finds out: \"" + LIGHT + "\""), told);
        assertEquals(List.of("KNOWS OBSERVED null " + LIGHT), known());
        assertTrue(offered().contains("listen false"));
    }

    /** When the world corrects a fact, the question stays answered in the history, but the old answer is not shown any more. */
    @Test
    void aCorrectedFactIsNoAnswer() {
        execute(new TypedCommand.AcceptQuest("stones"));
        execute(new TypedCommand.DoActivity("search"));
        UUID old = jdbc.queryForObject("select id from knowledge_claim where campaign_id = ? and fact_ref = 'trailhead/mover'", UUID.class,
                world.campaign());
        long version = Objects.requireNonNull(jdbc.queryForObject("select row_version from knowledge_claim where id = ?", Long.class,
                old));
        internal(new KnowledgeChange.Claim(UUID.randomUUID(), "location:trailhead", Predicate.STATEMENT, null, null, null,
                "The river moved the boundary stones.", "en", Disclosure.HOLDERS, Truth.TRUE, new Supersession(old, version), 0));
        assertEquals("who true null", questions().getFirst());
        assertTrue(offered().contains("search false"));
        assertEquals(List.of(), found("search"));
    }

    /** A copy of the playthrough knows the same and finds nothing twice. */
    @Test
    void aCopyKeepsWhatWasFoundOut() {
        execute(new TypedCommand.DoActivity("search"));
        var export = exports.export(world.owner(), world.adventure(), world.campaign(), CampaignExports.Audience.FULL_OWNER);
        UUID copy = restores.restore(world.owner(), world.adventure(), export.document(), export.sha256(),
                CampaignRestores.Identities.FRESH).campaignId();
        assertEquals(List.of("OBSERVED trailhead/mover", "OBSERVED trailhead/tracks"), jdbc.queryForList("select b.acquisition || ' ' || "
                + "c.fact_ref from knowledge_belief b join knowledge_claim c on c.campaign_id = b.campaign_id and c.id = b.claim_id where "
                + "b.campaign_id = ? order by c.fact_ref", String.class, copy));
        assertEquals(List.of("follow true", "listen true", "search false", "sit null"), offered(copy));
    }

    /** What the narrator is told that an activity found out. */
    private List<String> found(String activity) {
        var events = narrated(execute(new TypedCommand.DoActivity(activity))).events().stream().map(PublicFact::text).toList();
        assertTrue(events.getFirst().startsWith("Player spends "), events.toString());
        return events.stream().filter(text -> text.contains(" finds out: ")).toList();
    }

    /** The activities offered now, each with whether it finds something out. */
    private List<String> offered() {
        return offered(world.campaign());
    }

    private List<String> offered(UUID campaign) {
        return options(campaign).activities().stream().map(activity -> activity.activityId() + " " + activity.finds()).toList();
    }

    private List<String> topics() {
        return options().topics().stream().map(ExplorationOptions.Topic::topicId).toList();
    }

    private ExplorationOptions.Options options() {
        return options(world.campaign());
    }

    /** What the player of one playthrough could do now, read as the page reads it. */
    private ExplorationOptions.Options options(UUID campaign) {
        var content = catalogs.pinned(world.owner(), world.adventure(), campaign);
        var snapshot = new TransactionTemplate(manager);
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return Objects.requireNonNull(snapshot.execute(status -> ExplorationOptions.read(jdbc, campaign, content))).options();
    }

    private PlayPanels.Panels shown() {
        return panels.read(world.owner(), world.adventure(), world.campaign(), null, 20);
    }

    private PlayPanels.Quest quest() {
        return shown().quests().stream().filter(quest -> quest.id().equals("stones")).findFirst().orElseThrow();
    }

    /** The objectives of the quest, each with whether it is met and its answer. */
    private List<String> questions() {
        return quest().objectives().stream().map(objective -> objective.id() + " " + objective.satisfied() + " "
                + (objective.answer() == null ? null : objective.answer().text())).toList();
    }

    /** What the player knows, as stance, way, informant and statement, in the order of the text. */
    private List<String> known() {
        return shown().knowledge().discoveries().stream().map(fact -> fact.stance() + " " + fact.acquisition() + " " + fact.informant()
                + " " + fact.statement()).sorted(Comparator.comparing(entry -> entry.substring(entry.indexOf(' ')))).toList();
    }
}
