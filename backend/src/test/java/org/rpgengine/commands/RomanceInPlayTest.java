package org.rpgengine.commands;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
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
import org.rpgengine.content.PackRegistry;
import org.rpgengine.content.PackStaging;
import org.rpgengine.identity.LocalHttpAdmission;
import org.rpgengine.identity.OwnerProfile;
import org.rpgengine.inference.contract.ContractRunner;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.rpgengine.inference.scheduling.SchedulerSettings;
import org.rpgengine.inference.scheduling.TaskLedger;
import org.rpgengine.inference.session.AiRole;
import org.rpgengine.inference.session.Audience;
import org.rpgengine.inference.session.ScopedSessions;
import org.rpgengine.intent.RomanceController;
import org.rpgengine.memory.ContextAssembler;
import org.rpgengine.memory.ContextBudget;
import org.rpgengine.memory.ContinuitySummarizer;
import org.rpgengine.memory.MemorySettings;
import org.rpgengine.memory.MemorySummaries;
import org.rpgengine.narration.CharacterReplyAssembler;
import org.rpgengine.narration.NarrationContextAssembler;
import org.rpgengine.panels.Book;
import org.rpgengine.panels.PlayPanels;
import org.rpgengine.presentation.NarrationPort;
import org.rpgengine.presentation.PresentationEventStore;
import org.rpgengine.presentation.PresentationJobService;
import org.rpgengine.presentation.PresentationScopePort;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.world.RomanceRules.Step;
import org.rpgengine.world.Romances;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The romance module on real PostgreSQL (P22.7-D, ADR 0091), through the production admission, resolver and canonical commit. Three
 * declared adults stand at the trailhead: the guide goes as far as being a couple and wants to be the only one, the keeper courts at most,
 * and the ranger is not interested. The suite proves that nothing exists before the player turns it on, that a question costs nothing
 * whatever the answer is, that a no is final, that either side can step back, that a person elsewhere is known as of the last meeting, and
 * that turned off none of it is told any more (ADR 0108).
 */
@SpringBootTest
class RomanceInPlayTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @Autowired private CommandExecutionService execution;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private RomanceSettings settings;
    @Autowired private RomanceController controller;
    @Autowired private PlayPanels panels;
    @Autowired private Book book;
    @Autowired private NarrationContextAssembler narrator;
    @Autowired private CharacterReplyAssembler replies;
    @Autowired private ContextAssembler assembler;
    @Autowired private TaskLedger ledger;
    @Autowired private PresentationEventStore events;
    @Autowired private PresentationScopePort scopes;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private UUID owner;
    private UUID adventure;
    private UUID campaign;
    private UUID player;
    private UUID guide;
    private UUID keeper;
    private UUID ranger;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    RomanceInPlayTest() { }

    /** Create the owner and the adventure every case registers its pack into. */
    @BeforeEach
    void prepare() {
        clear();
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            var profile = OwnerProfile.create("Owner", Instant.now());
            entities.persist(profile);
            owner = profile.getId();
            var workspace = AdventureWorkspace.create(owner, "Romance", "romance", SupportedLocale.EN, Instant.now());
            entities.persist(workspace);
            adventure = workspace.getId();
        });
    }

    /** Remove disposable test rows, preserving production constraints and triggers. */
    @AfterEach
    void clear() {
        RulePackFixture.clear(jdbc);
    }

    /** Without the player's decision nothing is offered or possible, and the decision needs an adult protagonist. */
    @Test
    void isOffUntilThePlayerTurnsItOn() throws Exception {
        start(true);
        assertEquals(Romances.Settings.OFF, romance().settings());
        assertEquals(List.of(), offered());
        refused(new TypedCommand.AskRomance(guide, Step.INTERESTED));
        assertThrows(IllegalArgumentException.class, () -> settings.store(owner, adventure, campaign,
                new Romances.Settings(true, Step.COMMITTED, false), false));
        assertThrows(DataAccessException.class, () -> jdbc.update("insert into campaign_romance (campaign_id, enabled, adult_confirmed, "
                + "farthest, reserved) values (?, true, false, 'COMMITTED', false)", campaign));
        assertEquals(RomanceSettings.Result.UNKNOWN, settings.store(owner, adventure, UUID.randomUUID(),
                new Romances.Settings(true, Step.COMMITTED, false), true));

        long before = revision();
        allow(true, Step.COMMITTED);
        assertEquals(before, revision(), "a setting of the player changes nothing in the world");
        assertEquals(List.of("Guide null interested", "Keeper null interested", "Ranger null interested"), offered());
        refused(new TypedCommand.AskRomance(guide, Step.COURTING));
    }

    /** A pack in which nobody can be interested has nothing to turn on, although somebody in it can be asked in vain. */
    @Test
    void cannotBeTurnedOnWhereNobodyCanBeInterested() throws Exception {
        start(false);
        assertNull(romance());
        assertEquals(RomanceSettings.Result.NOT_OFFERED, settings.store(owner, adventure, campaign,
                new Romances.Settings(true, Step.COMMITTED, false), true));
        // Turning it off is always possible.
        allow(false, Step.COMMITTED);
        refused(new TypedCommand.AskRomance(ranger, Step.INTERESTED));
    }

    /**
     * Each step is a question. "Not yet" can be asked again the next day, a no never, and neither moves the bond; the steps the author left
     * out are where the person stops.
     */
    @Test
    void growsByQuestionsAndAnswers() throws Exception {
        start(true);
        allow(true, Step.COMMITTED);
        run(new TypedCommand.AskRomance(guide, Step.INTERESTED));
        assertEquals(List.of("Keeper null interested", "Ranger null interested"), offered());
        refused(new TypedCommand.AskRomance(guide, Step.INTERESTED));
        run(new TypedCommand.AskRomance(ranger, Step.INTERESTED));
        assertEquals(0, jdbc.queryForObject("select count(*) from relationship_change where campaign_id = ?", Integer.class, campaign));

        sleep();
        run(new TypedCommand.Speak(guide, "Good morning"));
        assertEquals(List.of("Guide null interested", "Keeper null interested"), offered());
        run(new TypedCommand.AskRomance(guide, Step.INTERESTED));
        run(new TypedCommand.AskRomance(guide, Step.COURTING));
        sleep();
        run(new TypedCommand.AskRomance(guide, Step.COURTING));
        run(new TypedCommand.Speak(guide, "Good morning"));
        run(new TypedCommand.AskRomance(guide, Step.TOGETHER));
        assertEquals("together", between(guide));
        run(new TypedCommand.AskRomance(guide, Step.COMMITTED));
        assertEquals(List.of("interested not-yet bond", "interested no", "interested yes", "courting not-yet time", "courting yes",
                "together yes", "committed no"), said());
        // The no to the last step leaves the two as they are, and the question does not come back.
        assertEquals("together", between(guide));
        assertEquals(List.of("Player and Guide are a couple."), told());
        sleep();
        refused(new TypedCommand.AskRomance(guide, Step.COMMITTED));
        refused(new TypedCommand.AskRomance(ranger, Step.INTERESTED));
        assertEquals(List.of("SPOKEN_TO", "SPOKEN_TO"), jdbc.queryForList("select cause from relationship_change where campaign_id = ? "
                + "order by changed_revision", String.class, campaign));
        assertEquals(List.of("COURTED", "TALK", "ROMANCE", "COURTED", "ROMANCE", "TALK", "ROMANCE", "COURTED"), jdbc.queryForList(
                "select kind from actor_episode where campaign_id = ? and actor_id = ? and role = 'TARGET' order by event_sequence",
                String.class, campaign, guide));
    }

    /** Whoever wants to be the only one does not begin with somebody who is a couple with another; an ending needs time to heal. */
    @Test
    void isExclusiveUntilItEnds() throws Exception {
        start(true);
        allow(true, Step.TOGETHER);
        for (UUID person : List.of(guide, keeper)) {
            run(new TypedCommand.Speak(person, "Good morning"));
            run(new TypedCommand.AskRomance(person, Step.INTERESTED));
        }
        sleep();
        run(new TypedCommand.Speak(guide, "Good morning"));
        run(new TypedCommand.AskRomance(guide, Step.COURTING));
        run(new TypedCommand.AskRomance(guide, Step.TOGETHER));
        run(new TypedCommand.AskRomance(keeper, Step.COURTING));
        assertEquals("courting not-yet exclusive", said().getLast());
        assertEquals(List.of("Guide together - endable", "Keeper interested - endable", "Ranger null interested"), offered());

        int bond = value(guide);
        run(new TypedCommand.EndRomance(guide));
        assertEquals("ended together true", said().getLast());
        assertEquals("ended", between(guide));
        assertEquals(bond, value(guide), "stepping back costs nothing between friends");
        refused(new TypedCommand.EndRomance(guide));
        refused(new TypedCommand.AskRomance(keeper, Step.COURTING));
        sleep();
        run(new TypedCommand.AskRomance(keeper, Step.COURTING));
        assertEquals("courting yes", said().getLast());
        run(new TypedCommand.AskRomance(guide, Step.INTERESTED));
        assertEquals("interested not-yet time", said().getLast());
    }

    /** A person steps back when the bond falls below what they set, and the player learns it at the next meeting. */
    @Test
    void theOtherPersonCanStepBackToo() throws Exception {
        start(true);
        allow(true, Step.COMMITTED);
        run(new TypedCommand.Speak(guide, "I will be back within the hour.", null,
                new TypedCommand.Promise(TypedCommand.Promise.Kept.WORD, null, 3_000L)));
        run(new TypedCommand.AskRomance(guide, Step.INTERESTED));
        run(new TypedCommand.Move("grove"));
        run(new TypedCommand.Wait(3_600));
        assertEquals(0, value(guide));
        assertEquals("interested", between(guide));
        assertEquals(List.of("Guide interested - endable"), offered());

        run(new TypedCommand.Move("trailhead"));
        assertEquals("left", between(guide));
        assertEquals(List.of("The romance between Player and Guide is over, as Guide chose."), told());
        refused(new TypedCommand.EndRomance(guide));
        // The bond recovers, and what has ended stays ended until it begins again.
        sleep();
        run(new TypedCommand.Speak(guide, "I am sorry"));
        assertEquals("left", between(guide));
        run(new TypedCommand.AskRomance(guide, Step.INTERESTED));
        assertEquals("interested not-yet time", said().getLast());
    }

    /** The turning points say that two became a couple and that it is over, whoever chose so, and nothing of it while it is turned off. */
    @Test
    void isATurningPointOnlyWhileItMayBeTold() throws Exception {
        start(true);
        allow(true, Step.TOGETHER);
        run(new TypedCommand.Speak(guide, "Good morning"));
        run(new TypedCommand.AskRomance(guide, Step.INTERESTED));
        sleep();
        run(new TypedCommand.Speak(guide, "Good morning"));
        run(new TypedCommand.AskRomance(guide, Step.COURTING));
        run(new TypedCommand.AskRomance(guide, Step.TOGETHER));
        String couple = "Guide says yes to Player: from now on they are together.";
        assertEquals(couple, turning().getFirst());
        allow(false, Step.TOGETHER);
        assertEquals(List.of("Player gets to know Guide."), turning());
        allow(true, Step.TOGETHER);
        assertEquals(4, turning().size());

        // Two words broken in one day and a third on the next cost more trust than there is.
        for (long due : List.of(90_000L, 90_000L, 180_000L)) {
            run(new TypedCommand.Speak(guide, "I will be back in time.", null, new TypedCommand.Promise(TypedCommand.Promise.Kept.WORD,
                    null, due)));
        }
        for (int day = 0; day < 3; day++) {
            sleep();
        }
        assertEquals("left", between(guide));
        assertTrue(turning().contains(couple + " It is over now, as Guide chose."), turning().toString());
    }

    /** Turned off, a romance is neither offered nor told; turned on again it is where it was, in the tone and up to the step allowed. */
    @Test
    void canBeTurnedOffAtAnyTime() throws Exception {
        start(true);
        allow(true, Step.COMMITTED);
        run(new TypedCommand.Speak(guide, "Good morning"));
        run(new TypedCommand.AskRomance(guide, Step.INTERESTED));
        allow(false, Step.COMMITTED);
        assertEquals(List.of(), offered());
        assertNull(between(guide));
        assertEquals(List.of(), told());
        refused(new TypedCommand.EndRomance(guide));

        assertEquals(RomanceSettings.Result.STORED, settings.store(owner, adventure, campaign,
                new Romances.Settings(true, Step.INTERESTED, true), true));
        assertEquals(List.of("Guide interested - endable", "Keeper null interested", "Ranger null interested"), offered());
        assertEquals(List.of("Player and Guide like each other and have said so. Tone: words and small gestures only."), told());
    }

    /**
     * While it is off, nothing recorded of a romance is told any more, neither in the journal nor to the narrator, to the person or to a
     * conversation that begins, and no task that may not tell it goes on with a conversation that knows of it. The story goes on being told
     * without it, and turned on again all of it is back (ADR 0108).
     */
    @Test
    void whatWasRecordedIsToldOnlyWhileItIsOn() throws Exception {
        start(true);
        allow(true, Step.TOGETHER);
        jdbc.update("insert into campaign_story_memory (campaign_id, enabled) values (?, true)", campaign);
        run(new TypedCommand.Speak(guide, "Good morning"));
        publish(run(new TypedCommand.AskRomance(guide, Step.INTERESTED)), null, "The silver bell rings while Guide blushes.");
        var port = new PlannerTaskPort();
        var sessions = new ScopedSessions(port, 16);
        var scheduler = new InferenceScheduler(sessions, port, ledger, SchedulerSettings.defaults(), Clock.systemUTC(), () -> 0.5);
        scheduler.recover();
        var summaries = new MemorySummaries(jdbc, manager, MemorySettings.defaults().withPressure(1), Clock.systemUTC());
        var summarizer = new ContinuitySummarizer(jdbc, summaries, assembler, new ContractRunner(scheduler, Clock.systemUTC()));
        summarize(summaries, summarizer, port, "Under the old bridge the two said what they feel.");
        assertTrue(port.seen.getLast().context().toString().contains("like each other"));
        sleep();
        run(new TypedCommand.Speak(guide, "Good morning"));
        UUID asked = run(new TypedCommand.AskRomance(guide, Step.COURTING));
        publish(asked, guide, "My heart is a lantern.");
        // The first scene is old enough to be called back now, and the last one is still one of the latest.
        run(new TypedCommand.Wait(60));
        run(new TypedCommand.Wait(60));
        UUID question = run(new TypedCommand.Speak(guide, "Do you remember the silver bell?"));
        romanceIsTold(retold(question));

        UUID knowing = port.seen.getLast().request().sessionId();
        String allowed = policy(question);
        allow(false, Step.TOGETHER);
        romanceIsWithheld(retold(question).values());
        assertNotEquals(allowed, policy(question), "the narrator would go on with a conversation that knows of it");
        assertEquals(allowed, policy(asked), "a command that tells of it itself belongs to a conversation that may know of it");
        summarize(summaries, summarizer, port, "A quiet day went by.");
        romanceIsWithheld(List.of(port.seen.getLast().context().toString()));
        assertNotEquals(knowing, port.seen.getLast().request().sessionId(), "the summary was asked in a conversation that knows of it");
        assertEquals(1, sessions.status().active(), "the conversation that knows of it is over");
        var without = retold(question);
        romanceIsWithheld(without.values());
        assertTrue(without.get("conversation").contains("A quiet day went by."), without.get("conversation"));

        allow(true, Step.TOGETHER);
        var again = retold(question);
        romanceIsTold(again);
        assertEquals(allowed, policy(question));
        assertTrue(again.get("conversation").contains("A quiet day went by."), again.get("conversation"));
        assertEquals(MemorySummaries.Request.Outcome.UP_TO_DATE, summaries.request(campaign, Audience.PUBLIC).outcome(),
                "no text is written a second time");
    }

    /** The route answers with fixed codes, takes exactly its documented members, and shows on the page's listing. */
    @Test
    void theSettingsRouteAnswersWithFixedCodes() throws Exception {
        start(true);
        String on = "{\"on\":true,\"adult\":true,\"farthest\":\"courting\",\"reserved\":true}";
        assertEquals(204, stored(campaign, on).getStatusCode().value());
        assertEquals(new Romances.Settings(true, Step.COURTING, true), romance().settings());
        assertEquals(204, stored(campaign, on.replace("\"adult\":true", "\"adult\":false").replace("\"on\":true", "\"on\":false"))
                .getStatusCode().value());
        assertFalse(romance().settings().on());
        for (String body : List.of("", "[]", "{}", on.replace("\"adult\":true", "\"adult\":false"), on.replace("courting", "married"),
                on.replace("\"courting\"", "null"), on.replace("\"reserved\":true", "\"reserved\":\"yes\""),
                on.replace("}", ",\"explicit\":true}"), on.replace("\"on\":true,", ""))) {
            code(400, "CAMPAIGN_READ_INPUT_INVALID", stored(campaign, body));
        }
        code(404, "CAMPAIGN_SCOPE_UNAVAILABLE", stored(UUID.randomUUID(), on));
        code(413, "COMMAND_BODY_TOO_LARGE", stored(campaign, on + " ".repeat(600)));
        code(403, "LOCAL_ADMISSION_DENIED", controller.store(new MockHttpServletRequest(), campaign.toString(), adventure.toString()));
        assertFalse(romance().settings().on(), "what is refused stores nothing");
    }

    // ---- helpers --------------------------------------------------------------------------------

    /** Everything the past is told from now, by who is told: the page's journal, the narrator, the guide and a new conversation. */
    private Map<String, String> retold(UUID question) {
        var narration = new NarrationPort.Request(adventure, campaign, question, revision(), 1, UUID.randomUUID(), 0);
        return Map.of("journal", panels.read(owner, adventure, campaign, null, PlayPanels.MAX_EVENT_PAGE).journal().toString(),
                "narrator", assertInstanceOf(NarrationContextAssembler.Assembly.Ready.class, narrator.assemble(narration)).context()
                        .toString(),
                "guide", replies.assemble(narration).orElseThrow().toString(),
                "conversation", assertInstanceOf(ContextAssembler.Assembled.class, assembler.assemble(new ContextAssembler.Request(
                        adventure, campaign, AiRole.NARRATOR, Audience.PUBLIC, null, List.of(), "silver bell", 1_000,
                        ContextBudget.standard(false), "d".repeat(64)))).envelope().json());
    }

    /** The audience policy an operation is narrated under, which decides the conversation it is told in. */
    private String policy(UUID operation) {
        long committed = jdbc.queryForObject("select committed_revision from operation_journal where id = ?", Long.class, operation);
        return assertInstanceOf(NarrationContextAssembler.Assembly.Ready.class, narrator.assemble(new NarrationPort.Request(adventure,
                campaign, operation, committed, 1, UUID.randomUUID(), 0))).context().binding().policyHash();
    }

    /** Each of them has what it can have of the romance: its events, the words of its scenes, and the summary that tells it. */
    private static void romanceIsTold(Map<String, String> told) {
        Map.of("journal", List.of("like each other", "courting"),
                "narrator", List.of("The silver bell rings", "My heart is a lantern"),
                "guide", List.of("like each other", "My heart is a lantern"),
                "conversation", List.of("courting", "The silver bell rings", "Under the old bridge"))
                .forEach((who, words) -> words.forEach(word -> assertTrue(told.get(who).contains(word), who + " lacks " + word + ": "
                        + told.get(who))));
    }

    /** None of these texts has anything of it. */
    private static void romanceIsWithheld(Collection<String> texts) {
        for (String text : texts) {
            for (String word : List.of("like each other", "courting", "The silver bell rings", "My heart is a lantern",
                    "Under the old bridge")) {
                assertFalse(text.contains(word), word + " in " + text);
            }
        }
    }

    /** Have the summary that is due written with these words. */
    private void summarize(MemorySummaries summaries, ContinuitySummarizer summarizer, PlannerTaskPort port, String words) {
        assertEquals(MemorySummaries.Request.Outcome.REQUESTED, summaries.request(campaign, Audience.PUBLIC).outcome());
        port.then(seen -> MemoryContinuityTest.summarized(seen, body -> body.put("summary", words)));
        var processed = summarizer.processNext(UUID.randomUUID()).orElseThrow();
        assertEquals(ContinuitySummarizer.Processed.Outcome.RECORDED, processed.outcome(), String.valueOf(processed.code()));
    }

    /** Publish scripted words for one operation through the real job service, and a plain sentence for the others that wait. */
    private void publish(UUID operation, UUID speaker, String words) {
        var plain = new NarrationPort.Passage(NarrationPort.PassageKind.NARRATION, null, null, "The day goes on.", List.of("event.1"));
        var told = new NarrationPort.Passage(speaker == null ? NarrationPort.PassageKind.NARRATION
                : NarrationPort.PassageKind.CHARACTER_SPEECH, speaker, speaker == null ? null : "Guide", words, List.of("event.1"));
        new PresentationJobService(entities, jdbc, manager, request -> NarrationPort.Result.delivered(new NarrationPort.Publication(
                SupportedLocale.EN, 0, 0, "c".repeat(64), false, List.of(request.operationId().equals(operation) ? told : plain),
                List.of(), null, null, null)), events, scopes).drain(16);
        assertEquals(1, jdbc.queryForObject("select count(*) from narration_publication where operation_id = ?", Integer.class,
                operation));
    }

    private ResponseEntity<?> stored(UUID id, String body) {
        var request = new MockHttpServletRequest();
        request.setAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE, owner);
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        return controller.store(request, id.toString(), adventure.toString());
    }

    private static void code(int status, String code, ResponseEntity<?> answer) {
        assertEquals(status, answer.getStatusCode().value(), code);
        assertEquals(Map.of("code", code), answer.getBody());
    }

    /** Create the campaign and look around once, so the player perceives everybody. */
    private void start(boolean interested) throws Exception {
        UUID revision = register(pack(interested)).revisionId();
        var created = creation.create(owner, adventure, new CampaignCreationService.Request(UUID.randomUUID(), revision, "Campaign",
                SupportedLocale.EN, new CharacterChoices("Player", "surveyor", Map.of(), Map.of(), null, null)));
        campaign = created.campaignId();
        player = created.actorId();
        guide = CreatedNpcs.id(jdbc, campaign, "guide");
        keeper = CreatedNpcs.id(jdbc, campaign, "keeper");
        ranger = CreatedNpcs.id(jdbc, campaign, "ranger");
        run(new TypedCommand.Wait(60));
    }

    private void allow(boolean on, Step farthest) {
        assertEquals(RomanceSettings.Result.STORED, settings.store(owner, adventure, campaign, new Romances.Settings(on, farthest, false),
                true));
    }

    /** What the page offers now, read as the page reads it. */
    private ExplorationOptions.Romance romance() {
        var content = catalogs.pinned(owner, adventure, campaign);
        var snapshot = new TransactionTemplate(manager);
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return snapshot.execute(status -> ExplorationOptions.read(jdbc, campaign, content)).options().romance();
    }

    /** With whom something can be asked or ended: name, standing, step to ask for, and whether it can be ended. */
    private List<String> offered() {
        return romance().people().stream().map(person -> person.name() + " " + person.standing() + " "
                + (person.ask() == null ? "-" : person.ask().token()) + (person.endable() ? " endable" : "")).sorted().toList();
    }

    /** Every answer and ending of the campaign, the oldest first. */
    private List<String> said() {
        return jdbc.queryForList("select case event_type when 'ROMANCE_ENDED' then concat_ws(' ', 'ended', payload ->> 'step', payload ->> "
                + "'present') else concat_ws(' ', payload ->> 'step', payload ->> 'answer', payload ->> 'reason') end from campaign_event "
                + "where campaign_id = ? and event_type in ('ROMANCE_ANSWERED', 'ROMANCE_ENDED') order by sequence", String.class,
                campaign);
    }

    /** What the player's page says is between the two, or null. */
    private String between(UUID person) {
        return panels.read(owner, adventure, campaign, null, 1).bonds().stream().filter(bond -> bond.actorId().equals(person))
                .findFirst().map(PlayPanels.Bond::romance).orElse(null);
    }

    /** What the narrator is told about bonds in the latest commit. */
    private List<String> told() {
        UUID operation = jdbc.queryForObject("select operation_id from campaign_event where campaign_id = ? order by sequence desc limit 1",
                UUID.class, campaign);
        var assembled = assertInstanceOf(NarrationContextAssembler.Assembly.Ready.class, narrator.assemble(new NarrationPort.Request(
                adventure, campaign, operation, revision(), 1, UUID.randomUUID(), 0)));
        return assembled.context().facts().stream()
                .filter(fact -> fact.id().startsWith("scene.bond.")).map(PublicFact::text).toList();
    }

    /** The turning points in the book, the newest first. */
    private List<String> turning() {
        return book.turningPoints(owner, adventure, campaign, null, null, Book.MAX_PART).events().stream().map(Book.Event::statement)
                .toList();
    }

    /** The current trust of somebody in the player. */
    private int value(UUID person) {
        return jdbc.queryForObject("select value_after from relationship_change where campaign_id = ? and holder_actor_id = ? order by "
                + "changed_revision desc, ordinal desc limit 1", Integer.class, campaign, person);
    }

    /** Let a whole day pass, in waits as long as a player's may be. */
    private void sleep() {
        for (int wait = 0; wait < 6; wait++) {
            run(new TypedCommand.Wait(14_400));
        }
    }

    /** Run a player intention end to end at the current revision and require its commit; returns its operation. */
    private UUID run(TypedCommand command) {
        var result = execution.execute(owner, adventure, campaign, new OperationAdmissionService.Command(UUID.randomUUID().toString(),
                revision(), command.type(), command.payload()));
        assertEquals(OperationStatus.COMMITTED, result.operation().status(), command.toString());
        return result.operation().operationId();
    }

    /** A command that is not possible is refused in the same words whatever the reason, and leaves nothing behind. */
    private void refused(TypedCommand command) {
        long before = revision();
        assertEquals(OperationAdmissionFailure.Kind.PREREQUISITE_UNMET, assertThrows(OperationAdmissionFailure.class,
                () -> execution.execute(owner, adventure, campaign, new OperationAdmissionService.Command(UUID.randomUUID().toString(),
                        before, command.type(), command.payload()))).kind());
        assertEquals(before, revision());
    }

    private long revision() {
        return jdbc.queryForObject("select state_revision from campaign where id = ?", Long.class, campaign);
    }

    /** The exploration fixture with three adults; without interest, only the ranger who has none keeps romance rules. */
    private Map<String, byte[]> pack(boolean interested) throws Exception {
        var files = new TreeMap<>(new PackStaging(PackStaging.Limits.standard()).directory(
                Path.of(getClass().getResource("/packs/fantasy-exploration").toURI())).files());
        var interest = Map.of("step", "interested", "atLeast", 5);
        var courting = Map.of("step", "courting", "atLeast", 10, "afterDays", 1);
        var together = Map.of("step", "together", "atLeast", 15, "afterDays", 0);
        files.put("npcs.json", JSON.writeValueAsBytes(Map.of("schemaVersion", 1, "definitions", List.of(
                person("guide", "Guide", interested ? Map.of("dimension", "trust", "endsBelow", 2, "steps",
                        List.of(interest, courting, together)) : null),
                person("keeper", "Keeper", interested ? Map.of("dimension", "trust", "steps", List.of(interest, courting)) : null),
                person("ranger", "Ranger", Map.of("never", true))))));
        @SuppressWarnings("unchecked")
        var manifest = (Map<String, Object>) JSON.readValue(files.get("adventure.json"), Map.class);
        @SuppressWarnings("unchecked")
        var listed = new ArrayList<>((List<Object>) manifest.get("files"));
        listed.add(Map.of("path", "npcs.json", "category", "npcs"));
        manifest.put("files", listed);
        manifest.put("id", "test:romance");
        manifest.put("version", "1.0.0");
        manifest.put("dependencies", List.of());
        manifest.put("modules", List.of(Map.of("id", "relationships"), Map.of("id", "romance")));
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
        return files;
    }

    /** An adult at the trailhead whose trust, -20..20 from 0, rises when spoken to and falls when a promise is broken. */
    private static Map<String, Object> person(String id, String name, Map<String, Object> romance) {
        var bond = new TreeMap<String, Object>(Map.of("dimensions", List.of(Map.of("id", "trust", "min", -20, "max", 20)), "causes",
                List.of(Map.of("on", "spoken-to", "dimension", "trust", "delta", 10),
                        Map.of("on", "promise-broken", "dimension", "trust", "delta", -10))));
        if (romance != null) {
            bond.put("romance", romance);
        }
        return Map.of("id", id, "kind", "npc", "data", Map.of("name", name, "role", "Traveller", "location", "trailhead", "adult", true,
                "relationship", bond));
    }

    /** Register the pack through real ZIP staging and sealing. */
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
