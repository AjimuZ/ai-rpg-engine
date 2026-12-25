package org.rpgengine.commands;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real PostgreSQL proof that a rumor starts with the people its author names, travels along their report routes and reaches the
 * player as hearsay, whatever its truth is (P22.5-B, ADR 0078). The warden at the trailhead tells the hermit in the grove after half
 * an hour, the hermit tells the warden back after as long, and the miller at the tower after an hour.
 */
@SpringBootTest
class RumorsInPlayTest extends NarrationCampaign {
    private static final String BRIDGE = "The old bridge will not last the winter.";
    private static final String GHOST = "Somebody walks in the grove at night and leaves no prints.";
    private static final String SURVEY = "A stranger has taken the survey job.";
    private static final String ASK = "Have you heard anything?";
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private PlayPanels panels;
    @Autowired private CampaignExports exports;
    @Autowired private CampaignRestores restores;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    RumorsInPlayTest() { }

    /** Give the people of the fixture routes and a question about rumors, and two places the rumors. */
    @Override
    void adjust(Map<String, byte[]> files) {
        var rumors = Map.of("id", "rumors", "ask", ASK, "rumors", true);
        put(files, "npcs.json", List.of(
                Map.of("id", "warden", "kind", "npc", "data", Map.of("name", "Warden", "role", "Trail keeper", "location", "trailhead",
                        "witness", true, "reports", List.of(Map.of("to", "hermit", "minutes", 30)), "topics", List.of(rumors))),
                Map.of("id", "lurker", "kind", "npc", "data", Map.of("name", "Lurker", "role", "Hidden watcher", "location",
                        "trailhead", "knowledge", "secret")),
                Map.of("id", "miller", "kind", "npc", "data", Map.of("name", "Miller", "role", "Miller", "location", "tower")),
                Map.of("id", "hermit", "kind", "npc", "data", Map.of("name", "Hermit", "role", "Recluse", "location", "grove",
                        "witness", true, "reports", List.of(Map.of("to", "warden", "minutes", 30), Map.of("to", "miller", "minutes", 60)),
                        "topics", List.of(rumors, Map.of("id", "bridge", "ask", "Did you see the bridge?", "reveals",
                                List.of(Map.of("of", "trailhead", "fact", "bridge"))))))));
        var places = definitions(files, "locations.json");
        for (var place : places) {
            @SuppressWarnings("unchecked")
            var data = (Map<String, Object>) place.get("data");
            if (place.get("id").equals("trailhead")) {
                data.put("facts", List.of(fact("bridge", BRIDGE, Map.of("truth", "true", "from", List.of("warden"))),
                        fact("survey", SURVEY, Map.of("from", List.of("warden"), "when", Map.of("questStatus",
                                Map.of("quest", "survey", "status", "active"))))));
            } else if (place.get("id").equals("grove")) {
                data.put("facts", List.of(fact("ghost", GHOST, Map.of("truth", "false", "from", List.of("hermit")))));
            }
        }
        put(files, "locations.json", places);
    }

    private static Map<String, Object> fact(String id, String text, Map<String, Object> rumor) {
        return Map.of("id", id, "text", text, "visibility", "secret", "rumor", rumor);
    }

    /**
     * Nobody has heard anything before the first action. From then on the warden can be asked, and no text made for the player holds
     * the rumor until it is told. It is narrated as a rumor, kept as one, and told once.
     */
    @Test
    void aRumorIsHeardFromSomebodyOnce() {
        assertEquals(List.of(), offered());
        var before = narrated(execute(new TypedCommand.Wait(60)));
        assertEquals(List.of("rumors: " + ASK), offered());
        for (String rumor : List.of(BRIDGE, GHOST, SURVEY)) {
            assertFalse((before + shown()).contains(rumor), rumor);
        }

        assertEquals(List.of("Player says to Warden: \"" + ASK + "\"", "Warden passes on a rumor to Player: \"" + BRIDGE + "\""),
                heard(world.warden()));
        assertEquals(List.of(List.of("RUMORED", "Warden", BRIDGE)), known());
        assertEquals(List.of(), offered());
        assertEquals(1, heard(world.warden()).size());
        assertEquals(1, known().size());
    }

    /** Whether a rumor is so is stored with the claim, and neither the event nor what the player can read tells it. */
    @Test
    void nothingTellsWhetherItIsTrue() {
        execute(new TypedCommand.Move("grove"));
        assertEquals("Hermit passes on a rumor to Player: \"" + GHOST + "\"", heard(hermit).getLast());
        assertEquals(List.of("FALSE", "TRUE"), jdbc.queryForList("select truth from knowledge_claim where campaign_id = ? and "
                + "fact_ref is not null order by truth", String.class, world.campaign()));
        assertEquals(Set.of("actorId", "informantActorId", "statement", "locale"), Set.copyOf(jdbc.queryForList(
                "select jsonb_object_keys(payload::jsonb) from campaign_event where campaign_id = ? and event_type = 'RUMOR_HEARD'",
                String.class, world.campaign())));
        for (String truth : List.of("FALSE", "UNDETERMINED", "truth")) {
            assertFalse(shown().contains(truth), truth);
        }
    }

    /**
     * A rumor goes on from whoever heard it, at the route's pace, also when one long wait covers the whole way. Everybody hears it
     * once, the way back included, and no event says that it travelled.
     */
    @Test
    void aRumorTravelsAlongTheRoutes() {
        execute(new TypedCommand.Wait(60));
        assertEquals(List.of("grove/ghost hermit null 60", "trailhead/bridge warden null 60"), travelled());
        int events = count("select count(*) from campaign_event where campaign_id = ?");
        execute(new TypedCommand.Wait(7_200));
        var everywhere = List.of("grove/ghost hermit null 60", "grove/ghost warden hermit 1860", "grove/ghost miller hermit 3660",
                "trailhead/bridge warden null 60", "trailhead/bridge hermit warden 1860", "trailhead/bridge miller hermit 5460");
        assertEquals(everywhere, travelled());
        assertEquals(events + 1, count("select count(*) from campaign_event where campaign_id = ?"));
        execute(new TypedCommand.Wait(7_200));
        assertEquals(everywhere, travelled());
        assertEquals(List.of("Warden passes on a rumor to Player: \"" + GHOST + "\"",
                "Warden passes on a rumor to Player: \"" + BRIDGE + "\""), heard(world.warden()).subList(1, 3));
    }

    /** A rumor about what the player did starts when it is done, and the latest one is told first. */
    @Test
    void aRumorStartsWhenItsConditionHolds() {
        execute(new TypedCommand.Wait(60));
        execute(new TypedCommand.Wait(60));
        assertEquals(0, count("select count(*) from knowledge_claim where campaign_id = ? and fact_ref = 'trailhead/survey'"));
        execute(new TypedCommand.AcceptQuest("survey"));
        assertEquals(List.of("Warden passes on a rumor to Player: \"" + SURVEY + "\"",
                "Warden passes on a rumor to Player: \"" + BRIDGE + "\""), heard(world.warden()).subList(1, 3));
    }

    /** Somebody who knows turns hearsay into knowledge, and what the player knows is not told as a rumor afterwards. */
    @Test
    void whoKnowsItTurnsARumorIntoKnowledge() {
        execute(new TypedCommand.Wait(60));
        heard(world.warden());
        execute(new TypedCommand.Move("grove"));
        assertTrue(offered().contains("bridge: Did you see the bridge?"), offered().toString());
        assertEquals("Hermit tells Player: \"" + BRIDGE + "\"", narrated(execute(new TypedCommand.Speak(hermit,
                "Did you see the bridge?", "bridge"))).events().getLast().text());
        assertEquals(List.of(List.of("KNOWS", "Hermit", BRIDGE)), known());
        assertEquals(1, count("select count(*) from knowledge_claim where campaign_id = ? and fact_ref = 'trailhead/bridge'"));
        assertFalse(offered().contains("bridge: Did you see the bridge?"));
        assertEquals("Hermit passes on a rumor to Player: \"" + GHOST + "\"", heard(hermit).getLast());
        assertEquals(List.of(), offered());
    }

    /** Who learned a fact before its rumor arrived does not hear it as one. */
    @Test
    void whatIsKnownIsNotARumorAnyMore() {
        execute(new TypedCommand.Move("grove"));
        execute(new TypedCommand.Speak(hermit, "Did you see the bridge?", "bridge"));
        execute(new TypedCommand.Move("trailhead"));
        assertEquals(List.of(), offered());
        assertEquals(1, heard(world.warden()).size());
        assertEquals(List.of(List.of("KNOWS", "Hermit", BRIDGE)), known());
    }

    /** When the world corrects a rumor, nobody passes the old words on. */
    @Test
    void aCorrectedRumorStops() {
        execute(new TypedCommand.Wait(60));
        UUID old = jdbc.queryForObject("select id from knowledge_claim where campaign_id = ? and fact_ref = 'trailhead/bridge'",
                UUID.class, world.campaign());
        long version = Objects.requireNonNull(jdbc.queryForObject("select row_version from knowledge_claim where id = ?", Long.class,
                old));
        internal(new KnowledgeChange.Claim(UUID.randomUUID(), "location:trailhead", Predicate.STATEMENT, null, null, null,
                "The old bridge was repaired.", "en", Disclosure.HOLDERS, Truth.TRUE, new Supersession(old, version), 0));
        assertEquals(List.of(), offered());
        execute(new TypedCommand.Wait(7_200));
        assertEquals(1, Objects.requireNonNull(jdbc.queryForObject("select count(*) from knowledge_belief where claim_id = ?",
                Integer.class, old)));
        assertEquals(List.of("Warden passes on a rumor to Player: \"" + GHOST + "\""),
                heard(world.warden()).stream().skip(1).toList());
    }

    /** A playthrough restored as a copy has new identities; what was heard there is not offered again. */
    @Test
    void aRestoredCopyKeepsWhatWasHeard() {
        execute(new TypedCommand.Wait(60));
        heard(world.warden());
        var export = exports.export(world.owner(), world.adventure(), world.campaign(), CampaignExports.Audience.FULL_OWNER);
        UUID copy = restores.restore(world.owner(), world.adventure(), export.document(), export.sha256(),
                CampaignRestores.Identities.FRESH).campaignId();
        assertEquals(3, jdbc.queryForObject("select count(*) from knowledge_belief where campaign_id = ? and stance = 'RUMORED'",
                Integer.class, copy));
        assertEquals(List.of(), offered(copy));
    }

    /** Ask one person about rumors and read what the narrator is told. */
    private List<String> heard(UUID person) {
        return narrated(execute(new TypedCommand.Speak(person, ASK, "rumors"))).events().stream().map(PublicFact::text).toList();
    }

    /** What the people of the world have heard: rumor, holder, informant and world time, in the order it reached them. */
    private List<String> travelled() {
        return jdbc.queryForList("select c.fact_ref || ' ' || h.definition_id || ' ' || coalesce(i.definition_id, 'null') || ' ' || "
                + "b.learned_world_time from knowledge_belief b join knowledge_claim c on c.campaign_id = b.campaign_id and c.id = "
                + "b.claim_id join actor h on h.id = b.holder_actor_id left join actor i on i.id = b.informant_actor_id where "
                + "b.campaign_id = ? and h.kind = 'NPC' and b.stance = 'RUMORED' order by c.fact_ref, b.learned_world_time",
                String.class, world.campaign());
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

    /** What the player knows or has heard, as stance, informant and statement. */
    private List<List<String>> known() {
        return panels.read(world.owner(), world.adventure(), world.campaign(), null, 20).knowledge().discoveries().stream()
                .map(fact -> List.of(fact.stance(), fact.informant(), fact.statement())).toList();
    }

    /** Everything the panels show. */
    private String shown() {
        return panels.read(world.owner(), world.adventure(), world.campaign(), null, 20).toString();
    }

    private int count(String query) {
        return Objects.requireNonNull(jdbc.queryForObject(query, Integer.class, world.campaign()));
    }
}
