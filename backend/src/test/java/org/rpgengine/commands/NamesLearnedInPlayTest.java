package org.rpgengine.commands;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.assets.RuntimeImageRequests;
import org.rpgengine.campaign.CreatedNpcs;
import org.rpgengine.exports.CampaignExports;
import org.rpgengine.inference.contract.KnownActor;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.inference.session.AiRole;
import org.rpgengine.inference.session.Audience;
import org.rpgengine.knowledge.KnowledgeChange;
import org.rpgengine.knowledge.KnowledgeChange.Acquisition;
import org.rpgengine.knowledge.KnowledgeChange.Disclosure;
import org.rpgengine.knowledge.KnowledgeChange.Predicate;
import org.rpgengine.knowledge.KnowledgeChange.Stance;
import org.rpgengine.knowledge.KnowledgeChange.Truth;
import org.rpgengine.knowledge.KnownNames;
import org.rpgengine.memory.ContextAssembler;
import org.rpgengine.memory.ContextBudget;
import org.rpgengine.memory.ResumeCards;
import org.rpgengine.panels.PlayPanels;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real PostgreSQL proof that nothing made for the player names a person before the player's character knows the name (P22.4-B,
 * ADR 0076): one check for every surface that prints a name, before and after a talk, and who counts as knowing it. The gate
 * keeper Osric and the porter Aaron stand beside the player and the recluse Aldous in the grove; each is known by a label.
 */
@SpringBootTest
class NamesLearnedInPlayTest extends NarrationCampaign {
    private static final String POLICY = "d".repeat(64);
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private ContextAssembler contexts;
    @Autowired private ResumeCards cards;
    @Autowired private PlayPanels panels;
    @Autowired private CampaignExports exports;
    @Autowired private RuntimeImageRequests images;
    /** Aaron, who sorts first by name and last by label. */
    private UUID porter;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    NamesLearnedInPlayTest() { }

    /** Give the people of the fixture a name to be learned, and the warden a companion. */
    @Override
    void adjust(Map<String, byte[]> files) {
        put(files, "npcs.json", List.of(person("warden", "Osric", "Gate keeper", "trailhead",
                        Map.of("id", "porter", "ask", "Who carries the bags?", "reveals", List.of(Map.of("nameOf", "porter")))),
                person("porter", "Aaron", "Young porter", "trailhead"), person("hermit", "Aldous", "Old recluse", "grove"),
                Map.of("id", "lurker", "kind", "npc", "data", Map.of("name", "Lurker", "role", "Hidden watcher", "location",
                        "trailhead", "knowledge", "secret"))));
    }

    @SafeVarargs
    private static Map<String, Object> person(String id, String name, String knownAs, String location,
            Map<String, Object>... topics) {
        return Map.of("id", id, "kind", "npc", "data", Map.of("name", name, "knownAs", knownAs, "role", "Local",
                "description", "Wears a grey coat.", "location", location, "topics", List.of(topics)));
    }

    /** Find the companion. */
    @BeforeEach
    void find() {
        porter = CreatedNpcs.id(jdbc, world.campaign(), "porter");
    }

    /**
     * Before any talk every surface shows the label and none a name, also after something was done to the person and with an open
     * promise. After the talk the same surfaces show the name, and the other person is still known by the label.
     */
    @Test
    void noSurfaceNamesSomebodyBeforeTheTalk() {
        promise(world.warden(), world.player(), "I will open the gate at dawn.");
        promise(porter, world.player(), "I will carry your bags.");
        var before = surfaces(execute(new TypedCommand.UseAbility("focus", List.of(world.warden()))));
        before.forEach((surface, text) -> {
            assertTrue(text.contains("Gate keeper"), surface + ": " + text);
            for (String name : List.of("Osric", "Aaron", "Aldous")) {
                assertFalse(text.contains(name), surface + ": " + text);
            }
        });

        var after = surfaces(execute(new TypedCommand.Speak(world.warden(), "Good morning")));
        assertEquals(before.keySet(), after.keySet());
        after.forEach((surface, text) -> {
            assertTrue(text.contains("Osric"), surface + ": " + text);
            for (String name : List.of("Aaron", "Aldous")) {
                assertFalse(text.contains(name), surface + ": " + text);
            }
        });
        for (String surface : List.of("actions", "resume card", "promises", "images")) {
            assertTrue(after.get(surface).contains("Osric") && !after.get(surface).contains("Gate keeper"), after.get(surface));
        }
    }

    /**
     * The narration of the first talk is told that the name is learned, and may let the person speak under it. A second talk
     * teaches nothing: one event, one claim, one belief that names who told it.
     */
    @Test
    void aFirstTalkTeachesTheNameOnce() {
        var context = narrated(execute(new TypedCommand.Speak(world.warden(), "Good morning")));
        assertEquals(List.of("Player says to Osric: \"Good morning\"", "Player learns that Gate keeper is called Osric."),
                context.events().stream().map(PublicFact::text).toList());
        assertTrue(context.speakers().contains(new KnownActor(world.warden(), "Osric")), context.speakers().toString());
        assertTrue(context.speakers().contains(new KnownActor(porter, "Young porter")), context.speakers().toString());

        assertEquals(1, narrated(execute(new TypedCommand.Speak(world.warden(), "Good evening"))).events().size());
        assertEquals(1, count("select count(*) from campaign_event where campaign_id = ? and event_type = 'NAME_LEARNED'"));
        assertEquals(1, count("select count(*) from knowledge_claim where campaign_id = ? and qualifier = 'name' and "
                + "statement = 'Gate keeper is called Osric.' and disclosure = 'HOLDERS'"));
        assertEquals(List.of(List.of(world.player(), "KNOWS", "TOLD", world.warden())), jdbc.query("select holder_actor_id, "
                + "stance, acquisition, informant_actor_id from knowledge_belief where campaign_id = ?",
                (row, index) -> List.of(row.getObject(1, UUID.class), row.getString(2), row.getString(3),
                        row.getObject(4, UUID.class)), world.campaign()));
    }

    /**
     * Somebody else can say who a person is (P22.5-B.2). The player then has the name before the first talk, which teaches nothing
     * more, and the question is not offered again.
     */
    @Test
    void somebodyElseGivesAName() {
        assertEquals(List.of("porter"), topics());
        var context = narrated(execute(new TypedCommand.Speak(world.warden(), "Who carries the bags?", "porter")));
        assertEquals(List.of("Player says to Osric: \"Who carries the bags?\"", "Player learns that Gate keeper is called Osric.",
                "Osric tells Player that Young porter is called Aaron."), context.events().stream().map(PublicFact::text).toList());
        assertTrue(context.speakers().contains(new KnownActor(porter, "Aaron")), context.speakers().toString());
        assertEquals(List.of("Aaron", "Osric"), present());
        assertEquals(List.of(), topics());
        assertEquals(world.warden(), jdbc.queryForObject("select b.informant_actor_id from knowledge_belief b join knowledge_claim c "
                + "on c.id = b.claim_id where b.campaign_id = ? and c.subject_ref = ?", UUID.class, world.campaign(), "actor:" + porter));

        assertEquals(1, narrated(execute(new TypedCommand.Speak(porter, "Good morning"))).events().size());
        assertEquals(1, narrated(execute(new TypedCommand.Speak(world.warden(), "Who carries the bags?", "porter"))).events().size());
        assertEquals(2, count("select count(*) from campaign_event where campaign_id = ? and event_type = 'NAME_LEARNED'"));
    }

    /** Once a person has said who they are, nobody is asked for that name any more. */
    @Test
    void aNameGivenInPersonNeedsNoQuestion() {
        execute(new TypedCommand.Speak(porter, "Good morning"));
        assertEquals(List.of(), topics());
    }

    /** People are sorted by what the player calls them, so their order says nothing about a name. */
    @Test
    void theOrderDoesNotGiveANameAway() {
        execute(new TypedCommand.Wait(60));
        assertEquals(List.of("Gate keeper", "Young porter"), present());
        execute(new TypedCommand.Speak(porter, "Good morning"));
        assertEquals(List.of("Aaron", "Gate keeper"), present());
    }

    /** Somebody seen before is found by the label. The name the player's character never heard finds nobody. */
    @Test
    void aMemoryIsFoundByTheLabelOnly() {
        execute(new TypedCommand.Move("grove"));
        execute(new TypedCommand.Move("trailhead"));
        var asked = recalled(execute(new TypedCommand.Speak(world.warden(), "Where is the old recluse?")));
        assertTrue(asked.stream().anyMatch(fact -> fact.contains("Player saw Old recluse")), asked.toString());
        assertFalse(asked.toString().contains("Aldous"), asked.toString());
        assertEquals(List.of(), recalled(execute(new TypedCommand.Speak(world.warden(), "Where is Aldous?"))));
    }

    /** The people of the world know each other's names, and so does a task that plans with everything. */
    @Test
    void peopleAndPlansKnowTheNames() {
        promise(porter, world.warden(), "I will bring the oil.");
        for (String text : List.of(context(AiRole.GUIDE, Audience.character("actor:" + world.warden())),
                context(AiRole.QUEST_PLANNER, Audience.PRIVILEGED))) {
            assertTrue(text.contains("Osric") && text.contains("Aaron"), text);
            assertFalse(text.contains("Gate keeper") || text.contains("Young porter"), text);
        }
    }

    /** A rumor or a false claim is not a name; what is held as true or is common knowledge is. An unknown viewer has none. */
    @Test
    void onlyAHeldTrueNameCounts() {
        assertEquals("Gate keeper", name(null, world.warden()));
        assertEquals("Gate keeper", name(world.player(), world.warden()));
        assertEquals("Osric", name(world.warden(), world.warden()));
        assertEquals("Osric", name(hermit, world.warden()));
        assertEquals("Player", name(world.player(), world.player()));

        named(world.warden(), "Osric", Disclosure.HOLDERS, Truth.TRUE, Stance.RUMORED);
        named(world.warden(), "Oswald", Disclosure.HOLDERS, Truth.FALSE, Stance.BELIEVES);
        assertEquals("Gate keeper", name(world.player(), world.warden()));
        named(world.warden(), "Osric", Disclosure.HOLDERS, Truth.TRUE, Stance.BELIEVES);
        assertEquals("Osric", name(world.player(), world.warden()));
        assertEquals("Gate keeper", name(null, world.warden()));
        named(porter, "Aaron", Disclosure.COMMON, Truth.TRUE, null);
        assertEquals("Aaron", name(world.player(), porter));
    }

    /** Learning a name is knowledge; the label of the person is part of who they are and stays. */
    @Test
    void theLabelNeverChanges() {
        execute(new TypedCommand.Speak(world.warden(), "Good morning"));
        assertEquals("Gate keeper", jdbc.queryForObject("select known_as from actor where id = ?", String.class, world.warden()));
        assertThrows(DataAccessException.class, () -> jdbc.update("update actor set known_as = 'Guard', row_version = row_version + 1 "
                + "where id = ?", world.warden()));
    }

    /** What the player can do now, read as the page reads it. */
    private ExplorationOptions.Options options() {
        var content = catalogs.pinned(world.owner(), world.adventure(), world.campaign());
        var snapshot = new TransactionTemplate(manager);
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return Objects.requireNonNull(snapshot.execute(status -> ExplorationOptions.read(jdbc, world.campaign(), content))).options();
    }

    /** The topics the player can bring up now. */
    private List<String> topics() {
        return options().topics().stream().map(ExplorationOptions.Topic::topicId).toList();
    }

    /** Every text the player, or a task that speaks to the player, gets now, by surface. The operation is the latest commit. */
    private Map<String, String> surfaces(OperationAdmissionService.OperationView operation) {
        var read = panels.read(world.owner(), world.adventure(), world.campaign(), null, 20);
        var shown = new LinkedHashMap<String, String>();
        shown.put("actions", options().people().toString());
        shown.put("resume card", cards.read(world.owner(), world.adventure(), world.campaign()).toString());
        shown.put("promises", read.knowledge().promises().toString());
        shown.put("journal", read.journal().toString());
        shown.put("player export", exports.export(world.owner(), world.adventure(), world.campaign(),
                CampaignExports.Audience.PLAYER).text());
        shown.put("public context", context(AiRole.NARRATOR, Audience.PUBLIC));
        shown.put("images", images.list(world.owner(), world.adventure(), world.campaign()).orElseThrow().subjects().toString());
        shown.put("narration", narrated(operation).toString());
        return shown;
    }

    /** The context of one task. */
    private String context(AiRole role, Audience audience) {
        return assertInstanceOf(ContextAssembler.Assembled.class, contexts.assemble(new ContextAssembler.Request(
                world.adventure(), world.campaign(), role, audience, null, List.of(), null, 1_000,
                ContextBudget.standard(audience.kind() == Audience.Kind.PRIVILEGED), POLICY))).envelope().json();
    }

    /** The memories told with the narration of the latest commit. */
    private List<String> recalled(OperationAdmissionService.OperationView operation) {
        return facts(narrated(operation)).stream().filter(fact -> fact.startsWith("recall.")).toList();
    }

    /** The people on the resume card, in its order. */
    private List<String> present() {
        return cards.read(world.owner(), world.adventure(), world.campaign()).presentActors().stream()
                .map(ResumeCards.PresentActor::name).toList();
    }

    private String name(UUID viewer, UUID person) {
        return KnownNames.of(jdbc, world.campaign(), viewer, Arrays.asList(person)).get(person);
    }

    /** Record what a person is called and, with a stance, that the player holds it from the recluse. */
    private void named(UUID person, String name, Disclosure disclosure, Truth truth, Stance stance) {
        UUID claim = UUID.randomUUID();
        internal(new KnowledgeChange.Claim(claim, "actor:" + person, Predicate.PROPERTY, null, KnownNames.PROPERTY,
                "\"" + name + "\"", "The name is " + name + ".", "en", disclosure, truth, null, 0));
        if (stance != null) {
            internal(new KnowledgeChange.Belief(UUID.randomUUID(), world.player(), claim, stance, Acquisition.TOLD, hermit, null,
                    null, 0));
        }
    }

    private int count(String query) {
        return Objects.requireNonNull(jdbc.queryForObject(query, Integer.class, world.campaign()));
    }
}
