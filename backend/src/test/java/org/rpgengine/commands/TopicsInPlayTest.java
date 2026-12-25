package org.rpgengine.commands;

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
import org.rpgengine.panels.PlayPanels;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real PostgreSQL proof that a topic of conversation teaches the player what its author wrote, once, and nothing else does
 * (P22.5-A, ADR 0077). The warden at the trailhead and the hermit in the grove know who moved the stones.
 */
@SpringBootTest
class TopicsInPlayTest extends NarrationCampaign {
    private static final String STONES = "The warden moved the boundary stones.";
    private static final String SPRING = "The spring by the trail dried up last summer.";
    private static final String LIGHT = "A lantern burns in the grove every night.";
    private static final String PAID = "Somebody is paid to count the travellers.";
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private PlayPanels panels;
    @Autowired private CampaignExports exports;
    @Autowired private CampaignRestores restores;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    TopicsInPlayTest() { }

    /** Give the people of the fixture something to be asked about, and two places a fact. */
    @Override
    void adjust(Map<String, byte[]> files) {
        put(files, "npcs.json", List.of(
                Map.of("id", "warden", "kind", "npc", "data", Map.of("name", "Warden", "role", "Trail keeper", "location", "trailhead",
                        "facts", List.of(fact("stones", STONES)), "topics", List.of(
                                Map.of("id", "stones", "ask", "Who moved the stones?", "reveals",
                                        List.of(Map.of("fact", "stones"), Map.of("of", "trailhead", "fact", "spring"))),
                                Map.of("id", "work", "ask", "Is there any work?", "when", Map.of("questStatus",
                                        Map.of("quest", "survey", "status", "available")), "reveals",
                                        List.of(Map.of("of", "trailhead", "fact", "spring"))),
                                Map.of("id", "grove", "ask", "What burns in the grove?", "when", Map.of("all", List.of(
                                        Map.of("visited", "grove"), Map.of("possesses", Map.of("item", "kit")))), "reveals",
                                        List.of(Map.of("of", "grove", "fact", "light"))),
                                Map.of("id", "watcher", "ask", "Who is watching us?", "when", Map.of("questStatus",
                                        Map.of("quest", "survey", "status", "active")), "reveals",
                                        List.of(Map.of("of", "lurker", "fact", "paid")))))),
                Map.of("id", "lurker", "kind", "npc", "data", Map.of("name", "Lurker", "role", "Hidden watcher", "location",
                        "trailhead", "knowledge", "secret", "facts", List.of(fact("paid", PAID)))),
                Map.of("id", "hermit", "kind", "npc", "data", Map.of("name", "Hermit", "role", "Recluse", "location", "grove",
                        "topics", List.of(Map.of("id", "news", "ask", "Any news of the stones?", "reveals",
                                List.of(Map.of("of", "warden", "fact", "stones"))))))));
        var places = definitions(files, "locations.json");
        for (var place : places) {
            @SuppressWarnings("unchecked")
            var data = (Map<String, Object>) place.get("data");
            if (place.get("id").equals("trailhead")) {
                data.put("facts", List.of(fact("spring", SPRING)));
            } else if (place.get("id").equals("grove")) {
                data.put("facts", List.of(fact("light", LIGHT)));
            }
        }
        put(files, "locations.json", places);
    }

    private static Map<String, Object> fact(String id, String text) {
        return Map.of("id", id, "text", text, "visibility", "secret");
    }

    /**
     * Before the question no text made for the player holds the answer. The answer is narrated as the person's own words and is in
     * "What you know" from then on; the question is not offered again, and asking it again teaches nothing.
     */
    @Test
    void aQuestionTeachesItsFactsOnce() {
        assertEquals(List.of("stones: Who moved the stones?", "work: Is there any work?"), offered());
        var before = narrated(execute(new TypedCommand.Wait(60)));
        for (String secret : List.of(STONES, SPRING, LIGHT, PAID)) {
            assertFalse((before + shown()).contains(secret), secret);
        }

        var question = new TypedCommand.Speak(world.warden(), "Who moved the stones?", "stones");
        var told = narrated(execute(question));
        assertEquals(List.of("Player says to Warden: \"Who moved the stones?\"", "Warden tells Player: \"" + STONES + "\"",
                "Warden tells Player: \"" + SPRING + "\""), told.events().stream().map(PublicFact::text).toList());
        assertEquals(List.of(List.of("KNOWS", "Warden", STONES), List.of("KNOWS", "Warden", SPRING)), known());
        assertEquals(List.of(), offered());

        assertEquals(1, narrated(execute(question)).events().size());
        assertEquals(2, count("select count(*) from knowledge_claim where campaign_id = ? and predicate = 'STATEMENT'"));
        assertEquals(2, count("select count(*) from knowledge_belief where campaign_id = ?"));
    }

    /** One fact is one record of the world, whoever tells it: a second person has nothing new to say about it. */
    @Test
    void theSameFactFromSomebodyElseIsKnown() {
        execute(new TypedCommand.Move("grove"));
        assertEquals(List.of("news: Any news of the stones?"), offered());
        execute(new TypedCommand.Speak(hermit, "Any news of the stones?", "news"));
        assertEquals(List.of(List.of("KNOWS", "Hermit", STONES)), known());
        assertEquals("actor:" + world.warden(), jdbc.queryForObject("select subject_ref from knowledge_claim where campaign_id = ? "
                + "and predicate = 'STATEMENT'", String.class, world.campaign()));
        assertEquals(hermit, jdbc.queryForObject("select informant_actor_id from knowledge_belief where campaign_id = ?",
                UUID.class, world.campaign()));

        execute(new TypedCommand.Move("trailhead"));
        // The warden's first topic still has the spring to tell, and only that.
        var told = narrated(execute(new TypedCommand.Speak(world.warden(), "Who moved the stones?", "stones"))).events();
        assertEquals("Warden tells Player: \"" + SPRING + "\"", told.getLast().text());
        assertEquals(2, told.size());
    }

    /**
     * A topic opens with what the player did and has. A closed one, an unknown one and one of somebody else are the same refusal,
     * which leaves nothing behind.
     */
    @Test
    void aConditionOpensAndClosesATopic() {
        long before = revision();
        for (var closed : List.of(new TypedCommand.Speak(world.warden(), "What burns in the grove?", "grove"),
                new TypedCommand.Speak(world.warden(), "Who is watching us?", "watcher"),
                new TypedCommand.Speak(world.warden(), "Any news?", "news"),
                new TypedCommand.Speak(world.warden(), "Hello?", "nothing"))) {
            assertEquals(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET,
                    assertThrows(OperationAdmissionFailure.class, () -> execute(closed)).kind(), closed.topicId());
        }
        assertEquals(before, revision());
        assertEquals(List.of(), known());

        execute(new TypedCommand.AcceptQuest("survey"));
        assertEquals(List.of("stones: Who moved the stones?", "watcher: Who is watching us?"), offered());
        execute(new TypedCommand.Move("grove"));
        execute(new TypedCommand.Move("trailhead"));
        assertTrue(offered().contains("grove: What burns in the grove?"), offered().toString());
        assertEquals("Warden tells Player: \"" + LIGHT + "\"", narrated(execute(new TypedCommand.Speak(world.warden(),
                "What burns in the grove?", "grove"))).events().getLast().text());
        assertEquals("location:grove", jdbc.queryForObject("select subject_ref from knowledge_claim where campaign_id = ? and "
                + "statement = ?", String.class, world.campaign(), LIGHT));
    }

    /** A fact about somebody hidden is told without saying who it is about. */
    @Test
    void aFactAboutSomebodyHiddenNamesNobody() {
        execute(new TypedCommand.AcceptQuest("survey"));
        var told = narrated(execute(new TypedCommand.Speak(world.warden(), "Who is watching us?", "watcher")));
        assertEquals("Warden tells Player: \"" + PAID + "\"", told.events().getLast().text());
        assertEquals("definition:lurker", jdbc.queryForObject("select subject_ref from knowledge_claim where campaign_id = ? and "
                + "statement = ?", String.class, world.campaign(), PAID));
        assertFalse((told + shown()).contains("Lurker"));
        assertEquals(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE, assertThrows(OperationAdmissionFailure.class,
                () -> execute(new TypedCommand.Speak(world.lurker(), "Hello"))).kind());
    }

    /** Words alone stay words: the same question without its topic writes no knowledge, whatever it says. */
    @Test
    void wordsAloneTeachNothing() {
        assertEquals(1, narrated(execute(new TypedCommand.Speak(world.warden(), "Who moved the stones? " + STONES))).events().size());
        assertEquals(List.of(), known());
        assertEquals(List.of("stones: Who moved the stones?", "work: Is there any work?"), offered());
    }

    /** When the world corrects a fact, the old one is not told again. */
    @Test
    void aCorrectedFactIsNotTold() {
        execute(new TypedCommand.Speak(world.warden(), "Who moved the stones?", "stones"));
        UUID old = jdbc.queryForObject("select id from knowledge_claim where campaign_id = ? and statement = ?", UUID.class,
                world.campaign(), STONES);
        long version = Objects.requireNonNull(jdbc.queryForObject("select row_version from knowledge_claim where id = ?", Long.class,
                old));
        internal(new KnowledgeChange.Claim(UUID.randomUUID(), "actor:" + world.warden(), Predicate.STATEMENT, null, null, null,
                "The river moved the boundary stones.", "en", Disclosure.HOLDERS, Truth.TRUE, new Supersession(old, version), 0));
        execute(new TypedCommand.Move("grove"));
        assertEquals(List.of(), offered());
        assertEquals(1, narrated(execute(new TypedCommand.Speak(hermit, "Any news of the stones?", "news"))).events().size());
    }

    /** A playthrough restored as a copy has new identities and the same facts: what the character knows is not offered again. */
    @Test
    void aRestoredCopyKeepsWhatWasTold() {
        execute(new TypedCommand.Speak(world.warden(), "Who moved the stones?", "stones"));
        var export = exports.export(world.owner(), world.adventure(), world.campaign(), CampaignExports.Audience.FULL_OWNER);
        UUID copy = restores.restore(world.owner(), world.adventure(), export.document(), export.sha256(),
                CampaignRestores.Identities.FRESH).campaignId();
        assertEquals(List.of("trailhead/spring", "warden/stones"), jdbc.queryForList("select fact_ref from knowledge_claim where "
                + "campaign_id = ? and predicate = 'STATEMENT' order by fact_ref", String.class, copy));
        assertEquals(List.of(), offered(copy));
    }

    /** What the player can ask now, as {@code topic: question}, read as the page reads it. */
    private List<String> offered() {
        return offered(world.campaign());
    }

    /** What the player of one playthrough can ask now. */
    private List<String> offered(UUID campaign) {
        var content = catalogs.pinned(world.owner(), world.adventure(), campaign);
        var snapshot = new TransactionTemplate(manager);
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return Objects.requireNonNull(snapshot.execute(status -> ExplorationOptions.read(jdbc, campaign, content)))
                .options().topics().stream().map(topic -> topic.topicId() + ": " + topic.ask()).toList();
    }

    /** What the player knows, as stance, informant and statement, in the order of the text. */
    private List<List<String>> known() {
        return panels.read(world.owner(), world.adventure(), world.campaign(), null, 20).knowledge().discoveries().stream()
                .map(fact -> List.of(fact.stance(), fact.informant(), fact.statement()))
                .sorted(java.util.Comparator.comparing(entry -> entry.getLast().equals(STONES) ? 0 : 1)).toList();
    }

    /** Everything the panels show. */
    private String shown() {
        return panels.read(world.owner(), world.adventure(), world.campaign(), null, 20).toString();
    }

    private int count(String query) {
        return Objects.requireNonNull(jdbc.queryForObject(query, Integer.class, world.campaign()));
    }
}
