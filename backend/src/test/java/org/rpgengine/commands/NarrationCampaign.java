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
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CampaignEvent;
import org.rpgengine.campaign.CampaignMode;
import org.rpgengine.campaign.EventVisibility;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.identity.OwnerProfile;
import org.rpgengine.inference.contract.NarrationContext;
import org.rpgengine.knowledge.KnowledgeChange;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentDisclosure;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentKind;
import org.rpgengine.narration.NarrationContextAssembler;
import org.rpgengine.presentation.NarrationPort;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * A real campaign whose narrations a suite inspects: {@link RulePackFixture} with described people, a hermit in the grove, a hidden
 * quest and one condition, and the ways to act in it, to commit knowledge and to read what the narrator is told. Subclasses are
 * Spring Boot suites over the disposable database.
 */
abstract class NarrationCampaign {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String HASH = "b".repeat(64);
    @Autowired private CommandExecutionService executions;
    @Autowired private CanonicalCommitService commits;
    @Autowired private MutationLeaseService leases;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private NarrationContextAssembler assembler;
    @Autowired EntityManager entities;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    RulePackFixture.World world;
    /** The recluse, who stands in the grove. */
    UUID hermit;

    /** Build the campaign. */
    @BeforeEach
    void prepare() throws Exception {
        clear();
        UUID owner = Objects.requireNonNull(new TransactionTemplate(manager).execute(status -> {
            var profile = OwnerProfile.create("Owner", Instant.now());
            entities.persist(profile);
            return profile.getId();
        }));
        world = new RulePackFixture(registry, creation, entities, manager).create(owner, files -> {
            peopled(files);
            adjust(files);
        });
        hermit = jdbc.queryForObject("select id from actor where campaign_id = ? and definition_id = 'hermit'", UUID.class,
                world.campaign());
    }

    /** Remove disposable test rows, preserving production constraints and triggers. */
    @AfterEach
    void clear() {
        RulePackFixture.clear(jdbc);
    }

    /**
     * Change the pack the suite plays, after its people and quests are described. The warden, the lurker and the hermit must stay.
     * The default changes nothing.
     *
     * @param files files of the root pack, by path
     */
    void adjust(Map<String, byte[]> files) { }

    /** Describe the people, hide a goal, two facts and a quest, and declare one condition. */
    private static void peopled(Map<String, byte[]> files) {
        put(files, "npcs.json", List.of(
                Map.of("id", "warden", "kind", "npc", "data", Map.of("name", "Warden", "role", "Trail keeper",
                        "description", "Keeps a brass lantern by the gate.", "goals", List.of("Sell the lantern key."),
                        "voice", Map.of("manner", "Slow and careful.", "avoid", "never mind", "address", "voi",
                                "lines", List.of(Map.of("id", "greeting", "text", "Mind the step."))),
                        "persona", Map.of("fears", List.of("Losing the keys in the dark.")),
                        "boundaries", List.of("Will not name who passed before."),
                        "facts", List.of(Map.of("text", "The warden moved the boundary stones.", "visibility", "secret")),
                        "location", "trailhead")),
                Map.of("id", "lurker", "kind", "npc", "data", Map.of("name", "Lurker", "role", "Hidden watcher",
                        "voice", Map.of("manner", "Whispers through the teeth."), "description", "Crouches behind the shelter.", "location", "trailhead", "knowledge", "secret")),
                Map.of("id", "hermit", "kind", "npc", "data", Map.of("name", "Hermit", "role", "Recluse",
                        "location", "grove"))));
        var quests = definitions(files, "quests.json");
        quests.add(Map.of("id", "shadow", "kind", "quest", "data", Map.of("name", "Shadow the player",
                "summary", "Follow the player to the tower.", "visibility", "secret", "initialStatus", "available",
                "objectives", List.of(Map.of("id", "arrive", "description", "Be at the tower.",
                        "when", Map.of("visited", "tower"))),
                "outcomes", List.of(Map.of("id", "arrived", "kind", "success", "when",
                        Map.of("objective", Map.of("quest", "shadow", "id", "arrive")),
                        "settlement", Map.of("consequences", List.of("Somebody was behind you.")))))));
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

    /** Replace one definition file of the pack. */
    static void put(Map<String, byte[]> files, String path, List<Map<String, Object>> definitions) {
        files.put(path, JSON.writeValueAsBytes(Map.of("schemaVersion", 1, "definitions", definitions)));
    }

    /** The background facts of a context, as {@code identity|text}. */
    static List<String> facts(NarrationContext context) {
        return context.facts().stream().map(fact -> fact.id() + "|" + fact.text()).toList();
    }

    /** The context of one committed operation, as its first narration attempt gets it. */
    NarrationContext narrated(OperationAdmissionService.OperationView operation) {
        return assertInstanceOf(NarrationContextAssembler.Assembly.Ready.class, assembler.assemble(new NarrationPort.Request(
                world.adventure(), world.campaign(), operation.operationId(), operation.committedRevision(), 1,
                UUID.randomUUID(), 0))).context();
    }

    /** Execute one player intention at the current revision; it must commit. */
    OperationAdmissionService.OperationView execute(TypedCommand command) {
        var operation = executions.execute(world.owner(), world.adventure(), world.campaign(),
                new OperationAdmissionService.Command(UUID.randomUUID().toString(), revision(), command.type(),
                        command.payload())).operation();
        assertEquals(OperationStatus.COMMITTED, operation.status());
        return operation;
    }

    /** Record one open promise between two people, known to them only. */
    void promise(UUID debtor, UUID creditor, String terms) {
        internal(new KnowledgeChange.Commitment(UUID.randomUUID(), CommitmentKind.PROMISE, debtor, creditor, null, terms, "en",
                true, CommitmentDisclosure.PARTIES, null, 0));
    }

    /** Commit one knowledge change through the trusted commit path. */
    void internal(KnowledgeChange change) {
        long base = revision();
        var operation = Objects.requireNonNull(new TransactionTemplate(manager).execute(status -> {
            var created = CampaignOperation.accept(world.campaign(), UUID.randomUUID().toString(), HASH, "narration-test", base,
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
                            new CampaignEvent.Body("test-narration", 1, 1, "{}"))),
                    List.of(), "{}", false, ResolvedCommit.Preparation.NONE, null, List.of(), List.of(change)));
        } finally {
            leases.release(world.adventure(), world.campaign(), operation.getId(), grant.token());
        }
    }

    /** The campaign's current revision. */
    long revision() {
        return jdbc.queryForObject("select state_revision from campaign where id = ?", Long.class, world.campaign());
    }
}
