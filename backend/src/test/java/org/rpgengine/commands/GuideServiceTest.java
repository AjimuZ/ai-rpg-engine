package org.rpgengine.commands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.rpgengine.adventure.AdventureWorkspace;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CharacterChoices;
import org.rpgengine.characters.Actor;
import org.rpgengine.characters.ActorKind;
import org.rpgengine.characters.ArmoryPack;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.content.PackStaging;
import org.rpgengine.guide.GuideKnowledge;
import org.rpgengine.guide.GuideService;
import org.rpgengine.guide.GuideService.Answers;
import org.rpgengine.guide.GuideService.Outcome;
import org.rpgengine.guide.GuideSettings;
import org.rpgengine.inference.InferenceSlot;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.UnavailableTaskPort;
import org.rpgengine.inference.contract.ContractRunner;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.rpgengine.inference.scheduling.SchedulerSettings;
import org.rpgengine.inference.scheduling.TaskLedger;
import org.rpgengine.inference.session.ScopedSessions;
import org.rpgengine.memory.ContextAssembler;
import org.rpgengine.memory.PackGlossaries;
import org.rpgengine.panels.PlayPanels;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.quests.QuestPack;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Real PostgreSQL and scheduler acceptance of the guide's written answers (P15.3-B, QA-22) with a scripted runtime: an answer
 * names the entries it rests on, an invalid, late or missing one leaves the matching entries, nothing hidden is sent or shown,
 * and a question changes no canonical row and is stored and logged nowhere.
 */
@SpringBootTest
@ExtendWith(OutputCaptureExtension.class)
class GuideServiceTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000001532");
    private static final String SECRET = "Only the warden knows this path.";
    private static final String KEY = "Who has a key?";
    private static final List<String> CANONICAL = List.of("campaign", "campaign_event", "operation_journal",
            "canonical_outbox", "actor", "actor_resource", "actor_condition", "item_instance", "character_state",
            "quest_state", "quest_objective", "location_visit", "query_epoch", "reward_settlement", "campaign_checkpoint",
            "operation_random_draw", "campaign_random_seed", "knowledge_claim", "knowledge_belief", "actor_commitment",
            "presentation_job", "narration_publication", "memory_summary_job");
    @Autowired private CommandExecutionService executions;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private PlayPanels panels;
    @Autowired private ContextAssembler context;
    @Autowired private PackGlossaries glossaries;
    @Autowired private TaskLedger ledger;
    @Autowired private GuideService configured;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private UUID adventure;
    private UUID content;
    private UUID campaign;
    private UUID rumor;
    private PlannerTaskPort port;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    GuideServiceTest() { }

    /** Create a campaign whose player heard a rumor, while the warden alone knows something else and a hidden quest exists. */
    @BeforeEach
    void prepare() throws Exception {
        clear();
        jdbc.update("insert into identity_owner_profile (id, display_name, ui_locale, created_at, updated_at) "
                + "values (?, 'Owner', 'en', now(), now())", OWNER);
        adventure = new TransactionTemplate(manager).execute(status -> {
            var workspace = AdventureWorkspace.create(OWNER, "Guide", "guide", SupportedLocale.EN, Instant.now());
            entities.persist(workspace);
            return workspace.getId();
        });
        content = registry.register(adventure, new PackStaging(PackStaging.Limits.standard())
                .archive(new ByteArrayInputStream(ArmoryPack.zip(QuestPack.files())))).revisionId();
        port = new PlannerTaskPort();
        rumor = play(SupportedLocale.EN);
    }

    /** Remove disposable rows, preserving production constraints. */
    @AfterEach
    void clear() {
        jdbc.execute("truncate campaign_story_memory, campaign_romance, book_page_mark, actor_episode, actor_life_change, "
                + "encounter_participant, encounter, quest_objective, quest_state, location_visit, item_creation, "
                + "equipment_assignment, actor_condition, ai_session_record, memory_invalidation, memory_summary, "
                + "memory_summary_job, relationship_change, faction_clock_change, learned_recipe, canon_correction, "
                + "actor_commitment, actor_sighting, knowledge_belief, knowledge_claim, inference_task, "
                + "narration_publication, presentation_event, presentation_job, campaign_stream_message, "
                + "campaign_stream_head, campaign_known_fact, campaign_known_quest, campaign_creation, character_state, "
                + "item_instance, learned_ability, plan_activation, plan_disposition, plan_admission, plan_dependency, "
                + "quest_plan_artifact, ai_job_attempt, ai_job, planning_snapshot, query_epoch, campaign_mutation_lease, "
                + "operation_random_draw, campaign_random_seed, canonical_outbox, campaign_checkpoint, "
                + "reward_settlement, campaign_event, operation_journal, actor_resource, actor, "
                + "presentation_campaign_settings, campaign, content_revision_report, content_revision_file, "
                + "content_revision, adventure_workspace, identity_owner_profile");
    }

    /**
     * A valid answer names its sources and the offered actions. The runtime received the matches first, the topics and the open
     * quests, and neither the warden's secret nor the hidden quest. No canonical row changed.
     */
    @Test
    void anAnswerNamesItsSourcesAndChangesNothing() {
        var before = canonical();
        port.then(seen -> answered(seen, "You heard that the warden hides it.", List.of("discovery:" + rumor, "topic:quests",
                "question"), List.of("action:read-knowledge", "action:talk"), false));
        var reply = guide(GuideSettings.Mode.AI).ask(OWNER, adventure, campaign, " " + KEY + " ");
        assertEquals(Outcome.ANSWERED, reply.outcome());
        assertEquals("You heard that the warden hides it.", reply.answer().text());
        assertFalse(reply.answer().uncertain());
        assertEquals(List.of(new GuideService.Source("discovery:" + rumor, "A rumor your character heard: The warden hides a key."),
                new GuideService.Source("topic:quests", "Quests and objectives")), reply.answer().sources());
        assertEquals(List.of(new GuideService.Source("action:read-knowledge", "Read what you know"),
                new GuideService.Source("action:talk", "Write what you want to say")), reply.answer().suggestions());
        assertEquals("discovery:" + rumor, reply.matches().getFirst().id());
        assertEquals(1, reply.scope().stateRevision());

        var seen = port.seen.getFirst();
        assertEquals("guide", seen.envelope().path("taskKind").asString());
        assertEquals("Guide", seen.context().path("persona").path("name").asString());
        assertEquals(KEY, seen.context().path("question").path("text").asString());
        var known = ids(seen, "knowledge");
        assertEquals("discovery:" + rumor, known.getFirst());
        assertTrue(known.containsAll(List.of("place:here", "clock:now", "quest:1", "quest:2", "topic:time", "topic:paused")),
                known.toString());
        assertEquals(List.of("action:talk", "action:look-for-fights", "action:read-quests", "action:read-knowledge"),
                ids(seen, "actions"));
        for (String hidden : List.of(SECRET, "Hidden Purse", "Never shown to the player.", "shadow")) {
            assertFalse(seen.request().instructions().contains(hidden), hidden);
        }
        assertEquals("guide|character:guide:engine|INTERACTIVE|COMPLETED", jdbc.queryForObject("select role || '|' || audience "
                + "|| '|' || work_class || '|' || status from inference_task", String.class));
        assertEquals(before, canonical(), "asking changes no revision, turn, world time, event or random draw");
    }

    /** An answer that cites only the question rests on nothing the player can read, so it is shown as uncertain. */
    @Test
    void anAnswerWithoutASourceIsUncertain() {
        port.then(seen -> answered(seen, "That is hard to say.", List.of("question"), List.of(), false));
        var reply = guide(GuideSettings.Mode.AI).ask(OWNER, adventure, campaign, KEY);
        assertEquals(Outcome.ANSWERED, reply.outcome());
        assertTrue(reply.answer().uncertain());
        assertEquals(List.of(), reply.answer().sources());
    }

    /** Whatever is wrong with an answer, the player gets the matching entries and no part of it. */
    @Test
    void anInvalidAnswerLeavesTheMatches() {
        Function<PlannerTaskPort.Seen, String> unknown = seen -> answered(seen, "Ask the hermit.", List.of("discovery:other"),
                List.of(), false);
        Function<PlannerTaskPort.Seen, String> leak = seen -> answered(seen, "Listen: " + SECRET.toUpperCase(java.util.Locale.ROOT),
                List.of("question"), List.of(), true);
        Function<PlannerTaskPort.Seen, String> unoffered = seen -> answered(seen, "Fight on.", List.of("question"),
                List.of("action:combat-panel"), true);
        for (var step : List.of(unknown, leak, unoffered)) {
            int sent = port.seen.size();
            port.then(step).then(step);
            helped(guide(GuideSettings.Mode.AI).ask(OWNER, adventure, campaign, KEY));
            assertEquals(sent + 2, port.seen.size(), "one repair, then the fallback");
        }
        port.then(seen -> null);
        helped(guide(GuideSettings.Mode.AI).ask(OWNER, adventure, campaign, KEY));
        port.then(seen -> {
            var body = body(null, null, null, null);
            body.put("reasonCode", "out-of-scope");
            return PlannerTaskPort.output(seen, "cannot-complete", body);
        });
        helped(guide(GuideSettings.Mode.AI).ask(OWNER, adventure, campaign, KEY));
    }

    /** The words of a question reach the runtime and nothing else: no table and no log line has them. */
    @Test
    void aQuestionIsNeitherStoredNorLogged(CapturedOutput output) {
        port.then(seen -> answered(seen, "Nobody knows.", List.of(), List.of(), true));
        guide(GuideSettings.Mode.AI).ask(OWNER, adventure, campaign, "Where is the zanzibar kingfisher?");
        assertTrue(port.seen.getFirst().request().instructions().contains("zanzibar"));
        for (String table : jdbc.queryForList("select table_name from information_schema.tables where table_schema = "
                + "current_schema() and table_type = 'BASE TABLE'", String.class)) {
            assertEquals(0, jdbc.queryForObject("select count(*) from \"" + table + "\" t where to_jsonb(t)::text ilike "
                    + "'%zanzibar%'", Integer.class), table);
        }
        assertFalse(output.getAll().contains("zanzibar"));
    }

    /** While one question waits, another is told so at once, with its own matches and without a second task. */
    @Test
    void aSecondQuestionIsBusy() {
        var service = guide(GuideSettings.Mode.AI);
        var second = new AtomicReference<GuideService.Reply>();
        port.then(seen -> {
            second.set(CompletableFuture.supplyAsync(() -> service.ask(OWNER, adventure, campaign, KEY)).join());
            return answered(seen, "You stand at the trailhead.", List.of("place:here"), List.of(), false);
        });
        assertEquals(Outcome.ANSWERED, service.ask(OWNER, adventure, campaign, "Where am I?").outcome());
        assertEquals(Outcome.BUSY, second.get().outcome());
        assertNull(second.get().answer());
        assertEquals("discovery:" + rumor, second.get().matches().getFirst().id());
        assertEquals(1, port.seen.size());
        port.then(seen -> answered(seen, "Still at the trailhead.", List.of("place:here"), List.of(), false));
        assertEquals(Outcome.ANSWERED, service.ask(OWNER, adventure, campaign, "Where am I?").outcome(), "the place is free again");
    }

    /** An answer about an older state is not shown. */
    @Test
    void aCampaignThatMovedOnGetsNoAnswer() {
        port.then(seen -> {
            execute(new TypedCommand.Wait(60));
            return answered(seen, "You stand at the trailhead.", List.of("place:here"), List.of(), false);
        });
        helped(guide(GuideSettings.Mode.AI).ask(OWNER, adventure, campaign, KEY));
        assertEquals(1, port.seen.size());
    }

    /** In a fight the offered actions are those of a fight. */
    @Test
    void aFightOffersItsPanel() {
        jdbc.update("update campaign set mode = 'ENCOUNTER', row_version = row_version + 1 where id = ?", campaign);
        port.then(seen -> answered(seen, "Look at the panel.", List.of("question"), List.of("action:combat-panel"), true));
        var reply = guide(GuideSettings.Mode.AI).ask(OWNER, adventure, campaign, "What can I do?");
        assertEquals(List.of("action:combat-panel", "action:read-quests", "action:read-knowledge"),
                ids(port.seen.getFirst(), "actions"));
        assertEquals("Read the actions listed in the combat panel", reply.answer().suggestions().getFirst().label());
    }

    /** Topics, wording and the answer's language follow the campaign, as the panels do. */
    @Test
    void theHelpSpeaksTheCampaignLanguage() {
        rumor = play(SupportedLocale.IT);
        port.then(seen -> answered(seen, "Hai sentito una voce sul guardiano.", List.of("discovery:" + rumor), List.of(), false));
        var service = guide(GuideSettings.Mode.AI);
        var view = service.view(OWNER, adventure, campaign);
        assertEquals("it", view.locale());
        assertEquals("Il tempo nel mondo", view.topics().getFirst().title());
        var reply = service.ask(OWNER, adventure, campaign, KEY);
        assertEquals(Outcome.ANSWERED, reply.outcome());
        assertEquals("Una voce che il tuo personaggio ha sentito: The warden hides a key.",
                reply.answer().sources().getFirst().label());
        assertEquals("it", port.seen.getFirst().envelope().path("outputLocale").asString());
        assertEquals("Guida", port.seen.getFirst().context().path("persona").path("name").asString());
    }

    /** Without the AI mode, a runtime or a player there is still help, and no task is sent. */
    @Test
    void helpNeedsNoRuntime() {
        // The application's own service runs with the defaults.
        var view = configured.view(OWNER, adventure, campaign);
        assertEquals(GuideSettings.Mode.HELP, view.mode());
        assertEquals(Answers.DISABLED, view.answers());
        assertEquals(10, view.topics().size());
        helped(configured.ask(OWNER, adventure, campaign, KEY));

        assertEquals(Answers.ENABLED, guide(GuideSettings.Mode.AI).view(OWNER, adventure, campaign).answers());
        var unconfigured = guide(GuideSettings.Mode.AI, new UnavailableTaskPort());
        assertEquals(Answers.UNAVAILABLE, unconfigured.view(OWNER, adventure, campaign).answers());
        helped(unconfigured.ask(OWNER, adventure, campaign, KEY));

        UUID legacy = UUID.randomUUID();
        jdbc.update("insert into campaign (id, adventure_id, content_revision_id, title, seed_identity, mode, created_at, "
                + "updated_at) values (?, ?, ?, 'Legacy save', 'legacy-seed', 'EXPLORATION', now(), now())", legacy, adventure,
                content);
        var service = guide(GuideSettings.Mode.AI);
        assertEquals(Answers.UNAVAILABLE, service.view(OWNER, adventure, legacy).answers());
        var bare = service.ask(OWNER, adventure, legacy, "How do quests work?");
        assertEquals(Outcome.HELP, bare.outcome());
        assertEquals("topic:quests", bare.matches().getFirst().id());
        assertEquals(0, port.seen.size());
        assertEquals(0, jdbc.queryForObject("select count(*) from inference_task", Integer.class));
    }

    /** With the help off nothing is offered, and another owner's campaign is as unknown as a missing one. */
    @Test
    void theHelpCanBeOffAndTheScopeIsChecked() {
        var off = guide(GuideSettings.Mode.OFF);
        var view = off.view(OWNER, adventure, campaign);
        assertEquals(GuideSettings.Mode.OFF, view.mode());
        assertEquals(Answers.DISABLED, view.answers());
        assertEquals(List.of(), view.topics());
        assertThrows(PlayPanels.ScopeUnavailable.class, () -> off.ask(OWNER, adventure, campaign, KEY));
        var service = guide(GuideSettings.Mode.AI);
        assertThrows(PlayPanels.ScopeUnavailable.class, () -> service.ask(UUID.randomUUID(), adventure, campaign, KEY));
        assertThrows(PlayPanels.ScopeUnavailable.class, () -> service.view(OWNER, UUID.randomUUID(), campaign));
    }

    /** A question is one line of bounded, well-formed text; a refusal does not repeat it. */
    @Test
    void questionsAreBounded() {
        assertEquals("a", GuideService.question(" a "));
        assertEquals(GuideService.MAX_QUESTION, GuideService.question("è".repeat(GuideService.MAX_QUESTION)).length());
        assertEquals("\uD83D\uDDDD?", GuideService.question("\uD83D\uDDDD?"));
        for (String refused : new String[] {null, "", " \t ", "a".repeat(GuideService.MAX_QUESTION + 1), "two\nlines", "bell\u0007",
                "half\uD83D"}) {
            var failure = assertThrows(IllegalArgumentException.class, () -> GuideService.question(refused));
            assertEquals("a question is one line of 1 to 300 characters", failure.getMessage());
        }
    }

    // --- helpers -------------------------------------------------------------------------------------------

    /** The reply has the matching entries and no answer. */
    private void helped(GuideService.Reply reply) {
        assertEquals(Outcome.HELP, reply.outcome());
        assertNull(reply.answer());
        assertEquals("discovery:" + rumor, reply.matches().stream().map(GuideKnowledge.Entry::id).findFirst().orElse(null));
    }

    /** The guide over the scripted runtime. */
    private GuideService guide(GuideSettings.Mode mode) {
        return guide(mode, port);
    }

    /** The guide over the real ledger, with a scripted runtime behind a real scheduler and a chosen readiness. */
    private GuideService guide(GuideSettings.Mode mode, NarrationTaskPort readiness) {
        var scheduler = new InferenceScheduler(new ScopedSessions(port, 16), port, ledger, SchedulerSettings.defaults(),
                Clock.systemUTC(), () -> 0.5);
        scheduler.recover();
        return new GuideService(panels, jdbc, context, glossaries, readiness, new ContractRunner(scheduler, Clock.systemUTC()),
                new GuideSettings(mode, InferenceSlot.STANDARD, Duration.ofSeconds(20)));
    }

    /** Start a campaign at revision 1 with the rumor and the secret; returns the rumor's claim. */
    private UUID play(SupportedLocale locale) {
        var created = creation.create(OWNER, adventure, new CampaignCreationService.Request(UUID.randomUUID(), content,
                "Campaign", locale, new CharacterChoices("Player", "surveyor", Map.of(), Map.of(), null, null)));
        campaign = created.campaignId();
        execute(new TypedCommand.Wait(60));
        UUID warden = new TransactionTemplate(manager).execute(status -> {
            var actor = Actor.create(campaign, ActorKind.NPC, "warden", "Warden", "trailhead", 0, Instant.now());
            entities.persist(actor);
            return actor.getId();
        });
        UUID heard = claim("The warden hides a key.", warden);
        belief(created.actorId(), heard, "RUMORED");
        belief(warden, claim(SECRET, warden), "BELIEVES");
        return heard;
    }

    private UUID claim(String statement, UUID subject) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into knowledge_claim (id, campaign_id, subject_ref, predicate, statement, statement_locale, "
                + "disclosure, truth, established_revision, established_world_time, established_event_sequence, "
                + "truth_revision, truth_event_sequence) values (?, ?, ?, 'STATEMENT', ?, 'en', 'HOLDERS', 'UNDETERMINED', 1, 60, "
                + "?, 1, ?)", id, campaign, "actor:" + subject, statement, sequence(), sequence());
        return id;
    }

    private void belief(UUID holder, UUID claim, String stance) {
        jdbc.update("insert into knowledge_belief (id, campaign_id, holder_actor_id, claim_id, stance, acquisition, "
                + "learned_revision, learned_world_time, learned_event_sequence) values (?, ?, ?, ?, ?, 'OBSERVED', 1, 60, ?)",
                UUID.randomUUID(), campaign, holder, claim, stance, sequence());
    }

    private long sequence() {
        return jdbc.queryForObject("select max(sequence) from campaign_event where campaign_id = ?", Long.class, campaign);
    }

    private void execute(TypedCommand command) {
        long revision = jdbc.queryForObject("select state_revision from campaign where id = ?", Long.class, campaign);
        var execution = executions.execute(OWNER, adventure, campaign, new OperationAdmissionService.Command(
                UUID.randomUUID().toString(), revision, command.type(), command.payload()));
        assertEquals(OperationStatus.COMMITTED, execution.operation().status());
    }

    /** Exact rows of every canonical table. */
    private Map<String, String> canonical() {
        var rows = new LinkedHashMap<String, String>();
        for (String table : CANONICAL) {
            rows.put(table, jdbc.queryForObject("select coalesce(jsonb_agg(to_jsonb(t) order by to_jsonb(t)::text), "
                    + "'[]'::jsonb)::text from " + table + " t", String.class));
        }
        return rows;
    }

    /** Identities of one list of the context the runtime received. */
    private static List<String> ids(PlannerTaskPort.Seen seen, String list) {
        var ids = new ArrayList<String>();
        seen.context().path(list).forEach(entry -> ids.add(entry.path("id").asString()));
        return ids;
    }

    /** A guide output with this answer. */
    private static String answered(PlannerTaskPort.Seen seen, String text, List<String> references, List<String> suggestions,
            boolean uncertain) {
        return PlannerTaskPort.output(seen, "proposed", body(text, references, suggestions, uncertain));
    }

    private static Map<String, Object> body(String text, List<String> references, List<String> suggestions, Boolean uncertain) {
        var body = new LinkedHashMap<String, Object>();
        body.put("answer", text);
        body.put("references", references == null ? List.of() : references);
        body.put("suggestions", suggestions == null ? List.of() : suggestions);
        body.put("uncertain", uncertain);
        body.put("reasonCode", null);
        return body;
    }
}
