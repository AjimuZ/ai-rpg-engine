package org.rpgengine.commands;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CampaignEvent;
import org.rpgengine.campaign.CampaignMode;
import org.rpgengine.campaign.EventVisibility;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.identity.OwnerProfile;
import org.rpgengine.inference.contract.KnownActor;
import org.rpgengine.inference.contract.NarrationContext;
import org.rpgengine.knowledge.KnowledgeChange;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentDisclosure;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentKind;
import org.rpgengine.narration.NarrationContextAssembler;
import org.rpgengine.presentation.NarrationPort;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * Real PostgreSQL proof of what the narrator is told about the scene (P22.2, ADR 0073), over a campaign of a sealed pack: the
 * place, the people the player perceives, what is open between them and the quests under way enter as background facts, and
 * everybody perceived may speak. A concealed person, a hidden quest, goals, authored secrets, promises between others and
 * people only reported here never enter. Wording and budget are proven by {@code SceneCardTest}.
 */
@SpringBootTest
class NarrationSceneTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String HASH = "b".repeat(64);
    /** Text no narration may ever receive: a goal, authored facts, a hidden quest and everything about the concealed lurker. */
    private static final List<String> SECRETS = List.of("Sell the lantern key", "moved the boundary stones", "Shadow the player",
            "Follow the player to the tower", "Lurker", "Hidden watcher", "Crouches behind the shelter");
    @Autowired private CommandExecutionService executions;
    @Autowired private CanonicalCommitService commits;
    @Autowired private MutationLeaseService leases;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private NarrationContextAssembler assembler;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private RulePackFixture.World world;
    private UUID hermit;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    NarrationSceneTest() { }

    /** Build the campaign of {@link RulePackFixture} with described people, a hermit in the grove, a hidden quest and a condition. */
    @BeforeEach
    void prepare() throws Exception {
        clear();
        UUID owner = Objects.requireNonNull(new TransactionTemplate(manager).execute(status -> {
            var profile = OwnerProfile.create("Owner", Instant.now());
            entities.persist(profile);
            return profile.getId();
        }));
        world = new RulePackFixture(registry, creation, entities, manager).create(owner, NarrationSceneTest::peopled);
        hermit = jdbc.queryForObject("select id from actor where campaign_id = ? and definition_id = 'hermit'", UUID.class,
                world.campaign());
    }

    /** Remove disposable test rows, preserving production constraints and triggers. */
    @AfterEach
    void clear() {
        RulePackFixture.clear(jdbc);
    }

    /** The whole card of one ordinary moment, and nothing the player may not know. */
    @Test
    void tellsThePlaceThePeopleAndWhatIsOpenBetweenThem() {
        execute(new TypedCommand.AcceptQuest("survey"));
        assertEquals("active", jdbc.queryForObject("select status from quest_state where campaign_id = ? and quest_id = 'shadow'",
                String.class, world.campaign()), "the hidden quest is under way, so its absence below is a decision");
        jdbc.update("insert into actor_condition (campaign_id, actor_id, condition_id, stacks, remaining_rounds, "
                + "applied_revision, updated_revision) values (?, ?, 'chilled', 1, 3, 0, 0)", world.campaign(), world.player());
        promise(world.warden(), world.player(), "I will show you the ford before dusk.");
        promise(world.player(), hermit, "I will bring salt to the grove.");
        promise(world.lurker(), world.player(), "I will not follow you.");
        promise(world.warden(), world.lurker(), "I will leave the gate open.");
        var context = narrated(execute(new TypedCommand.Speak(world.warden(), "Good evening")));
        assertEquals(List.of("scene.place|Place: Mosslight Trailhead.",
                "scene.place.about|About the place: A footpath leaves a public shelter beneath bright leaves.",
                "scene.time|World time: day 1, night.", "scene.person.1|Present: Warden, Trail keeper.",
                "scene.person.1.about|About Warden: Keeps a brass lantern by the gate.",
                "scene.promise.1|Open promise of Warden to Player: \"I will show you the ford before dusk.\".",
                "scene.quest.1|Quest under way: Find the Waystone.", "scene.conditions|Conditions of Player: Chilled."),
                facts(context));
        assertEquals(List.of(new KnownActor(world.warden(), "Warden")), context.speakers());
        assertNothingSecret(context);
        String all = context.toString();
        for (String absent : List.of("salt to the grove", "not follow you", "leave the gate open", "Hermit")) {
            assertFalse(all.contains(absent), absent);
        }
    }

    /** Whoever the player perceives may speak without being addressed, and the scene follows the player. */
    @Test
    void whoeverIsPresentMaySpeakWhereverThePlayerIs() {
        promise(world.warden(), world.player(), "I will show you the ford before dusk.");
        promise(world.player(), hermit, "I will bring salt to the grove.");
        assertEquals(List.of(new KnownActor(world.warden(), "Warden")),
                narrated(execute(new TypedCommand.Wait(60))).speakers());
        var grove = narrated(execute(new TypedCommand.Move("grove")));
        assertEquals(List.of(new KnownActor(hermit, "Hermit")), grove.speakers());
        assertEquals(List.of("scene.place|Place: Lantern Grove.",
                "scene.place.about|About the place: Pale flowers surround a weathered waystone.",
                "scene.time|World time: day 1, night.", "scene.person.1|Present: Hermit, Recluse.",
                "scene.promise.1|Open promise of Player to Hermit: \"I will bring salt to the grove.\"."), facts(grove));
        assertNothingSecret(grove);
    }

    /** A concealed person enters by name once it is revealed; what the pack keeps secret about it stays out. */
    @Test
    void aConcealedPersonEntersByNameOnlyAfterItsReveal() {
        internal(new KnowledgeChange.Claim(UUID.randomUUID(), "actor:" + world.lurker(), KnowledgeChange.Predicate.EXISTS, null,
                null, null, null, null, KnowledgeChange.Disclosure.COMMON, KnowledgeChange.Truth.TRUE, null, 0));
        var context = narrated(execute(new TypedCommand.Wait(60)));
        assertEquals(List.of(new KnownActor(world.lurker(), "Lurker"), new KnownActor(world.warden(), "Warden")),
                context.speakers());
        assertEquals("scene.person.1|Present: Lurker.", facts(context).get(3));
        for (String secret : SECRETS) {
            assertEquals(secret.equals("Lurker"), context.toString().contains(secret), secret);
        }
    }

    /** Somebody only reported to be here is not present and does not speak. */
    @Test
    void aReportIsNotPresence() {
        var operation = execute(new TypedCommand.Wait(60));
        jdbc.update("insert into actor_sighting (campaign_id, observer_actor_id, subject_actor_id, location_id, acquisition, "
                + "informant_actor_id, observed_revision, observed_world_time, observed_event_sequence) select campaign_id, "
                + "observer_actor_id, ?, location_id, 'TOLD', subject_actor_id, observed_revision, observed_world_time, "
                + "observed_event_sequence from actor_sighting where campaign_id = ? and observer_actor_id = ? and "
                + "subject_actor_id = ?", hermit, world.campaign(), world.player(), world.warden());
        assertEquals(List.of(new KnownActor(world.warden(), "Warden")), narrated(operation).speakers());
    }

    /** The scene is the present one, so an action narrated after a later one has its own events and no scene. */
    @Test
    void anEarlierActionIsNarratedWithoutTheLaterScene() {
        var spoken = execute(new TypedCommand.Speak(world.warden(), "Good evening"));
        execute(new TypedCommand.Move("grove"));
        var context = narrated(spoken);
        assertEquals(List.of(), context.facts());
        assertEquals(List.of(new KnownActor(world.warden(), "Warden")), context.speakers());
        assertEquals(1, context.events().size());
    }

    /** An Italian campaign is told the scene in Italian, and which texts the pack has only in English. */
    @Test
    void anItalianCampaignIsToldInItalian() {
        jdbc.update("update presentation_campaign_settings set narrative_locale = 'it', locale_revision = locale_revision + 1, "
                + "updated_at = now(), row_version = row_version + 1 where campaign_id = ?", world.campaign());
        execute(new TypedCommand.AcceptQuest("survey"));
        assertEquals(List.of("scene.place|Luogo: Inizio del sentiero di Mosslight.",
                "scene.place.about|Descrizione del luogo: Un sentiero parte da un riparo pubblico sotto un fogliame luminoso.",
                "scene.time|Tempo del mondo: giorno 1, notte.",
                "scene.person.1|Presente: Warden, Trail keeper (testo in inglese).",
                "scene.person.1.about|Descrizione di Warden (testo in inglese): Keeps a brass lantern by the gate.",
                "scene.quest.1|Missione in corso: Trova la pietra segnavia."),
                facts(narrated(execute(new TypedCommand.Wait(60)))));
    }

    /** Describe the people, hide a goal, two facts and a quest, and declare one condition. */
    private static void peopled(Map<String, byte[]> files) {
        put(files, "npcs.json", List.of(
                Map.of("id", "warden", "kind", "npc", "data", Map.of("name", "Warden", "role", "Trail keeper",
                        "description", "Keeps a brass lantern by the gate.", "goals", List.of("Sell the lantern key."),
                        "facts", List.of(Map.of("text", "The warden moved the boundary stones.", "visibility", "secret")),
                        "location", "trailhead")),
                Map.of("id", "lurker", "kind", "npc", "data", Map.of("name", "Lurker", "role", "Hidden watcher",
                        "description", "Crouches behind the shelter.", "location", "trailhead", "knowledge", "secret")),
                Map.of("id", "hermit", "kind", "npc", "data", Map.of("name", "Hermit", "role", "Recluse",
                        "location", "grove"))));
        var quests = definitions(files, "quests.json");
        quests.add(Map.of("id", "shadow", "kind", "quest", "data", Map.of("name", "Shadow the player",
                "summary", "Follow the player to the tower.", "visibility", "secret", "initialStatus", "available",
                "objectives", List.of(Map.of("id", "arrive", "description", "Be at the tower.",
                        "when", Map.of("visited", "tower"))),
                "outcomes", List.of(Map.of("id", "arrived", "kind", "success", "when",
                        Map.of("objective", Map.of("quest", "shadow", "id", "arrive")),
                        "settlement", Map.of("consequences", List.of("Somebody was behind you."))))))));
        put(files, "quests.json", quests);
        put(files, "conditions.json", List.of(Map.of("id", "chilled", "kind", "condition", "data", Map.of("name", "Chilled",
                "description", "Cold to the bone.", "stacking", "refresh", "durationRounds", 3))));
        @SuppressWarnings("unchecked")
        Map<String, Object> manifest = JSON.readValue(files.get("adventure.json"), Map.class);
        @SuppressWarnings("unchecked")
        var listed = new java.util.ArrayList<>((List<Object>) manifest.get("files"));
        listed.add(Map.of("path", "conditions.json", "category", "conditions"));
        manifest.put("files", listed);
        files.put("adventure.json", JSON.writeValueAsBytes(manifest));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> definitions(Map<String, byte[]> files, String path) {
        return new java.util.ArrayList<>((List<Map<String, Object>>) JSON.readValue(files.get(path), Map.class)
                .get("definitions"));
    }

    private static void put(Map<String, byte[]> files, String path, List<Map<String, Object>> definitions) {
        files.put(path, JSON.writeValueAsBytes(Map.of("schemaVersion", 1, "definitions", definitions)));
    }

    private static void assertNothingSecret(NarrationContext context) {
        for (String secret : SECRETS) {
            assertFalse(context.toString().contains(secret), secret);
        }
    }

    private static List<String> facts(NarrationContext context) {
        return context.facts().stream().map(fact -> fact.id() + "|" + fact.text()).toList();
    }

    /** The context of one committed operation, as its first narration attempt gets it. */
    private NarrationContext narrated(OperationAdmissionService.OperationView operation) {
        return assertInstanceOf(NarrationContextAssembler.Assembly.Ready.class, assembler.assemble(new NarrationPort.Request(
                world.adventure(), world.campaign(), operation.operationId(), operation.committedRevision(), 1,
                UUID.randomUUID(), 0))).context();
    }

    /** Execute one player intention at the current revision; it must commit. */
    private OperationAdmissionService.OperationView execute(TypedCommand command) {
        var operation = executions.execute(world.owner(), world.adventure(), world.campaign(),
                new OperationAdmissionService.Command(UUID.randomUUID().toString(), revision(), command.type(),
                        command.payload())).operation();
        assertEquals(OperationStatus.COMMITTED, operation.status());
        return operation;
    }

    /** Record one open promise between two people, known to them only. */
    private void promise(UUID debtor, UUID creditor, String terms) {
        internal(new KnowledgeChange.Commitment(UUID.randomUUID(), CommitmentKind.PROMISE, debtor, creditor, null, terms, "en",
                true, CommitmentDisclosure.PARTIES, null, 0));
    }

    /** Commit one knowledge change through the trusted commit path. */
    private void internal(KnowledgeChange change) {
        long base = revision();
        var operation = Objects.requireNonNull(new TransactionTemplate(manager).execute(status -> {
            var created = CampaignOperation.accept(world.campaign(), UUID.randomUUID().toString(), HASH, "scene-test", base,
                    Instant.now());
            created.transitionTo(OperationStatus.PLANNING, Instant.now());
            created.transitionTo(OperationStatus.VALIDATING, Instant.now());
            entities.persist(created);
            return created;
        }));
        long version = jdbc.queryForObject("select operation_version from operation_journal where id = ?", Long.class,
                operation.getId());
        var grant = leases.acquire(world.adventure(), world.campaign(), operation.getId(), operation.getId(),
                Duration.ofSeconds(60));
        try {
            commits.commit(new ResolvedCommit(new ResolvedCommit.Context(world.adventure(), world.campaign(),
                    operation.getId(), world.revision(), HASH, base, version, grant.token()),
                    new ResolvedCommit.WorldChange(false, 0, CampaignMode.EXPLORATION, null), List.of(),
                    List.of(new ResolvedCommit.Event(null, null, EventVisibility.INTERNAL,
                            new CampaignEvent.Body("test-scene", 1, 1, "{}"))),
                    List.of(), "{}", false, ResolvedCommit.Preparation.NONE, null, List.of(), List.of(change)));
        } finally {
            leases.release(world.adventure(), world.campaign(), operation.getId(), grant.token());
        }
    }

    private long revision() {
        return jdbc.queryForObject("select state_revision from campaign where id = ?", Long.class, world.campaign());
    }
}
