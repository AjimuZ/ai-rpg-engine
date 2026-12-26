package org.rpgengine.commands;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.campaign.EventVisibility;
import org.rpgengine.commands.TypedCommand.Promise.Kept;
import org.rpgengine.inventory.InventoryModel;
import org.rpgengine.knowledge.KnowledgeChange;
import org.rpgengine.knowledge.KnownNames;
import org.rpgengine.quests.QuestChanges;
import org.rpgengine.quests.QuestPlan;
import org.rpgengine.quests.QuestPredicate;
import org.rpgengine.quests.QuestRules;
import org.rpgengine.quests.QuestStatus;
import org.rpgengine.quests.QuestStore;
import org.rpgengine.quests.SocialFacts;
import org.rpgengine.rules.CheckRules;
import org.rpgengine.rules.WorldCalendar;
import org.rpgengine.world.LifeStatus;
import org.rpgengine.world.NpcSchedule;
import org.rpgengine.world.RelationshipRules;
import org.rpgengine.world.RomanceRules;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure proof of the P07.4 local calculation: expression semantics, draw ordinal order,
 * timing phases, conditional branches, exact cost payment, clamping, vocabulary-bound
 * targets, event visibility, receipt details and byte-identical determinism. No database
 * is involved: draws come from a recording function, so every reserved ordinal is visible.
 */
class LocalActionResolverTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID ALLY = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID STRANGER = UUID.fromString("00000000-0000-0000-0000-00000000000c");
    private static final UUID VIGOR = UUID.fromString("00000000-0000-0000-0000-0000000000f1");
    private static final UUID FOCUS = UUID.fromString("00000000-0000-0000-0000-0000000000f2");
    private static final UUID ALLY_VIGOR = UUID.fromString("00000000-0000-0000-0000-0000000000f3");
    private static final UUID STRANGER_VIGOR = UUID.fromString("00000000-0000-0000-0000-0000000000f4");

    /** Construct the stateless fixture. */
    LocalActionResolverTest() { }

    /** Numeric operators follow the compiler's integer semantics and dice consume ordinals in order. */
    @Test
    void evaluatesExpressionsAndReservesDrawsInEvaluationOrder() {
        // add(2d6, might, rank, div(-7, 2), clamp(15, 0, 10), min(4, 9), max(-1, 0), mul(2, 3), sub(1, 5))
        var amount = op("add", new EffectProgram.Dice(2, 6), new EffectProgram.Attribute("might"),
                new EffectProgram.Skill("lore"), op("div", constant(-7), constant(2)),
                op("clamp", constant(15), constant(0), constant(10)), op("min", constant(4), constant(9)),
                op("max", constant(-1), constant(0)), op("sub", op("mul", constant(2), constant(3)), constant(5)));
        var requested = new ArrayList<int[]>();
        var result = resolve(ability("vital", modify("self", "vigor", amount)), List.of(),
                (ordinal, sides) -> {
                    requested.add(new int[] {ordinal, sides});
                    return ordinal + 2;
                });
        // Dice 2 + 3, might 2, lore 1, -3 (truncation toward zero), 10, 4, 0, 1.
        long expected = 5 + 2 + 1 - 3 + 10 + 4 + 0 + 1;
        assertEquals(List.of(List.of(0, 6), List.of(1, 6)), requested.stream().map(pair -> List.of(pair[0], pair[1])).toList());
        var details = details(result);
        var calculation = details.path("calculations").get(0);
        assertEquals("effects/0/amount", calculation.path("path").asString());
        assertEquals(expected, calculation.path("value").asLong());
        assertEquals("[0,1]", calculation.path("drawOrdinals").toString());
        // Vigor 3 of 8 rises by 20 and is clamped at the maximum.
        var effect = payload(result, 1);
        assertEquals("CLAMPED", effect.path("outcomes").get(0).path("outcome").asString());
        assertEquals(5, effect.path("outcomes").get(0).path("applied").asLong());
        assertEquals(List.of(new ResolvedCommit.ResourceChange(VIGOR, 7, 5)), result.resources());
    }

    /** Pre-timing nodes run before post-timing nodes; a conditional runs only its chosen branch. */
    @Test
    void ordersTimingPhasesAndBranchesDeterministically() {
        var post = modify("self", "vigor", constant(-1));
        var guarded = new EffectProgram.Conditional("pre",
                op("gt", new EffectProgram.Dice(1, 20), constant(10)),
                List.of(new EffectProgram.ModifyResource("pre", "self", "focus", constant(2))),
                List.of(new EffectProgram.ModifyResource("pre", "self", "focus", constant(-2))));
        // Short-circuit: "any" stops at the true literal, so its die reserves no ordinal.
        var shortcut = new EffectProgram.Conditional("post",
                op("any", new EffectProgram.Flag(true), op("gt", new EffectProgram.Dice(1, 4), constant(0))),
                List.of(modify("self", "vigor", constant(1))), List.of());
        var result = resolve(ability("ordered", post, guarded, shortcut), List.of(), (ordinal, sides) -> 15);
        var paths = new ArrayList<String>();
        for (int index = 1; index < result.events().size(); index++) {
            paths.add(payload(result, index).path("path").asString());
        }
        assertEquals(List.of("effects/1/then/0", "effects/0", "effects/2/then/0"), paths);
        var calculations = details(result).path("calculations");
        assertEquals("effects/1/when", calculations.get(0).path("path").asString());
        assertTrue(calculations.get(0).path("value").asBoolean());
        assertEquals("[0]", calculations.get(0).path("drawOrdinals").toString());
        assertEquals("[]", calculations.get(3).path("drawOrdinals").toString());
        // The low roll takes the else branch instead.
        var low = resolve(ability("ordered", guarded), List.of(), (ordinal, sides) -> 3);
        assertEquals("effects/0/else/0", payload(low, 1).path("path").asString());
    }

    /** Costs are paid exactly before effects, and net deltas merge per pool with the read storage version. */
    @Test
    void paysCostsAndMergesNetChanges() {
        var spend = new CommandRuleCatalog.Ability("pack:a", List.of(), Set.of(), Map.of("vigor", 2, "focus", 0),
                "self", 1, List.of(modify("self", "vigor", constant(1))));
        var result = resolve(spend, List.of(), (ordinal, sides) -> 1);
        assertEquals(List.of("ABILITY_USED", "RESOURCE_SPENT", "EFFECT_RESOLVED"),
                result.events().stream().map(event -> event.body().eventType()).toList());
        var spent = payload(result, 1);
        assertEquals("vigor", spent.path("resourceKey").asString());
        assertEquals(3, spent.path("before").asLong());
        assertEquals(1, spent.path("after").asLong());
        assertEquals(List.of(new ResolvedCommit.ResourceChange(VIGOR, 7, -1)), result.resources());
        assertEquals("[{\"actorId\":\"" + PLAYER + "\",\"resourceKey\":\"vigor\",\"before\":3,\"after\":2}]",
                details(result).path("changes").toString());
        assertEquals(List.of("actor:" + PLAYER), result.queryScopes());
    }

    /**
     * Effects reach only explicit targets holding the resource in the ability's vocabulary; others are
     * explicitly unaffected. Values of other actors' pools make the event engine-internal.
     */
    @Test
    void appliesTargetsByVocabularyAndHidesOtherActorsValues() {
        var heal = ability("mend", modify("targets", "vigor", constant(-4)));
        var result = resolve(heal, List.of(ALLY, STRANGER), (ordinal, sides) -> 1);
        var outcomes = payload(result, 1).path("outcomes");
        assertEquals("CLAMPED", outcomes.get(0).path("outcome").asString());
        assertEquals(1, outcomes.get(0).path("before").asLong());
        assertEquals(0, outcomes.get(0).path("after").asLong());
        assertEquals("NO_RESOURCE", outcomes.get(1).path("outcome").asString());
        assertFalse(outcomes.get(1).has("before"));
        assertEquals(EventVisibility.INTERNAL, result.events().get(1).visibility());
        assertEquals(List.of(new ResolvedCommit.ResourceChange(ALLY_VIGOR, 2, -1)), result.resources());
        assertEquals(List.of("actor:" + ALLY), result.queryScopes());
        // A self-policy ability's "target" effect lands on the acting player and stays public.
        var self = resolve(ability("steady", modify("target", "vigor", constant(1))), List.of(),
                (ordinal, sides) -> 1);
        assertEquals(EventVisibility.PUBLIC, self.events().get(1).visibility());
        assertEquals(PLAYER.toString(), payload(self, 1).path("outcomes").get(0).path("actorId").asString());
    }

    /** Movement adds the authored duration of its link, stays within the clock and needs the pinned origin. */
    @Test
    void movementTakesTheDurationOfItsLink() {
        var move = LocalActionResolver.resolve(new TypedCommand.Move("grove"), snapshot(), places(45), (o, s) -> 1);
        assertEquals(2_700, move.world().elapsedSeconds());
        assertEquals(2_700, JSON.readTree(move.events().getFirst().body().payload()).path("seconds").asLong());
        assertEquals(2_700, details(move).path("elapsedSeconds").asLong());
        assertEquals(2_700, details(move).path("location").path("seconds").asLong());
        // The clock is bounded again where time is resolved: a defect cannot carry the world past its end.
        var late = snapshotAt(org.rpgengine.rules.WorldClock.END_SECONDS - 10, Set.of());
        assertThrows(IllegalArgumentException.class,
                () -> LocalActionResolver.resolve(new TypedCommand.Move("grove"), late, places(45), (o, s) -> 1));
        assertThrows(NullPointerException.class,
                () -> LocalActionResolver.resolve(new TypedCommand.Move("grove"), snapshot(), null, (o, s) -> 1));
        assertThrows(IllegalStateException.class, () -> LocalActionResolver.resolve(new TypedCommand.Move("grove"),
                snapshot(), new CommandRuleCatalog(UUID.randomUUID(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of()),
                (o, s) -> 1));
    }

    /**
     * A rest follows its recorded interruption draw: a draw at or under the chance halves the time and the
     * restoration and ends no condition, any other draw runs to the end. A policy that cannot be interrupted
     * reserves no draw.
     */
    @Test
    void restFollowsItsRecordedDraw() {
        var requested = new ArrayList<int[]>();
        var cut = LocalActionResolver.resolve(new TypedCommand.Rest("camp"), snapshotAt(1_000, Set.of("dazed", "rattled")),
                restCatalog(), (ordinal, sides) -> {
                    requested.add(new int[] {ordinal, sides});
                    return 40;
                });
        assertEquals(List.of(List.of(0, 100)), requested.stream().map(pair -> List.of(pair[0], pair[1])).toList());
        assertEquals(14_400, cut.world().elapsedSeconds());
        assertEquals(List.of("REST_INTERRUPTED", "RESOURCE_RECOVERED"),
                cut.events().stream().map(event -> event.body().eventType()).toList());
        // Vigor 3 of 8 gains half of 6, and no condition ends.
        assertEquals(List.of(new ResolvedCommit.ResourceChange(VIGOR, 7, 3)), cut.resources());
        assertTrue(cut.conditions().isEmpty());
        var rest = details(cut).path("rest");
        assertTrue(rest.path("interrupted").asBoolean());
        assertEquals(0, rest.path("drawOrdinal").asInt());
        assertEquals(List.of("actor:" + PLAYER), cut.queryScopes());

        var full = LocalActionResolver.resolve(new TypedCommand.Rest("camp"), snapshotAt(1_000, Set.of("dazed", "rattled")),
                restCatalog(), (ordinal, sides) -> 41);
        assertEquals(28_800, full.world().elapsedSeconds());
        assertEquals(List.of("REST_COMPLETED", "RESOURCE_RECOVERED", "CONDITION_REMOVED"),
                full.events().stream().map(event -> event.body().eventType()).toList());
        // The five missing units fit below the maximum of 8: the six declared units are clamped.
        assertEquals(List.of(new ResolvedCommit.ResourceChange(VIGOR, 7, 5)), full.resources());
        assertEquals(List.of(new ResolvedCommit.ConditionRemoval(PLAYER, "dazed")), full.conditions());
        assertFalse(details(full).path("rest").path("interrupted").asBoolean());
        assertEquals("[\"dazed\"]", details(full).path("rest").path("conditionsEnded").toString());

        // A policy that cannot be interrupted never touches the draw source.
        var calm = LocalActionResolver.resolve(new TypedCommand.Rest("calm"), snapshotAt(0, Set.of()), restCatalog(),
                (ordinal, sides) -> {
                    throw new AssertionError("no draw expected");
                });
        assertEquals(600, calm.world().elapsedSeconds());
        assertFalse(details(calm).path("rest").has("drawOrdinal"));
        // Restoring a pool that is not the player's vocabulary key changes nothing and is not an error.
        assertTrue(calm.conditions().isEmpty());
        assertEquals(new ResolvedCommit.WorldChange(true, 600, org.rpgengine.campaign.CampaignMode.EXPLORATION, null),
                calm.world());
    }

    /** Missing attributes, foreign draws and stale premises fail closed instead of reading zero. */
    @Test
    void failsClosedOnUnknownValuesAndBadDraws() {
        assertThrows(IllegalStateException.class, () -> resolve(ability("x", modify("self", "vigor",
                new EffectProgram.Attribute("grace"))), List.of(), (ordinal, sides) -> 1));
        assertThrows(IllegalStateException.class, () -> resolve(ability("x", modify("self", "vigor",
                new EffectProgram.Resource("luck"))), List.of(), (ordinal, sides) -> 1));
        assertThrows(IllegalStateException.class, () -> resolve(ability("x", modify("self", "vigor",
                new EffectProgram.Dice(1, 6))), List.of(), (ordinal, sides) -> 7));
        var unpayable = new CommandRuleCatalog.Ability("pack:a", List.of(), Set.of(), Map.of("vigor", 4), "self", 1,
                List.of(modify("self", "vigor", constant(1))));
        assertThrows(IllegalStateException.class, () -> resolve(unpayable, List.of(), (ordinal, sides) -> 1));
        var unsupported = new CommandRuleCatalog.Ability("pack:a", List.of(), Set.of(), Map.of(), "self", 1,
                List.of(new EffectProgram.Unsupported("post", "damage")));
        assertThrows(IllegalStateException.class, () -> resolve(unsupported, List.of(), (ordinal, sides) -> 1));
    }

    /** Exploration intentions produce exact placements, durations, events and the cleared decision. */
    @Test
    void resolvesMovementWaitingAndSpeech() {
        // An instantaneous link: the pack declared no travel time.
        var move = LocalActionResolver.resolve(new TypedCommand.Move("grove"), snapshot(), places(0), (o, s) -> 1);
        assertEquals(List.of(new ResolvedCommit.Placement(PLAYER, 4, "grove")), move.placements());
        assertEquals(new ResolvedCommit.WorldChange(true, 0, org.rpgengine.campaign.CampaignMode.EXPLORATION, null),
                move.world());
        assertEquals("ACTOR_MOVED", move.events().getFirst().body().eventType());
        assertEquals("{\"actorId\":\"" + PLAYER + "\",\"from\":\"trailhead\",\"to\":\"grove\",\"seconds\":0}",
                move.events().getFirst().body().payload());
        assertEquals(List.of("actor:" + PLAYER), move.queryScopes());
        var wait = LocalActionResolver.resolve(new TypedCommand.Wait(90), snapshot(), null, (o, s) -> 1);
        assertEquals(90, wait.world().elapsedSeconds());
        assertTrue(wait.resources().isEmpty() && wait.placements().isEmpty() && wait.queryScopes().isEmpty());
        var speech = LocalActionResolver.resolve(new TypedCommand.Speak(ALLY, "Hold the lineé"), snapshot(), null,
                (o, s) -> 1);
        var spoken = JSON.readTree(speech.events().getFirst().body().payload());
        assertEquals("Hold the lineé", spoken.path("text").asString());
        assertEquals(ALLY.toString(), spoken.path("recipientActorId").asString());
        var details = JSON.readTree(move.receiptDetails());
        assertEquals(LocalActionResolver.RESOLVER, details.path("resolver").asString());
        assertTrue(details.path("pendingDecision").isNull());
        assertTrue(details.path("turnAdvanced").asBoolean());
    }

    /**
     * Somebody whose name the player does not know says it when spoken to: one public event with the label and the name, and what
     * the player knows from them, in the campaign's language. The identities follow from the operation, so a replay writes the
     * same rows. Speech with somebody already known teaches nothing.
     */
    @Test
    void aFirstTalkTeachesAName() {
        var talk = new TypedCommand.Speak(ALLY, "Good evening");
        assertEquals(List.of(), LocalActionResolver.resolve(talk, snapshot(), null, (o, s) -> 1).knowledge());

        var stranger = introducing(new KnownNames.Introduction(ALLY, ALLY, "Mara", "Custode del traghetto", "it"));
        var result = LocalActionResolver.resolve(talk, stranger, null, (o, s) -> 1);
        assertEquals(List.of("SPEECH_DELIVERED", "NAME_LEARNED"),
                result.events().stream().map(event -> event.body().eventType()).toList());
        assertEquals(EventVisibility.PUBLIC, result.events().get(1).visibility());
        var event = payload(result, 1);
        assertEquals(List.of(PLAYER.toString(), ALLY.toString(), "Custode del traghetto", "Mara"),
                List.of(event.path("actorId").asString(), event.path("personActorId").asString(),
                        event.path("knownAs").asString(), event.path("name").asString()));
        var claim = assertInstanceOf(KnowledgeChange.Claim.class, result.knowledge().getFirst());
        var belief = assertInstanceOf(KnowledgeChange.Belief.class, result.knowledge().get(1));
        assertEquals(new KnowledgeChange.Claim(claim.claimId(), "actor:" + ALLY, KnowledgeChange.Predicate.PROPERTY, null, "name",
                "\"Mara\"", "Custode del traghetto si chiama Mara.", "it", KnowledgeChange.Disclosure.HOLDERS,
                KnowledgeChange.Truth.TRUE, null, 1), claim);
        assertEquals(new KnowledgeChange.Belief(belief.beliefId(), PLAYER, claim.claimId(), KnowledgeChange.Stance.KNOWS,
                KnowledgeChange.Acquisition.TOLD, ALLY, null, null, 1), belief);
        assertEquals(2, result.knowledge().size());
        assertEquals(result, LocalActionResolver.resolve(talk, stranger, null, (o, s) -> 1));
        assertEquals("Ferry keeper is called Mara.",
                new KnownNames.Introduction(ALLY, ALLY, "Mara", "Ferry keeper", "en").statement());
        assertTrue(event.path("informantActorId").isMissingNode());
    }

    /** Somebody can also give another person's name: the event and what the player knows say who told it. */
    @Test
    void anotherPersonsNameIsLearnedFromWhoTellsIt() {
        var talk = new TypedCommand.Speak(ALLY, "Who is that?", "who");
        var result = LocalActionResolver.resolve(talk, introducing(new KnownNames.Introduction(ALLY, ALLY, "Mara", "Ferry keeper", "en"),
                new KnownNames.Introduction(STRANGER, ALLY, "Tobin", "Reed cutter", "en")), null, (o, s) -> 1);
        assertEquals(List.of("SPEECH_DELIVERED", "NAME_LEARNED", "NAME_LEARNED"),
                result.events().stream().map(event -> event.body().eventType()).toList());
        assertEquals(List.of(STRANGER.toString(), ALLY.toString()), List.of(payload(result, 2).path("personActorId").asString(),
                payload(result, 2).path("informantActorId").asString()));
        var claim = assertInstanceOf(KnowledgeChange.Claim.class, result.knowledge().get(2));
        assertEquals(List.of("actor:" + STRANGER, "Reed cutter is called Tobin."), List.of(claim.subjectRef(), claim.statement()));
        var belief = assertInstanceOf(KnowledgeChange.Belief.class, result.knowledge().get(3));
        assertEquals(new KnowledgeChange.Belief(belief.beliefId(), PLAYER, claim.claimId(), KnowledgeChange.Stance.KNOWS,
                KnowledgeChange.Acquisition.TOLD, ALLY, null, null, 2), belief);
        assertEquals(4, result.knowledge().stream().map(change -> change instanceof KnowledgeChange.Claim known ? known.claimId()
                : ((KnowledgeChange.Belief) change).beliefId()).distinct().count());
    }

    /**
     * A topic teaches its facts in order: one public event with the author's words for each, and what the player knows from the
     * person asked. A fact somebody else learned before is stored already, so only the belief is new. Nothing new, no event.
     */
    @Test
    void aTopicTeachesItsFacts() {
        var talk = new TypedCommand.Speak(ALLY, "Who moved the stones?", "stones");
        UUID spring = UUID.randomUUID();
        var asking = learning(new Lessons.Lesson("warden/stones", null, "actor:" + ALLY, "I moved the stones.", "en", false, null),
                new Lessons.Lesson("trailhead/spring", spring, "location:trailhead", "La sorgente è asciutta.", "it", false, null));
        var result = LocalActionResolver.resolve(talk, asking, null, (o, s) -> 1);
        assertEquals(List.of("SPEECH_DELIVERED", "FACT_LEARNED", "FACT_LEARNED"),
                result.events().stream().map(event -> event.body().eventType()).toList());
        assertEquals("{\"actorId\":\"" + PLAYER + "\",\"informantActorId\":\"" + ALLY
                + "\",\"statement\":\"I moved the stones.\",\"locale\":\"en\"}", result.events().get(1).body().payload());
        assertEquals(EventVisibility.PUBLIC, result.events().get(2).visibility());
        assertEquals("stones", JSON.readTree(result.receiptDetails()).path("topicId").asString());
        assertEquals(3, result.knowledge().size());
        var stones = assertInstanceOf(KnowledgeChange.Claim.class, result.knowledge().getFirst());
        assertEquals(new KnowledgeChange.Claim(stones.claimId(), "actor:" + ALLY, KnowledgeChange.Predicate.STATEMENT, null, null,
                null, "I moved the stones.", "en", KnowledgeChange.Disclosure.HOLDERS, KnowledgeChange.Truth.TRUE, null, 1,
                "warden/stones"), stones);
        var first = assertInstanceOf(KnowledgeChange.Belief.class, result.knowledge().get(1));
        var second = assertInstanceOf(KnowledgeChange.Belief.class, result.knowledge().get(2));
        assertEquals(new KnowledgeChange.Belief(first.beliefId(), PLAYER, stones.claimId(), KnowledgeChange.Stance.KNOWS,
                KnowledgeChange.Acquisition.TOLD, ALLY, null, null, 1), first);
        assertEquals(List.of(spring, 2), List.of(second.claimId(), second.sourceEvent()));
        assertEquals(result, LocalActionResolver.resolve(talk, asking, null, (o, s) -> 1));
        assertEquals(1, LocalActionResolver.resolve(talk, learning(), null, (o, s) -> 1).events().size());
    }

    /** A snapshot in which the answer teaches these lessons and the person's name is known. */
    private static LocalActionResolver.Snapshot learning(Lessons.Lesson... lessons) {
        var base = introducing();
        return new LocalActionResolver.Snapshot(base.player(), base.location(), base.playerRowVersion(), base.attributes(),
                base.skills(), base.pools(), base.vocabularies(), base.operationId(), base.stacks(), base.stored(),
                base.worldTimeSeconds(), base.conditions(), base.worn(), base.encounter(), base.learned(), base.wornInstances(),
                base.recipes(), List.of(), List.of(lessons), Promises.Ledger.NONE);
    }

    /**
     * A promise is one public event after the speech and one open commitment with the exact words: what keeps it is its subject, and
     * its time counts from now. The same words without the promise leave nothing.
     */
    @Test
    void aPromiseIsRecordedWithWhatKeepsIt() {
        var kinds = new java.util.LinkedHashMap<TypedCommand.Promise, String>();
        kinds.put(new TypedCommand.Promise(Kept.WORD, null, null), null);
        kinds.put(new TypedCommand.Promise(Kept.RETURN, null, 600L), "actor:" + ALLY);
        kinds.put(new TypedCommand.Promise(Kept.QUEST, "dep#survey", 60L), "definition:dep#survey");
        kinds.forEach((promise, subject) -> {
            var talk = new TypedCommand.Speak(ALLY, "Hai la mia parola.", null, promise);
            var result = LocalActionResolver.resolve(talk, owing(1_000), null, (o, s) -> 1);
            assertEquals(List.of("SPEECH_DELIVERED", "PROMISE_MADE"), types(result));
            Long due = promise.dueInSeconds() == null ? null : 1_000 + promise.dueInSeconds();
            assertEquals("{\"actorId\":\"" + PLAYER + "\",\"debtorActorId\":\"" + PLAYER + "\",\"creditorActorId\":\"" + ALLY
                    + "\",\"basis\":\"" + promise.kept().wire() + "\"" + (due == null ? "" : ",\"dueWorldTime\":" + due) + "}",
                    result.events().getLast().body().payload());
            assertEquals(EventVisibility.PUBLIC, result.events().getLast().visibility());
            var made = assertInstanceOf(KnowledgeChange.Commitment.class, result.knowledge().getFirst());
            assertEquals(List.of(new KnowledgeChange.Commitment(made.commitmentId(), KnowledgeChange.CommitmentKind.PROMISE, PLAYER,
                    ALLY, subject, "Hai la mia parola.", "it", true, KnowledgeChange.CommitmentDisclosure.PARTIES, due, 1)),
                    result.knowledge());
            assertEquals(result, LocalActionResolver.resolve(talk, owing(1_000), null, (o, s) -> 1));
        });
        assertEquals(List.of(), LocalActionResolver.resolve(new TypedCommand.Speak(ALLY, "Hai la mia parola."), owing(1_000), null,
                (o, s) -> 1).knowledge());
    }

    /**
     * What the calendar wrote on a moment is told by the command whose time reaches it: after the command's own effects, oldest first and
     * before a promise that ends, in the language of the campaign. What nobody is told of leaves no event (P22.10-B).
     */
    @Test
    void aDatedEventIsToldWhenItsTimeComes() {
        var rules = dating(dated("bell", 1_030, WorldCalendar.Announce.BEFORE, "grove"),
                dated("tide", 1_040, WorldCalendar.Announce.NEVER, null), dated("comet", 1_060, WorldCalendar.Announce.THEN, null),
                dated("feast", 1_061, WorldCalendar.Announce.BEFORE, null));
        var waited = LocalActionResolver.resolve(new TypedCommand.Wait(60), owing(1_000, open(PLAYER, ALLY, null, 1_050L, false)), rules,
                (o, s) -> 1);
        assertEquals(List.of("TIME_PASSED", "DATED_EVENT", "DATED_EVENT", "PROMISE_BROKEN"), types(waited));
        assertEquals("{\"eventId\":\"bell\",\"name\":\"Nome bell\",\"locale\":\"it\",\"at\":1030,\"statement\":\"Testo bell\","
                + "\"statementLocale\":\"it\",\"placeId\":\"grove\"}", waited.events().get(1).body().payload());
        assertEquals("{\"eventId\":\"comet\",\"name\":\"Nome comet\",\"locale\":\"it\",\"at\":1060}",
                waited.events().get(2).body().payload());
        assertEquals(EventVisibility.PUBLIC, waited.events().get(1).visibility());

        var next = owing(1_060).withAnnounced(Set.of("bell", "comet"));
        assertEquals(List.of("TIME_PASSED", "DATED_EVENT"), types(LocalActionResolver.resolve(new TypedCommand.Wait(60), next, rules,
                (o, s) -> 1)), "each event is told once");
        assertEquals(List.of("SPEECH_DELIVERED"), types(LocalActionResolver.resolve(new TypedCommand.Speak(ALLY, "Eccomi."), next, rules,
                (o, s) -> 1)), "no time passes while talking");
        assertEquals(List.of("TIME_PASSED"), types(LocalActionResolver.resolve(new TypedCommand.Wait(60), owing(1_000), null,
                (o, s) -> 1)), "without the pinned rules nothing is told");
        assertEquals(List.of("SPEECH_DELIVERED", "DATED_EVENT", "DATED_EVENT", "DATED_EVENT"), types(LocalActionResolver.resolve(
                new TypedCommand.Speak(ALLY, "Eccomi."), owing(90_000), rules, (o, s) -> 1)), "the next command that has them catches up");
    }

    /** A leap over many dates tells a bounded number of them, the oldest first; the next command goes on from there. */
    @Test
    void aLeapOverManyDatesIsToldInParts() {
        var rules = dating(java.util.stream.IntStream.rangeClosed(1, LocalActionResolver.MAX_DATED + 2)
                .mapToObj(index -> dated("day-" + index, index, WorldCalendar.Announce.THEN, null)).toArray(WorldCalendar.Event[]::new));
        var first = LocalActionResolver.resolve(new TypedCommand.Wait(60), owing(0), rules, (o, s) -> 1);
        var told = first.events().stream().skip(1).map(event -> JSON.readTree(event.body().payload()).path("eventId").asString()).toList();
        assertEquals(LocalActionResolver.MAX_DATED, told.size());
        assertEquals("day-1", told.getFirst());
        var second = LocalActionResolver.resolve(new TypedCommand.Wait(60), owing(60).withAnnounced(Set.copyOf(told)), rules, (o, s) -> 1);
        assertEquals(List.of("TIME_PASSED", "DATED_EVENT", "DATED_EVENT"), types(second));
        assertEquals("day-" + (LocalActionResolver.MAX_DATED + 1), payload(second, 1).path("eventId").asString());
    }

    /** One dated event; it has a description when it has a place. */
    private static WorldCalendar.Event dated(String id, long at, WorldCalendar.Announce announce, String place) {
        return new WorldCalendar.Event(id, at, announce, words("Name " + id, "Nome " + id),
                place == null ? null : words("Text " + id, "Testo " + id), place);
    }

    private static WorldCalendar.Name words(String en, String it) {
        return new WorldCalendar.Name(new WorldCalendar.Word(en, "en"), new WorldCalendar.Word(it, "it"));
    }

    /** Pinned rules without any quest, whose calendar has these events. */
    private static CommandRuleCatalog dating(WorldCalendar.Event... events) {
        var base = rules(living(ALLY, LifeStatus.ACTIVE, "grove", true, Set.of()));
        return new CommandRuleCatalog(base.revisionId(), base.locations(), base.actorDefinitions(), base.resourceVocabularies(),
                base.actorPacks(), base.abilities(), base.items(), base.characters(), base.quests(), base.rests(), base.combat(),
                base.npcs(), base.relationships(), base.clocks(), base.creative(), base.progression(), base.topics(), base.rumors(),
                base.lives(), base.merchants(), new WorldCalendar(0, WorldCalendar.STANDARD.parts(), List.of(), 0, List.of(), 0, 1, null,
                        List.of(events)));
    }

    /**
     * A choice ends its moment first, then takes its price and has its effects, all without any time. A life that waited for it changes
     * with the same command, and the same moment does not begin again (P22.11).
     */
    @Test
    void aChoiceEndsItsMoment() {
        var light = new Moments.Choice("light", worded("Light it"), worded("It burns."), null, Map.of(), new CommandRuleCatalog.Ability(
                "pack:a", List.of(), Set.of(), Map.of("vigor", 1), "self", 1, List.of(modify("self", "focus", constant(2)))));
        var leaves = new Lives.Change("leaves", LifeStatus.AWAY, null, new QuestPredicate.Social(Set.of(new SocialFacts.Chose("gate",
                "light"))), told("leaves"));
        var catalog = scenes(Map.of("gate", scene(2, 2, null, light)), leaves);
        var result = LocalActionResolver.resolve(new TypedCommand.ChooseMoment("gate", "light"), stage(8, open(1), leaves), catalog,
                (o, s) -> 1);
        assertEquals("MOMENT_ENDED", types(result).getFirst());
        assertTrue(types(result).contains("RESOURCE_SPENT"));
        assertFalse(types(result).contains("MOMENT_BEGAN"));
        assertEquals(JSON.readTree("{\"actorId\":\"" + PLAYER + "\",\"momentId\":\"gate\",\"name\":\"Gate\",\"locale\":\"en\","
                + "\"over\":true,\"day\":1,\"choiceId\":\"light\",\"choice\":\"Light it\",\"statement\":\"It burns.\","
                + "\"statementLocale\":\"en\",\"withActorIds\":[\"" + ALLY + "\"]}"), payload(result, 0));
        assertEquals(List.of(0L, "gate", "light"), List.of(details(result).path("elapsedSeconds").asLong(), details(result).path("momentId")
                .asString(), details(result).path("choiceId").asString()));
        assertEquals(List.of("leaves AWAY null"), result.lives().stream().map(turn -> turn.changeId() + " " + turn.after() + " "
                + turn.location()).toList());
        var alone = stage(8, open(1), leaves).withMoments(new Moments.Stage(8, Map.of("gate", new Moments.Past(1, 1, false)), open(1),
                Map.of("ally", new Moments.Person(ALLY, LifeStatus.ACTIVE, "grove", null, false, List.of()))));
        assertEquals(0, payload(LocalActionResolver.resolve(new TypedCommand.ChooseMoment("gate", "light"), alone, catalog, (o, s) -> 1),
                0).path("withActorIds").size(), "the ally was sent home while the moment waited");
        assertThrows(IllegalStateException.class, () -> LocalActionResolver.resolve(new TypedCommand.ChooseMoment("gate", "light"),
                stage(8, null, leaves), catalog, (o, s) -> 1), "the gate admits only the open moment");
    }

    /**
     * An open moment waits for its number of commands, and not when the player leaves or somebody it needs is gone. While it can be
     * offered again nothing is decided; after the last offer the default way out holds and counts at once (P22.11).
     */
    @Test
    void anOpenMomentPasses() {
        var gone = new Lives.Change("gone", LifeStatus.AWAY, null, new QuestPredicate.Flag(true), told("gone"));
        var sulks = new Lives.Change("sulks", LifeStatus.AWAY, null, new QuestPredicate.Social(Set.of(new SocialFacts.Chose("gate",
                Moments.OTHERWISE))), told("sulks"));
        var catalog = scenes(Map.of("gate", scene(2, 2, null, leaving())), sulks);
        var wait = new TypedCommand.Wait(60);
        assertEquals(List.of("TIME_PASSED"), types(LocalActionResolver.resolve(wait, stage(8, open(1), sulks), catalog, (o, s) -> 1)));
        var passed = LocalActionResolver.resolve(wait, stage(9, open(1), sulks), catalog, (o, s) -> 1);
        assertEquals(List.of("TIME_PASSED", "MOMENT_ENDED"), types(passed));
        assertEquals(JSON.readTree("{\"actorId\":\"" + PLAYER + "\",\"momentId\":\"gate\",\"name\":\"Gate\",\"locale\":\"en\","
                + "\"over\":false,\"day\":1}"), payload(passed, 1));
        assertEquals(List.of(), passed.lives());

        var last = LocalActionResolver.resolve(wait, stage(9, open(2), sulks), catalog, (o, s) -> 1);
        assertEquals(List.of(true, Moments.OTHERWISE, "It goes out."), List.of(payload(last, 1).path("over").asBoolean(), payload(last, 1)
                .path("choiceId").asString(), payload(last, 1).path("statement").asString()));
        assertTrue(payload(last, 1).path("choice").isMissingNode());
        assertEquals(1, last.lives().size());

        assertTrue(types(LocalActionResolver.resolve(new TypedCommand.Move("grove"), stage(8, open(1), sulks), catalog, (o, s) -> 1))
                .contains("MOMENT_ENDED"), "the player left");
        assertTrue(types(LocalActionResolver.resolve(wait, stage(8, open(1), gone), scenes(Map.of("gate", scene(2, 2, null, leaving())),
                gone), (o, s) -> 1)).contains("MOMENT_ENDED"), "the ally left");
    }

    /** At most one moment begins, as the last event of a command, and only while none is open (P22.11). */
    @Test
    void oneMomentBeginsAtTheEnd() {
        var never = new Lives.Change("never", LifeStatus.DEAD, null, new QuestPredicate.Flag(false), told("never"));
        var catalog = scenes(Map.of("gate", scene(2, 2, null, leaving()), "gust", scene(1, 1, null)), never);
        var wait = new TypedCommand.Wait(60);
        var begun = LocalActionResolver.resolve(wait, stage(8, null, never), catalog, (o, s) -> 1);
        assertEquals(List.of("TIME_PASSED", "MOMENT_BEGAN"), types(begun));
        assertEquals(JSON.readTree("{\"actorId\":\"" + PLAYER + "\",\"momentId\":\"gate\",\"name\":\"Gate\",\"locale\":\"en\","
                + "\"statement\":\"A lantern.\",\"statementLocale\":\"en\",\"offer\":1,\"open\":true,\"turn\":8,\"day\":1,"
                + "\"placeId\":\"trailhead\",\"withActorIds\":[\"" + ALLY + "\"]}"), payload(begun, 1));
        assertEquals(List.of("TIME_PASSED", "MOMENT_ENDED", "MOMENT_BEGAN"), types(LocalActionResolver.resolve(wait, stage(9, open(1),
                never), catalog, (o, s) -> 1)), "another one can follow at once");
        assertEquals(List.of("TIME_PASSED"), types(LocalActionResolver.resolve(wait, stage(8, open(1), never), catalog, (o, s) -> 1)));
        assertEquals(List.of("TIME_PASSED"), types(LocalActionResolver.resolve(wait, stage(8, null, never), null, (o, s) -> 1)));
        var after = new QuestPredicate.Social(Set.of(new SocialFacts.MomentOver("storm")));
        assertEquals(List.of("TIME_PASSED"), types(LocalActionResolver.resolve(wait, stage(8, null, never), scenes(Map.of("gate",
                scene(2, 2, after, leaving())), never), (o, s) -> 1)), "its condition does not hold");
    }

    /** An ending tells its epilogue as the last event, with the route it closes, and a closed route has no other ending (P22.11-C). */
    @Test
    void anEndingTellsItsEpilogue() {
        var never = new Lives.Change("never", LifeStatus.DEAD, null, new QuestPredicate.Flag(false), told("never"));
        var lamp = new Moments.Moment(worded("Lamp"), worded("It is lit."), Set.of(), null, null, new Activities.Hours(
                WorldCalendar.STANDARD, Set.of(), Set.of()), null, 0, 1, 1, Map.of(), List.of(), new Moments.Ending("harbor",
                        worded("It burned until spring.")));
        var catalog = scenes(Map.of("lamp", lamp), never);
        var ended = LocalActionResolver.resolve(new TypedCommand.Wait(60), stage(8, null, never), catalog, (o, s) -> 1);
        assertEquals(List.of("TIME_PASSED", "MOMENT_BEGAN", "ENDING_REACHED"), types(ended));
        assertFalse(payload(ended, 1).path("open").asBoolean());
        assertEquals(JSON.readTree("{\"actorId\":\"" + PLAYER + "\",\"momentId\":\"lamp\",\"name\":\"Lamp\",\"locale\":\"en\","
                + "\"route\":\"harbor\",\"statement\":\"It burned until spring.\",\"statementLocale\":\"en\",\"day\":1}"),
                payload(ended, 2));
        var closed = stage(8, null, never).withMoments(new Moments.Stage(8, Map.of(), null, Map.of(), Set.of("harbor")));
        assertEquals(List.of("TIME_PASSED"), types(LocalActionResolver.resolve(new TypedCommand.Wait(60), closed, catalog,
                (o, s) -> 1)));
    }

    /**
     * A moment that passes for good because somebody left counts for what begins with the same command, although quests and lives were
     * settled before (P22.11).
     */
    @Test
    void whatBeginsKnowsWhatJustPassed() {
        var gone = new Lives.Change("gone", LifeStatus.AWAY, null, new QuestPredicate.Flag(true), told("gone"));
        var over = new QuestPredicate.Social(Set.of(new SocialFacts.MomentOver("gate")));
        for (boolean waits : new boolean[] {true, false}) {
            var when = waits ? over : new QuestPredicate.Operation("not", List.of(over));
            var gust = new Moments.Moment(worded("Gust"), worded("A gust."), Set.of(), "trailhead", null, new Activities.Hours(
                    WorldCalendar.STANDARD, Set.of(), Set.of()), when, 0, 1, 1, Map.of(), List.of());
            var told = types(LocalActionResolver.resolve(new TypedCommand.Wait(60), stage(8, open(2), gone), scenes(Map.of("gate",
                    scene(2, 2, null, leaving()), "gust", gust), gone), (o, s) -> 1));
            assertTrue(told.contains("MOMENT_ENDED"));
            assertEquals(waits, told.contains("MOMENT_BEGAN"));
        }
    }

    /**
     * Nothing begins with a companion whom this very command may send home, because only the commit knows whether it does; the next
     * command does (P22.11). A command that cannot do that, or somebody who has nowhere else to be, makes no difference.
     */
    @Test
    void aMomentDoesNotCountOnWhoMayLeave() {
        var bond = new RelationshipRules(Map.of("trust", new RelationshipRules.Dimension(-10, 10, 0)), List.of(new RelationshipRules.Cause(
                RelationshipRules.Trigger.SPOKEN_TO, "trust", -2)), new RelationshipRules.Companion("trust", 5));
        var never = new Lives.Change("never", LifeStatus.DEAD, null, new QuestPredicate.Flag(false), told("never"));
        var base = scenes(Map.of("gate", scene(2, 2, null, leaving())), never);
        var catalog = new CommandRuleCatalog(base.revisionId(), base.locations(), base.actorDefinitions(), base.resourceVocabularies(),
                base.actorPacks(), base.abilities(), base.items(), base.characters(), base.quests(), base.rests(), base.combat(),
                base.npcs(), Map.of("ally", bond), base.clocks(), base.creative(), base.progression(), base.topics(), base.rumors(),
                base.lives(), base.merchants(), base.calendar(), base.activities(), base.meetings(), base.moments());
        for (String home : List.of("grove", "trailhead")) {
            var routine = NpcSchedule.declared(List.of(Map.of("from", "00:00", "location", home)), place -> place);
            var snapshot = stage(8, null, never).withMoments(new Moments.Stage(8, Map.of(), null, Map.of("ally", new Moments.Person(ALLY,
                    LifeStatus.ACTIVE, "trailhead", routine, true, List.of()))));
            assertEquals(home.equals("trailhead"), types(LocalActionResolver.resolve(new TypedCommand.Speak(ALLY, "Go home."), snapshot,
                    catalog, (o, s) -> 1)).contains("MOMENT_BEGAN"), home);
            assertTrue(types(LocalActionResolver.resolve(new TypedCommand.Wait(60), snapshot, catalog, (o, s) -> 1))
                    .contains("MOMENT_BEGAN"));
        }
    }

    /** A moment at the trailhead that needs the ally, by these numbers. */
    private static Moments.Moment scene(int offers, int exchanges, QuestPredicate when, Moments.Choice... choices) {
        return new Moments.Moment(worded("Gate"), worded("A lantern."), Set.of("ally"), "trailhead", null,
                new Activities.Hours(WorldCalendar.STANDARD, Set.of(), Set.of()), when, 0, offers, exchanges, worded("It goes out."),
                List.of(choices));
    }

    /** A choice that costs and brings nothing. */
    private static Moments.Choice leaving() {
        return new Moments.Choice("leave", worded("Leave it"), worded("It stays."), null, Map.of(),
                new CommandRuleCatalog.Ability("pack:a", List.of(), Set.of(), Map.of(), "self", 1, List.of()));
    }

    /** The gate, begun with turn 7. */
    private static Moments.Open open(int offer) {
        return new Moments.Open("gate", "trailhead", offer, 7);
    }

    /** The standard snapshot in that turn, with the ally at the trailhead, whose life can take these changes. */
    private static LocalActionResolver.Snapshot stage(long turn, Moments.Open open, Lives.Change... changes) {
        var past = open == null ? Map.<String, Moments.Past>of() : Map.of("gate", new Moments.Past(open.offer(), 1, false));
        return among(living(ALLY, LifeStatus.ACTIVE, "trailhead", true, Set.of(), changes)).withMoments(new Moments.Stage(turn, past, open,
                Map.of("ally", new Moments.Person(ALLY, LifeStatus.ACTIVE, "trailhead", null, false, List.of()))));
    }

    /** Pinned rules without any quest, with these moments and changes of the ally's life. */
    private static CommandRuleCatalog scenes(Map<String, Moments.Moment> moments, Lives.Change... changes) {
        var base = rules(living(ALLY, LifeStatus.ACTIVE, "trailhead", true, Set.of(), changes));
        return new CommandRuleCatalog(base.revisionId(), base.locations(), base.actorDefinitions(), base.resourceVocabularies(),
                base.actorPacks(), base.abilities(), base.items(), base.characters(), base.quests(), base.rests(), base.combat(),
                base.npcs(), base.relationships(), base.clocks(), base.creative(), base.progression(), base.topics(), base.rumors(),
                base.lives(), base.merchants(), base.calendar(), base.activities(), base.meetings(), moments);
    }

    /** One text of an author who wrote only English. */
    private static Map<String, TopicRules.Wording> worded(String text) {
        var words = new TopicRules.Wording(text, "en");
        return Map.of("en", words, "it", words);
    }

    /**
     * Two recorded dice decide an attempt, before anything the activity does draws its own. A success has the effects of the activity and a
     * failure those of the setback; the price is paid either way (P22.12-A).
     */
    @Test
    void theDiceOfAnAttemptChooseWhatHappens() {
        var requested = new ArrayList<List<Integer>>();
        var odds = attempting(2, 1, 0, CheckRules.Difficulty.DEMANDING);
        var climbed = LocalActionResolver.resolve(new TypedCommand.DoActivity("climb"), odds, climbing(), (ordinal, sides) -> {
            requested.add(List.of(ordinal, sides));
            return ordinal == 0 ? 7 : ordinal == 1 ? 2 : 1;
        });
        assertEquals(List.of(List.of(0, 10), List.of(1, 10), List.of(2, 4)), requested);
        assertEquals(List.of("ACTIVITY_DONE", "RESOURCE_SPENT", "EFFECT_RESOLVED"), types(climbed));
        assertEquals("You are up.", payload(climbed, 0).path("result").asString());
        var attempt = details(climbed).path("attempt");
        assertEquals(attempt, payload(climbed, 0).path("attempt"));
        assertEquals(JSON.readTree("{\"success\":true,\"difficulty\":\"demanding\",\"score\":12,\"attributeKey\":\"might\",\"attribute\":2,"
                + "\"skillId\":\"lore\",\"rank\":1,\"circumstances\":0,\"bonus\":3,\"percent\":72,\"dice\":[7,2],\"drawOrdinals\":[0,1]}"),
                attempt);
        // Vigor pays 1 of 3; Focus gains the die.
        assertEquals(Set.of(new ResolvedCommit.ResourceChange(VIGOR, 7, -1), new ResolvedCommit.ResourceChange(FOCUS, 1, 1)),
                Set.copyOf(climbed.resources()));

        var fell = LocalActionResolver.resolve(new TypedCommand.DoActivity("climb"), odds, climbing(), (ordinal, sides) -> 4);
        assertFalse(details(fell).path("attempt").path("success").asBoolean());
        assertEquals("You slide down.", payload(fell, 0).path("result").asString());
        assertEquals(List.of(new ResolvedCommit.ResourceChange(VIGOR, 7, -2)), fell.resources());
    }

    /**
     * What an activity finds out follows it at once, as an event without an informant and as something the player observed. An attempt that
     * fails finds nothing and leaves nothing to know (P22.12-C).
     */
    @Test
    void anActivityFindsOutOnlyWhatItBringsOff() {
        UUID spring = UUID.randomUUID();
        var hearsay = new KnowledgeChange.Supersession(UUID.randomUUID(), 2);
        var climbing = finding(new Lessons.Lesson("warden/stones", null, "actor:" + ALLY, "The stones were moved.", "en", false, null),
                new Lessons.Lesson("trailhead/spring", spring, "location:trailhead", "La sorgente è asciutta.", "it", false, hearsay));
        var climbed = LocalActionResolver.resolve(new TypedCommand.DoActivity("climb"), climbing, climbing(),
                (ordinal, sides) -> sides == 10 ? 9 : 1);
        assertEquals(List.of("ACTIVITY_DONE", "FACT_LEARNED", "FACT_LEARNED", "RESOURCE_SPENT", "EFFECT_RESOLVED"), types(climbed));
        assertEquals("{\"actorId\":\"" + PLAYER + "\",\"statement\":\"The stones were moved.\",\"locale\":\"en\"}",
                climbed.events().get(1).body().payload());
        assertEquals(EventVisibility.PUBLIC, climbed.events().get(1).visibility());
        assertEquals(3, climbed.knowledge().size());
        var stones = assertInstanceOf(KnowledgeChange.Claim.class, climbed.knowledge().getFirst());
        assertEquals(List.of("actor:" + ALLY, "warden/stones", KnowledgeChange.Disclosure.HOLDERS, KnowledgeChange.Truth.TRUE),
                List.of(stones.subjectRef(), stones.factRef(), stones.disclosure(), stones.truth()));
        var first = assertInstanceOf(KnowledgeChange.Belief.class, climbed.knowledge().get(1));
        assertEquals(new KnowledgeChange.Belief(first.beliefId(), PLAYER, stones.claimId(), KnowledgeChange.Stance.KNOWS,
                KnowledgeChange.Acquisition.OBSERVED, null, null, null, 1), first);
        var second = assertInstanceOf(KnowledgeChange.Belief.class, climbed.knowledge().get(2));
        assertEquals(new KnowledgeChange.Belief(second.beliefId(), PLAYER, spring, KnowledgeChange.Stance.KNOWS,
                KnowledgeChange.Acquisition.OBSERVED, null, null, hearsay, 2), second, "it was only hearsay before");

        var fell = LocalActionResolver.resolve(new TypedCommand.DoActivity("climb"), climbing, climbing(), (ordinal, sides) -> 1);
        assertEquals(List.of("ACTIVITY_DONE", "RESOURCE_SPENT", "EFFECT_RESOLVED"), types(fell));
        assertEquals(List.of(), fell.knowledge());
    }

    /** What cannot go wrong is not rolled; an attempt without a chance or without figures was never admitted. */
    @Test
    void aCertainAttemptDrawsNothing() {
        var requested = new ArrayList<Integer>();
        var climbed = LocalActionResolver.resolve(new TypedCommand.DoActivity("climb"), attempting(4, 1, 1, CheckRules.Difficulty.ROUTINE),
                climbing(), (ordinal, sides) -> {
                    requested.add(sides);
                    return 1;
                });
        assertEquals(List.of(4), requested, "only the effect draws");
        var attempt = details(climbed).path("attempt");
        assertTrue(attempt.path("success").asBoolean());
        assertEquals(List.of("[]", "[]", "100"), List.of(attempt.path("dice").toString(), attempt.path("drawOrdinals").toString(),
                attempt.path("percent").toString()));
        for (var never : List.of(attempting(2, 1, 0, CheckRules.Difficulty.EXCEPTIONAL), snapshot())) {
            assertThrows(IllegalStateException.class, () -> LocalActionResolver.resolve(new TypedCommand.DoActivity("climb"), never,
                    climbing(), (ordinal, sides) -> 10));
        }
    }

    /**
     * Two recorded dice decide a step before anything the end of the contest does draws its own. The event says how it went and how the
     * contest stands, the receipt has the same figures, and only the step that decides has an outcome and its effects (P22.12-B).
     */
    @Test
    void theDiceOfAStepMoveAContest() {
        var requested = new ArrayList<List<Integer>>();
        var helped = LocalActionResolver.resolve(new TypedCommand.ContestStep(ALLY, "toll", "ask"), disputing(0, 0), climbing(),
                (ordinal, sides) -> {
                    requested.add(List.of(ordinal, sides));
                    return ordinal == 0 ? 7 : 2;
                });
        assertEquals(List.of(List.of(0, 10), List.of(1, 10)), requested);
        assertEquals(List.of("CONTEST_STEP"), types(helped));
        var told = payload(helped, 0);
        assertEquals(List.of("ally/toll", "The toll", "ask", "Ask", "2", "1"), List.of("contestId", "name", "stepId", "statement", "round",
                "day").stream().map(field -> told.path(field).asString()).toList());
        assertEquals(List.of(1, 0, 1, 0), standing(told));
        assertEquals(List.of(PLAYER.toString(), ALLY.toString()), List.of(told.path("actorId").asString(),
                told.path("counterpartyActorId").asString()));
        for (String absent : List.of("result", "outcome", "offence")) {
            assertFalse(told.has(absent), absent);
        }
        assertEquals(List.of("[7,2]", "72"), List.of(told.path("attempt").path("dice").toString(),
                told.path("attempt").path("percent").toString()));
        assertEquals(told.path("attempt"), details(helped).path("attempt"));
        assertEquals(JSON.readTree("{\"gained\":1,\"pressed\":0,\"goal\":1,\"goalMax\":4,\"pressure\":0,\"pressureMax\":3}"),
                details(helped).path("contest"));
        assertEquals(List.of(), helped.resources());

        requested.clear();
        var won = LocalActionResolver.resolve(new TypedCommand.ContestStep(ALLY, "toll", "ask"), disputing(3, 2), climbing(),
                (ordinal, sides) -> {
                    requested.add(List.of(ordinal, sides));
                    return ordinal == 0 ? 7 : ordinal == 1 ? 2 : 3;
                });
        assertEquals(List.of(List.of(0, 10), List.of(1, 10), List.of(2, 4)), requested, "the prize draws after the step");
        assertEquals(List.of("CONTEST_STEP", "EFFECT_RESOLVED"), types(won));
        assertEquals(List.of("won", "You may pass."), List.of(payload(won, 0).path("result").asString(),
                payload(won, 0).path("outcome").asString()));
        assertFalse(details(won).path("contest").has("againAfterDays"));
        assertEquals(List.of(new ResolvedCommit.ResourceChange(FOCUS, 1, 3)), won.resources());

        var lost = LocalActionResolver.resolve(new TypedCommand.ContestStep(ALLY, "toll", "shout"), disputing(3, 2), climbing(),
                (ordinal, sides) -> 1);
        assertEquals(List.of(0, 2, 3, 3), standing(payload(lost, 0)));
        assertEquals(List.of("lost", "Go away.", "It is loud"), List.of(payload(lost, 0).path("result").asString(),
                payload(lost, 0).path("outcome").asString(), payload(lost, 0).path("offence").asString()));
        assertEquals(3, details(lost).path("contest").path("againAfterDays").asInt());
        assertEquals(List.of(new ResolvedCommit.ResourceChange(VIGOR, 7, -1)), lost.resources());
    }

    /** What the person wants needs no dice; what was not offered, or has no chance, was never admitted. */
    @Test
    void aKnownWantDrawsNothing() {
        var given = LocalActionResolver.resolve(new TypedCommand.ContestStep(ALLY, "toll", "rope"), disputing(1, 2), climbing(),
                (ordinal, sides) -> {
                    throw new AssertionError("nothing is rolled");
                });
        assertEquals(List.of(1, 0, 2, 2), standing(payload(given, 0)));
        assertFalse(payload(given, 0).has("attempt") || details(given).has("attempt"));
        for (var never : List.of(new TypedCommand.ContestStep(ALLY, "toll", "swim"), new TypedCommand.ContestStep(ALLY, "tax", "ask"),
                new TypedCommand.ContestStep(ALLY, "toll", "stare"))) {
            assertThrows(IllegalStateException.class, () -> LocalActionResolver.resolve(never, disputing(0, 0), climbing(),
                    (ordinal, sides) -> 10), never.toString());
        }
        assertThrows(IllegalStateException.class, () -> LocalActionResolver.resolve(new TypedCommand.ContestStep(ALLY, "toll", "ask"),
                snapshot(), climbing(), (ordinal, sides) -> 10));
    }

    /** How a contest ended counts with the command that ends it, and not before. */
    @Test
    void theEndOfAContestCountsAtOnce() {
        var goes = living(ALLY, LifeStatus.ACTIVE, "grove", true, Set.of(), new Lives.Change("goes", LifeStatus.AWAY, null,
                new QuestPredicate.Social(Set.of(new SocialFacts.ContestOver("ally/toll", "won"))), told("goes")));
        for (int goal : List.of(1, 3)) {
            var lives = LocalActionResolver.resolve(new TypedCommand.ContestStep(ALLY, "toll", "rope"),
                    among(goes).withContest(disputed(goal, 0)), rules(goes), (ordinal, sides) -> 1).lives();
            assertEquals(goal == 3 ? List.of("goes") : List.of(), lives.stream().map(turn -> turn.changeId()).toList());
        }
    }

    /** The standard snapshot in a contest that stands so. */
    private static LocalActionResolver.Snapshot disputing(int goal, int pressure) {
        return snapshot().withContest(disputed(goal, pressure));
    }

    /** The second round of a contest with the ally: it brings a die of focus when it is won and takes one vigor when it is lost. */
    private static Contests.Open disputed(int goal, int pressure) {
        var ask = new Contests.Approach("ask", worded("Ask"), "might", "lore", CheckRules.Difficulty.DEMANDING, List.of(), null, null);
        var shout = new Contests.Approach("shout", worded("Shout"), "might", null, CheckRules.Difficulty.DEMANDING, List.of(), null,
                new Contests.Offence(worded("It is loud"), null));
        var stare = new Contests.Approach("stare", worded("Stare"), "might", null, CheckRules.Difficulty.EXCEPTIONAL, List.of(), null,
                null);
        var rope = new Contests.Want("rope", worded("Offer a rope"), new QuestPredicate.Flag(true));
        var prize = new CommandRuleCatalog.Ability("pack:a", List.of(), Set.of(), Map.of(), "self", 1,
                List.of(modify("self", "focus", new EffectProgram.Dice(1, 4))));
        var setback = new CommandRuleCatalog.Ability("pack:a", List.of(), Set.of(), Map.of(), "self", 1,
                List.of(modify("self", "vigor", constant(-1))));
        var toll = new Contests.Contest("ally", "toll", worded("The toll"), worded("The ally waits."), null, List.of(ask, shout, stare),
                List.of(rope), worded("You may pass."), worded("Go away."), prize, setback, 3);
        return new Contests.Open(toll, 2, new org.rpgengine.rules.ContestRules.Standing(goal, pressure), List.of(
                tried(ask, 1, null), tried(shout, 0, shout.offence()), tried(stare, 0, null),
                new Contests.Option("rope", rope.text(), null, null, null)));
    }

    /** What the player's might and this rank bring to an approach. */
    private static Contests.Option tried(Contests.Approach approach, int rank, Contests.Offence offence) {
        return new Contests.Option(approach.id(), approach.text(), approach,
                new Attempts.Odds(new CheckRules.Figures(2, rank, 0, approach.difficulty()), List.of()), offence);
    }

    /** What a step gained and strained, and how the contest stands after it. */
    private static List<Integer> standing(JsonNode told) {
        return List.of("gained", "pressed", "goal", "pressure").stream().map(field -> told.path(field).asInt()).toList();
    }

    /** The standard snapshot with the figures of an attempt. */
    private static LocalActionResolver.Snapshot attempting(int attribute, int rank, int circumstances, CheckRules.Difficulty difficulty) {
        return snapshot().withAttempt(new Attempts.Odds(new CheckRules.Figures(attribute, rank, circumstances, difficulty), List.of()));
    }

    /** The snapshot of an attempt with a fair chance that would find this out. */
    private static LocalActionResolver.Snapshot finding(Lessons.Lesson... lessons) {
        return learning(lessons).withAttempt(new Attempts.Odds(new CheckRules.Figures(2, 1, 0, CheckRules.Difficulty.DEMANDING),
                List.of()));
    }

    /** Pinned rules without any quest, with a climb that costs one vigor, brings a die of focus and takes one more vigor when it fails. */
    private static CommandRuleCatalog climbing() {
        var base = rules(living(ALLY, LifeStatus.ACTIVE, "grove", true, Set.of()));
        var up = new CommandRuleCatalog.Ability("pack:a", List.of(), Set.of(), Map.of("vigor", 1), "self", 1,
                List.of(modify("self", "focus", new EffectProgram.Dice(1, 4))));
        var down = new CommandRuleCatalog.Ability("pack:a", List.of(), Set.of(), Map.of(), "self", 1,
                List.of(modify("self", "vigor", constant(-1))));
        return new CommandRuleCatalog(base.revisionId(), base.locations(), base.actorDefinitions(), base.resourceVocabularies(),
                base.actorPacks(), base.abilities(), base.items(), base.characters(), base.quests(), base.rests(), base.combat(),
                base.npcs(), base.relationships(), base.clocks(), base.creative(), base.progression(), base.topics(), base.rumors(),
                base.lives(), base.merchants(), base.calendar(), Map.of("climb", new Activities.Activity(worded("Climb"), Map.of(), 600,
                        null, null, new Activities.Hours(WorldCalendar.STANDARD, Set.of(), Set.of()), null, Map.of(), null, up,
                        new Attempts.Check("might", "lore", CheckRules.Difficulty.DEMANDING, List.of(), worded("You are up."),
                                worded("You slide down."), down), List.of())), base.meetings(), base.moments());
    }

    /** Each ending cites its own event, in the order the promises were made. Whoever else owes something is left alone. */
    @Test
    void openPromisesEndInTheOrderTheyWereMade() {
        var late = open(PLAYER, ALLY, null, 1_059L, false);
        var back = open(PLAYER, ALLY, "actor:" + ALLY, 1_060L, true);
        var word = open(PLAYER, ALLY, null, 1_060L, true);
        var stayed = open(PLAYER, ALLY, "actor:" + ALLY, null, false);
        var elsewhere = open(PLAYER, STRANGER, "actor:" + STRANGER, null, true);
        var owed = open(ALLY, PLAYER, "actor:" + PLAYER, 5L, true);
        var waited = LocalActionResolver.resolve(new TypedCommand.Wait(60), owing(1_000, late, back, word, stayed, elsewhere, owed),
                null, (o, s) -> 1);
        assertEquals(List.of("TIME_PASSED", "PROMISE_BROKEN"), types(waited));
        assertEquals("{\"actorId\":\"" + PLAYER + "\",\"debtorActorId\":\"" + PLAYER + "\",\"creditorActorId\":\"" + ALLY
                + "\",\"statement\":\"Parola mia.\",\"locale\":\"it\",\"cause\":\"late\"}",
                waited.events().getLast().body().payload());
        assertEquals(List.of(new KnowledgeChange.Resolution(late.id(), 3, KnowledgeChange.CommitmentStatus.BROKEN, 1)),
                waited.knowledge());

        var spoken = LocalActionResolver.resolve(new TypedCommand.Speak(ALLY, "Eccomi."),
                owing(1_060, late, back, word, stayed, elsewhere, owed), null, (o, s) -> 1);
        assertEquals(List.of("SPEECH_DELIVERED", "PROMISE_BROKEN", "PROMISE_KEPT"), types(spoken));
        assertEquals("return", payload(spoken, 2).path("basis").asString());
        assertEquals(List.of(new KnowledgeChange.Resolution(late.id(), 3, KnowledgeChange.CommitmentStatus.BROKEN, 1),
                new KnowledgeChange.Resolution(back.id(), 3, KnowledgeChange.CommitmentStatus.FULFILLED, 2)), spoken.knowledge());
    }

    /** A quest promise follows the quest; without the pinned quests nothing is decided. */
    @Test
    void aQuestDecidesItsPromise() {
        var promise = open(PLAYER, ALLY, "definition:survey", null, false);
        for (var status : List.of(QuestStatus.ACTIVE, QuestStatus.SUSPENDED, QuestStatus.COMPLETED, QuestStatus.FAILED)) {
            var base = owing(0, promise);
            var stored = new QuestStore.Stored(Map.of("survey", new QuestPlan.State(status, status.terminal() ? "end" : null, 0,
                    Set.of())), Set.of());
            var snapshot = new LocalActionResolver.Snapshot(base.player(), base.location(), base.playerRowVersion(), base.attributes(),
                    base.skills(), base.pools(), base.vocabularies(), base.operationId(), base.stacks(), stored, 0, base.conditions(),
                    base.worn(), null, base.learned(), base.wornInstances(), base.recipes(), List.of(), List.of(), base.promises());
            var quest = new QuestRules.Quest("survey", false, QuestStatus.AVAILABLE, null, List.of(), List.of());
            var catalog = new CommandRuleCatalog(UUID.randomUUID(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                    new org.rpgengine.characters.CharacterRuleCatalog(Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of()),
                    new QuestRules(Map.of("survey", quest)), Map.of());
            var result = LocalActionResolver.resolve(new TypedCommand.Wait(60), snapshot, catalog, (o, s) -> 1);
            assertEquals(switch (status) {
                case COMPLETED -> List.of("TIME_PASSED", "PROMISE_KEPT");
                case FAILED -> List.of("TIME_PASSED", "PROMISE_BROKEN");
                default -> List.of("TIME_PASSED");
            }, types(result), status.name());
            if (status.terminal()) {
                assertEquals(status == QuestStatus.COMPLETED ? "quest" : "failed", payload(result, 1).path(
                        status == QuestStatus.COMPLETED ? "basis" : "cause").asString());
            }
            assertEquals(List.of("TIME_PASSED"), types(LocalActionResolver.resolve(new TypedCommand.Wait(60), snapshot, null,
                    (o, s) -> 1)));
        }
    }

    /**
     * A meeting is kept by being there at any moment of it, by staying or by arriving, and missed only when it is over (P22.10-D, ADR
     * 0096). A wait across the whole of it is being there; a way that ends after it is not.
     */
    @Test
    void aMeetingLooksAtTheWholeTimeOfTheCommand() {
        var here = meeting("trailhead", true);
        var there = meeting("grove", true);
        for (var told : Map.of(900L, List.of("TIME_PASSED"), 940L, List.of("TIME_PASSED", "PROMISE_KEPT"), 1_500L,
                List.of("TIME_PASSED", "PROMISE_KEPT"), 2_000L, List.of("TIME_PASSED", "PROMISE_KEPT")).entrySet()) {
            var result = LocalActionResolver.resolve(new TypedCommand.Wait(60), owing(told.getKey(), here), null, (o, s) -> 1);
            assertEquals(told.getValue(), types(result), "from " + told.getKey());
        }
        var across = LocalActionResolver.resolve(new TypedCommand.Wait(3_600), owing(0, here, there), null, (o, s) -> 1);
        assertEquals(List.of("TIME_PASSED", "PROMISE_KEPT", "PROMISE_BROKEN"), types(across));
        assertEquals("meeting", payload(across, 1).path("basis").asString());
        assertEquals("missed", payload(across, 2).path("cause").asString());
        assertEquals(List.of(new KnowledgeChange.Resolution(here.id(), 3, KnowledgeChange.CommitmentStatus.FULFILLED, 1),
                new KnowledgeChange.Resolution(there.id(), 3, KnowledgeChange.CommitmentStatus.BROKEN, 2)), across.knowledge());
        // The way takes ten minutes: too early, just in time, in the last moment, and a second too late.
        for (var arrives : Map.of(399L, List.of("ACTOR_MOVED"), 400L, List.of("ACTOR_MOVED", "PROMISE_KEPT"), 1_400L,
                List.of("ACTOR_MOVED", "PROMISE_KEPT"), 1_401L, List.of("ACTOR_MOVED", "PROMISE_BROKEN")).entrySet()) {
            assertEquals(arrives.getValue(), types(LocalActionResolver.resolve(new TypedCommand.Move("grove"),
                    owing(arrives.getKey(), there), places(10), (o, s) -> 1)), "from " + arrives.getKey());
        }
        // Leaving in time is not staying: the place counts where the command ends.
        assertEquals(List.of("ACTOR_MOVED"), types(LocalActionResolver.resolve(new TypedCommand.Move("grove"), owing(900, here), places(10),
                (o, s) -> 1)));
    }

    /** Somebody who cannot come leaves nobody to blame, but not to have come is missed whatever became of them, and says nothing of it. */
    @Test
    void whoeverCannotComeReleasesTheMeeting() {
        var waited = LocalActionResolver.resolve(new TypedCommand.Wait(60), owing(1_000, meeting("trailhead", false)), null, (o, s) -> 1);
        assertEquals(List.of("TIME_PASSED", "PROMISE_RELEASED"), types(waited));
        assertEquals("absent", payload(waited, 1).path("cause").asString());
        var missed = LocalActionResolver.resolve(new TypedCommand.Wait(60), owing(1_960, meeting("grove", false)), null, (o, s) -> 1);
        assertEquals(List.of("TIME_PASSED", "PROMISE_BROKEN"), types(missed));
        assertFalse(missed.events().getLast().body().payload().contains("absent"));
    }

    /** Two who travel together by now do not miss each other: the meeting ends without blame, but being there still keeps it. */
    @Test
    void whoeverTravelsAlongMissesNoMeeting() {
        for (var told : Map.of("grove", "PROMISE_RELEASED", "trailhead", "PROMISE_KEPT").entrySet()) {
            var base = owing(1_960);
            var snapshot = new LocalActionResolver.Snapshot(base.player(), base.location(), base.playerRowVersion(), base.attributes(),
                    base.skills(), base.pools(), base.vocabularies(), base.operationId(), base.stacks(), base.stored(),
                    base.worldTimeSeconds(), base.conditions(), base.worn(), base.encounter(), base.learned(), base.wornInstances(),
                    base.recipes(), List.of(), List.of(),
                    new Promises.Ledger(List.of(meeting(told.getKey(), true)), "it", null, Set.of(ALLY)));
            var result = LocalActionResolver.resolve(new TypedCommand.Wait(60), snapshot, null, (o, s) -> 1);
            assertEquals(List.of("TIME_PASSED", told.getValue()), types(result), told.getKey());
            assertEquals(told.getKey().equals("grove") ? "together" : "", payload(result, 1).path("cause").asString(""));
        }
    }

    /** The answer is public either way; only a yes is a promise, with the place, the beginning and the end. Asking takes no time. */
    @Test
    void theAnswerToAMeetingIsAPromiseOrOnlySaid() {
        var evening = WorldCalendar.STANDARD.parts().get(2);
        var radura = new TopicRules.Wording("Radura", "it");
        var place = new Meetings.Place("grove", Map.of("en", radura, "it", radura),
                new Activities.Hours(WorldCalendar.STANDARD, Set.of("evening"), Set.of()), null);
        var slot = new Meetings.Slot(1, evening, null, 64_800, 79_200);
        var ask = new TypedCommand.ArrangeMeeting(ALLY, "grove", 1, "evening");
        for (boolean yes : new boolean[] {true, false}) {
            var base = owing(1_000);
            var snapshot = new LocalActionResolver.Snapshot(base.player(), base.location(), base.playerRowVersion(), base.attributes(),
                    base.skills(), base.pools(), base.vocabularies(), base.operationId(), base.stacks(), base.stored(),
                    base.worldTimeSeconds(), base.conditions(), base.worn(), base.encounter(), base.learned(), base.wornInstances(),
                    base.recipes(), List.of(), List.of(),
                    new Promises.Ledger(List.of(), "it", new Meetings.Proposal("ally", place, slot, yes), Set.of()));
            var result = LocalActionResolver.resolve(ask, snapshot, null, (o, s) -> 1);
            assertEquals(List.of(yes ? "PROMISE_MADE" : "MEETING_DECLINED"), types(result));
            assertEquals(EventVisibility.PUBLIC, result.events().getFirst().visibility());
            assertEquals("Incontro: Radura, giorno 1, sera, dalle 18:00 alle 22:00.", payload(result, 0).path("statement").asString());
            assertEquals(ALLY.toString(), details(result).path("personActorId").asString());
            assertEquals(0, result.world().elapsedSeconds());
            if (yes) {
                assertEquals("meeting", payload(result, 0).path("basis").asString());
                assertEquals(List.of(64_800L, 79_200L), List.of(payload(result, 0).path("fromWorldTime").asLong(),
                        payload(result, 0).path("dueWorldTime").asLong()));
                var made = assertInstanceOf(KnowledgeChange.Commitment.class, result.knowledge().getFirst());
                assertEquals(List.of(PLAYER, ALLY, "location:grove", 64_800L, 79_200L), List.of(made.debtorId(), made.creditorId(),
                        made.subjectRef(), made.fromWorldTime(), made.dueWorldTime()));
                assertFalse(made.quoted(), "nobody has said these words");
            } else {
                assertEquals(List.of(), result.knowledge());
            }
        }
    }

    /** The two commands end exactly the promise they name, which is not settled a second time. */
    @Test
    void aPromiseIsEndedByCommand() {
        var word = open(PLAYER, ALLY, null, 1_000L, true);
        var owed = open(ALLY, PLAYER, null, null, true);
        var kept = LocalActionResolver.resolve(new TypedCommand.KeepPromise(word.id()), owing(1_000, word, owed), null, (o, s) -> 1);
        assertEquals(List.of("PROMISE_KEPT"), types(kept));
        assertEquals("word", payload(kept, 0).path("basis").asString());
        assertEquals(List.of(new KnowledgeChange.Resolution(word.id(), 3, KnowledgeChange.CommitmentStatus.FULFILLED, 0)),
                kept.knowledge());
        assertEquals(0, kept.world().elapsedSeconds());

        var released = LocalActionResolver.resolve(new TypedCommand.ReleasePromise(owed.id()), owing(1_000, word, owed), null,
                (o, s) -> 1);
        assertEquals(List.of("PROMISE_RELEASED"), types(released));
        assertEquals(List.of(ALLY.toString(), PLAYER.toString()), List.of(payload(released, 0).path("debtorActorId").asString(),
                payload(released, 0).path("creditorActorId").asString()));
        assertEquals(List.of(new KnowledgeChange.Resolution(owed.id(), 3, KnowledgeChange.CommitmentStatus.RELEASED, 0)),
                released.knowledge());
        assertThrows(IllegalStateException.class, () -> LocalActionResolver.resolve(new TypedCommand.KeepPromise(UUID.randomUUID()),
                owing(0, word), null, (o, s) -> 1));
    }

    /** A debt waits until it is paid. When its time is over it is broken, unless nobody could have taken it (P22.12-D2). */
    @Test
    void aDebtRunsOutLikeAPromise() {
        for (var told : Map.of(true, List.of("PROMISE_BROKEN", "late"), false, List.of("PROMISE_RELEASED", "gone")).entrySet()) {
            var debt = new Promises.Open(UUID.randomUUID(), 3, PLAYER, ALLY, "definition:coin", "Consegnare 2 × Moneta.", "it", 1_060L,
                    true, null, new Promises.Debt("coin", 2, told.getKey()));
            assertEquals(TypedCommand.Promise.Kept.DEBT, debt.kept(Map.of()));
            assertEquals(List.of("TIME_PASSED"), types(LocalActionResolver.resolve(new TypedCommand.Wait(60), owing(1_000, debt), null,
                    (o, s) -> 1)));
            var over = LocalActionResolver.resolve(new TypedCommand.Wait(61), owing(1_000, debt), null, (o, s) -> 1);
            assertEquals(told.getValue(), List.of(over.events().getLast().body().eventType(), payload(over, 1).path("cause").asString()));
        }
    }

    /**
     * What becomes of a person the player perceives where the command leaves them is public and becomes something seen. Anywhere else,
     * or when the person is hidden, it is internal and teaches nothing. Places visited count without any quest.
     */
    @Test
    void whatBecomesOfPeopleIsSeenByWhoIsThere() {
        var dies = new Lives.Change("dies", LifeStatus.DEAD, null, new QuestPredicate.Visited("grove"), told("died"));
        for (var place : List.of("grove", "trailhead")) {
            for (boolean open : List.of(true, false)) {
                var person = living(ALLY, LifeStatus.ACTIVE, place, open, Set.of(), dies);
                var result = LocalActionResolver.resolve(new TypedCommand.Move("grove"), among(person), rules(person), (o, s) -> 1);
                boolean seen = open && place.equals("grove");
                assertEquals(List.of("ACTOR_MOVED", "LIFE_CHANGED"), types(result));
                assertEquals(seen ? EventVisibility.PUBLIC : EventVisibility.INTERNAL, result.events().getLast().visibility());
                assertEquals("{\"subjectActorId\":\"" + ALLY + "\",\"before\":\"active\",\"after\":\"dead\","
                        + "\"statement\":\"This is died.\",\"locale\":\"en\"}", result.events().getLast().body().payload());
                assertEquals(List.of(new Lives.Turn(ALLY, 5, "dies", LifeStatus.ACTIVE, LifeStatus.DEAD, null, "ally/died", 1)),
                        result.lives());
                assertEquals(List.of(new QuestChanges.VisitWrite(PLAYER, "trailhead"), new QuestChanges.VisitWrite(PLAYER, "grove")),
                        result.quests().visits());
                if (!seen) {
                    assertEquals(List.of(), result.knowledge());
                    continue;
                }
                var claim = assertInstanceOf(KnowledgeChange.Claim.class, result.knowledge().getFirst());
                assertEquals(new KnowledgeChange.Claim(claim.claimId(), "actor:" + ALLY, KnowledgeChange.Predicate.STATEMENT, null, null,
                        null, "This is died.", "en", KnowledgeChange.Disclosure.HOLDERS, KnowledgeChange.Truth.TRUE, null, 1,
                        "ally/died"), claim);
                var belief = assertInstanceOf(KnowledgeChange.Belief.class, result.knowledge().getLast());
                assertEquals(new KnowledgeChange.Belief(belief.beliefId(), PLAYER, claim.claimId(), KnowledgeChange.Stance.KNOWS,
                        KnowledgeChange.Acquisition.OBSERVED, null, null, null, 1), belief);
            }
        }
    }

    /**
     * One person changes at most once in a command, by the first change in the author's order that is due, has not happened and is one.
     * A captive is held where it is unless the change says where, and somebody who comes back comes home.
     */
    @Test
    void aLifeTakesOneStepAtATime() {
        var always = new QuestPredicate.Flag(true);
        var never = new Lives.Change("never", LifeStatus.DEAD, null, new QuestPredicate.Flag(false), told("never"));
        var taken = new Lives.Change("taken", LifeStatus.CAPTIVE, null, always, told("taken"));
        var moved = new Lives.Change("moved", LifeStatus.CAPTIVE, "cellar", always, told("moved"));
        var gone = new Lives.Change("gone", LifeStatus.AWAY, null, always, told("gone"));
        var back = new Lives.Change("back", LifeStatus.ACTIVE, null, always, told("back"));
        assertEquals(List.of("taken CAPTIVE grove"), steps(living(ALLY, LifeStatus.ACTIVE, "grove", true, Set.of(), never, taken, gone)));
        assertEquals(List.of("moved CAPTIVE cellar"), steps(living(ALLY, LifeStatus.ACTIVE, "grove", true, Set.of(), moved)));
        // Somebody held is not taken again, and what has happened does not happen twice.
        assertEquals(List.of("gone AWAY null"), steps(living(ALLY, LifeStatus.CAPTIVE, "grove", true, Set.of("back"), taken, back, gone)));
        assertEquals(List.of("back ACTIVE home"), steps(living(ALLY, LifeStatus.AWAY, null, true, Set.of("gone"), gone, back)));
        assertEquals(List.of("back ACTIVE cellar"), steps(living(ALLY, LifeStatus.CAPTIVE, "cellar", true, Set.of(), back)));
        assertEquals(List.of(), steps(living(ALLY, LifeStatus.DEAD, null, true, Set.of(), back)));
        assertEquals(List.of(), steps(living(ALLY, LifeStatus.ACTIVE, "grove", true, Set.of(), never, back)));

        // More people than one command changes wait for the next one. Words let lives change too (P22.8), unless no pinned rules can be read.
        var crowd = java.util.stream.IntStream.rangeClosed(0, Lives.MAX_CHANGES)
                .mapToObj(index -> living(new UUID(7, index), LifeStatus.ACTIVE, "grove", true, Set.of(), gone))
                .toArray(Lives.Person[]::new);
        assertEquals(Lives.MAX_CHANGES, steps(crowd).size());
        var hello = new TypedCommand.Speak(ALLY, "Hello.");
        assertEquals(Lives.MAX_CHANGES, LocalActionResolver.resolve(hello, among(crowd), rules(crowd[0]), (o, s) -> 1).lives().size());
        assertEquals(List.of(), LocalActionResolver.resolve(hello, among(crowd), null, (o, s) -> 1).lives());
    }

    /**
     * Words count for what waits for them in the same command: whom they are for, and the promise they make. Conditions about somebody
     * else, about how that promise ends and about company do not hold by it (P22.8).
     */
    @Test
    void whatIsSaidCountsWithTheCommandThatSaysIt() {
        var hello = new TypedCommand.Speak(ALLY, "Hello.");
        var word = new TypedCommand.Speak(ALLY, "You have my word.", null, new TypedCommand.Promise(TypedCommand.Promise.Kept.WORD, null, null));
        assertEquals(List.of("goes AWAY null"), waiting(hello, new SocialFacts.Met("ally")));
        assertEquals(List.of("goes AWAY null"), waiting(hello, new SocialFacts.SpokenWith("ally")));
        assertEquals(List.of("goes AWAY null"), waiting(word, new SocialFacts.Promise("ally", SocialFacts.PromiseState.OPEN)));
        for (var not : List.of(new SocialFacts.SpokenWith("other"), new SocialFacts.Companion("ally"),
                new SocialFacts.Promise("ally", SocialFacts.PromiseState.OPEN), new SocialFacts.Heard("ally/died"))) {
            assertEquals(List.of(), waiting(hello, not), not.toString());
        }
        assertEquals(List.of(), waiting(word, new SocialFacts.Promise("ally", SocialFacts.PromiseState.KEPT)));
        assertEquals(List.of(), waiting(new TypedCommand.Wait(60), new SocialFacts.SpokenWith("ally")));
        // A step of a fight that goes on is not looked at; its settlement is.
        assertFalse(LocalActionResolver.evaluates(new TypedCommand.EndActivation()));
        assertTrue(LocalActionResolver.evaluates(new TypedCommand.SettleEncounter(UUID.randomUUID())));
        assertTrue(LocalActionResolver.evaluates(hello));
    }

    /** What becomes of somebody who leaves as soon as this is so, when the command speaks to the ally. */
    private static List<String> waiting(TypedCommand command, SocialFacts.Fact fact) {
        var person = living(ALLY, LifeStatus.ACTIVE, "grove", true, Set.of(), new Lives.Change("goes", LifeStatus.AWAY, null,
                new QuestPredicate.Social(Set.of(fact)), told("goes")));
        var base = among(person);
        var snapshot = new LocalActionResolver.Snapshot(base.player(), base.location(), base.playerRowVersion(), base.attributes(),
                base.skills(), base.pools(), base.vocabularies(), base.operationId(), base.stacks(), base.stored(),
                base.worldTimeSeconds(), base.conditions(), base.worn(), base.encounter(), base.learned(), base.wornInstances(),
                base.recipes(), base.introductions(), base.lessons(), base.promises(), base.people(), base.bond(),
                new LocalActionResolver.Society(SocialFacts.NONE, command instanceof TypedCommand.Speak ? "ally" : null, null));
        return LocalActionResolver.resolve(command, snapshot, rules(person), (o, s) -> 1).lives().stream()
                .map(turn -> turn.changeId() + " " + turn.after() + " " + turn.location()).toList();
    }

    /** What a waiting player's command does to these people: the change, the status and the place after it. */
    private static List<String> steps(Lives.Person... people) {
        return LocalActionResolver.resolve(new TypedCommand.Wait(60), among(people), rules(people[0]), (o, s) -> 1).lives().stream()
                .map(turn -> turn.changeId() + " " + turn.after() + " " + turn.location()).toList();
    }

    private static Lives.Person living(UUID id, LifeStatus status, String place, boolean open, Set<String> happened,
            Lives.Change... changes) {
        return new Lives.Person(id, 5, status, place, open, "actor:" + id, new Lives.Rules("home", List.of(changes)), happened);
    }

    /** A fact of the ally in the author's words. */
    private static TopicRules.Fact told(String id) {
        var words = new TopicRules.Wording("This is " + id + ".", "en");
        return new TopicRules.Fact("ally", false, id, Map.of("en", words, "it", words));
    }

    /** The standard snapshot among people whose life can still change. */
    private static LocalActionResolver.Snapshot among(Lives.Person... people) {
        var base = snapshot();
        return new LocalActionResolver.Snapshot(base.player(), base.location(), base.playerRowVersion(), base.attributes(),
                base.skills(), base.pools(), base.vocabularies(), base.operationId(), base.stacks(), base.stored(),
                base.worldTimeSeconds(), base.conditions(), base.worn(), base.encounter(), base.learned(), base.wornInstances(),
                base.recipes(), List.of(), List.of(), new Promises.Ledger(List.of(), "en"), List.of(people));
    }

    /** Pinned rules without any quest, in which this person's life can change and the trailhead leads to the grove. */
    private static CommandRuleCatalog rules(Lives.Person person) {
        var base = new CommandRuleCatalog(UUID.randomUUID(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                new org.rpgengine.characters.CharacterRuleCatalog(Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of()),
                new QuestRules(Map.of()), Map.of());
        return new CommandRuleCatalog(base.revisionId(),
                Map.of("trailhead", new CommandRuleCatalog.Location(true, Set.of("grove"))), base.actorDefinitions(), base.resourceVocabularies(),
                base.actorPacks(), base.abilities(), base.items(), base.characters(), base.quests(), base.rests(), base.combat(),
                base.npcs(), base.relationships(), base.clocks(), base.creative(), base.progression(), base.topics(), base.rumors(),
                Map.of("ally", person.rules()));
    }

    private static List<String> types(LocalActionResolver.Resolution result) {
        return result.events().stream().map(event -> event.body().eventType()).toList();
    }

    /** A meeting of the player with the ally at this place, from 1,000 to 2,000. */
    private static Promises.Open meeting(String place, boolean free) {
        return new Promises.Open(UUID.randomUUID(), 3, PLAYER, ALLY, "location:" + place, "Incontro: Radura.", "it", 2_000L, false,
                new Meetings.Arranged(place, 1_000, 2_000, free));
    }

    /** One open promise with the words {@code Parola mia.} */
    private static Promises.Open open(UUID debtor, UUID creditor, String subject, Long due, boolean travelled) {
        return new Promises.Open(UUID.randomUUID(), 3, debtor, creditor, subject, "Parola mia.", "it", due, travelled);
    }

    /** The standard snapshot at a time, in an Italian campaign with these open promises. */
    private static LocalActionResolver.Snapshot owing(long clock, Promises.Open... open) {
        var base = snapshot();
        return new LocalActionResolver.Snapshot(base.player(), base.location(), base.playerRowVersion(), base.attributes(),
                base.skills(), base.pools(), base.vocabularies(), base.operationId(), base.stacks(), base.stored(), clock,
                base.conditions(), base.worn(), base.encounter(), base.learned(), base.wornInstances(), base.recipes(), List.of(),
                List.of(), new Promises.Ledger(List.of(open), "it"));
    }

    /**
     * A rumor is a public event of its own and leaves hearsay, over the claim the world already holds. Hearing the same thing from
     * somebody who knows replaces the hearsay.
     */
    @Test
    void aRumorIsHeardAndKnowingReplacesIt() {
        var talk = new TypedCommand.Speak(ALLY, "Have you heard anything?", "rumors");
        UUID claim = UUID.randomUUID();
        var hearsay = new KnowledgeChange.Supersession(UUID.randomUUID(), 0);
        var heard = LocalActionResolver.resolve(talk, learning(new Lessons.Lesson("trailhead/bridge", claim, "location:trailhead",
                "The bridge will fall.", "en", true, null)), null, (o, s) -> 1);
        assertEquals(List.of("SPEECH_DELIVERED", "RUMOR_HEARD"), heard.events().stream().map(event -> event.body().eventType()).toList());
        assertEquals("{\"actorId\":\"" + PLAYER + "\",\"informantActorId\":\"" + ALLY
                + "\",\"statement\":\"The bridge will fall.\",\"locale\":\"en\"}", heard.events().getLast().body().payload());
        assertEquals(EventVisibility.PUBLIC, heard.events().getLast().visibility());
        var rumor = assertInstanceOf(KnowledgeChange.Belief.class, heard.knowledge().getFirst());
        assertEquals(List.of(new KnowledgeChange.Belief(rumor.beliefId(), PLAYER, claim, KnowledgeChange.Stance.RUMORED,
                KnowledgeChange.Acquisition.TOLD, ALLY, null, null, 1)), heard.knowledge());

        var told = LocalActionResolver.resolve(talk, learning(new Lessons.Lesson("trailhead/bridge", claim, "location:trailhead",
                "The bridge will fall.", "en", false, hearsay)), null, (o, s) -> 1);
        assertEquals("FACT_LEARNED", told.events().getLast().body().eventType());
        var known = assertInstanceOf(KnowledgeChange.Belief.class, told.knowledge().getFirst());
        assertEquals(List.of(new KnowledgeChange.Belief(known.beliefId(), PLAYER, claim, KnowledgeChange.Stance.KNOWS,
                KnowledgeChange.Acquisition.TOLD, ALLY, null, hearsay, 1)), told.knowledge());
        assertThrows(IllegalArgumentException.class, () -> new Lessons.Lesson("trailhead/bridge", null, "location:trailhead", "Text.",
                "en", true, null));
    }

    /**
     * A gift the person refuses changes no hands and is told as an offer; one they have a taste for says how it was taken, and any other
     * nothing (P22.7-B).
     */
    @Test
    void aGiftIsTakenOrDeclined() {
        UUID flute = UUID.randomUUID();
        var stack = new InventoryModel.Stack(flute, PLAYER, "flute", 2, 5, 0);
        var gift = new TypedCommand.TransferItem(flute, ALLY, 1);
        var declined = LocalActionResolver.resolve(gift, offering(stack, RelationshipRules.Taste.REFUSED), null, (o, s) -> 1);
        assertEquals(List.of("GIFT_DECLINED"), types(declined));
        assertEquals("{\"fromActorId\":\"" + PLAYER + "\",\"toActorId\":\"" + ALLY + "\",\"definitionId\":\"flute\",\"quantity\":1}",
                declined.events().getFirst().body().payload());
        assertEquals(List.of(), declined.items().changes());
        assertEquals("DECLINED", details(declined).path("items").get(0).path("kind").asString());

        var loved = LocalActionResolver.resolve(gift, offering(stack, RelationshipRules.Taste.LOVED), null, (o, s) -> 1);
        assertEquals(List.of("ITEM_TRANSFERRED"), types(loved));
        assertEquals("loved", payload(loved, 0).path("reception").asString());
        assertFalse(loved.items().changes().isEmpty());
        assertFalse(payload(LocalActionResolver.resolve(gift, offering(stack, null), null, (o, s) -> 1), 0).has("reception"));
    }

    /**
     * A question about a romance commits the answer with its reason and nothing else, and an ending says what it ended and whether the
     * other person was there (P22.7-D).
     */
    @Test
    void commitsWhatIsAnsweredAndWhatEnds() {
        var ask = new TypedCommand.AskRomance(ALLY, RomanceRules.Step.COURTING);
        String asked = "{\"actorId\":\"" + PLAYER + "\",\"counterpartyActorId\":\"" + ALLY + "\",\"step\":\"courting\",\"answer\":";
        for (var answer : Map.of(RomanceRules.Answer.YES, "\"yes\"}", RomanceRules.Answer.NO, "\"no\"}", RomanceRules.Answer.BOND,
                "\"not-yet\",\"reason\":\"bond\"}").entrySet()) {
            var said = LocalActionResolver.resolve(ask, courting(new Bonds.Romance(RomanceRules.Step.COURTING, answer.getKey(), true)),
                    null, (ordinal, sides) -> 1);
            assertEquals(List.of("ROMANCE_ANSWERED"), types(said));
            assertEquals(asked + answer.getValue(), said.events().getFirst().body().payload());
            assertEquals(ALLY.toString(), details(said).path("personActorId").asString());
        }
        var ended = LocalActionResolver.resolve(new TypedCommand.EndRomance(ALLY),
                courting(new Bonds.Romance(RomanceRules.Step.TOGETHER, null, false)), null, (ordinal, sides) -> 1);
        assertEquals(List.of("ROMANCE_ENDED"), types(ended));
        assertEquals("{\"actorId\":\"" + PLAYER + "\",\"counterpartyActorId\":\"" + ALLY + "\",\"step\":\"together\",\"present\":false}",
                ended.events().getFirst().body().payload());
    }

    /** The standard snapshot, in which this comes of a question or an ending. */
    private static LocalActionResolver.Snapshot courting(Bonds.Romance romance) {
        return turning(List.of(), new Bonds.Turn(null, null, null, null, romance));
    }

    /** The standard snapshot, whose player holds a stack that the other person takes like this. */
    private static LocalActionResolver.Snapshot offering(InventoryModel.Stack stack, RelationshipRules.Taste taste) {
        return turning(List.of(stack), new Bonds.Turn(null, null, null, taste));
    }

    /** The standard snapshot with these stacks and what the command does to a bond. */
    private static LocalActionResolver.Snapshot turning(List<InventoryModel.Stack> stacks, Bonds.Turn turn) {
        var base = snapshot();
        return new LocalActionResolver.Snapshot(base.player(), base.location(), base.playerRowVersion(), base.attributes(),
                base.skills(), base.pools(), base.vocabularies(), base.operationId(), stacks, base.stored(),
                base.worldTimeSeconds(), base.conditions(), base.worn(), base.encounter(), base.learned(), base.wornInstances(),
                base.recipes(), List.of(), List.of(), Promises.Ledger.NONE, List.of(), turn);
    }

    /** The same inputs and draws give byte-identical effects, events and receipt details. */
    @Test
    void isDeterministic() {
        var program = ability("volley", modify("targets", "vigor", op("sub", constant(0),
                new EffectProgram.Dice(3, 4))), modify("self", "focus", new EffectProgram.Dice(1, 8)));
        var first = resolve(program, List.of(ALLY, STRANGER), (ordinal, sides) -> ordinal % sides + 1);
        var second = resolve(program, List.of(ALLY, STRANGER), (ordinal, sides) -> ordinal % sides + 1);
        assertEquals(first, second);
        assertEquals(first.receiptDetails(), second.receiptDetails());
    }

    /** Resolve one ability of pack {@code pack:a} for the fixed player with explicit targets. */
    private static LocalActionResolver.Resolution resolve(CommandRuleCatalog.Ability ability, List<UUID> targets,
            LocalActionResolver.Draws draws) {
        var catalog = new CommandRuleCatalog(UUID.randomUUID(), Map.of(), Map.of(), Map.of(), Map.of(),
                Map.of("subject", ability));
        return LocalActionResolver.resolve(new TypedCommand.UseAbility("subject", targets), snapshot(), catalog, draws);
    }

    /** Catalog with one link from the trailhead to the grove that takes the given minutes. */
    private static CommandRuleCatalog places(int minutes) {
        return new CommandRuleCatalog(UUID.randomUUID(), Map.of("trailhead",
                new CommandRuleCatalog.Location(true, Set.of("grove"), Map.of("grove", minutes), Set.of())),
                Map.of(), Map.of(), Map.of(), Map.of());
    }

    /** Catalog with two rest policies of pack:a: an interruptible camp and a calm short rest. */
    private static CommandRuleCatalog restCatalog() {
        var camp = new org.rpgengine.rules.RestRules.Policy("pack:a", 480, null, 40, Map.of("vigor", 6, "ghost", 2),
                List.of("dazed"));
        var calm = new org.rpgengine.rules.RestRules.Policy("pack:a", 10, null, 0, Map.of("ghost", 1), List.of());
        return new CommandRuleCatalog(UUID.randomUUID(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(),
                new org.rpgengine.characters.CharacterRuleCatalog(Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of()),
                org.rpgengine.quests.QuestRules.NONE, Map.of("camp", camp, "calm", calm));
    }

    /** The standard snapshot with a given world clock and the player's active conditions. */
    private static LocalActionResolver.Snapshot snapshotAt(long clock, Set<String> conditions) {
        var base = snapshot();
        return new LocalActionResolver.Snapshot(base.player(), base.location(), base.playerRowVersion(),
                base.attributes(), base.skills(), base.pools(), base.vocabularies(), base.operationId(), base.stacks(),
                base.stored(), clock, conditions);
    }

    /** The standard snapshot, whose player is about to be told a name. */
    private static LocalActionResolver.Snapshot introducing(KnownNames.Introduction... introductions) {
        var base = snapshot();
        return new LocalActionResolver.Snapshot(base.player(), base.location(), base.playerRowVersion(), base.attributes(),
                base.skills(), base.pools(), base.vocabularies(), base.operationId(), base.stacks(), base.stored(),
                base.worldTimeSeconds(), base.conditions(), base.worn(), base.encounter(), base.learned(), base.wornInstances(),
                base.recipes(), List.of(introductions), List.of(), Promises.Ledger.NONE);
    }

    /** Player at trailhead with vigor 3/8 and focus 5/10; the ally shares pack:a, the stranger uses pack:b. */
    private static LocalActionResolver.Snapshot snapshot() {
        return new LocalActionResolver.Snapshot(PLAYER, "trailhead", 4, Map.of("might", 2L), Map.of("lore", 1L),
                Map.of(PLAYER, Map.of("vigor", new LocalActionResolver.Pool(VIGOR, 7, 0, 3, 8),
                                "focus", new LocalActionResolver.Pool(FOCUS, 1, 0, 5, 10)),
                        ALLY, Map.of("vigor", new LocalActionResolver.Pool(ALLY_VIGOR, 2, 0, 1, 6)),
                        STRANGER, Map.of("vigor", new LocalActionResolver.Pool(STRANGER_VIGOR, 0, 0, 4, 4))),
                Map.of(PLAYER, "pack:a", ALLY, "pack:a", STRANGER, "pack:b"));
    }

    /** Cost-free multiple-target ability of pack:a with the given effects; the ID only labels the case. */
    private static CommandRuleCatalog.Ability ability(String id, EffectProgram.Effect... effects) {
        return new CommandRuleCatalog.Ability("pack:a", List.of(), Set.of(), Map.of(), "multiple", 8, List.of(effects));
    }

    /** Post-timing resource modification. */
    private static EffectProgram.ModifyResource modify(String target, String resource, EffectProgram.Formula amount) {
        return new EffectProgram.ModifyResource("post", target, resource, amount);
    }

    /** Operator node. */
    private static EffectProgram.Operation op(String operator, EffectProgram.Formula... operands) {
        return new EffectProgram.Operation(operator, List.of(operands));
    }

    /** Integer literal. */
    private static EffectProgram.Constant constant(long value) {
        return new EffectProgram.Constant(value);
    }

    /** Parsed receipt details. */
    private static JsonNode details(LocalActionResolver.Resolution resolution) {
        return JSON.readTree(resolution.receiptDetails());
    }

    /** Parsed payload of the event at index. */
    private static JsonNode payload(LocalActionResolver.Resolution resolution, int index) {
        return JSON.readTree(resolution.events().get(index).body().payload());
    }
}
