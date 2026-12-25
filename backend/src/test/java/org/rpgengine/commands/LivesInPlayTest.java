package org.rpgengine.commands;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.exports.CampaignExports;
import org.rpgengine.exports.CampaignRestores;
import org.rpgengine.inference.contract.KnownActor;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.panels.PlayPanels;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real PostgreSQL proof that what becomes of a person is brought about by the player's commands, is seen only by who is there, and
 * takes the person out of the world's rules (P22.6-A, ADR 0080).
 *
 * <p>The hermit in the grove dies two hours into the story. The warden leaves the trailhead after four and is back after six. The
 * miller lives at the tower, is taken to the grove when the player gets there, and is free again once the survey is done. The hidden
 * lurker dies when the player accepts it.
 */
@SpringBootTest
class LivesInPlayTest extends NarrationCampaign {
    private static final String DIED = "The hermit closes her eyes and does not wake up.";
    private static final String TAKEN = "Two riders took the miller to the grove.";
    private static final String FREED = "The riders cut the miller's ropes and ride off.";
    private static final String LEFT = "The warden shoulders his pack and walks north.";
    private static final String BACK = "The warden comes down the northern path.";
    private static final String FELL = "Behind the shelter somebody falls and lies still.";
    private static final String NEWS = "Have you heard anything?";
    private static final String HERMIT = "How is the hermit?";
    @Autowired private CommandExecutionService service;
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private PlayPanels panels;
    @Autowired private CampaignExports exports;
    @Autowired private CampaignRestores restores;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    LivesInPlayTest() { }

    /** Give each of the four a life, and let the warden be asked about the others. */
    @Override
    void adjust(Map<String, byte[]> files) {
        put(files, "npcs.json", List.of(
                npc("warden", Map.of("name", "Warden", "role", "Trail keeper", "location", "trailhead", "witness", true,
                        "reports", List.of(Map.of("to", "miller", "minutes", 30)),
                        "topics", List.of(Map.of("id", "news", "ask", NEWS, "rumors", true), Map.of("id", "hermit", "ask", HERMIT,
                                "reveals", List.of(Map.of("of", "hermit", "fact", "died")))),
                        "facts", List.of(fact("left", LEFT), fact("back", BACK)),
                        "life", Map.of("changes", List.of(change("leaves", "away", hours(4), "left"),
                                change("returns", "active", hours(6), "back"))))),
                npc("lurker", Map.of("name", "Lurker", "role", "Hidden watcher", "location", "trailhead", "knowledge", "secret",
                        "facts", List.of(fact("fell", FELL)),
                        "life", Map.of("changes", List.of(change("falls", "dead", survey("active"), "fell"))))),
                npc("miller", Map.of("name", "Miller", "role", "Grinds the corn", "location", "tower",
                        "schedule", List.of(Map.of("from", "00:00", "location", "tower"), Map.of("from", "01:00", "location", "ridge")),
                        "facts", List.of(Map.of("id", "taken", "text", TAKEN, "visibility", "secret", "rumor",
                                Map.of("truth", "true", "from", List.of("warden"))), fact("freed", FREED)),
                        "life", Map.of("changes", List.of(Map.of("id", "taken", "to", "captive", "at", "grove", "when",
                                Map.of("visited", "grove"), "fact", "taken"), change("freed", "active", survey("completed"), "freed"))))),
                npc("hermit", Map.of("name", "Hermit", "role", "Recluse", "location", "grove",
                        "facts", List.of(fact("died", DIED)),
                        "life", Map.of("changes", List.of(change("dies", "dead", hours(2), "died")))))));
    }

    private static Map<String, Object> npc(String id, Map<String, Object> data) {
        return Map.of("id", id, "kind", "npc", "data", data);
    }

    private static Map<String, Object> fact(String id, String text) {
        return Map.of("id", id, "text", text, "visibility", "secret");
    }

    private static Map<String, Object> change(String id, String to, Map<String, Object> when, String fact) {
        return Map.of("id", id, "to", to, "when", when, "fact", fact);
    }

    /** From this many hours into the story. */
    private static Map<String, Object> hours(int from) {
        return Map.of("ge", List.of(Map.of("worldTime", "hours"), from));
    }

    private static Map<String, Object> survey(String status) {
        return Map.of("questStatus", Map.of("quest", "survey", "status", status));
    }

    /**
     * Whoever is there sees it: one public event in the author's words, which stays as something seen. The dead are in no place, do
     * not answer in the scene they die in, and are neither addressed nor listed afterwards.
     */
    @Test
    void whoIsThereSeesIt() {
        execute(new TypedCommand.Move("grove"));
        assertTrue(speakers(new TypedCommand.Speak(hermit, "Good evening.")).contains(hermit));
        execute(new TypedCommand.Wait(3_600));
        var scene = narrated(execute(new TypedCommand.Wait(1_800)));
        assertEquals("Hermit dies. This is what happens: \"" + DIED + "\"", scene.events().getLast().text());
        assertFalse(scene.speakers().stream().map(KnownActor::actorId).toList().contains(hermit));
        assertFalse(facts(scene).toString().contains("Present: Hermit"), facts(scene).toString());
        assertEquals("DEAD null", life(hermit));
        assertEquals(List.of("KNOWS OBSERVED null " + DIED), known());
        assertEquals(List.of("dies ACTIVE DEAD hermit/died 7200 LIFE_CHANGED PUBLIC"), changes(hermit));

        assertEquals(List.of("Miller"), people());
        refused(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE, new TypedCommand.Speak(hermit, "Wake up."));
        execute(new TypedCommand.Wait(14_400));
        assertEquals("DEAD null", life(hermit));
        assertEquals(1, changes(hermit).size());
    }

    /**
     * Whoever is not there has to be told. The event stays internal and no text for the player or the narrator holds it. Until it
     * has happened nobody can be asked about it; from then on the question teaches it.
     */
    @Test
    void whoIsNotThereHasToBeTold() {
        execute(new TypedCommand.Wait(3_600));
        assertEquals(List.of(), offered());
        refused(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET, new TypedCommand.Speak(world.warden(), HERMIT, "hermit"));

        var scene = narrated(execute(new TypedCommand.Wait(3_600)));
        assertEquals("DEAD null", life(hermit));
        assertEquals(List.of("dies ACTIVE DEAD hermit/died 7200 LIFE_CHANGED INTERNAL"), changes(hermit));
        assertEquals(1, scene.events().size());
        assertFalse((scene.toString() + shown()).contains(DIED));
        assertEquals(List.of(), known());

        assertEquals(List.of("hermit: " + HERMIT), offered());
        assertEquals("Warden tells Player: \"" + DIED + "\"", told(new TypedCommand.Speak(world.warden(), HERMIT, "hermit")).getLast());
        assertEquals(List.of("KNOWS TOLD Warden " + DIED), known());
        assertEquals(List.of(), offered());
    }

    /**
     * A captive is held in one place: it can be met and spoken to there, trades nothing, keeps no routine and hears no news. Set
     * free, it goes back to its routine and hears what it missed.
     */
    @Test
    void aCaptiveStaysWhereItIsHeld() {
        execute(new TypedCommand.Wait(60));
        assertEquals("ACTIVE tower", life(miller()));
        assertEquals(List.of(), heard());
        var arrival = narrated(execute(new TypedCommand.Move("grove")));
        assertEquals("CAPTIVE grove", life(miller()));
        // It was done before the player got there: they find the captive, not the deed.
        assertFalse(arrival.events().toString().contains(TAKEN));
        assertTrue(facts(arrival).stream().anyMatch(fact -> fact.contains("Present: Miller, Grinds the corn, held captive here.")),
                facts(arrival).toString());
        assertEquals(List.of("Hermit", "Miller"), people());
        execute(new TypedCommand.Speak(miller(), "Who did this to you?"));
        refused(OperationAdmissionFailure.Kind.TRADE_REFUSED, new TypedCommand.TradeItems(miller(),
                List.of(new TypedCommand.TradeItems.Line(UUID.randomUUID(), 1)),
                List.of(new TypedCommand.TradeItems.Line(UUID.randomUUID(), 1))));

        // The rumor starts once it has happened, and the routine would have changed at one o'clock.
        execute(new TypedCommand.Wait(3_600));
        assertEquals("CAPTIVE grove", life(miller()));
        assertEquals(List.of("miller/taken warden"), heard());

        var free = told(new TypedCommand.AcceptQuest("survey"));
        assertTrue(free.contains("Miller is free again. This is what happens: \"" + FREED + "\""), free.toString());
        assertEquals("ACTIVE ridge", life(miller()));
        assertEquals(List.of("taken ACTIVE CAPTIVE miller/taken 1860 LIFE_CHANGED INTERNAL",
                "freed CAPTIVE ACTIVE miller/freed 5460 LIFE_CHANGED PUBLIC"), changes(miller()));
        assertEquals(List.of("miller/taken warden", "miller/taken miller"), heard());
    }

    /**
     * Somebody goes away before the player's eyes and comes back to the place they live at. One long wait past both times brings the
     * first, and the next command the second.
     */
    @Test
    void somebodyGoesAwayAndComesBack() {
        execute(new TypedCommand.Wait(10_800));
        var scene = narrated(execute(new TypedCommand.Wait(14_400)));
        assertEquals("Warden leaves these parts. This is what happens: \"" + LEFT + "\"", scene.events().getLast().text());
        assertFalse(scene.speakers().stream().map(KnownActor::actorId).toList().contains(world.warden()));
        assertEquals("AWAY null", life(world.warden()));
        refused(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE, new TypedCommand.Speak(world.warden(), "Wait!"));

        assertEquals("Warden is back. This is what happens: \"" + BACK + "\"", told(new TypedCommand.Wait(60)).getLast());
        assertEquals("ACTIVE trailhead", life(world.warden()));
        assertTrue(speakers(new TypedCommand.Speak(world.warden(), "Welcome back.")).contains(world.warden()));
        execute(new TypedCommand.Wait(14_400));
        assertEquals(2, changes(world.warden()).size());
    }

    /** What happens to somebody the player cannot perceive is not told, also when it happens beside them. */
    @Test
    void aHiddenPersonDiesUnnoticed() {
        var scene = narrated(execute(new TypedCommand.AcceptQuest("survey")));
        assertEquals("DEAD null", life(world.lurker()));
        assertEquals(List.of("falls ACTIVE DEAD lurker/fell 0 LIFE_CHANGED INTERNAL"), changes(world.lurker()));
        for (String hidden : List.of(FELL, "Lurker")) {
            assertFalse((scene.toString() + shown()).contains(hidden), hidden);
        }
        assertEquals(List.of(), known());
    }

    /** A copy of the playthrough has new people, whose lives go on from where they were. */
    @Test
    void aRestoredCopyKeepsTheLives() {
        execute(new TypedCommand.Wait(7_200));
        var export = exports.export(world.owner(), world.adventure(), world.campaign(), CampaignExports.Audience.FULL_OWNER);
        UUID copy = restores.restore(world.owner(), world.adventure(), export.document(), export.sha256(),
                CampaignRestores.Identities.FRESH).campaignId();
        assertEquals("DEAD", jdbc.queryForObject("select life_status from actor where campaign_id = ? and definition_id = 'hermit'",
                String.class, copy));
        assertEquals(List.of("hermit: " + HERMIT), offered(copy));
    }

    /** The database refuses a status without its cause, a return from the dead and a rewritten history. */
    @Test
    void theDatabaseKeepsLivesHonest() {
        for (String forged : List.of("update actor set life_status = 'CAPTIVE' where id = ?",
                "update actor set life_status = 'DEAD', location_id = null where id = ?")) {
            assertThrows(DataAccessException.class, () -> jdbc.update(forged, hermit), forged);
        }
        assertThrows(DataAccessException.class, () -> jdbc.update("update actor set life_status = 'CAPTIVE' where id = ?",
                world.player()));
        execute(new TypedCommand.Wait(7_200));
        for (String forged : List.of("update actor set life_status = 'ACTIVE' where id = ?",
                "update actor set location_id = 'grove' where id = ?", "delete from actor_life_change where actor_id = ?",
                "update actor_life_change set status_after = 'AWAY' where actor_id = ?")) {
            assertThrows(DataAccessException.class, () -> jdbc.update(forged, hermit), forged);
        }
        assertEquals("DEAD null", life(hermit));
    }

    private UUID miller() {
        return jdbc.queryForObject("select id from actor where campaign_id = ? and definition_id = 'miller'", UUID.class,
                world.campaign());
    }

    /** Status and place of one person. */
    private String life(UUID person) {
        return jdbc.queryForObject("select life_status || ' ' || coalesce(location_id, 'null') from actor where id = ?", String.class,
                person);
    }

    /** The recorded changes of one person: which, before, after, the fact, world time, and the type and visibility of the cause. */
    private List<String> changes(UUID person) {
        return jdbc.queryForList("select l.change_id || ' ' || l.status_before || ' ' || l.status_after || ' ' || l.fact_ref || ' ' || "
                + "l.changed_world_time || ' ' || e.event_type || ' ' || e.visibility from actor_life_change l join campaign_event e "
                + "on e.campaign_id = l.campaign_id and e.sequence = l.event_sequence where l.actor_id = ? order by "
                + "l.changed_revision", String.class, person);
    }

    /** Who of the world has heard which rumor, in the order it reached them. */
    private List<String> heard() {
        return jdbc.queryForList("select c.fact_ref || ' ' || h.definition_id from knowledge_belief b join knowledge_claim c on "
                + "c.campaign_id = b.campaign_id and c.id = b.claim_id join actor h on h.id = b.holder_actor_id where "
                + "b.campaign_id = ? and h.kind = 'NPC' order by b.learned_world_time", String.class, world.campaign());
    }

    /** What the player knows: stance, how, from whom and the words. */
    private List<String> known() {
        return panels.read(world.owner(), world.adventure(), world.campaign(), null, 20).knowledge().discoveries().stream()
                .map(fact -> fact.stance() + " " + fact.acquisition() + " " + fact.informant() + " " + fact.statement()).toList();
    }

    /** Everything the panels show. */
    private String shown() {
        return panels.read(world.owner(), world.adventure(), world.campaign(), null, 20).toString();
    }

    /** Commit a command and read what the narrator is told about it. */
    private List<String> told(TypedCommand command) {
        return narrated(execute(command)).events().stream().map(PublicFact::text).toList();
    }

    /** Commit a command and read who may speak in its scene. */
    private List<UUID> speakers(TypedCommand command) {
        return narrated(execute(command)).speakers().stream().map(KnownActor::actorId).toList();
    }

    /** Names of the people the page offers to talk to. */
    private List<String> people() {
        return options(world.campaign()).people().stream().map(ExplorationOptions.Person::name).sorted().toList();
    }

    /** What the player can ask now, as {@code topic: question}. */
    private List<String> offered() {
        return offered(world.campaign());
    }

    private List<String> offered(UUID campaign) {
        return options(campaign).topics().stream().map(topic -> topic.topicId() + ": " + topic.ask()).toList();
    }

    /** What the player could do now, read as the page reads it. */
    private ExplorationOptions.Options options(UUID campaign) {
        var content = catalogs.pinned(world.owner(), world.adventure(), campaign);
        var snapshot = new TransactionTemplate(manager);
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return Objects.requireNonNull(snapshot.execute(status -> ExplorationOptions.read(jdbc, campaign, content))).options();
    }

    /** The command must be refused before anything is written. */
    private void refused(OperationAdmissionFailure.Kind kind, TypedCommand command) {
        long before = revision();
        var failure = assertThrows(OperationAdmissionFailure.class, () -> service.execute(world.owner(), world.adventure(),
                world.campaign(), new OperationAdmissionService.Command(UUID.randomUUID().toString(), before, command.type(),
                        command.payload())));
        assertEquals(kind, failure.kind());
        assertEquals(before, revision());
    }
}
