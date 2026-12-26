package org.rpgengine.commands;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.commands.ExplorationOptions.Attempt;
import org.rpgengine.commands.ExplorationOptions.Circumstance;
import org.rpgengine.commands.ExplorationOptions.Contest;
import org.rpgengine.commands.ExplorationOptions.ContestStep;
import org.rpgengine.commands.ExplorationOptions.Words;
import org.rpgengine.exports.CampaignExports;
import org.rpgengine.exports.CampaignRestores;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.rules.ContestRules;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real PostgreSQL proof that a person is won over step by step, that what they are known to want helps without dice, and that a contest
 * ends once, with its effects (P22.12-B, ADR 0100). The story starts at midnight of day 1. The warden at the trailhead has the key of the
 * tower. The player's attribute and skill add 3 to the dice: flattery always helps and always offends, so together with the want it always
 * wins, and a demand can never help twice, so it always loses.
 */
@SpringBootTest
class ContestsInPlayTest extends NarrationCampaign {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String TRIES = "Player talks with Warden; at stake is \"The tower key\": ";
    private static final String PROUD = " It offends: \"The warden bows to nobody\".";
    @Autowired private CommandExecutionService service;
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private CampaignExports exports;
    @Autowired private CampaignRestores restores;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    ContestsInPlayTest() { }

    /** Give the warden two contests, a fact that tells of a want and a bond, and write a quest for each end of the first contest. */
    @Override
    void adjust(Map<String, byte[]> files) {
        var people = definitions(files, "npcs.json");
        @SuppressWarnings("unchecked")
        var warden = (Map<String, Object>) people.stream().filter(npc -> npc.get("id").equals("warden")).findFirst().orElseThrow()
                .get("data");
        warden.put("facts", List.of(Map.of("id", "stones", "text", "The warden wants the boundary stones back.", "visibility", "secret")));
        warden.put("topics", List.of(Map.of("id", "stones", "ask", "What troubles you?", "reveals", List.of(Map.of("fact", "stones")))));
        warden.put("relationship", Map.of("dimensions", List.of(Map.of("id", "trust", "min", -20, "max", 20)), "causes", List.of(
                Map.of("on", "contest-ended", "contest", "key", "result", "won", "dimension", "trust", "delta", 5),
                Map.of("on", "contest-ended", "contest", "key", "result", "lost", "dimension", "trust", "delta", -2))));
        var key = new java.util.HashMap<String, Object>(Map.of("id", "key", "name", "The tower key", "opening",
                "The warden closes a hand around it.", "approaches", List.of(
                        approach("ask", "Ask for it", "demanding", Map.of("skill", "fieldwork")),
                        approach("flatter", "Praise the lantern", "routine", Map.of("skill", "fieldwork", "modifiers", List.of(Map.of(
                                "id", "quiet", "when", Map.of("ge", List.of(Map.of("worldTime", "days"), 0)), "amount", 3, "why",
                                "It is quiet")), "offends", Map.of("why", "The warden bows to nobody"))),
                        approach("demand", "Demand it", "severe", Map.of("skill", "fieldwork", "offends", Map.of("why",
                                "The warden bows to nobody"))),
                        approach("lift", "Stare until it is handed over", "exceptional", Map.of("skill", "fieldwork")),
                        approach("guide", "Tell of the grove", "demanding", Map.of("when", Map.of("visited", "grove")))),
                "wants", List.of(Map.of("id", "mend", "text", "Offer to put the stones back", "fact", "stones")),
                "success", "The warden unhooks the key.", "failure", "The warden turns to the lamp.",
                "effects", List.of(Map.of("type", "createItem", "item", "tower-key", "quantity", 1)), "againAfterDays", 2));
        key.put("setback", List.of(Map.of("type", "modifyResource", "resource", "vigor", "amount", -1)));
        warden.put("contests", List.of(key, Map.of("id", "fire", "name", "A place by the fire", "opening", "The warden warms both hands.",
                "when", Map.of("visited", "grove"), "approaches", List.of(approach("sit", "Sit down", "routine", Map.of())), "success",
                "There is room.", "failure", "There is none.")));
        put(files, "npcs.json", people);
        var items = definitions(files, "items.json");
        items.add(Map.of("id", "tower-key", "kind", "item", "data", Map.of("name", "Tower Key", "description", "Cold iron.", "itemType",
                "misc", "maxStack", 5, "rarity", "ordinary", "appearance", Map.of("id", "key.iron", "summary", "Black iron."))));
        put(files, "items.json", items);
        var quests = definitions(files, "quests.json");
        for (String result : List.of("won", "lost")) {
            quests.add(Map.of("id", result, "kind", "quest", "data", Map.of("name", "Quest " + result, "summary",
                    "Waits for its condition.", "initialStatus", "undiscovered", "availableWhen", Map.of("contest", Map.of("npc", "warden",
                            "id", "key", "result", result)), "objectives", List.of(Map.of("id", "wait", "description", "Wait for years.",
                                    "when", Map.of("ge", List.of(Map.of("worldTime", "days"), 900)))), "outcomes", List.of(Map.of("id",
                                            "waited", "kind", "success", "when", Map.of("objective", Map.of("quest", result, "id",
                                                    "wait")))))));
        }
        put(files, "quests.json", quests);
        @SuppressWarnings("unchecked")
        Map<String, Object> manifest = JSON.readValue(files.get("adventure.json"), Map.class);
        manifest.put("modules", List.of(Map.of("id", "relationships")));
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
    }

    private static Map<String, Object> approach(String id, String text, String difficulty, Map<String, Object> more) {
        var approach = new java.util.HashMap<String, Object>(more);
        approach.putAll(Map.of("id", id, "text", text, "attribute", "awareness", "difficulty", difficulty));
        return approach;
    }

    /** The page reads what is at stake, every way with its figures and why it offends, and the chance to win from here. */
    @Test
    void thePageReadsTheFiguresFirst() {
        var ask = figures("demanding", 12, 3, 72);
        var before = List.of(new ContestStep("ask", words("Ask for it"), ask, null, null),
                new ContestStep("flatter", words("Praise the lantern"), new Attempt("awareness", 2, "fieldwork", 1, List.of(
                        new Circumstance(words("It is quiet"), 3)), "routine", 8, 6, 100), words("The warden bows to nobody"), null),
                new ContestStep("demand", words("Demand it"), figures("severe", 20, 3, 10), words("The warden bows to nobody"), null),
                new ContestStep("lift", words("Stare until it is handed over"), figures("exceptional", 24, 3, 0), null,
                        OperationAdmissionFailure.Kind.PREREQUISITE_UNMET));
        assertEquals(List.of(new Contest(world.warden(), "key", words("The tower key"), words("The warden closes a hand around it."), 0,
                ContestRules.GOAL, 0, ContestRules.PRESSURE, 99, before)), options().contests());

        learn();
        var known = new ArrayList<>(before);
        known.add(new ContestStep("mend", words("Offer to put the stones back"), null, null, null));
        assertEquals(List.of(known, 100), List.of(key().steps(), key().percent()));

        execute(step("mend"));
        assertEquals(List.of(1, 0, 100, before), List.of(key().goal(), key().pressure(), key().percent(), key().steps()),
                "what they want is given once");
        execute(new TypedCommand.Move("grove"));
        assertEquals(List.of(), options().contests(), "nobody to win over");
        execute(new TypedCommand.Move("trailhead"));
        assertEquals(List.of("key", "fire"), options().contests().stream().map(Contest::contestId).toList());
        assertEquals(List.of("ask", "flatter", "demand", "lift", "guide"), key().steps().stream().map(ContestStep::stepId).toList());
        assertEquals(1, key().goal(), "it stays where it is");
    }

    /** A want helps without dice, takes no time and strains nobody. The step that wins has the effects, the bond and the conditions. */
    @Test
    void whatTheyWantAndAWayThatHelpsWin() {
        learn();
        long clock = clock();
        var given = submit(step("mend"));
        assertEquals(List.of(TRIES + "\"Offer to put the stones back\". It helps. Nothing is decided yet."), told(given));
        assertFalse(given.receipt().containsKey("attempt"));
        assertEquals("{gained=1, pressed=0, goal=1, goalMax=4, pressure=0, pressureMax=3, result=null, againAfterDays=null}",
                given.receipt().get("contest").toString());
        refused(OperationAdmissionFailure.Kind.CONTEST_UNAVAILABLE, step("mend"));
        assertEquals(List.of(), causes());
        int vigor = vigor();

        int strain = 0;
        CommandExecutionService.Execution last;
        do {
            last = submit(step("flatter"));
            strain += result(last) == null ? 1 : 0;
            assertEquals(strain, line(last).get("pressure"), "the step that wins strains nobody any more");
        } while (result(last) == null);
        assertEquals("won", result(last));
        assertEquals(ContestRules.GOAL, line(last).get("goal"));
        assertNull(line(last).get("againAfterDays"));
        String told = told(last).getFirst();
        assertTrue(told.startsWith(TRIES + "\"Praise the lantern\". It helps"), told);
        assertTrue(told.endsWith(PROUD + " In the end it is won: \"The warden unhooks the key.\""), told);
        assertEquals(1, jdbc.queryForObject("select sum(quantity) from item_instance where campaign_id = ? and actor_id = ? and "
                + "definition_id = 'tower-key'", Integer.class, world.campaign(), world.player()));
        assertEquals(List.of("won"), opened());
        assertEquals(List.of("CONTEST_ENDED key 5"), causes());
        assertEquals(List.of(clock, vigor), List.of(clock(), vigor()));

        for (int wait = 0; wait < 19; wait++) {
            execute(new TypedCommand.Wait(14_400));
        }
        assertEquals(List.of(), options().contests(), "won is over for good");
        refused(OperationAdmissionFailure.Kind.CONTEST_UNAVAILABLE, step("ask"));
    }

    /** The dice are recorded, a failure and an offence strain, and a lost contest has its setback and begins again days later. */
    @Test
    void aLostOneCanBeTriedAgainLater() {
        int vigor = vigor();
        int goal = 0;
        int strain = 0;
        CommandExecutionService.Execution last;
        do {
            last = submit(step("demand"));
            var attempt = (Map<?, ?>) last.receipt().get("attempt");
            boolean helped = (Boolean) attempt.get("success");
            assertEquals(2, ((List<?>) attempt.get("dice")).size());
            assertEquals(List.of(3, 20), List.of(attempt.get("bonus"), attempt.get("score")));
            goal += helped ? 1 : 0;
            strain = Math.min(ContestRules.PRESSURE, strain + (helped ? 1 : 2));
            assertEquals(List.of(helped ? 1 : 0, helped ? 1 : 2, goal, strain), List.of(line(last).get("gained"), line(last).get("pressed"),
                    line(last).get("goal"), line(last).get("pressure")));
            assertEquals(TRIES + "\"Demand it\"." + (helped ? " It helps." : " It does not help.") + PROUD + (strain < ContestRules.PRESSURE
                    ? " Nothing is decided yet." : " In the end it is lost: \"The warden turns to the lamp.\""), told(last).getFirst());
        } while (result(last) == null);
        assertEquals(List.of("lost", 2), List.of(result(last), line(last).get("againAfterDays")));
        assertEquals(vigor - 1, vigor());
        assertEquals(List.of("lost"), opened());
        assertEquals(List.of("CONTEST_ENDED key -2"), causes());

        refused(OperationAdmissionFailure.Kind.CONTEST_UNAVAILABLE, step("ask"));
        for (int wait = 0; wait < 11; wait++) {
            execute(new TypedCommand.Wait(14_400));
        }
        assertEquals(List.of(), options().contests(), "it is still the second day");
        refused(OperationAdmissionFailure.Kind.CONTEST_UNAVAILABLE, step("ask"));
        execute(new TypedCommand.Wait(14_400));
        assertEquals(List.of(0, 0, 99), List.of(key().goal(), key().pressure(), key().percent()));
        execute(step("demand"));
        assertEquals(List.of("1", "2"), jdbc.queryForList("select distinct payload ->> 'round' from campaign_event where campaign_id = ? "
                + "and event_type = 'CONTEST_STEP' order by 1", String.class, world.campaign()));
    }

    /** What is not offered is refused in one way, who is not here in another, and what no dice can bring off in a third. */
    @Test
    void whatIsNotOfferedIsRefused() {
        for (var unknown : List.of(step("mend"), step("guide"), step("swim"), new TypedCommand.ContestStep(world.warden(), "fire", "sit"),
                new TypedCommand.ContestStep(world.warden(), "door", "ask"))) {
            refused(OperationAdmissionFailure.Kind.CONTEST_UNAVAILABLE, unknown);
        }
        for (UUID person : List.of(hermit, world.lurker(), world.player(), UUID.randomUUID())) {
            refused(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE, new TypedCommand.ContestStep(person, "key", "ask"));
        }
        refused(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET, step("lift"));
        assertEquals(List.of(0, 0), List.of(key().goal(), key().pressure()));
    }

    /** Until it is decided a contest is talk to the person; how it ended is kept. Who stands by sees both. */
    @Test
    void theEndIsRemembered() {
        CommandExecutionService.Execution last;
        int steps = 0;
        do {
            last = submit(step("demand"));
            steps++;
        } while (result(last) == null);
        var expected = new ArrayList<String>(List.of("TARGET TALK noticed pinned"));
        for (int more = 2; more < steps; more++) {
            expected.add("TARGET TALK noticed");
        }
        expected.add("TARGET CONTEST noticed pinned");
        assertEquals(expected, memories(world.warden()));
        assertEquals(List.of("WITNESS TALK", "WITNESS CONTEST"), memories(world.lurker()).stream().distinct().toList());
    }

    /** A copy of the playthrough stands where the first one does. */
    @Test
    void aCopyStandsWhereItWas() {
        learn();
        execute(step("mend"));
        execute(step("demand"));
        var catalog = catalogs.pinned(world.owner(), world.adventure(), world.campaign()).catalog();
        var contest = Contests.named(catalog.contests().get("warden"), "key");
        var open = standing(world.campaign(), world.player(), contest, catalog);
        assertEquals(1, open.round());
        assertTrue(open.standing().pressure() > 0);
        assertNull(open.option("mend"));
        var export = exports.export(world.owner(), world.adventure(), world.campaign(), CampaignExports.Audience.FULL_OWNER);
        UUID copy = restores.restore(world.owner(), world.adventure(), export.document(), export.sha256(),
                CampaignRestores.Identities.FRESH).campaignId();
        UUID player = jdbc.queryForObject("select distinct actor_id from campaign_event where campaign_id = ? and event_type = "
                + "'CONTEST_STEP'", UUID.class, copy);
        assertEquals(open, standing(copy, player, contest, catalog));
    }

    /** How the contest stands in one playthrough, worked out in one transaction as the rules do, which {@link Contests#open} asks for. */
    private Contests.Open standing(UUID campaign, UUID player, Contests.Contest contest, CommandRuleCatalog catalog) {
        return new TransactionTemplate(manager).execute(status -> Contests.open(jdbc, campaign, player, contest, catalog, clock()));
    }

    /** What the player learns of the warden's want. */
    private void learn() {
        execute(new TypedCommand.Speak(world.warden(), "What troubles you?", "stones"));
    }

    private TypedCommand step(String id) {
        return new TypedCommand.ContestStep(world.warden(), "key", id);
    }

    private static Attempt figures(String difficulty, int score, int bonus, int percent) {
        return new Attempt("awareness", 2, "fieldwork", 1, List.of(), difficulty, score, bonus, percent);
    }

    private static Words words(String text) {
        return new Words(text, "en");
    }

    /** The contest for the key, as the page reads it now. */
    private Contest key() {
        return options().contests().stream().filter(contest -> contest.contestId().equals("key")).findFirst().orElseThrow();
    }

    /** What the player could do now, read as the page reads it. */
    private ExplorationOptions.Options options() {
        var content = catalogs.pinned(world.owner(), world.adventure(), world.campaign());
        var snapshot = new TransactionTemplate(manager);
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return Objects.requireNonNull(snapshot.execute(status -> ExplorationOptions.read(jdbc, world.campaign(), content))).options();
    }

    /** Commit a command and keep its receipt. */
    private CommandExecutionService.Execution submit(TypedCommand command) {
        var done = service.execute(world.owner(), world.adventure(), world.campaign(), new OperationAdmissionService.Command(
                UUID.randomUUID().toString(), revision(), command.type(), command.payload()));
        assertEquals(OperationStatus.COMMITTED, done.operation().status());
        return done;
    }

    private static Map<?, ?> line(CommandExecutionService.Execution done) {
        return (Map<?, ?>) done.receipt().get("contest");
    }

    private static Object result(CommandExecutionService.Execution done) {
        return line(done).get("result");
    }

    /** What the narrator is told about a committed command. */
    private List<String> told(CommandExecutionService.Execution done) {
        return narrated(done.operation()).events().stream().map(PublicFact::text).toList();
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

    /** What one person remembers, in the order it happened: role, kind, whether the player noticed them, whether it is pinned. */
    private List<String> memories(UUID person) {
        return jdbc.queryForList("select role || ' ' || kind || case when noticed then ' noticed' else '' end || case when pinned then "
                + "' pinned' else '' end from actor_episode where actor_id = ? order by event_sequence", String.class, person);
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
