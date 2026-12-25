package org.rpgengine.narration;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.commands.CommandExecutionService;
import org.rpgengine.commands.OperationAdmissionService;
import org.rpgengine.commands.OperationStatus;
import org.rpgengine.commands.RulePackFixture;
import org.rpgengine.commands.TypedCommand;
import org.rpgengine.commands.TypedCommand.Promise;
import org.rpgengine.commands.TypedCommand.Promise.Kept;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.corrections.CanonCorrections;
import org.rpgengine.identity.OwnerProfile;
import org.rpgengine.inference.contract.CharacterReplyContract;
import org.rpgengine.inference.contract.ContractRunner;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.rpgengine.inference.scheduling.SchedulerSettings;
import org.rpgengine.inference.scheduling.TaskLedger;
import org.rpgengine.inference.session.ScopedSessions;
import org.rpgengine.knowledge.KnowledgeChange;
import org.rpgengine.presentation.PresentationEventStore;
import org.rpgengine.presentation.PresentationJobService;
import org.rpgengine.presentation.PresentationScopePort;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real PostgreSQL proof that whoever the player speaks to answers for themselves, with what they are, remember and may tell, and that
 * everything else stays with the narrator (P22.6-C, ADR 0082). Commands, jobs, contracts and sessions are the production ones; only
 * the runtime's output is scripted. The warden stands at the trailhead and dies two hours into the story; the recluse Aldous, whose
 * name the player has not heard, is in the grove with Tilda, whose card says what only she can tell.
 */
@SpringBootTest
class CharacterReplyInPlayTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String KEY = "The key to the cellar lies under the third stone.";
    @Autowired private CommandExecutionService executions;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private NarrationContextAssembler assembler;
    @Autowired private CharacterReplyAssembler replies;
    @Autowired private CanonCorrections corrections;
    @Autowired private PresentationEventStore events;
    @Autowired private PresentationScopePort scopes;
    @Autowired private TaskLedger ledger;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private RulePackFixture.World world;
    private NarratorTaskPort port;
    private PresentationJobService jobs;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    CharacterReplyInPlayTest() { }

    /** Build the campaign and the production narration over a scripted runtime. */
    @BeforeEach
    void prepare() throws Exception {
        clear();
        UUID owner = Objects.requireNonNull(new TransactionTemplate(manager).execute(status -> {
            var profile = OwnerProfile.create("Owner", Instant.now());
            entities.persist(profile);
            return profile.getId();
        }));
        world = new RulePackFixture(registry, creation, entities, manager).create(owner,
                files -> files.put("npcs.json", JSON.writeValueAsBytes(Map.of("schemaVersion", 1, "definitions", List.of(
                        person("warden", Map.of("name", "Warden", "role", "Trail keeper", "location", "trailhead",
                                "description", "Keeps a brass lantern by the gate.",
                                "voice", Map.of("manner", "Slow and careful.", "avoid", "never mind, my friend", "address", "voi",
                                        "lines", List.of(Map.of("id", "greeting", "text", "Mind the step."))),
                                "persona", Map.of("values", List.of("Brings food to Aldous every week."),
                                        "fears", List.of("Losing the keys in the dark.")),
                                "boundaries", List.of("Will not name who passed before."),
                                "facts", List.of(Map.of("id", "died", "text", "The warden does not get up again.", "visibility", "secret")),
                                "life", Map.of("changes", List.of(Map.of("id", "dies", "to", "dead", "when",
                                        Map.of("ge", List.of(Map.of("worldTime", "hours"), 2)), "fact", "died"))))),
                        person("lurker", Map.of("name", "Lurker", "role", "Hidden watcher", "location", "trailhead", "knowledge", "secret")),
                        person("tilda", Map.of("name", "Tilda", "role", "Weaver", "location", "grove",
                                "persona", Map.of("values", List.of("Is ashamed that Aldous stole the silver bell.")),
                                "facts", List.of(Map.of("id", "thief", "text", "Aldous stole the silver bell.", "visibility", "secret")),
                                "topics", List.of(Map.of("id", "bell", "ask", "What happened to the silver bell?", "reveals",
                                        List.of(Map.of("fact", "thief")))))),
                        person("hermit", Map.of("name", "Aldous", "knownAs", "Old recluse", "role", "Recluse", "location", "grove")))))));
        port = new NarratorTaskPort();
        var scheduler = new InferenceScheduler(new ScopedSessions(port, 16), port, ledger, SchedulerSettings.defaults(),
                Clock.systemUTC(), () -> 0.5);
        scheduler.recover();
        jobs = new PresentationJobService(entities, jdbc, manager, new GroundedNarration(port, assembler, replies,
                new ContractRunner(scheduler, Clock.systemUTC()), Duration.ofSeconds(20)), events, scopes);
    }

    /** Remove disposable test rows, preserving production constraints and triggers. */
    @AfterEach
    void clear() {
        RulePackFixture.clear(jdbc);
    }

    /**
     * A line to the warden is answered in the warden's own session, from the whole card. The player reads what can be seen of him and
     * then his words, under his name.
     */
    @Test
    void whoeverIsSpokenToAnswers() {
        UUID operation = commit(new TypedCommand.Speak(world.warden(), "Good evening."));
        var asked = answered("plain", "Warden lifts the lantern.", "Good evening to you.");
        assertEquals("character-reply", asked.envelope().path("taskKind").asString());
        assertEquals("character:actor:" + world.warden(), asked.envelope().path("audience").asString());
        var speaker = asked.context().path("speaker");
        assertEquals("Warden, Trail keeper: Keeps a brass lantern by the gate.", speaker.path("name").asString() + ", "
                + speaker.path("role").asString() + ": " + speaker.path("description").asString());
        assertEquals("{\"manner\":\"Slow and careful.\",\"avoid\":[\"never mind\",\"my friend\"],\"address\":null,"
                + "\"lines\":[\"Mind the step.\"]}", speaker.path("voice").toString());
        assertEquals("[\"Losing the keys in the dark.\"]", speaker.path("persona").path("fears").toString());
        assertEquals("[\"Will not name who passed before.\"]", speaker.path("boundaries").toString());
        assertEquals("[\"plain\",\"guarded\",\"refusing\"]", asked.context().path("stances").toString());
        assertEquals(List.of("Player says to Warden: \"Good evening.\""), texts(asked.context().path("heard")));
        assertEquals(List.of("scene.place", "scene.place.about", "scene.time", "memory.none"), ids(asked));

        var stored = jdbc.queryForMap("select passages::text as passages, suggestions::text as suggestions, template_hash from "
                + "narration_publication where operation_id = ?", operation);
        assertEquals(new CharacterReplyContract().templateHash(), stored.get("template_hash"));
        var passages = JSON.readTree((String) stored.get("passages"));
        assertEquals(List.of("Warden lifts the lantern.", "Good evening to you."), texts(passages));
        assertTrue(passages.get(0).path("speakerActorId").asString("").isEmpty(), passages.toString());
        assertEquals(world.warden() + " Warden", passages.get(1).path("speakerActorId").asString() + " "
                + passages.get(1).path("speakerName").asString());
    }

    /** The people of the persona whom the player knows only by a label are called by it, and the narrator is told none of it. */
    @Test
    void namesThePlayerDoesNotKnowStayOut() {
        commit(new TypedCommand.Speak(world.warden(), "Good evening."));
        var asked = answered("plain", null, "Good evening to you.");
        assertEquals("[\"Brings food to Old recluse every week.\"]",
                asked.context().path("speaker").path("persona").path("values").toString());
        assertFalse(asked.request().instructions().contains("Aldous"));
        commit(new TypedCommand.Wait(60));
        String told = narrated().request().instructions();
        for (String own : List.of("Brings food", "Losing the keys", "Will not name")) {
            assertFalse(told.contains(own), own);
        }
    }

    /** Travelling, waiting and a line after which the player has already done something else are told by the narrator. */
    @Test
    void everythingElseIsToldByTheNarrator() {
        commit(new TypedCommand.Wait(60));
        assertEquals("narration", narrated().envelope().path("taskKind").asString());
        commit(new TypedCommand.Speak(world.warden(), "Good evening."));
        commit(new TypedCommand.Move("grove"));
        assertEquals(List.of("narration", "narration"), List.of(narrated().envelope().path("taskKind").asString(),
                narrated().envelope().path("taskKind").asString()));
    }

    /** Each person has their own days: the warden goes on from his own words, and the recluse has never seen the player. */
    @Test
    void eachRemembersTheirOwnDays() {
        commit(new TypedCommand.Speak(world.warden(), "Is the silver bell still in the tower?"));
        answered("plain", "Warden lifts the lantern.", "It is, and it rings no more.");
        commit(new TypedCommand.Speak(world.warden(), "Why does it ring no more?"));
        var again = answered("guarded", null, "Ask somebody else.");
        // What the warden said is his; the prose around it was the player's.
        assertEquals(List.of("Shortly before. Player to Warden: \"Is the silver bell still in the tower?\". As told then: "
                + "\"Warden: “It is, and it rings no more.”\"."), facts(again, "recent."));
        assertEquals(List.of(), facts(again, "memory."));

        commit(new TypedCommand.Move("grove"));
        narrated();
        commit(new TypedCommand.Speak(somebody("hermit"), "Do you know the silver bell?"));
        var stranger = answered("plain", null, "I know no bell.");
        // The recluse gives his name in this very answer, so he already speaks under it.
        assertEquals("Aldous", stranger.context().path("speaker").path("name").asString());
        assertEquals(List.of("Player says to Aldous: \"Do you know the silver bell?\"", "Player learns that Old recluse is called Aldous."),
                texts(stranger.context().path("heard")));
        assertEquals(List.of("memory.none"), ids(stranger).stream().filter(id -> !id.startsWith("scene.")).toList());
        assertFalse(stranger.request().instructions().contains("tower"), "the hermit was not there");
    }

    /** After ten commits a talk is a memory of its day and place, with what was said then. */
    @Test
    void aTalkBecomesAMemory() {
        commit(new TypedCommand.Speak(world.warden(), "Is the silver bell still in the tower?"));
        answered("plain", null, "It is, and it rings no more.");
        for (int minute = 0; minute < 10; minute++) {
            commit(new TypedCommand.Wait(60));
            narrated();
        }
        commit(new TypedCommand.Speak(world.warden(), "Good evening."));
        var asked = answered("plain", null, "Good evening to you.");
        assertEquals(List.of(), facts(asked, "recent."));
        assertEquals(List.of("Memory of day 1 (Mosslight Trailhead): Player says to Warden: \"Is the silver bell still in the tower?\" "
                + "Warden: “It is, and it rings no more.”"), facts(asked, "memory."));
    }

    /** The first meeting is remembered however long the life after it was, and the person knows that there was more. */
    @Test
    void theFirstMeetingOutlivesALongLife() {
        commit(new TypedCommand.Speak(world.warden(), "Is the silver bell still in the tower?"));
        answered("plain", "Warden nods.", null);
        UUID later = commit(new TypedCommand.Wait(60));
        narrated();
        // Far above the campaign's own counter, so that no later event takes one of these numbers.
        jdbc.update("insert into campaign_event (id, campaign_id, sequence, operation_id, actor_id, correlation_id, event_type, "
                + "event_version, state_revision, world_time_seconds, ruleset_hash, visibility, payload_schema_version, payload, "
                + "created_at) select gen_random_uuid(), campaign_id, 100000 + n, operation_id, actor_id, correlation_id, event_type, "
                + "event_version, state_revision, world_time_seconds, ruleset_hash, visibility, payload_schema_version, payload, "
                + "created_at from campaign_event cross join generate_series(1, 500) n where operation_id = ? and event_type = "
                + "'TIME_PASSED'", later);
        assertEquals(500, jdbc.update("insert into actor_episode (campaign_id, actor_id, event_sequence, role, kind, noticed, pinned, "
                + "location_id, episode_revision, episode_world_time) select campaign_id, ?, sequence, 'WITNESS', 'FIGHT', true, false, "
                + "'trailhead', state_revision, world_time_seconds from campaign_event where operation_id = ? and sequence > 100000",
                world.warden(), later));
        commit(new TypedCommand.Speak(world.warden(), "Good evening."));
        var asked = answered("plain", null, "Good evening to you.");
        assertEquals("Memory of day 1 (Mosslight Trailhead): Player says to Warden: \"Is the silver bell still in the tower?\"",
                facts(asked, "memory.").getFirst());
        assertTrue(ids(asked).contains("memory.more"), ids(asked).toString());
    }

    /** What the owner has corrected is not told as something just said, and neither is a line that repeats it. */
    @Test
    void whatWasCorrectedIsNotGoneOnFrom() {
        UUID first = commit(new TypedCommand.Speak(world.warden(), "Good evening."));
        answered("plain", null, "Good evening to you.");
        UUID claim = secret(first);
        belief(world.player(), claim, first);
        commit(new TypedCommand.Speak(world.warden(), "Where is the key to the cellar?"));
        answered("plain", null, KEY);
        commit(new TypedCommand.Speak(world.warden(), "Thank you."));
        answered("plain", null, "You are welcome.");
        var request = new CanonCorrections.Request(UUID.randomUUID().toString(), revision(), claim, KnowledgeChange.Truth.TRUE,
                "The key to the cellar lies in the well.", "en", null, "It was moved.");
        corrections.apply(world.owner(), world.adventure(), world.campaign(), request,
                corrections.preview(world.owner(), world.adventure(), world.campaign(), request).sha256());
        commit(new TypedCommand.Wait(60));
        assertEquals(List.of("Shortly before. Player to Warden: \"Thank you.\". As told then: \"Warden: “You are welcome.”\"."),
                facts(narrated(), "recent."));
    }

    /** The narrator learns what a person answered, and is not told again what it told itself. */
    @Test
    void theNarratorGoesOnFromTheAnswer() {
        commit(new TypedCommand.Speak(world.warden(), "Good evening."));
        answered("plain", "Warden lifts the lantern.", "Good evening to you.");
        commit(new TypedCommand.Wait(60));
        String said = "Shortly before. Player to Warden: \"Good evening.\". As told then: \"Warden lifts the lantern. Warden: “Good "
                + "evening to you.”\".";
        assertEquals(List.of(said), facts(narrated(), "recent."));
        commit(new TypedCommand.Wait(60));
        assertEquals(List.of(said), facts(narrated(), "recent."), "the first wait was told by the narrator itself");
    }

    /**
     * What only the warden knows is not in his context, and an answer that tells it is refused: the player reads the receipt. Once the
     * player knows it too, the warden can speak of it.
     */
    @Test
    void aSecretIsNeitherGivenNorTold() {
        UUID first = commit(new TypedCommand.Speak(world.warden(), "Good evening."));
        answered("plain", null, "Good evening to you.");
        UUID claim = secret(first);
        UUID asking = commit(new TypedCommand.Speak(world.warden(), "Where is the key to the cellar?"));
        port.then(seen -> NarratorTaskPort.answered(seen, "warm", null, "I trust you."))
                .then(seen -> NarratorTaskPort.answered(seen, "plain", null, "Well, "
                        + "the key to the cellar lies under the third stone, as ever."));
        assertEquals(1, jobs.drain(1));
        for (var request : port.requests) {
            assertFalse(request.instructions().contains("third stone"));
        }
        assertEquals("NARRATION_FAILED", jobs.presentation(world.campaign(), asking).reason());

        belief(world.player(), claim, asking);
        commit(new TypedCommand.Speak(world.warden(), "Is the key to the cellar still there?"));
        assertEquals(List.of("Warden knows: \"" + KEY + "\"."), facts(answered("plain", null, "It is, as you know."), "belief."));
    }

    /**
     * Somebody whose card repeats a fact that nobody has told the player does not answer, although a name in it is given as a label: the
     * narrator, who has no card, tells the line. Once the fact is told, they answer.
     */
    @Test
    void aCardThatTellsAnUntoldFactIsNotUsed() {
        commit(new TypedCommand.Move("grove"));
        narrated();
        commit(new TypedCommand.Speak(somebody("tilda"), "Good evening."));
        assertEquals("narration", narrated().envelope().path("taskKind").asString());
        commit(new TypedCommand.Speak(somebody("tilda"), "What happened to the silver bell?", "bell"));
        var asked = answered("guarded", null, "It was stolen, and I know by whom.");
        assertEquals(List.of("Player says to Tilda: \"What happened to the silver bell?\"",
                "Tilda tells Player: \"Aldous stole the silver bell.\""), texts(asked.context().path("heard")));
        assertEquals("[\"Is ashamed that Old recluse stole the silver bell.\"]",
                asked.context().path("speaker").path("persona").path("values").toString());
    }

    /** A gift makes the warden warmer; a promise that was not kept makes him colder, and he remembers both. */
    @Test
    void whatThePlayerDidDecidesHowTheyMeet() {
        commit(new TypedCommand.TransferItem(jdbc.queryForObject("select id from item_instance where actor_id = ? and "
                + "definition_id = 'kit'", UUID.class, world.player()), world.warden(), 1));
        narrated();
        commit(new TypedCommand.Speak(world.warden(), "I will be quick.", null, new Promise(Kept.WORD, null, 600L)));
        var given = answered("warm", null, "I will wait here.");
        assertEquals("[\"warm\",\"plain\",\"refusing\"]", given.context().path("stances").toString());
        assertEquals(2, given.context().path("heard").size());
        assertEquals(1, facts(given, "scene.promise.").size());
        assertEquals(1, facts(given, "memory.").size());

        commit(new TypedCommand.Wait(601));
        narrated();
        commit(new TypedCommand.Speak(world.warden(), "Here I am."));
        var broken = answered("cold", null, "I waited.");
        assertEquals("[\"cold\",\"guarded\",\"refusing\"]", broken.context().path("stances").toString());
        assertTrue(facts(broken, "memory.").toString().contains("breaks this promise"), facts(broken, "memory.").toString());
        assertEquals(List.of(), facts(broken, "scene.promise."));
    }

    /** Somebody who dies while the answer is written says nothing: the player reads the receipt. */
    @Test
    void theDeadSayNothing() {
        UUID operation = commit(new TypedCommand.Speak(world.warden(), "Good evening."));
        port.then(seen -> {
            commit(new TypedCommand.Wait(7_200));
            return NarratorTaskPort.answered(seen, "plain", null, "Good evening to you.");
        });
        assertEquals(1, jobs.drain(1));
        assertEquals("NARRATION_FAILED", jobs.presentation(world.campaign(), operation).reason());
        assertEquals(0, jdbc.queryForObject("select count(*) from narration_publication where operation_id = ?", Integer.class,
                operation));
    }

    /** When the memories cannot be read in time, the line is not lost: the narrator tells it. */
    @Test
    void withoutMemoriesTheNarratorTellsTheLine() throws SQLException {
        commit(new TypedCommand.Speak(world.warden(), "Good evening."));
        try (var other = Objects.requireNonNull(jdbc.getDataSource()).getConnection(); var statement = other.createStatement()) {
            other.setAutoCommit(false);
            statement.execute("lock table actor_episode in access exclusive mode");
            assertEquals("narration", narrated().envelope().path("taskKind").asString());
            other.rollback();
        }
    }

    /** Commit one command at the current revision and return its operation. */
    private UUID commit(TypedCommand command) {
        var operation = executions.execute(world.owner(), world.adventure(), world.campaign(),
                new OperationAdmissionService.Command(UUID.randomUUID().toString(), revision(), command.type(),
                        command.payload())).operation();
        assertEquals(OperationStatus.COMMITTED, operation.status());
        return operation.operationId();
    }

    /** Let the next job be answered by the person, and return what the person was asked. */
    private NarratorTaskPort.Seen answered(String stance, String reaction, String speech) {
        port.then(seen -> NarratorTaskPort.answered(seen, stance, reaction, speech));
        return delivered();
    }

    /** Let the next job be told by the narrator, and return what the narrator was asked. */
    private NarratorTaskPort.Seen narrated() {
        port.then(seen -> NarratorTaskPort.narrated(seen, false));
        return delivered();
    }

    /** Run one job, which must publish at the first attempt. */
    private NarratorTaskPort.Seen delivered() {
        int asked = port.requests.size();
        int told = publications();
        assertEquals(1, jobs.drain(1));
        assertEquals(asked + 1, port.requests.size());
        assertEquals(told + 1, publications());
        return NarratorTaskPort.parse(port.requests.getLast());
    }

    private long revision() {
        return jdbc.queryForObject("select state_revision from campaign where id = ?", Long.class, world.campaign());
    }

    private int publications() {
        return jdbc.queryForObject("select count(*) from narration_publication", Integer.class);
    }

    /** Let the warden know where the key is, since the words of one operation. */
    private UUID secret(UUID operation) {
        UUID claim = UUID.randomUUID();
        jdbc.update("insert into knowledge_claim (id, campaign_id, subject_ref, predicate, statement, statement_locale, disclosure, "
                + "truth, established_revision, established_world_time, established_event_sequence, truth_revision, "
                + "truth_event_sequence) select ?, e.campaign_id, 'location:grove', 'STATEMENT', ?, 'en', 'HOLDERS', 'TRUE', "
                + "e.state_revision, e.world_time_seconds, e.sequence, e.state_revision, e.sequence from campaign_event e where "
                + "e.operation_id = ? and e.event_type = 'SPEECH_DELIVERED'", claim, KEY, operation);
        belief(world.warden(), claim, operation);
        return claim;
    }

    /** Let somebody know a statement by what they saw during one operation. */
    private void belief(UUID holder, UUID claim, UUID operation) {
        jdbc.update("insert into knowledge_belief (id, campaign_id, holder_actor_id, claim_id, stance, acquisition, "
                + "learned_revision, learned_world_time, learned_event_sequence) select ?, e.campaign_id, ?, ?, 'KNOWS', 'OBSERVED', "
                + "e.state_revision, e.world_time_seconds, e.sequence from campaign_event e where e.operation_id = ? and "
                + "e.event_type = 'SPEECH_DELIVERED'", UUID.randomUUID(), holder, claim, operation);
    }

    private UUID somebody(String definition) {
        return jdbc.queryForObject("select id from actor where campaign_id = ? and definition_id = ?", UUID.class,
                world.campaign(), definition);
    }

    private static Map<String, Object> person(String id, Map<String, Object> data) {
        return Map.of("id", id, "kind", "npc", "data", data);
    }

    /** Identities of the background facts, in order. */
    private static List<String> ids(NarratorTaskPort.Seen seen) {
        var ids = new ArrayList<String>();
        seen.context().path("facts").forEach(fact -> ids.add(fact.path("id").asString()));
        return ids;
    }

    /** Texts of the background facts whose identity starts like this. */
    private static List<String> facts(NarratorTaskPort.Seen seen, String prefix) {
        var facts = new ArrayList<String>();
        seen.context().path("facts").forEach(fact -> {
            if (fact.path("id").asString().startsWith(prefix)) {
                facts.add(fact.path("text").asString());
            }
        });
        return facts;
    }

    private static List<String> texts(JsonNode entries) {
        var texts = new ArrayList<String>();
        entries.forEach(entry -> texts.add(entry.path("text").asString()));
        return texts;
    }
}
