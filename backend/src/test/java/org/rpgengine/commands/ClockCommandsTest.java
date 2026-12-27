package org.rpgengine.commands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.adventure.AdventureWorkspace;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.characters.ArmoryPack;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.content.PackStaging;
import org.rpgengine.identity.OwnerProfile;
import org.rpgengine.intent.ActionLists;
import org.rpgengine.panels.PlayPanels;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.rules.ClockPack;
import org.rpgengine.rules.RestRules;
import org.rpgengine.rules.WorldClock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Real PostgreSQL acceptance of P10.4 on a campaign created from the sealed clock pack: travel takes the
 * authored duration of its link, waiting is bounded, a rest restores resources, ends conditions and can be
 * interrupted by a recorded draw, a clock-driven quest completes as time passes, the clock never passes its
 * end, and a refused or failed command leaves the clock untouched. With a calendar, a dated event is told once however the time passes
 * (P22.10-B), and an activity takes its time and its price where, when and as often as the pack allows (P22.10-C).
 */
@SpringBootTest
class ClockCommandsTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @Autowired private CommandExecutionService executions;
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private CampaignCreationService creation;
    @Autowired private PlayPanels panels;
    @Autowired private ActionLists lists;
    @Autowired private PackRegistry registry;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private UUID owner;
    private UUID adventure;
    private UUID campaign;
    private UUID player;
    private long revision;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    ClockCommandsTest() { }

    /** Register the clock pack and create a campaign through production code. */
    @BeforeEach
    void prepare() throws Exception {
        begin(ClockPack.files());
    }

    /** Begin a campaign of this pack in an empty database. */
    private void begin(Map<String, byte[]> files) throws Exception {
        clear();
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            var profile = OwnerProfile.create("Owner", Instant.now());
            entities.persist(profile);
            owner = profile.getId();
            var workspace = AdventureWorkspace.create(owner, "Clock", "clock", SupportedLocale.EN, Instant.now());
            entities.persist(workspace);
            adventure = workspace.getId();
        });
        UUID content = registry.register(adventure, new PackStaging(PackStaging.Limits.standard())
                .archive(new ByteArrayInputStream(ArmoryPack.zip(files)))).revisionId();
        var created = creation.create(owner, adventure, new CampaignCreationService.Request(UUID.randomUUID(), content,
                "Campaign", SupportedLocale.EN, new CharacterChoices("Player", "surveyor", Map.of(), Map.of(), null, null)));
        campaign = created.campaignId();
        player = created.actorId();
        revision = 0;
    }

    /** Remove disposable rows, preserving production constraints. */
    @AfterEach
    void clear() {
        jdbc.execute("alter table campaign enable trigger campaign_world_time_step");
        jdbc.execute("truncate campaign_story_memory, campaign_romance, book_page_mark, encounter_participant, encounter, quest_objective, quest_state, location_visit, item_creation, equipment_assignment, actor_condition, ai_session_record, memory_invalidation, memory_summary, memory_summary_job, actor_episode, actor_life_change, relationship_change, faction_clock_change, learned_recipe, canon_correction, actor_commitment, actor_sighting, knowledge_belief, knowledge_claim, inference_task, narration_publication, presentation_event, presentation_job, campaign_stream_message, campaign_stream_head, campaign_known_fact, campaign_known_quest, campaign_creation, character_state, item_instance, "
                + "learned_ability, plan_activation, plan_disposition, plan_admission, plan_dependency, quest_plan_artifact, ai_job_attempt, "
                + "ai_job, planning_snapshot, query_epoch, campaign_mutation_lease, operation_random_draw, "
                + "campaign_random_seed, canonical_outbox, campaign_checkpoint, reward_settlement, campaign_event, "
                + "operation_journal, actor_resource, actor, presentation_campaign_settings, campaign, "
                + "content_revision_report, content_revision_file, content_revision, adventure_workspace, "
                + "identity_owner_profile");
    }

    /** A move adds exactly the authored duration of the link it follows, and the event records the clock it reached. */
    @Test
    void travelTakesTheAuthoredDurationOfItsLink() {
        assertEquals(0, clock());
        var out = execute(new TypedCommand.Move("grove"));
        assertEquals(2_700L, out.receipt().get("elapsedSeconds"));
        assertEquals(2_700, clock());
        var back = execute(new TypedCommand.Move("trailhead"));
        assertEquals(1_800L, back.receipt().get("elapsedSeconds"));
        assertEquals(4_500, clock());
        assertEquals(List.of(2_700L, 4_500L), jdbc.queryForList("select world_time_seconds from campaign_event "
                + "where campaign_id = ? and event_type = 'ACTOR_MOVED' order by sequence", Long.class, campaign));
        assertEquals(2_700, JSON.readTree((String) events().getFirst().get("payload")).get("seconds").asInt());
        // The longest legal link is a whole day and still fits one operation.
        execute(new TypedCommand.Move("far-pass"));
        assertEquals(4_500 + WorldClock.DAY, clock());
        assertEquals(3L, state("game_turn"));
    }

    /** A wait is legal up to four hours; a longer one is refused and a refusal changes nothing. */
    @Test
    void waitingIsBounded() {
        rejects(OperationAdmissionFailure.Kind.TIME_ILLEGAL, new TypedCommand.Wait(WorldClock.MAX_WAIT_SECONDS + 1));
        assertEquals(0, clock());
        var waited = execute(new TypedCommand.Wait(WorldClock.MAX_WAIT_SECONDS));
        assertEquals(14_400L, waited.receipt().get("elapsedSeconds"));
        assertEquals(14_400, clock());
        // Waiting changes no other world fact: no event but the wait itself.
        assertEquals(List.of("TIME_PASSED"), eventTypes());
    }

    /** The clock never passes its end: a step that would is refused before anything is written. */
    @Test
    void theClockStopsAtItsEnd() {
        setClock(WorldClock.END_SECONDS - 600);
        rejects(OperationAdmissionFailure.Kind.TIME_ILLEGAL, new TypedCommand.Wait(601));
        rejects(OperationAdmissionFailure.Kind.TIME_ILLEGAL, new TypedCommand.Move("grove"));
        rejects(OperationAdmissionFailure.Kind.TIME_ILLEGAL, new TypedCommand.Rest("night"));
        execute(new TypedCommand.Wait(600));
        assertEquals(WorldClock.END_SECONDS, clock());
        rejects(OperationAdmissionFailure.Kind.TIME_ILLEGAL, new TypedCommand.Wait(1));
        // A command that takes no time still works at the end of the clock.
        execute(new TypedCommand.AcceptQuest("vigil"));
        assertEquals(WorldClock.END_SECONDS, clock());
    }

    /**
     * The listed rests are the ones this place and the clock allow, with their length, risk and gain; a listed quest offers the
     * one step that fits its status, and a completed one offers none.
     */
    @Test
    void theListingFollowsPlaceClockAndQuestStatus() {
        var breath = new ExplorationOptions.Rest("catch-breath", 600, 0, List.of(new ExplorationOptions.Cost("vigor", 2)));
        var night = new ExplorationOptions.Rest("night", 28_800, 0, List.of(new ExplorationOptions.Cost("vigor", 8)));
        var remedy = new ExplorationOptions.Rest("remedy", 3_600, 0, List.of());
        var uneasy = new ExplorationOptions.Rest("uneasy", 28_800, 99, List.of(new ExplorationOptions.Cost("vigor", 8)));
        assertEquals(List.of(breath, night, remedy, uneasy), options().rests());
        assertEquals(List.of(new ExplorationOptions.Quest("vigil", ExplorationOptions.QuestStep.ACCEPT)), options().quests());
        execute(new TypedCommand.AcceptQuest("vigil"));
        assertEquals(List.of(new ExplorationOptions.Quest("vigil", ExplorationOptions.QuestStep.SUSPEND)), options().quests());
        execute(new TypedCommand.SuspendQuest("vigil"));
        assertEquals(List.of(new ExplorationOptions.Quest("vigil", ExplorationOptions.QuestStep.RESUME)), options().quests());
        execute(new TypedCommand.ResumeQuest("vigil"));

        execute(new TypedCommand.Move("camp"));
        assertEquals(List.of(breath, remedy, uneasy), options().rests(), "the camp is no shelter for the night");
        execute(new TypedCommand.Move("trailhead"));
        execute(new TypedCommand.Rest("night"));
        assertEquals("completed", questStatus("vigil"));
        assertEquals(List.of(), options().quests());

        setClock(WorldClock.END_SECONDS - 600);
        assertEquals(List.of(breath), options().rests());
        assertEquals(600, options().maxWaitSeconds());
    }

    /** Rests of several rules and packs can outnumber what a page shows: the listing keeps the first ones by ID. */
    @Test
    void theListingHoldsABoundedNumberOfRests() {
        var pinned = catalogs.pinned(owner, adventure, campaign).catalog();
        var rests = new TreeMap<String, RestRules.Policy>();
        for (int index = 0; index < ExplorationOptions.MAX_RESTS + 6; index++) {
            rests.put("breath-%03d".formatted(index), pinned.rests().get("catch-breath"));
        }
        var crowded = new CommandRuleCatalog(pinned.revisionId(), pinned.locations(), pinned.actorDefinitions(),
                pinned.resourceVocabularies(), pinned.actorPacks(), pinned.abilities(), pinned.items(), pinned.characters(),
                pinned.quests(), rests, pinned.combat(), pinned.npcs(), pinned.relationships(), pinned.clocks(),
                pinned.creative(), pinned.progression());
        assertEquals(rests.keySet().stream().limit(ExplorationOptions.MAX_RESTS).toList(),
                options(new CommandRuleCatalogs.Content(crowded)).rests().stream().map(ExplorationOptions.Rest::restId).toList());
    }

    /** What the player could do now, read as a listing reads it. */
    private ExplorationOptions.Options options() {
        return options(catalogs.pinned(owner, adventure, campaign));
    }

    private ExplorationOptions.Options options(CommandRuleCatalogs.Content content) {
        var snapshot = new TransactionTemplate(manager);
        snapshot.setReadOnly(true);
        return snapshot.execute(status -> ExplorationOptions.read(jdbc, campaign, content)).options();
    }

    /** The database refuses time that moves without its revision, by more than a day, backwards or past the end. */
    @Test
    void theDatabaseGuardsTheClockAgainstAnyWriter() {
        execute(new TypedCommand.Wait(60));
        long base = clock();
        long revisionNow = state("state_revision");
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "update campaign set world_time_seconds = world_time_seconds + 5, row_version = row_version + 1 where id = ?",
                campaign));
        assertThrows(DataAccessException.class, () -> jdbc.update("update campaign set world_time_seconds = ?, "
                + "state_revision = state_revision + 1, row_version = row_version + 1 where id = ?",
                base + WorldClock.DAY + 1, campaign));
        assertThrows(DataAccessException.class, () -> jdbc.update("update campaign set world_time_seconds = ?, "
                + "state_revision = state_revision + 1, row_version = row_version + 1 where id = ?",
                WorldClock.END_SECONDS + 1, campaign));
        assertEquals(base, clock());
        assertEquals(revisionNow, state("state_revision"));
        // One revision may add up to a day, and an update that leaves time alone is unaffected.
        assertEquals(1, jdbc.update("update campaign set world_time_seconds = ?, state_revision = state_revision + 1, "
                + "row_version = row_version + 1 where id = ?", base + WorldClock.DAY, campaign));
        assertThrows(DataAccessException.class, () -> jdbc.update("update campaign set world_time_seconds = 1, "
                + "state_revision = state_revision + 1, row_version = row_version + 1 where id = ?", campaign));
        assertThrows(DataAccessException.class, () -> jdbc.update("update campaign_event set world_time_seconds = ? "
                + "where campaign_id = ?", WorldClock.END_SECONDS + 1, campaign));
    }

    /**
     * An uninterrupted rest at a shelter restores to the pool maximum, ends the listed conditions and only those,
     * takes its full duration and reports all of it in the receipt.
     */
    @Test
    void aRestRestoresResourcesAndEndsConditions() {
        setVigor(2);
        condition("dazed");
        condition("rattled");
        condition("steadfast");
        var rested = execute(new TypedCommand.Rest("night"));
        assertEquals(OperationStatus.COMMITTED, rested.operation().status());
        assertEquals(28_800L, rested.receipt().get("elapsedSeconds"));
        assertEquals(28_800, clock());
        assertEquals(8, vigor());
        assertEquals(List.of("steadfast"), jdbc.queryForList("select condition_id from actor_condition where actor_id = ?",
                String.class, player));
        assertEquals(List.of("REST_COMPLETED", "RESOURCE_RECOVERED", "CONDITION_REMOVED", "CONDITION_REMOVED"), eventTypes());
        assertEquals(Map.of("restId", "night", "interrupted", false, "seconds", 28_800L,
                "conditionsEnded", List.of("dazed", "rattled")), rested.receipt().get("rest"));
        assertEquals(List.of(Map.of("resourceKey", "vigor", "before", 2L, "after", 8L)), rested.receipt().get("resources"));
        assertEquals(List.of(), rested.receipt().get("randomDraws"), "a policy that cannot be interrupted draws nothing");
        // A second rest has nothing to restore or remove, yet still takes its time: it is an action.
        var again = execute(new TypedCommand.Rest("night"));
        assertEquals(List.of("REST_COMPLETED"), eventTypes().subList(4, 5));
        assertEquals(57_600, clock());
        assertEquals(List.of(), again.receipt().get("resources"));
    }

    /** A short rest restores only what the pool can still take. */
    @Test
    void restorationStopsAtThePoolMaximum() {
        setVigor(7);
        var rested = execute(new TypedCommand.Rest("catch-breath"));
        assertEquals(8, vigor());
        assertEquals(600L, rested.receipt().get("elapsedSeconds"));
        assertEquals(List.of(Map.of("resourceKey", "vigor", "before", 7L, "after", 8L)), rested.receipt().get("resources"));
    }

    /** The one interruption draw decides the outcome: half the time, half the restoration and no condition removed. */
    @Test
    void anInterruptedRestFollowsItsRecordedDraw() {
        setVigor(0);
        condition("dazed");
        var rested = execute(new TypedCommand.Rest("uneasy"));
        @SuppressWarnings("unchecked")
        var draws = (List<Map<String, Object>>) rested.receipt().get("randomDraws");
        assertEquals(1, draws.size());
        assertEquals(100, draws.getFirst().get("sides"));
        int draw = (Integer) draws.getFirst().get("value");
        boolean interrupted = draw <= 99;
        @SuppressWarnings("unchecked")
        var rest = (Map<String, Object>) rested.receipt().get("rest");
        assertEquals(interrupted, rest.get("interrupted"));
        if (interrupted) {
            assertEquals(14_400L, rested.receipt().get("elapsedSeconds"));
            assertEquals(4, vigor());
            assertEquals(1, count("actor_condition"));
            assertEquals(List.of("REST_INTERRUPTED", "RESOURCE_RECOVERED"), eventTypes());
        } else {
            assertEquals(28_800L, rested.receipt().get("elapsedSeconds"));
            assertEquals(8, vigor());
            assertEquals(0, count("actor_condition"));
        }
        // The same request replays the same receipt and never draws or restores twice.
        var before = clock();
        var replay = executions.execute(owner, adventure, campaign, lastEnvelope);
        assertTrue(replay.replayed());
        assertEquals(rested.receipt(), replay.receipt());
        assertEquals(before, clock());
    }

    /** Rest refusals share a category per cause and write nothing. */
    @Test
    void restRefusalsWriteNothing() {
        rejects(OperationAdmissionFailure.Kind.REST_UNAVAILABLE, new TypedCommand.Rest("missing"));
        execute(new TypedCommand.Move("camp"));
        // The wild camp carries no shelter tag, so the night's rest cannot be taken there.
        rejects(OperationAdmissionFailure.Kind.REST_UNAVAILABLE, new TypedCommand.Rest("night"));
        execute(new TypedCommand.Rest("catch-breath"));
        assertEquals(7_200 + 600, clock());
    }

    /**
     * A dated event is told once: by the command whose time reaches it, however long it takes, before the quest that waited for the same
     * hours, and never again. What is never told only opens its quest, and the database refuses a second telling (P22.10-B).
     */
    @Test
    void aDatedEventHappensOnceAcrossALongWait() throws Exception {
        begin(ClockPack.dated());
        assertEquals(18 * WorldClock.HOUR, clock());
        assertEquals(List.of("bell"), coming());
        execute(new TypedCommand.Wait(3_600));
        assertEquals(List.of("TIME_PASSED"), eventTypes());
        assertEquals(List.of("bell"), coming());

        // Four hours pass over the bell and end at the tide.
        execute(new TypedCommand.Wait(WorldClock.MAX_WAIT_SECONDS));
        assertEquals(List.of("TIME_PASSED", "DATED_EVENT", "QUEST_AVAILABLE"), eventTypes().subList(1, eventTypes().size()));
        var bell = JSON.readTree((String) events().get(2).get("payload"));
        assertEquals(List.of("bell", "The Old Bell", "The old bell rings once.", "grove", "72000"), List.of(bell.get("eventId").asString(),
                bell.get("name").asString(), bell.get("statement").asString(), bell.get("placeId").asString(), bell.get("at").toString()));
        assertEquals("available", questStatus("walk"));
        assertEquals(List.of(), coming(), "nobody announces the comet");

        execute(new TypedCommand.Rest("night"));
        assertEquals(List.of("bell", "comet"), told());
        for (int wait = 0; wait < 6; wait++) {
            execute(new TypedCommand.Wait(WorldClock.MAX_WAIT_SECONDS));
        }
        execute(new TypedCommand.Move("far-pass"));
        assertEquals(List.of("bell", "comet"), told());

        var twice = assertThrows(DataAccessException.class, () -> jdbc.update("insert into campaign_event select "
                + "(jsonb_populate_record(e, jsonb_build_object('id', gen_random_uuid(), 'sequence', e.sequence + 1000))).* from "
                + "campaign_event e where e.campaign_id = ? and e.event_type = 'DATED_EVENT' order by e.sequence limit 1", campaign));
        assertTrue(String.valueOf(twice.getMessage()).contains("campaign_event_dated_uk"), twice.getMessage());
    }

    /**
     * An activity takes its authored time, its cost and gives what comes of it in one commit; the quests that count it see it at once, and
     * a dated event inside its time is told. It is offered only where it can be done, and closes at its limit.
     */
    @Test
    void anActivityTakesItsTimeAndCounts() throws Exception {
        begin(ClockPack.busy());
        assertEquals(List.of(sweep(2, null)), options().activities());
        rejects(OperationAdmissionFailure.Kind.ACTIVITY_UNAVAILABLE, new TypedCommand.DoActivity("read-stars"));
        rejects(OperationAdmissionFailure.Kind.ACTIVITY_UNAVAILABLE, new TypedCommand.DoActivity("whistle"));
        rejects(OperationAdmissionFailure.Kind.ACTIVITY_UNAVAILABLE, new TypedCommand.DoActivity("nothing"));

        var swept = execute(new TypedCommand.DoActivity("sweep"));
        assertEquals(3_600L, swept.receipt().get("elapsedSeconds"));
        assertEquals(19 * WorldClock.HOUR, clock());
        assertEquals(6, vigor());
        assertEquals(3, coins());
        assertEquals(List.of("ACTIVITY_DONE", "RESOURCE_SPENT", "ITEM_CREATED", "QUEST_AVAILABLE"), eventTypes());
        var told = JSON.readTree((String) events().getFirst().get("payload"));
        assertEquals(List.of(player.toString(), "sweep", "Sweep the Yard", "en", "You sweep the yard by lantern light.", "3600", "1"),
                List.of(told.get("actorId").asString(), told.get("activityId").asString(), told.get("name").asString(),
                        told.get("locale").asString(), told.get("statement").asString(), told.get("seconds").toString(),
                        told.get("day").toString()));
        assertEquals("en", told.get("statementLocale").asString());
        assertEquals(List.of(sweep(1, null)), options().activities());

        execute(new TypedCommand.AcceptQuest("yard"));
        execute(new TypedCommand.DoActivity("sweep"));
        assertEquals("completed", questStatus("yard"), "the second time counts in its own commit");
        assertEquals(List.of("bell"), told(), "the bell rings as the second hour ends");
        var whistle = new ExplorationOptions.Activity("whistle", new ExplorationOptions.Words("Whistle a Tune", "en"), null, 600, List.of(),
                List.of(), List.of(), List.of(), null, null, null, null);
        assertEquals(List.of(sweep(0, OperationAdmissionFailure.Kind.ACTIVITY_CLOSED), whistle), options().activities());
        rejects(OperationAdmissionFailure.Kind.ACTIVITY_CLOSED, new TypedCommand.DoActivity("sweep"));

        // At the camp the stars take five of the six coins, once in the whole campaign.
        execute(new TypedCommand.Move("camp"));
        assertEquals(List.of(stars(1, null), whistle), options().activities());
        execute(new TypedCommand.DoActivity("read-stars"));
        assertEquals(List.of("ACTIVITY_DONE", "ITEM_SPENT"), eventTypes().subList(eventTypes().size() - 2, eventTypes().size()));
        assertEquals(1, coins());
        assertEquals(List.of(stars(0, OperationAdmissionFailure.Kind.ACTIVITY_CLOSED), whistle), options().activities());
        rejects(OperationAdmissionFailure.Kind.ACTIVITY_CLOSED, new TypedCommand.DoActivity("read-stars"));

        // After midnight the yard could be swept twice again, but not before the evening.
        execute(new TypedCommand.Move("trailhead"));
        assertEquals(List.of(sweep(2, OperationAdmissionFailure.Kind.ACTIVITY_CLOSED), whistle), options().activities());
        rejects(OperationAdmissionFailure.Kind.ACTIVITY_CLOSED, new TypedCommand.DoActivity("sweep"));
    }

    /** What an activity takes must be there: it is listed with that reason, and a refusal changes nothing. */
    @Test
    void anActivityNeedsWhatItTakes() throws Exception {
        begin(ClockPack.busy());
        setVigor(1);
        assertEquals(List.of(sweep(2, OperationAdmissionFailure.Kind.RESOURCE_INSUFFICIENT)), options().activities());
        rejects(OperationAdmissionFailure.Kind.RESOURCE_INSUFFICIENT, new TypedCommand.DoActivity("sweep"));
        execute(new TypedCommand.Move("camp"));
        assertEquals(List.of(stars(1, OperationAdmissionFailure.Kind.RESOURCE_INSUFFICIENT)), options().activities());
        rejects(OperationAdmissionFailure.Kind.RESOURCE_INSUFFICIENT, new TypedCommand.DoActivity("read-stars"));
        assertEquals(JSON.readTree("[{\"activityId\":\"read-stars\","
                + "\"name\":{\"text\":\"Read the Stars\",\"locale\":\"en\",\"fallback\":false},"
                + "\"description\":null,\"seconds\":1800,\"costs\":[],\"items\":[{\"definitionId\":\"coin\",\"name\":{\"text\":\"Coin\","
                + "\"locale\":\"en\",\"fallback\":false},\"quantity\":5}],\"partsOfDay\":[],\"weekdays\":[],\"limit\":{\"times\":1,"
                + "\"every\":\"campaign\",\"left\":1},\"attempt\":null,\"finds\":null,"
                + "\"blocked\":\"COMMAND_RESOURCE_INSUFFICIENT\"}]"), JSON.readTree(
                JSON.writeValueAsString(lists.read(owner, adventure, campaign, "disabled").activities())), "the page reads exactly this");
    }

    /**
     * An attempt shows its chance before it is made. One that is certain is not rolled and counts as a success at once, for the quests of
     * the same commit and for a later reading of the history; one that no dice could bring off is listed and refused.
     */
    @Test
    void anAttemptShowsItsChanceFirst() throws Exception {
        begin(ClockPack.daring());
        assertEquals(List.of("climb", "lift", "step", "sweep"), options().activities().stream().map(ExplorationOptions.Activity::activityId)
                .toList());
        assertEquals(new ExplorationOptions.Attempt("might", 2, "bladework", 2, List.of(), "demanding", 12, 4, 79), attempt("climb"));
        assertEquals(new ExplorationOptions.Attempt("might", 2, null, 0, List.of(), "exceptional", 24, 2, 0), attempt("lift"));
        assertEquals(new ExplorationOptions.Attempt("might", 2, "bladework", 2, List.of(new ExplorationOptions.Circumstance(
                new ExplorationOptions.Words("It is a low step", "en"), 2)), "routine", 8, 6, 100), attempt("step"));
        assertEquals(List.of(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET), options().activities().stream()
                .map(ExplorationOptions.Activity::blocked).filter(java.util.Objects::nonNull).toList());
        rejects(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET, new TypedCommand.DoActivity("lift"));
        var row = JSON.readTree(JSON.writeValueAsString(lists.read(owner, adventure, campaign, "disabled").activities())).get(2);
        assertEquals(JSON.readTree("{\"attributeKey\":\"might\",\"attribute\":2,\"skillId\":\"bladework\","
                + "\"skill\":{\"text\":\"Bladework\",\"locale\":\"en\",\"fallback\":false},\"rank\":2,\"circumstances\":[{"
                + "\"why\":{\"text\":\"It is a low step\",\"locale\":\"en\",\"fallback\":false},\"amount\":2}],"
                + "\"difficulty\":\"routine\",\"score\":8,\"bonus\":6,\"percent\":100}"), row.get("attempt"),
                "the page reads exactly this");

        var up = execute(new TypedCommand.DoActivity("step"));
        assertEquals(Map.of("success", true, "dice", List.of(), "bonus", 6, "score", 8), up.receipt().get("attempt"));
        assertEquals(List.of(), up.receipt().get("randomDraws"));
        assertEquals(List.of("ACTIVITY_DONE", "QUEST_AVAILABLE"), eventTypes());
        var told = JSON.readTree((String) events().getFirst().get("payload"));
        assertEquals("You are up.", told.get("result").asString());
        assertTrue(told.get("attempt").get("success").asBoolean());
        execute(new TypedCommand.AcceptQuest("steps"));
        assertEquals("completed", questStatus("steps"), "the success is read from the history");
    }

    /**
     * The recorded dice decide an attempt by the figures that were shown. Time and costs are gone either way; what comes of it needs the
     * success, and a failure has its own consequence. What helps and hinders follows what happened and the hour.
     */
    @Test
    void theDiceDecideAnAttempt() throws Exception {
        begin(ClockPack.daring());
        var climbed = execute(new TypedCommand.DoActivity("climb"));
        var shown = (Map<?, ?>) climbed.receipt().get("attempt");
        var draws = (List<?>) climbed.receipt().get("randomDraws");
        var dice = draws.stream().map(draw -> (Integer) ((Map<?, ?>) draw).get("value")).toList();
        assertEquals(List.of(10, 10), draws.stream().map(draw -> ((Map<?, ?>) draw).get("sides")).toList());
        assertEquals(dice, shown.get("dice"));
        assertEquals(List.of(4, 12), List.of(shown.get("bonus"), shown.get("score")));
        boolean success = dice.getFirst() + dice.getLast() + 4 >= 12;
        assertEquals(success, shown.get("success"));
        assertEquals(1_800L, climbed.receipt().get("elapsedSeconds"));
        assertEquals(success ? 7 : 6, vigor());
        assertEquals(success ? 2 : 0, coins());
        assertEquals(List.of("ACTIVITY_DONE", "RESOURCE_SPENT", success ? "ITEM_CREATED" : "EFFECT_RESOLVED"), eventTypes());
        assertEquals(success ? "You stand on the roof." : "You slide back into the yard.",
                JSON.readTree((String) events().getFirst().get("payload")).get("result").asString());

        execute(new TypedCommand.DoActivity("sweep"));
        var swept = new ExplorationOptions.Circumstance(new ExplorationOptions.Words("The yard is swept", "en"), 1);
        assertEquals(new ExplorationOptions.Attempt("might", 2, "bladework", 2, List.of(swept), "demanding", 12, 5, 85), attempt("climb"));
        execute(new TypedCommand.Wait(WorldClock.MAX_WAIT_SECONDS));
        var dark = new ExplorationOptions.Circumstance(new ExplorationOptions.Words("It is dark", "en"), -2);
        assertEquals(new ExplorationOptions.Attempt("might", 2, "bladework", 2, List.of(swept, dark), "demanding", 12, 3, 72),
                attempt("climb"));
    }

    /** What an activity listed now would be rolled with. */
    private ExplorationOptions.Attempt attempt(String id) {
        return options().activities().stream().filter(activity -> activity.activityId().equals(id)).findFirst().orElseThrow().attempt();
    }

    /** The listed yard, with the times left today. */
    private static ExplorationOptions.Activity sweep(int left, OperationAdmissionFailure.Kind blocked) {
        return new ExplorationOptions.Activity("sweep", new ExplorationOptions.Words("Sweep the Yard", "en"),
                new ExplorationOptions.Words("You sweep the yard by lantern light.", "en"), 3_600,
                List.of(new ExplorationOptions.Cost("vigor", 2)), List.of(), List.of(new ExplorationOptions.Words("evening", "en")),
                List.of(),
                new ExplorationOptions.Limit(2, "day", left), null, null, blocked);
    }

    /** The listed stars, with the times left at all. */
    private static ExplorationOptions.Activity stars(int left, OperationAdmissionFailure.Kind blocked) {
        return new ExplorationOptions.Activity("read-stars", new ExplorationOptions.Words("Read the Stars", "en"), null, 1_800, List.of(),
                List.of(new ExplorationOptions.Units("coin", 5)), List.of(), List.of(), new ExplorationOptions.Limit(1, "campaign", left),
                null, null, blocked);
    }

    private long coins() {
        return jdbc.queryForObject("select coalesce(sum(quantity), 0) from item_instance where actor_id = ? and definition_id = 'coin'",
                Long.class, player);
    }

    /** The dated events the player has been told, in the order it happened. */
    private List<String> told() {
        return jdbc.queryForList("select payload ->> 'eventId' from campaign_event where campaign_id = ? and event_type = 'DATED_EVENT' "
                + "order by sequence", String.class, campaign);
    }

    /** The dated events the panels announce. */
    private List<String> coming() {
        var coming = panels.read(owner, adventure, campaign, null, 1).coming();
        return coming == null ? List.of() : coming.events().stream().map(PlayPanels.Ahead::eventId).toList();
    }

    /** A clock threshold in a quest predicate becomes true as committed time passes, and a query cannot cause it. */
    @Test
    void aClockQuestCompletesAsTimePasses() {
        execute(new TypedCommand.AcceptQuest("vigil"));
        execute(new TypedCommand.Wait(WorldClock.MAX_WAIT_SECONDS));
        assertEquals("active", questStatus("vigil"));
        assertEquals(0, count("reward_settlement"));
        // Seven hours have passed; one more hour crosses the threshold in the command that takes it.
        execute(new TypedCommand.Wait(WorldClock.MAX_WAIT_SECONDS));
        assertEquals("completed", questStatus("vigil"));
        assertEquals(1, count("reward_settlement"));
        assertEquals(28_800, clock());
        execute(new TypedCommand.Wait(60));
        assertEquals(1, count("reward_settlement"));
    }

    /** A rest can finish a clock quest in the same commit that moves the clock, paying its reward once. */
    @Test
    void aRestCanCompleteAClockQuestInOneCommit() {
        execute(new TypedCommand.AcceptQuest("vigil"));
        var rested = execute(new TypedCommand.Rest("night"));
        assertEquals("completed", questStatus("vigil"));
        assertEquals(List.of("REST_COMPLETED", "QUEST_OBJECTIVE_SATISFIED", "QUEST_COMPLETED", "ITEM_CREATED"),
                eventTypes().subList(1, 5).stream().filter(type -> !type.equals("RESOURCE_RECOVERED")).toList());
        assertEquals(3, jdbc.queryForObject("select coalesce(sum(quantity), 0) from item_instance where actor_id = ? "
                + "and definition_id = 'coin'", Integer.class, player));
        assertNotEquals(0, rested.receipt().get("quests").toString().length());
    }

    /** A failure after the clock changed in memory leaves the committed clock and the events untouched. */
    @Test
    void aFailedCommitDoesNotMoveTheClock() {
        jdbc.execute("create or replace function test_fail_job() returns trigger language plpgsql as $$ begin "
                + "raise exception 'injected failure'; end $$");
        jdbc.execute("create trigger test_fail_job before insert on presentation_job for each row "
                + "execute function test_fail_job()");
        try {
            var before = clock();
            var failed = executions.execute(owner, adventure, campaign, envelope(new TypedCommand.Wait(600)));
            assertNotEquals(OperationStatus.COMMITTED, failed.operation().status());
            assertEquals(before, clock());
            assertEquals(0, count("campaign_event"));
            assertEquals(0L, state("state_revision"));
        } finally {
            jdbc.execute("drop trigger if exists test_fail_job on presentation_job");
            jdbc.execute("drop function if exists test_fail_job()");
        }
    }

    /** A forged plan cannot end a condition of an actor the rest does not involve, and nothing is written. */
    @Test
    void attributionRefusesConditionRemovalOfAnUninvolvedActor() {
        UUID bystander = UUID.randomUUID();
        var world = new ResolvedCommit.WorldChange(true, 600, org.rpgengine.campaign.CampaignMode.EXPLORATION, null);
        var context = new ResolvedCommit.Context(adventure, campaign, UUID.randomUUID(), UUID.randomUUID(), "a".repeat(64),
                0, 2, new MutationLeaseService.Token(UUID.randomUUID(), 1));
        var event = new ResolvedCommit.Event(player, null, org.rpgengine.campaign.EventVisibility.PUBLIC,
                new org.rpgengine.campaign.CampaignEvent.Body("REST_COMPLETED", 1, 1, "{}"));
        java.util.function.Function<UUID, ResolvedCommit> plan = actor -> new ResolvedCommit(context, world, List.of(),
                List.of(event), List.of(), "{}", false, ResolvedCommit.Preparation.NONE, null, List.of(), List.of(),
                org.rpgengine.inventory.ItemPlan.NONE, org.rpgengine.quests.QuestChanges.NONE,
                List.of(new ResolvedCommit.ConditionRemoval(actor, "dazed")));
        var before = world();
        CommandRules.requireAttributed(jdbc, campaign, java.util.Set.of(player), plan.apply(player));
        assertThrows(IllegalStateException.class, () -> CommandRules.requireAttributed(jdbc, campaign,
                java.util.Set.of(player), plan.apply(bystander)));
        assertEquals(before, world());
    }

    // --- helpers -------------------------------------------------------------------------------------------

    private OperationAdmissionService.Command lastEnvelope;

    private CommandExecutionService.Execution execute(TypedCommand command) {
        lastEnvelope = envelope(command);
        var execution = executions.execute(owner, adventure, campaign, lastEnvelope);
        assertEquals(OperationStatus.COMMITTED, execution.operation().status(), command.toString());
        revision = execution.operation().committedRevision();
        return execution;
    }

    private OperationAdmissionService.Command envelope(TypedCommand command) {
        return new OperationAdmissionService.Command(UUID.randomUUID().toString(), revision, command.type(),
                command.payload());
    }

    /** Submit a command that must be refused at admission with the given category and change nothing. */
    private void rejects(OperationAdmissionFailure.Kind kind, TypedCommand command) {
        var before = world();
        var failure = assertThrows(OperationAdmissionFailure.class, () -> executions.execute(owner, adventure, campaign,
                envelope(command)), command.toString());
        assertEquals(kind, failure.kind(), command.toString());
        assertEquals(before, world(), "a refusal writes nothing: " + command);
    }

    /** Put the committed clock somewhere else without a revision change: the guard trigger is lifted for this write only. */
    private void setClock(long seconds) {
        jdbc.execute("alter table campaign disable trigger campaign_world_time_step");
        jdbc.update("update campaign set world_time_seconds = ?, row_version = row_version + 1 where id = ?", seconds, campaign);
        jdbc.execute("alter table campaign enable trigger campaign_world_time_step");
    }

    private void setVigor(long value) {
        jdbc.update("update actor_resource set current_value = ?, row_version = row_version + 1 where actor_id = ? "
                + "and resource_key = 'vigor'", value, player);
    }

    private long vigor() {
        return jdbc.queryForObject("select current_value from actor_resource where actor_id = ? and resource_key = 'vigor'",
                Long.class, player);
    }

    private void condition(String id) {
        jdbc.update("insert into actor_condition (campaign_id, actor_id, condition_id, stacks, remaining_rounds, "
                + "applied_revision, updated_revision) values (?, ?, ?, 1, 3, 0, 0)", campaign, player, id);
    }

    private String questStatus(String quest) {
        return jdbc.queryForObject("select status from quest_state where quest_id = ?", String.class, quest);
    }

    private long clock() {
        return state("world_time_seconds");
    }

    private long state(String column) {
        return jdbc.queryForObject("select " + column + " from campaign where id = ?", Long.class, campaign);
    }

    private int count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }

    private List<Map<String, Object>> events() {
        return jdbc.queryForList("select event_type, visibility, payload::text as payload from campaign_event "
                + "where campaign_id = ? order by sequence", campaign);
    }

    private List<String> eventTypes() {
        return events().stream().map(row -> (String) row.get("event_type")).toList();
    }

    /** Every table a command can touch, for exact before/after comparison. */
    private Map<String, List<String>> world() {
        var tables = new java.util.LinkedHashMap<String, List<String>>();
        for (String table : List.of("campaign", "actor", "actor_resource", "actor_condition", "item_instance",
                "campaign_event", "operation_journal", "canonical_outbox", "query_epoch", "quest_state", "reward_settlement")) {
            tables.put(table, jdbc.queryForList("select to_jsonb(t)::text from " + table + " t order by 1", String.class));
        }
        return tables;
    }

    /** Guard against a vacuous comparison: the snapshot really covers the clock. */
    @Test
    void worldSnapshotCoversTheClock() {
        var before = world();
        execute(new TypedCommand.Wait(60));
        assertNotEquals(before, world());
        assertFalse(world().get("campaign").isEmpty());
    }
}
