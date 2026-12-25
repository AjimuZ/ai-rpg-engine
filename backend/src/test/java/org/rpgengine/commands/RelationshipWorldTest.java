package org.rpgengine.commands;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.adventure.AdventureWorkspace;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.campaign.CreatedNpcs;
import org.rpgengine.combat.EncounterPack;
import org.rpgengine.combat.EncounterWriter;
import org.rpgengine.content.PackException;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.content.PackStaging;
import org.rpgengine.identity.OwnerProfile;
import org.rpgengine.knowledge.KnowledgeView;
import org.rpgengine.preparation.QueryEpochs;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.world.Relationships;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Relationship causes and companions on real PostgreSQL (P15.1-B), through the production admission, resolver and
 * canonical commit. A sealed pack enables the {@code relationships} module and gives a guide a trust dimension that
 * rises when the player speaks to it, with a companion threshold; the guide's schedule keeps it at the trailhead. The
 * suite proves that every change is one immutable row citing the event of its own revision, that a clamped no-op
 * records nothing, that the change crossing the threshold is marked JOINED, that a companion follows the player's
 * move instead of its schedule, and that reads change nothing. Since P22.7-A it also proves that what is repeated on one
 * day counts less and less, and that the end of a quest or of a fight changes a bond by its name or by the deed the author sees in
 * it. The same pack without the module stores no relationship row, moves no companion and refuses the relationship field outright.
 */
@SpringBootTest
class RelationshipWorldTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<String> TABLES = List.of("campaign", "actor", "campaign_event", "relationship_change",
            "query_epoch");
    @Autowired private CommandExecutionService execution;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private KnowledgeView view;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private UUID owner;
    private UUID adventure;
    private UUID campaign;
    private UUID player;
    private UUID guide;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    RelationshipWorldTest() { }

    /** Create the owner and adventure every case registers its pack variant into. */
    @BeforeEach
    void prepare() {
        clear();
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            var profile = OwnerProfile.create("Owner", Instant.now());
            entities.persist(profile);
            owner = profile.getId();
            var workspace = AdventureWorkspace.create(owner, "Bonds", "bonds", SupportedLocale.EN, Instant.now());
            entities.persist(workspace);
            adventure = workspace.getId();
        });
    }

    /** Remove disposable test rows, preserving production constraints and triggers. */
    @AfterEach
    void clear() {
        jdbc.execute("truncate encounter_participant, encounter, quest_objective, quest_state, location_visit, item_creation, equipment_assignment, actor_condition, ai_session_record, memory_invalidation, memory_summary, memory_summary_job, actor_episode, actor_life_change, relationship_change, faction_clock_change, learned_recipe, canon_correction, actor_commitment, actor_sighting, knowledge_belief, knowledge_claim, inference_task, "
                + "narration_publication, presentation_event, presentation_job, campaign_stream_message, campaign_stream_head, "
                + "campaign_known_fact, campaign_known_quest, campaign_creation, character_state, item_instance, "
                + "learned_ability, plan_activation, plan_disposition, plan_admission, plan_dependency, "
                + "quest_plan_artifact, ai_job_attempt, ai_job, planning_snapshot, query_epoch, "
                + "campaign_mutation_lease, operation_random_draw, campaign_random_seed, canonical_outbox, "
                + "campaign_checkpoint, reward_settlement, campaign_event, operation_journal, actor_resource, actor, "
                + "presentation_campaign_settings, campaign, content_revision_report, content_revision_file, "
                + "content_revision, adventure_workspace, identity_owner_profile");
    }

    /**
     * Speaking to the guide raises its trust 0, 2, 3 (JOINED), 4 and then not at all on the same day, and on the next one to 5
     * (clamped); each change cites the SPEECH_DELIVERED event of its own revision. As a companion the guide walks to the grove with
     * the player and stays there although its schedule says trailhead; the rows cannot be edited or removed.
     */
    @Test
    void causedChangesAreRecordedAndCompanionsFollowThePlayer() throws Exception {
        start(true);
        // The first command lets the player perceive the guide; nothing names it yet, so nothing changes.
        run(new TypedCommand.Wait(60));
        assertEquals(List.of(), changes());

        run(new TypedCommand.Speak(guide, "Good morning"));
        long first = revision();
        var opened = only(changes());
        assertEquals(List.of(first, 0L, "SPOKEN_TO", 2, 0, 2, "", "trust"), opened.subList(0, 8));
        assertEquals(List.of("SPEECH_DELIVERED", first), cause((Long) opened.get(8)));
        assertEquals(1L, epoch(Relationships.scope(guide)));

        // Reads and real time change nothing a cause could depend on.
        var before = snapshot();
        for (int round = 0; round < 3; round++) {
            view.forActor(campaign, player);
            view.forActor(campaign, guide);
            view.privileged(campaign);
            Thread.sleep(100);
        }
        assertEquals(before, snapshot());

        run(new TypedCommand.Speak(guide, "Will you come along?"));
        var joined = changes().get(1);
        assertEquals(List.of(revision(), 0L, "SPOKEN_TO", 1, 2, 3, "JOINED", "trust"), joined.subList(0, 8));
        assertEquals(List.of("SPEECH_DELIVERED", revision()), cause((Long) joined.get(8)));
        // The guide remembers the first words and that it joined, both for good (P22.6-B).
        assertEquals(List.of("TARGET TALK true trailhead", "TARGET JOINED true trailhead"), episodes());

        // The companion stood where the move began, so it arrives with the player in the same commit.
        long version = rowVersion(guide);
        long actorEpoch = epoch("actor:" + guide);
        run(new TypedCommand.Move("grove"));
        assertEquals("grove", location(player));
        assertEquals("grove", location(guide));
        assertEquals(version + 1, rowVersion(guide));
        assertEquals(actorEpoch + 1, epoch("actor:" + guide));
        // Its schedule (trailhead all day) is suspended while it is a companion.
        run(new TypedCommand.Wait(60));
        assertEquals("grove", location(guide));

        // The third time on one day counts for little and the fourth for nothing, however often the player tries (P22.7-A).
        run(new TypedCommand.Speak(guide, "Thank you"));
        assertEquals("TARGET TALK false grove", episodes().getLast());
        assertEquals(List.of(revision(), 0L, "SPOKEN_TO", 1, 3, 4, "", "trust"), changes().get(2).subList(0, 8));
        run(new TypedCommand.Speak(guide, "Again"));
        assertEquals(3, changes().size());
        // The next day it counts in full, but 4 + 2 clamps to the maximum 5; a cause that cannot move the value records nothing.
        sleep();
        run(new TypedCommand.Speak(guide, "Good morning"));
        assertEquals(List.of(revision(), 0L, "SPOKEN_TO", 2, 4, 5, "", "trust"), changes().get(3).subList(0, 8));
        run(new TypedCommand.Speak(guide, "Again"));
        assertEquals(4, changes().size());
        assertEquals(4L, epoch(Relationships.scope(guide)));
        // The caused history and the companion's move were deterministic rules of the commits alone (P15.6-A fallback).
        DirectionFallback.assertNoDirectionWork(jdbc, campaign);

        assertThrows(DataAccessException.class, () -> jdbc.update("update relationship_change set value_after = 1 "
                + "where campaign_id = ?", campaign));
        assertThrows(DataAccessException.class, () -> jdbc.update("delete from relationship_change where campaign_id = ?",
                campaign));
    }

    /**
     * A promise the engine saw kept or broken moves trust, citing the event that ended it. Only saying that one is kept moves
     * nothing, so nobody is won over by claims (P22.5-C).
     */
    @Test
    void onlyAPromiseTheEngineSawKeptMovesTrust() throws Exception {
        start(true);
        run(promising(TypedCommand.Promise.Kept.WORD, null));
        assertEquals(List.of("SPOKEN_TO"), changes().stream().map(change -> change.get(2)).toList());
        run(new TypedCommand.KeepPromise(open()));
        assertEquals(1, changes().size());

        run(promising(TypedCommand.Promise.Kept.WORD, 60L));
        run(new TypedCommand.Wait(120));
        assertEquals(List.of(revision(), 0L, "PROMISE_BROKEN", -4, 3, -1, "LEFT", "trust"), changes().getLast().subList(0, 8));
        assertEquals(List.of("PROMISE_BROKEN", revision()), cause((Long) changes().getLast().get(8)));
        assertEquals("TARGET LEFT true trailhead", episodes().getLast());

        run(promising(TypedCommand.Promise.Kept.RETURN, null));
        run(new TypedCommand.Move("grove"));
        run(new TypedCommand.Move("trailhead"));
        run(new TypedCommand.Speak(guide, "Here I am."));
        assertEquals(List.of(revision(), 0L, "PROMISE_KEPT", 1, 0, 1, "", "trust"), changes().getLast().subList(0, 8));
        assertEquals(List.of("PROMISE_KEPT", revision()), cause((Long) changes().getLast().get(8)));

        // Once the guide travels along, coming back to them would mean nothing.
        sleep();
        run(new TypedCommand.Speak(guide, "Will you come along?"));
        assertEquals("JOINED", changes().getLast().get(6));
        var back = promising(TypedCommand.Promise.Kept.RETURN, null);
        assertEquals(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET, assertThrows(OperationAdmissionFailure.class,
                () -> execution.execute(owner, adventure, campaign, new OperationAdmissionService.Command(
                        UUID.randomUUID().toString(), revision(), back.type(), back.payload()))).kind());
    }

    /**
     * A companion who is taken captive stays where it is held, and goes along again once it is free. The bond itself does not change
     * (P22.6-A).
     */
    @Test
    void aCaptiveCompanionStaysBehind() throws Exception {
        start(captured(pack(fixture(), true, true)));
        run(new TypedCommand.Wait(60));
        run(new TypedCommand.Speak(guide, "Good morning"));
        run(new TypedCommand.Speak(guide, "Will you come along?"));
        run(new TypedCommand.Wait(3_600));
        run(new TypedCommand.Move("grove"));
        assertEquals("grove", location(player));
        assertEquals("trailhead", location(guide));
        run(new TypedCommand.Move("trailhead"));
        run(new TypedCommand.Wait(3_600));
        run(new TypedCommand.Move("grove"));
        assertEquals("grove", location(guide));
        assertEquals(2, changes().size());
    }

    /**
     * The end of a quest reaches the person whose rules name it, wherever they are; a deed is judged only by who saw it. Who is won over
     * by the news was not on the road, so they stay where they are and remember it as something they heard (P22.7-A).
     */
    @Test
    void theEndOfAQuestReachesWhoItConcernsAndADeedWhoSawIt() throws Exception {
        start(judged(pack(fixture(), true, true)));
        UUID ranger = CreatedNpcs.id(jdbc, campaign, "ranger");
        run(new TypedCommand.AcceptQuest("survey"));
        run(new TypedCommand.Move("grove"));
        assertEquals(List.of("QUEST_ENDED survey 4 0 4 JOINED"), causes(guide));
        assertEquals(List.of("QUEST_COMPLETED", revision()), cause((Long) only(changes()).get(8)));
        assertEquals(List.of("DEED care 3 0 3 JOINED"), causes(ranger));
        assertEquals("trailhead", location(guide));
        assertEquals(List.of("TOLD JOINED true -"), episodes());
    }

    /** A companion who walks along sees what happens on arrival and judges it there. */
    @Test
    void aCompanionJudgesWhatHappensOnArrival() throws Exception {
        start(judged(pack(fixture(), true, true)));
        run(new TypedCommand.Wait(60));
        run(new TypedCommand.Speak(guide, "Good morning"));
        run(new TypedCommand.Speak(guide, "Will you come along?"));
        run(new TypedCommand.AcceptQuest("survey"));
        run(new TypedCommand.Move("grove"));
        assertEquals("grove", location(guide));
        assertEquals(List.of("SPOKEN_TO - 2 0 2 -", "SPOKEN_TO - 1 2 3 JOINED", "QUEST_ENDED survey 4 3 7 -", "DEED care 3 7 10 -"),
                causes(guide));
    }

    /**
     * A fight changes a bond by how it ended: the verdict the rules name, and the deed the author sees in it. The same again on one day
     * counts less, and a cause with a limit stops there.
     */
    @Test
    void aFightIsJudgedByHowItEnded() throws Exception {
        start(fought(EncounterPack.tactics()), "warden");
        var judged = List.of("ENCOUNTER_ENDED trail-ambush 2 0 2 -", "DEED flight -3 2 -1 -", "ENCOUNTER_ENDED trail-ambush 1 -1 0 -",
                "DEED flight -1 0 -1 -", "ENCOUNTER_ENDED trail-ambush 1 -1 0 -");
        for (int seen : List.of(2, 4, 5)) {
            run(new TypedCommand.Engage("trail-ambush", null));
            run(new TypedCommand.RollInitiative());
            run(new TypedCommand.MoveZone("escape-route"));
            run(new TypedCommand.SettleEncounter(EncounterWriter.active(jdbc, campaign).orElseThrow().id()));
            assertEquals(judged.subList(0, seen), causes(guide));
        }
        assertEquals(List.of("ENCOUNTER_SETTLED", revision()), cause((Long) changes().getLast().get(8)));
        assertThrows(DataAccessException.class, () -> jdbc.update("insert into relationship_change (campaign_id, changed_revision, "
                + "ordinal, holder_actor_id, subject_actor_id, dimension_id, cause, cause_event_sequence, delta, value_before, "
                + "value_after, changed_world_time) select campaign_id, changed_revision, ordinal + 1, holder_actor_id, "
                + "subject_actor_id, dimension_id, 'DEED', cause_event_sequence, 1, 0, 1, changed_world_time from relationship_change "
                + "where campaign_id = ? and changed_revision = ?", campaign, revision()), "a deed says which one it was");
    }

    /**
     * The survey ends with a deed of care. The guide's rules name the quest and the deed, and a ranger at the grove judges the deed only;
     * both would travel along from trust 3 of 20.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, byte[]> judged(Map<String, byte[]> files) {
        var quests = (Map<String, Object>) JSON.readValue(files.get("quests.json"), Map.class);
        var survey = (Map<String, Object>) ((List<Map<String, Object>>) quests.get("definitions")).getFirst().get("data");
        ((List<Map<String, Object>>) survey.get("outcomes")).getFirst().put("deeds", List.of("care"));
        files.put("quests.json", JSON.writeValueAsBytes(quests));
        var npcs = (Map<String, Object>) JSON.readValue(files.get("npcs.json"), Map.class);
        var people = (List<Map<String, Object>>) npcs.get("definitions");
        var deed = Map.<String, Object>of("on", "deed", "deed", "care", "dimension", "trust", "delta", 3);
        ((Map<String, Object>) people.getFirst().get("data")).put("relationship", bond(
                Map.of("on", "spoken-to", "dimension", "trust", "delta", 2),
                Map.of("on", "quest-ended", "quest", "survey", "outcome", "surveyed", "dimension", "trust", "delta", 4), deed));
        people.add(Map.of("id", "ranger", "kind", "npc", "data", Map.of("name", "Ranger", "role", "Keeper of the grove", "location",
                "grove", "relationship", bond(deed))));
        files.put("npcs.json", JSON.writeValueAsBytes(npcs));
        return files;
    }

    /** The warden likes that the player gets away from the ambush, and minds the flight itself, but only up to a point. */
    @SuppressWarnings("unchecked")
    private static Map<String, byte[]> fought(Map<String, byte[]> files) {
        var encounters = (Map<String, Object>) JSON.readValue(files.get("encounters.json"), Map.class);
        var ambush = ((List<Map<String, Object>>) encounters.get("definitions")).stream()
                .filter(definition -> definition.get("id").equals("trail-ambush")).findFirst().orElseThrow();
        ((Map<String, Object>) ambush.get("data")).put("deeds", List.of(Map.of("deed", "flight", "verdicts", List.of("escape"))));
        files.put("encounters.json", JSON.writeValueAsBytes(encounters));
        var npcs = (Map<String, Object>) JSON.readValue(files.get("npcs.json"), Map.class);
        var warden = ((List<Map<String, Object>>) npcs.get("definitions")).stream()
                .filter(definition -> definition.get("id").equals("warden")).findFirst().orElseThrow();
        ((Map<String, Object>) warden.get("data")).put("relationship", bond(
                Map.of("on", "encounter-ended", "encounter", "trail-ambush", "verdict", "escape", "dimension", "trust", "delta", 2),
                Map.of("on", "encounter-ended", "encounter", "trail-ambush", "verdict", "victory", "dimension", "trust", "delta", 5),
                Map.of("on", "deed", "deed", "flight", "dimension", "trust", "delta", -3, "limit", 4)));
        files.put("npcs.json", JSON.writeValueAsBytes(npcs));
        var manifest = (Map<String, Object>) JSON.readValue(files.get("adventure.json"), Map.class);
        manifest.put("modules", List.of(Map.of("id", "relationships")));
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
        return files;
    }

    /** Trust -20..20 from 0, moved by these causes, and company from 3. */
    @SafeVarargs
    private static Map<String, Object> bond(Map<String, Object>... causes) {
        return Map.of("dimensions", List.of(Map.of("id", "trust", "min", -20, "max", 20)), "causes", List.of(causes),
                "companion", Map.of("dimension", "trust", "atLeast", 3));
    }

    /** What changed a holder's bond with the player: cause, what it names, change, value before and after, and membership. */
    private List<String> causes(UUID holder) {
        return jdbc.queryForList("select cause || ' ' || coalesce(cause_ref, '-') || ' ' || delta || ' ' || value_before || ' ' || "
                + "value_after || ' ' || coalesce(membership, '-') from relationship_change where campaign_id = ? and "
                + "holder_actor_id = ? and subject_actor_id = ? order by changed_revision, ordinal", String.class, campaign, holder,
                player);
    }

    /** Let a whole day pass, in waits as long as a player's may be. */
    private void sleep() {
        for (int wait = 0; wait < 6; wait++) {
            run(new TypedCommand.Wait(14_400));
        }
    }

    /** The guide is taken at one o'clock, where it stands, and is free again at two. */
    @SuppressWarnings("unchecked")
    private static Map<String, byte[]> captured(Map<String, byte[]> files) {
        var npcs = (Map<String, Object>) JSON.readValue(files.get("npcs.json"), Map.class);
        var guide = (Map<String, Object>) ((List<Map<String, Object>>) npcs.get("definitions")).getFirst().get("data");
        guide.put("facts", List.of(Map.of("id", "taken", "text", "Hands drag the guide away.", "visibility", "secret"),
                Map.of("id", "freed", "text", "The guide slips the rope.", "visibility", "secret")));
        guide.put("life", Map.of("changes", List.of(
                Map.of("id", "taken", "to", "captive", "when", Map.of("ge", List.of(Map.of("worldTime", "hours"), 1)), "fact", "taken"),
                Map.of("id", "freed", "to", "active", "when", Map.of("ge", List.of(Map.of("worldTime", "hours"), 2)), "fact", "freed"))));
        files.put("npcs.json", JSON.writeValueAsBytes(npcs));
        return files;
    }

    /** Words to the guide that are a promise. */
    private TypedCommand promising(TypedCommand.Promise.Kept kept, Long dueInSeconds) {
        return new TypedCommand.Speak(guide, "You have my word.", null, new TypedCommand.Promise(kept, null, dueInSeconds));
    }

    /** The one open promise. */
    private UUID open() {
        return jdbc.queryForObject("select id from actor_commitment where campaign_id = ? and status = 'OPEN'", UUID.class, campaign);
    }

    /**
     * The module disabled: the relationship field is refused at registration, and the same world without it runs the
     * same commands with no relationship row, no relationship scope and the guide kept on its schedule.
     */
    @Test
    void disabledModuleLeavesNoTrace() throws Exception {
        var refused = assertThrows(PackException.class, () -> register(pack(fixture(), false, true)));
        assertEquals("MODULE_DISABLED", refused.code());

        start(false);
        run(new TypedCommand.Wait(60));
        run(new TypedCommand.Speak(guide, "Good morning"));
        run(new TypedCommand.Speak(guide, "Will you come along?"));
        run(new TypedCommand.Move("grove"));
        assertEquals("grove", location(player));
        assertEquals("trailhead", location(guide));
        assertEquals(0, jdbc.queryForObject("select count(*) from relationship_change", Integer.class));
        assertEquals(0, jdbc.queryForObject("select count(*) from query_epoch where campaign_id = ? "
                + "and scope_key like 'relationships:%'", Integer.class, campaign));
    }

    // ---- helpers --------------------------------------------------------------------------------

    /** Register a variant and create the campaign through production creation, which places the guide at the trailhead. */
    private void start(boolean enabled) throws Exception {
        start(pack(fixture(), enabled, enabled));
    }

    /** {@link #start(boolean)} with these pack files. */
    private void start(Map<String, byte[]> files) throws Exception {
        start(files, "guide");
    }

    /** {@link #start(Map)} with another NPC of the pack in the part of the guide. */
    private void start(Map<String, byte[]> files, String npc) throws Exception {
        UUID revision = register(files).revisionId();
        var created = creation.create(owner, adventure, new CampaignCreationService.Request(UUID.randomUUID(),
                revision, "Campaign", SupportedLocale.EN, new CharacterChoices("Player", "surveyor", Map.of(),
                Map.of(), null, null)));
        campaign = created.campaignId();
        player = created.actorId();
        guide = CreatedNpcs.id(jdbc, campaign, npc);
    }

    /** The single element of a list. */
    private static <T> T only(List<T> list) {
        assertEquals(1, list.size(), list.toString());
        return list.getFirst();
    }

    /**
     * Every change of this campaign in commit order: revision, ordinal, cause, delta, before, after, membership (empty
     * when none), dimension and the cited event sequence.
     */
    private List<List<Object>> changes() {
        return jdbc.query("select changed_revision, ordinal, cause, delta, value_before, value_after, "
                + "coalesce(membership, ''), dimension_id, cause_event_sequence from relationship_change "
                + "where campaign_id = ? and holder_actor_id = ? and subject_actor_id = ? "
                + "order by changed_revision, ordinal", (row, index) -> List.<Object>of(row.getLong(1),
                        (long) row.getInt(2), row.getString(3), row.getInt(4), row.getInt(5), row.getInt(6),
                        row.getString(7), row.getString(8), row.getLong(9)), campaign, guide, player);
    }

    /** What the guide remembers, in the order it happened: role, kind, whether it is pinned, and the place. */
    private List<String> episodes() {
        return jdbc.queryForList("select role || ' ' || kind || ' ' || pinned || ' ' || coalesce(location_id, '-') from actor_episode where "
                + "campaign_id = ? and actor_id = ? order by event_sequence", String.class, campaign, guide);
    }

    /** Type and revision of the event at a sequence. */
    private List<Object> cause(long sequence) {
        return jdbc.queryForObject("select event_type, state_revision from campaign_event where campaign_id = ? "
                + "and sequence = ?", (row, index) -> List.<Object>of(row.getString(1), row.getLong(2)), campaign,
                sequence);
    }

    /** Run a registered player intention end to end at the current revision and require its commit. */
    private void run(TypedCommand command) {
        var result = execution.execute(owner, adventure, campaign, new OperationAdmissionService.Command(
                UUID.randomUUID().toString(), revision(), command.type(), command.payload()));
        assertEquals(OperationStatus.COMMITTED, result.operation().status(), command.toString());
    }

    /** Current committed state revision. */
    private long revision() {
        return jdbc.queryForObject("select state_revision from campaign where id = ?", Long.class, campaign);
    }

    /** Current canonical location of an actor. */
    private String location(UUID actor) {
        return jdbc.queryForObject("select location_id from actor where id = ?", String.class, actor);
    }

    /** Current storage version of an actor row. */
    private long rowVersion(UUID actor) {
        return jdbc.queryForObject("select row_version from actor where id = ?", Long.class, actor);
    }

    /** Current epoch of a query scope. */
    private long epoch(String scope) {
        return QueryEpochs.current(jdbc, campaign, scope);
    }

    /** Exact committed rows of every table a cause or a companion move could touch. */
    private Map<String, String> snapshot() {
        var snapshot = new LinkedHashMap<String, String>();
        for (String table : TABLES) {
            snapshot.put(table, jdbc.queryForObject("select coalesce(jsonb_agg(to_jsonb(t) order by to_jsonb(t)::text), "
                    + "'[]'::jsonb)::text from " + table + " t", String.class));
        }
        return snapshot;
    }

    /** Files of the packaged exploration fixture. */
    private Map<String, byte[]> fixture() throws Exception {
        return new TreeMap<>(new PackStaging(PackStaging.Limits.standard()).directory(
                Path.of(getClass().getResource("/packs/fantasy-exploration").toURI())).files());
    }

    /**
     * Fixture variant with one guide NPC whose schedule keeps it at the trailhead all day.
     *
     * @param module whether the manifest enables the relationships module
     * @param rules whether the guide declares relationship rules: trust -5..5 from 0, +2 when spoken to, +1 for a kept and
     *        -4 for a broken promise, companion from 3
     */
    private static Map<String, byte[]> pack(Map<String, byte[]> fixture, boolean module, boolean rules) {
        var files = new TreeMap<>(fixture);
        var guide = new LinkedHashMap<String, Object>(Map.of("name", "NPC guide", "role", "Trail guide",
                "location", "trailhead"));
        guide.put("schedule", List.of(Map.of("from", "00:00", "location", "trailhead")));
        if (rules) {
            guide.put("relationship", Map.of(
                    "dimensions", List.of(Map.of("id", "trust", "min", -5, "max", 5, "initial", 0)),
                    "causes", List.of(Map.of("on", "spoken-to", "dimension", "trust", "delta", 2),
                            Map.of("on", "promise-kept", "dimension", "trust", "delta", 1),
                            Map.of("on", "promise-broken", "dimension", "trust", "delta", -4)),
                    "companion", Map.of("dimension", "trust", "atLeast", 3)));
        }
        files.put("npcs.json", JSON.writeValueAsBytes(Map.of("schemaVersion", 1, "definitions",
                List.of(Map.of("id", "guide", "kind", "npc", "data", guide)))));
        @SuppressWarnings("unchecked")
        var manifest = (Map<String, Object>) JSON.readValue(files.get("adventure.json"), Map.class);
        @SuppressWarnings("unchecked")
        var listed = new ArrayList<>((List<Object>) manifest.get("files"));
        listed.add(Map.of("path", "npcs.json", "category", "npcs"));
        manifest.put("files", listed);
        manifest.put("id", module ? "test:bonds" : "test:bonds-off");
        manifest.put("version", "1.0.0");
        manifest.put("dependencies", List.of());
        manifest.put("modules", module ? List.of(Map.of("id", "relationships")) : List.of());
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
        return files;
    }

    /** Register the variant through real ZIP staging and sealing. */
    private PackRegistry.Registration register(Map<String, byte[]> files) throws Exception {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            zip.setLevel(0);
            for (var file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue());
                zip.closeEntry();
            }
        }
        return registry.register(adventure, new PackStaging(PackStaging.Limits.standard())
                .archive(new ByteArrayInputStream(output.toByteArray())));
    }
}
