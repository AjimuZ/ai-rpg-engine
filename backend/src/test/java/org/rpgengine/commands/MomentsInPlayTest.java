package org.rpgengine.commands;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.commands.ExplorationOptions.Choice;
import org.rpgengine.commands.ExplorationOptions.Cost;
import org.rpgengine.commands.ExplorationOptions.Moment;
import org.rpgengine.commands.ExplorationOptions.Words;
import org.rpgengine.exports.CampaignExports;
import org.rpgengine.exports.CampaignRestores;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.narration.CharacterReplyAssembler;
import org.rpgengine.presentation.NarrationPort;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real PostgreSQL proof that authored moments begin by themselves, one at a time, that a choice has its effects once, and that a moment
 * nobody chose in comes back and then takes its default way out (P22.11, ADR 0097). The story starts at midnight of day 1; the grove is
 * half an hour from the trailhead. The warden asks the player at the gate once the two have spoken. An owl only calls in the grove, and
 * the hermit there has something to show to whoever lit the lantern.
 */
@SpringBootTest
class MomentsInPlayTest extends NarrationCampaign {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypedCommand LIGHT = new TypedCommand.ChooseMoment("gate", "light");
    private static final String BEGINS = "The scene \"At the Gate\" begins: \"The warden lifts a lantern.\" It is now up to Player to "
            + "decide.";
    private static final String PASSES = "The scene \"At the Gate\" passes without a decision of Player.";
    @Autowired private CommandExecutionService service;
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private CampaignExports exports;
    @Autowired private CampaignRestores restores;
    @Autowired private CharacterReplyAssembler replies;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    MomentsInPlayTest() { }

    /** Write three moments, a quest for each thing a condition can ask about them, and what the warden thinks of the answer. */
    @Override
    void adjust(Map<String, byte[]> files) {
        var people = definitions(files, "npcs.json");
        @SuppressWarnings("unchecked")
        var warden = (Map<String, Object>) people.stream().filter(npc -> npc.get("id").equals("warden")).findFirst().orElseThrow()
                .get("data");
        warden.put("relationship", Map.of("dimensions", List.of(Map.of("id", "trust", "min", -20, "max", 20)), "causes", List.of(
                Map.of("on", "moment-chosen", "moment", "gate", "choice", "light", "dimension", "trust", "delta", 5),
                Map.of("on", "moment-chosen", "moment", "gate", "choice", "otherwise", "dimension", "trust", "delta", -5))));
        put(files, "npcs.json", people);
        var items = definitions(files, "items.json");
        items.add(Map.of("id", "candle", "kind", "item", "data", Map.of("name", "Candle", "description", "A stub of wax.", "itemType",
                "misc", "maxStack", 5, "rarity", "ordinary", "appearance", Map.of("id", "candle.wax", "summary", "Yellow wax."))));
        put(files, "items.json", items);
        put(files, "moments.json", List.of(
                moment("gate", Map.of("name", "At the Gate", "opening", "The warden lifts a lantern.", "brief", "The wind is loud.",
                        "with", List.of("warden"), "place", "trailhead", "when", Map.of("spokenWith", "warden"), "offers", 2,
                        "exchanges", 2, "otherwise", "The warden puts the lantern down.", "choices", List.of(
                                Map.of("id", "light", "text", "Light it", "outcome", "The flame holds.", "costs", List.of(Map.of("resource",
                                        "vigor", "amount", 1)), "effects", List.of(Map.of("type", "createItem", "item", "candle",
                                                "quantity", 2))),
                                Map.of("id", "carry", "text", "Carry it up", "outcome", "It is heavy.", "when", Map.of("visited", "tower")),
                                Map.of("id", "climb", "text", "Climb the post", "outcome", "You see far.", "costs", List.of(Map.of(
                                        "resource", "vigor", "amount", 9))),
                                Map.of("id", "refuse", "text", "Shake your head", "outcome", "The warden nods.")))),
                moment("owl", Map.of("name", "An Owl", "opening", "An owl calls twice.", "place", "grove", "priority", 10)),
                moment("stone", Map.of("name", "The Stone", "opening", "The hermit points at a stone.", "with", List.of("hermit"), "when",
                        Map.of("chose", Map.of("moment", "gate", "choice", "light")), "offers", 1, "exchanges", 1, "choices",
                        List.of(Map.of("id", "touch", "text", "Touch it", "outcome", "It is warm."))))));
        var quests = definitions(files, "quests.json");
        Map.of("lit", Map.of("chose", Map.of("moment", "gate", "choice", "light")), "dark", Map.of("chose", Map.of("moment", "gate",
                "choice", "otherwise")), "settled", Map.of("momentOver", "gate"), "heard", Map.of("momentOver", "owl"))
                .forEach((id, when) -> quests.add(Map.of("id", id, "kind", "quest", "data", Map.of("name", "Quest " + id, "summary",
                        "Waits for its condition.", "initialStatus", "undiscovered", "availableWhen", when, "objectives", List.of(Map.of(
                                "id", "wait", "description", "Wait for years.", "when", Map.of("ge", List.of(Map.of("worldTime", "days"),
                                        900)))), "outcomes", List.of(Map.of("id", "waited", "kind", "success", "when", Map.of("objective",
                                                Map.of("quest", id, "id", "wait"))))))));
        put(files, "quests.json", quests);
        @SuppressWarnings("unchecked")
        Map<String, Object> manifest = JSON.readValue(files.get("adventure.json"), Map.class);
        var listed = new ArrayList<Object>((List<?>) manifest.get("files"));
        listed.add(Map.of("path", "moments.json", "category", "anchors"));
        manifest.put("files", listed);
        manifest.put("modules", List.of(Map.of("id", "relationships")));
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
    }

    private static Map<String, Object> moment(String id, Map<String, Object> data) {
        return Map.of("id", id, "kind", "anchor", "data", data);
    }

    /** The choice is told in the author's words, takes no time, pays, gives, moves the bond and answers the conditions at once. */
    @Test
    void aChoiceHasItsWordsAndItsEffects() {
        execute(new TypedCommand.Wait(60));
        assertEquals(List.of(), moments(), "the two have not spoken");
        assertEquals(BEGINS, told(new TypedCommand.Speak(world.warden(), "Good evening.")).getLast());
        long clock = clock();
        int vigor = vigor();
        assertEquals("In the scene \"At the Gate\" Player decides: \"Light it\". What follows: \"The flame holds.\"",
                told(LIGHT).getFirst());
        assertEquals(clock, clock());
        assertEquals(vigor - 1, vigor());
        assertEquals(2, jdbc.queryForObject("select sum(quantity) from item_instance where campaign_id = ? and actor_id = ? and "
                + "definition_id = 'candle'", Integer.class, world.campaign(), world.player()));
        assertEquals(List.of("lit", "settled"), opened());
        assertEquals(List.of("MOMENT_CHOSEN gate 5"), causes());
        refused(OperationAdmissionFailure.Kind.MOMENT_UNAVAILABLE, LIGHT);
        for (int wait = 0; wait < 7; wait++) {
            execute(new TypedCommand.Wait(14_400));
        }
        assertEquals(List.of("MOMENT_BEGAN gate 1", "MOMENT_ENDED gate light"), moments(), "what was decided does not come back");
    }

    /**
     * The narrator is told what waits and how the author wants it told, and that the decision is made; somebody who answers knows only what
     * waits. A choice that depends on a condition is named to neither (P22.11-B).
     */
    @Test
    void theNarratorKnowsWhatWaitsForThePlayer() {
        String brief = "scene.moment.brief|How the author wants it told: The wind is loud.";
        String waits = "scene.moment|The scene \"At the Gate\" waits for Player to decide. The choices: \"Light it\"; \"Climb the post\"; "
                + "\"Shake your head\".";
        assertEquals(List.of(), staged(new TypedCommand.Wait(60)));
        var first = execute(new TypedCommand.Speak(world.warden(), "Good evening."));
        assertTrue(replies.assemble(answer(first)).isEmpty(), "the narrator tells how the moment begins");
        assertEquals(List.of(waits, brief), scene(first));
        var second = execute(new TypedCommand.Speak(world.warden(), "What is it?"));
        assertEquals(List.of(waits), replies.assemble(answer(second)).orElseThrow().facts().stream()
                .filter(fact -> fact.id().startsWith("scene.moment")).map(fact -> fact.id() + "|" + fact.text()).toList());
        assertEquals(List.of(waits, brief), scene(second), "it still waits");
        assertEquals(List.of("scene.moment|The scene \"At the Gate\" is over with the decision of Player.", brief), staged(LIGHT));
        assertEquals(List.of(), staged(new TypedCommand.Wait(60)));
        assertEquals(List.of(), staged(new TypedCommand.Move("grove")), "the owl has no brief, and its event says the rest");
    }

    /**
     * The page is told what waits, for how many commands, and what can be decided: a choice whose condition does not hold is left out, and
     * one the player cannot pay for says so (P22.11-B).
     */
    @Test
    void thePageKnowsWhatCanBeDecided() {
        assertNull(options().moment());
        execute(new TypedCommand.Speak(world.warden(), "Good evening."));
        var expected = new Moment("gate", words("At the Gate"), words("The warden lifts a lantern."), 2, List.of(
                new Choice("light", words("Light it"), List.of(new Cost("vigor", 1)), List.of(), null),
                new Choice("climb", words("Climb the post"), List.of(new Cost("vigor", 9)), List.of(),
                        OperationAdmissionFailure.Kind.RESOURCE_INSUFFICIENT),
                new Choice("refuse", words("Shake your head"), List.of(), List.of(), null)));
        assertEquals(expected, options().moment());
        execute(new TypedCommand.Wait(60));
        assertEquals(new Moment("gate", expected.name(), expected.opening(), 1, expected.choices()), options().moment());
        execute(LIGHT);
        assertNull(options().moment());
    }

    /** Whoever the moment is about keeps the decision, who stands by sees it, and a moment that passes is nobody's memory (P22.11-B). */
    @Test
    void theDecisionIsRemembered() {
        execute(new TypedCommand.Speak(world.warden(), "Good evening."));
        execute(LIGHT);
        assertEquals(List.of("TARGET TALK noticed pinned", "TARGET CHOICE noticed pinned"), memories(world.warden()));
        assertEquals(List.of("WITNESS TALK", "WITNESS CHOICE"), memories(world.lurker()));
        execute(new TypedCommand.Move("grove"));
        execute(new TypedCommand.Wait(60));
        execute(new TypedCommand.Wait(60));
        assertEquals("MOMENT_ENDED stone otherwise", moments().getLast());
        assertEquals(0, jdbc.queryForObject("select count(*) from actor_episode m join actor a on a.id = m.actor_id where "
                + "m.campaign_id = ? and a.definition_id = 'hermit'", Integer.class, world.campaign()));
    }

    /** Only the open choices of the open moment can be made, and a refusal leaves the moment open. */
    @Test
    void whatIsNotOpenIsRefused() {
        refused(OperationAdmissionFailure.Kind.MOMENT_UNAVAILABLE, LIGHT);
        execute(new TypedCommand.Speak(world.warden(), "Good evening."));
        for (var choice : List.of(new TypedCommand.ChooseMoment("gate", "carry"), new TypedCommand.ChooseMoment("gate", "swim"),
                new TypedCommand.ChooseMoment("gate", "otherwise"), new TypedCommand.ChooseMoment("stone", "touch"),
                new TypedCommand.ChooseMoment("owl", "otherwise"), new TypedCommand.ChooseMoment("storm", "light"))) {
            refused(OperationAdmissionFailure.Kind.MOMENT_UNAVAILABLE, choice);
        }
        refused(OperationAdmissionFailure.Kind.RESOURCE_INSUFFICIENT, new TypedCommand.ChooseMoment("gate", "climb"));
        execute(new TypedCommand.ChooseMoment("gate", "refuse"));
        assertEquals(List.of("settled"), opened());
        assertEquals(List.of(), causes(), "the warden has no opinion on that");
    }

    /**
     * Two commands without the choice let the moment pass, and nothing is decided. It comes back on the next day; leaving then is the
     * default way out, which has its words, its conditions and its bond. The same command brings the owl of the grove, which asks nothing.
     */
    @Test
    void whoeverDoesNotChooseGetsTheDefaultWayOut() {
        execute(new TypedCommand.Speak(world.warden(), "Good evening."));
        assertEquals(1, told(new TypedCommand.Wait(60)).size());
        assertEquals(PASSES, told(new TypedCommand.Wait(60)).getLast());
        assertEquals(List.of(), opened());
        refused(OperationAdmissionFailure.Kind.MOMENT_UNAVAILABLE, LIGHT);
        for (int wait = 0; wait < 5; wait++) {
            execute(new TypedCommand.Wait(14_400));
        }
        assertEquals(2, moments().size(), "not twice on one day");
        assertEquals(BEGINS, told(new TypedCommand.Wait(14_400)).getLast());
        var left = told(new TypedCommand.Move("grove"));
        assertEquals("The scene \"An Owl\" begins: \"An owl calls twice.\"", left.getLast());
        assertEquals(1, left.stream().filter((PASSES + " What follows: \"The warden puts the lantern down.\"")::equals).count());
        assertEquals(List.of("dark", "settled"), opened());
        assertEquals(List.of("MOMENT_CHOSEN gate -5"), causes());
        execute(new TypedCommand.Wait(60));
        assertEquals(List.of("heard"), opened(), "what is only told is over with the next command");
        assertEquals(List.of("MOMENT_BEGAN gate 1", "MOMENT_ENDED gate -", "MOMENT_BEGAN gate 2", "MOMENT_ENDED gate otherwise",
                "MOMENT_BEGAN owl 1"), moments());
    }

    /** One moment can wait for the end of another, and one begins with each command, the more urgent first. */
    @Test
    void oneMomentFollowsAnother() {
        execute(new TypedCommand.Speak(world.warden(), "Good evening."));
        execute(LIGHT);
        execute(new TypedCommand.Move("grove"));
        execute(new TypedCommand.Wait(60));
        assertEquals("The scene \"The Stone\" passes without a decision of Player.", told(new TypedCommand.Wait(60)).getLast());
        for (int wait = 0; wait < 7; wait++) {
            execute(new TypedCommand.Wait(14_400));
        }
        assertEquals(List.of("MOMENT_BEGAN gate 1", "MOMENT_ENDED gate light", "MOMENT_BEGAN owl 1", "MOMENT_BEGAN stone 1",
                "MOMENT_ENDED stone otherwise"), moments());
    }

    /** The same request answers the same and writes nothing twice, neither the beginning nor the choice. */
    @Test
    void aRetryChangesNothing() {
        for (var command : List.of(new TypedCommand.Speak(world.warden(), "Good evening."), LIGHT)) {
            var request = new OperationAdmissionService.Command(UUID.randomUUID().toString(), revision(), command.type(),
                    command.payload());
            var first = service.execute(world.owner(), world.adventure(), world.campaign(), request).operation();
            var again = service.execute(world.owner(), world.adventure(), world.campaign(), request).operation();
            assertEquals(first.operationId(), again.operationId());
            assertEquals(first.committedRevision(), again.committedRevision());
        }
        assertEquals(List.of("MOMENT_BEGAN gate 1", "MOMENT_ENDED gate light"), moments());
        assertEquals(List.of("MOMENT_CHOSEN gate 5"), causes());
    }

    /** A copy of the playthrough waits for the same choice. */
    @Test
    void aCopyWaitsForTheSameChoice() {
        execute(new TypedCommand.Speak(world.warden(), "Good evening."));
        var catalog = catalogs.pinned(world.owner(), world.adventure(), world.campaign()).catalog();
        var open = Moments.open(jdbc, world.campaign(), world.player(), catalog);
        assertEquals(List.of("gate", "trailhead", 1), List.of(open.id(), open.place(), open.offer()));
        var export = exports.export(world.owner(), world.adventure(), world.campaign(), CampaignExports.Audience.FULL_OWNER);
        UUID copy = restores.restore(world.owner(), world.adventure(), export.document(), export.sha256(),
                CampaignRestores.Identities.FRESH).campaignId();
        UUID player = jdbc.queryForObject("select actor_id from campaign_event where campaign_id = ? and event_type = 'MOMENT_BEGAN'",
                UUID.class, copy);
        assertEquals(open, Moments.open(jdbc, copy, player, catalog));
    }

    private static Words words(String text) {
        return new Words(text, "en");
    }

    /** What the player could do now, read as the page reads it. */
    private ExplorationOptions.Options options() {
        var content = catalogs.pinned(world.owner(), world.adventure(), world.campaign());
        var snapshot = new TransactionTemplate(manager);
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return Objects.requireNonNull(snapshot.execute(status -> ExplorationOptions.read(jdbc, world.campaign(), content))).options();
    }

    /** What one person remembers, in the order it happened: role, kind, whether the player noticed them, whether it is pinned. */
    private List<String> memories(UUID person) {
        return jdbc.queryForList("select role || ' ' || kind || case when noticed then ' noticed' else '' end || case when pinned then "
                + "' pinned' else '' end from actor_episode where actor_id = ? order by event_sequence", String.class, person);
    }

    /** What asks the person spoken to for an answer to a committed operation. */
    private NarrationPort.Request answer(OperationAdmissionService.OperationView operation) {
        return new NarrationPort.Request(world.adventure(), world.campaign(), operation.operationId(), operation.committedRevision(), 1,
                UUID.randomUUID(), 0);
    }

    /** Commit a command and read what the narrator is told about the authored moment beside the events. */
    private List<String> staged(TypedCommand command) {
        return scene(execute(command));
    }

    private List<String> scene(OperationAdmissionService.OperationView operation) {
        return facts(narrated(operation)).stream().filter(fact -> fact.startsWith("scene.moment")).toList();
    }

    /** Commit a command and read what the narrator is told about it. */
    private List<String> told(TypedCommand command) {
        return narrated(execute(command)).events().stream().map(PublicFact::text).toList();
    }

    /** The command must be refused before anything is written. */
    private void refused(OperationAdmissionFailure.Kind kind, TypedCommand command) {
        long before = revision();
        var failure = assertThrows(OperationAdmissionFailure.class, () -> service.execute(world.owner(), world.adventure(),
                world.campaign(), new OperationAdmissionService.Command(UUID.randomUUID().toString(), before, command.type(),
                        command.payload())));
        assertEquals(kind, failure.kind(), command.toString());
        assertEquals(before, revision());
    }

    /** Every beginning with its offer and every end with its choice, in their order. */
    private List<String> moments() {
        return jdbc.queryForList("select event_type || ' ' || (payload ->> 'momentId') || ' ' || coalesce(payload ->> 'offer', payload ->> "
                + "'choiceId', '-') from campaign_event where campaign_id = ? and event_type in ('MOMENT_BEGAN', 'MOMENT_ENDED') order "
                + "by sequence", String.class, world.campaign());
    }

    /** The quests that became available with the last command. */
    private List<String> opened() {
        return jdbc.queryForList("select payload ->> 'questId' from campaign_event where campaign_id = ? and state_revision = ? and "
                + "event_type = 'QUEST_AVAILABLE' order by 1", String.class, world.campaign(), revision());
    }

    /** What changed the warden's bond so far. */
    private List<String> causes() {
        return jdbc.queryForList("select cause || ' ' || cause_ref || ' ' || delta from relationship_change where campaign_id = ? and "
                + "holder_actor_id = ? order by changed_revision, ordinal", String.class, world.campaign(), world.warden());
    }

    private long clock() {
        return Objects.requireNonNull(jdbc.queryForObject("select world_time_seconds from campaign where id = ?", Long.class,
                world.campaign()));
    }

    private int vigor() {
        return Objects.requireNonNull(jdbc.queryForObject("select current_value from actor_resource where campaign_id = ? and actor_id = ? "
                + "and resource_key = 'vigor'", Integer.class, world.campaign(), world.player()));
    }
}
