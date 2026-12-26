package org.rpgengine.commands;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.commands.ExplorationOptions.Pledge;
import org.rpgengine.commands.TypedCommand.Promise;
import org.rpgengine.commands.TypedCommand.Promise.Kept;
import org.rpgengine.exports.CampaignExports;
import org.rpgengine.exports.CampaignRestores;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.knowledge.KnowledgeChange;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentDisclosure;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentKind;
import org.rpgengine.panels.PlayPanels;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real PostgreSQL proof that a promise exists only when the player makes one, and that it ends when its condition happens, when its
 * time is over or when the two people agree (P22.5-C, ADR 0079). The warden stands at the trailhead and the hermit in the grove,
 * half an hour away.
 */
@SpringBootTest
class PromisesInPlayTest extends NarrationCampaign {
    private static final Promise WORD = new Promise(Kept.WORD, null, null);
    private static final Promise RETURN = new Promise(Kept.RETURN, null, null);
    @Autowired private CommandExecutionService service;
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private PlayPanels panels;
    @Autowired private CampaignExports exports;
    @Autowired private CampaignRestores restores;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    PromisesInPlayTest() { }

    /** Add a quest that fails when the player leaves for the grove, which completes the survey. */
    @Override
    void adjust(Map<String, byte[]> files) {
        var quests = definitions(files, "quests.json");
        quests.add(Map.of("id", "watch", "kind", "quest", "data", Map.of("name", "Watch the gate", "summary", "Stay at the trailhead.",
                "initialStatus", "available", "objectives", List.of(Map.of("id", "stay", "description", "Watch from the tower.",
                        "when", Map.of("visited", "tower"))),
                "outcomes", List.of(Map.of("id", "watched", "kind", "success", "when", Map.of("visited", "tower")),
                        Map.of("id", "left", "kind", "failure", "when", Map.of("visited", "grove"))))));
        put(files, "quests.json", quests);
    }

    /** Words alone promise nothing, however they sound. The command that promises is narrated as one and listed with its words. */
    @Test
    void onlyTheCommandMakesAPromise() {
        execute(new TypedCommand.Speak(world.warden(), "I promise that I will come back."));
        assertEquals(List.of(), promises());

        assertEquals(List.of("Player says to Warden: \"I will guard the gate.\"",
                "The words of Player are a promise to Warden. It is due by 02:00 on day 1."),
                told(promising(world.warden(), "I will guard the gate.", new Promise(Kept.WORD, null, 7_200L))));
        assertEquals(List.of("YOU_OWE Warden I will guard the gate. 7200"), promises());
    }

    /** Coming back is speaking with that same person after a journey; asking again on the spot is not. */
    @Test
    void comingBackKeepsAPromise() {
        execute(promising(world.warden(), "I will come back.", RETURN));
        execute(new TypedCommand.Speak(world.warden(), "I am still here."));
        execute(new TypedCommand.Move("grove"));
        execute(new TypedCommand.Speak(hermit, "Good evening."));
        execute(new TypedCommand.Move("trailhead"));
        assertEquals(1, promises().size());
        assertEquals("Player has come back to Warden and keeps this promise: \"I will come back.\"",
                told(new TypedCommand.Speak(world.warden(), "Here I am.")).getLast());
        assertEquals(List.of("FULFILLED"), ended());
        assertEquals(List.of(), promises());
        assertEquals(1, told(new TypedCommand.Speak(world.warden(), "Here I am.")).size());
    }

    /** A quest keeps a promise when it is completed and breaks it when it fails, in the command that ends it. */
    @Test
    void aQuestEndsItsPromise() {
        execute(new TypedCommand.AcceptQuest("survey"));
        execute(new TypedCommand.AcceptQuest("watch"));
        execute(promising(world.warden(), "I will find the waystone.", new Promise(Kept.QUEST, "survey", null)));
        execute(promising(world.warden(), "I will watch the gate.", new Promise(Kept.QUEST, "watch", null)));
        var told = told(new TypedCommand.Move("grove"));
        assertEquals(List.of("Player keeps this promise to Warden, because the quest is completed: \"I will find the waystone.\"",
                "The quest has failed and Player cannot keep this promise to Warden: \"I will watch the gate.\""),
                told.subList(told.size() - 2, told.size()));
        assertEquals(List.of("FULFILLED", "BROKEN"), ended());
        // An ended quest, a secret one and one that does not exist cannot be promised, and the refusals are the same.
        for (String quest : List.of("survey", "watch", "shadow", "nothing")) {
            refused(OperationAdmissionFailure.Kind.QUEST_UNAVAILABLE,
                    promising(hermit, "I will do it.", new Promise(Kept.QUEST, quest, null)));
        }
    }

    /** The last second is still in time; after it the promise is broken by whatever the player does, also far away. */
    @Test
    void aPromiseIsBrokenWhenItsTimeIsOver() {
        execute(promising(world.warden(), "I will be quick.", new Promise(Kept.WORD, null, 600L)));
        execute(new TypedCommand.Wait(600));
        assertEquals(1, promises().size());
        var broken = narrated(execute(new TypedCommand.Move("grove")));
        assertEquals("The time is over and Player breaks this promise to Warden: \"I will be quick.\"",
                broken.events().getLast().text());
        // The event says it, so no memory repeats it.
        assertEquals(List.of(), facts(broken).stream().filter(fact -> fact.contains("promise of")).toList());
        assertEquals(List.of("BROKEN"), ended());

        // The walk back to the grove takes a second too long, so being there again does not count.
        execute(promising(hermit, "I will come back soon.", new Promise(Kept.RETURN, null, 1_799L)));
        execute(new TypedCommand.Move("trailhead"));
        execute(new TypedCommand.Move("grove"));
        assertEquals(List.of("BROKEN", "BROKEN"), ended());
        assertEquals(1, told(new TypedCommand.Speak(hermit, "Here I am.")).size());
    }

    /** A promise on the character's word is kept by telling the person, face to face and once. */
    @Test
    void aPromiseOnTheirWordIsKeptInPerson() {
        execute(promising(world.warden(), "I will feed the dog.", WORD));
        var keep = new TypedCommand.KeepPromise(only());
        execute(new TypedCommand.Move("grove"));
        refused(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE, keep);
        execute(new TypedCommand.Move("trailhead"));
        assertEquals(List.of("Player tells Warden that this promise is kept: \"I will feed the dog.\""), told(keep));
        assertEquals(List.of("FULFILLED"), ended());
        refused(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET, keep);
        refused(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET, new TypedCommand.KeepPromise(UUID.randomUUID()));

        // What the engine watches is not kept by saying so.
        execute(promising(world.warden(), "I will come back.", RETURN));
        refused(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET, new TypedCommand.KeepPromise(only()));
    }

    /** Either of the two is let off by the other, in person, and what the player owes only while it is in time. */
    @Test
    void aPromiseEndsByAgreement() {
        execute(promising(world.warden(), "I will come back.", RETURN));
        assertEquals(List.of("Warden lets Player off this promise: \"I will come back.\""),
                told(new TypedCommand.ReleasePromise(only())));

        promise(world.warden(), world.player(), "I will hold the gate.");
        refused(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET, new TypedCommand.KeepPromise(only()));
        assertEquals(List.of("Player lets Warden off this promise: \"I will hold the gate.\""),
                told(new TypedCommand.ReleasePromise(only())));
        assertEquals(List.of("RELEASED", "RELEASED"), ended());
        refused(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET, new TypedCommand.ReleasePromise(UUID.randomUUID()));

        // A promise between two others is not the player's to end.
        promise(world.warden(), hermit, "I will bring the wood.");
        refused(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET, new TypedCommand.ReleasePromise(only()));
    }

    /** What somebody else owes stays open when its time passes: the engine did not see whether they did it. */
    @Test
    void whatOthersOweIsNotSettled() {
        internal(new KnowledgeChange.Commitment(UUID.randomUUID(), CommitmentKind.PROMISE, world.warden(), world.player(), null,
                "I will be there at noon.", "en", true, CommitmentDisclosure.PARTIES, 100L, 0));
        internal(new KnowledgeChange.Commitment(UUID.randomUUID(), CommitmentKind.OBLIGATION, world.player(), world.warden(), null,
                "Pay the toll.", "en", true, CommitmentDisclosure.PARTIES, 100L, 0));
        assertEquals(1, told(new TypedCommand.Wait(3_600)).size());
        assertEquals(List.of(), ended());
        assertEquals(2, promises().size());
    }

    /** Three open promises to one person are enough, and there is only one to come back. */
    @Test
    void promisesAreLimited() {
        execute(promising(world.warden(), "I will come back.", RETURN));
        refused(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET, promising(world.warden(), "I will come back soon.", RETURN));
        execute(promising(world.warden(), "I will feed the dog.", WORD));
        execute(promising(world.warden(), "I will feed the cat.", WORD));
        refused(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET, promising(world.warden(), "I will feed the hens.", WORD));
        execute(new TypedCommand.Move("grove"));
        execute(promising(hermit, "I will come back.", RETURN));
        assertEquals(4, promises().size());
    }

    /** The page is offered exactly the promises the rules admit, and says of each open one what keeps it and whether it can be ended here. */
    @Test
    void thePageIsOfferedWhatTheRulesAdmit() {
        // The dependency of the pack declares an available quest of its own, which can be promised like the others.
        var quests = List.of("survey", "test:dep#survey", "watch");
        assertEquals(List.of(new Pledge(world.warden(), true, quests, Promises.MAX_DUE)), options().pledges());
        execute(promising(world.warden(), "I will come back.", RETURN));
        assertEquals(List.of(new Pledge(world.warden(), false, quests, Promises.MAX_DUE)), options().pledges());
        execute(promising(world.warden(), "I will find the waystone.", new Promise(Kept.QUEST, "survey", null)));
        assertEquals(List.of("test:dep#survey", "watch"), options().pledges().getFirst().quests());
        execute(promising(world.warden(), "I will feed the dog.", WORD));
        // Three open promises are enough, so nothing more is offered.
        assertEquals(List.of(), options().pledges());
        assertEquals(List.of("I will come back. true false", "I will find the waystone. true false", "I will feed the dog. true true"),
                here());
        assertEquals(List.of("I will come back. return null", "I will feed the dog. word null",
                "I will find the waystone. quest survey"), kept());

        // Who is somewhere else can neither be promised anything nor hear that a promise is kept.
        execute(new TypedCommand.Move("grove"));
        assertEquals(List.of(hermit), options().pledges().stream().map(Pledge::actorId).toList());
        assertEquals(List.of(), here());

        // The player can let somebody off, but not say that they have kept their word.
        promise(hermit, world.player(), "I will mend the bridge.");
        assertEquals(List.of("I will mend the bridge. false false"), here());
        assertTrue(kept().contains("I will mend the bridge. null null"));
    }

    /** A copy of the playthrough has new people, and a promise to come back to one of them is still kept there. */
    @Test
    void aRestoredCopyKeepsTheCondition() {
        execute(promising(world.warden(), "I will come back.", RETURN));
        var export = exports.export(world.owner(), world.adventure(), world.campaign(), CampaignExports.Audience.FULL_OWNER);
        UUID copy = restores.restore(world.owner(), world.adventure(), export.document(), export.sha256(),
                CampaignRestores.Identities.FRESH).campaignId();
        var kept = Objects.requireNonNull(jdbc.queryForObject("select creditor_actor_id, subject_ref, debtor_actor_id from "
                + "actor_commitment where campaign_id = ?", (row, index) -> List.of(row.getString(1), row.getString(2),
                        row.getString(3)), copy));
        assertEquals("actor:" + kept.getFirst(), kept.get(1));
        assertEquals(Kept.RETURN, Promises.open(jdbc, copy, UUID.fromString(kept.get(2))).getFirst().kept(Map.of()));
    }

    /** What the player could do now, read as the page reads it. */
    private ExplorationOptions.Options options() {
        var content = catalogs.pinned(world.owner(), world.adventure(), world.campaign());
        var snapshot = new TransactionTemplate(manager);
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return Objects.requireNonNull(snapshot.execute(status -> ExplorationOptions.read(jdbc, world.campaign(), content))).options();
    }

    /** Open promises with the people here: the words, whether the player owes them, and whether the player can say that they are kept. */
    private List<String> here() {
        return options().promises().stream().map(open -> open.words() + " " + open.owed() + " " + open.keepable()).toList();
    }

    /** What the page says keeps each open promise, by its words. */
    private List<String> kept() {
        return panels.read(world.owner(), world.adventure(), world.campaign(), null, 20).knowledge().promises().stream()
                .map(promise -> promise.terms() + " " + promise.keptBy() + " " + promise.questId()).sorted().toList();
    }

    private static TypedCommand promising(UUID person, String words, Promise promise) {
        return new TypedCommand.Speak(person, words, null, promise);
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
        assertEquals(kind, failure.kind());
        assertEquals(before, revision());
    }

    /** The one open promise. */
    private UUID only() {
        return jdbc.queryForObject("select id from actor_commitment where campaign_id = ? and status = 'OPEN'", UUID.class,
                world.campaign());
    }

    /** How the ended promises ended, in the order of their ends. */
    private List<String> ended() {
        return jdbc.queryForList("select status from actor_commitment where campaign_id = ? and status <> 'OPEN' order by "
                + "resolved_event_sequence", String.class, world.campaign());
    }

    /** The open promises on the page: who owes, the other person, the words and the time. */
    private List<String> promises() {
        return panels.read(world.owner(), world.adventure(), world.campaign(), null, 20).knowledge().promises().stream()
                .map(promise -> promise.direction() + " " + (promise.direction().equals("YOU_OWE") ? promise.creditor()
                        : promise.debtor()) + " " + promise.terms() + " " + promise.dueWorldTime()).toList();
    }
}
