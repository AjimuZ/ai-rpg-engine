package org.rpgengine.commands;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.rpgengine.campaign.CampaignCreationService;
import org.rpgengine.campaign.CampaignEvent;
import org.rpgengine.campaign.CampaignMode;
import org.rpgengine.campaign.EventVisibility;
import org.rpgengine.commands.ExplorationOptions.Ability;
import org.rpgengine.commands.ExplorationOptions.Cost;
import org.rpgengine.commands.ExplorationOptions.Destination;
import org.rpgengine.commands.ExplorationOptions.Item;
import org.rpgengine.commands.ExplorationOptions.Person;
import org.rpgengine.commands.ExplorationOptions.Pledge;
import org.rpgengine.commands.ExplorationOptions.Quest;
import org.rpgengine.commands.ExplorationOptions.QuestStep;
import org.rpgengine.commands.ExplorationOptions.Rest;
import org.rpgengine.commands.OperationAdmissionFailure.Kind;
import org.rpgengine.commands.TypedCommand.Promise.Kept;
import org.rpgengine.content.PackRegistry;
import org.rpgengine.knowledge.KnowledgeChange;
import org.rpgengine.rules.WorldClock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real PostgreSQL proof that the listed exploration options are the admission gate's own answer: what is listed is admitted on
 * the same state, what is refused is either absent (places, people, quests and rests) or carries the refusal's category
 * (learned abilities), and reading them works in a read-only snapshot and changes nothing. What can be done with held items is
 * proven by {@code ItemCommandsTest}, and rests, activities and quests over time by {@code ClockCommandsTest}.
 */
@SpringBootTest
class ExplorationOptionsTest {
    private static final String HASH = "b".repeat(64);
    @Autowired private OperationAdmissionService admissions;
    @Autowired private CommandRuleCatalogs catalogs;
    @Autowired private CanonicalCommitService commits;
    @Autowired private MutationLeaseService leases;
    @Autowired private CampaignCreationService creation;
    @Autowired private PackRegistry registry;
    @Autowired private EntityManager entities;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    private RulePackFixture.World world;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    ExplorationOptionsTest() { }

    /** Build the campaign of {@link RulePackFixture}. */
    @BeforeEach
    void prepare() throws Exception {
        clear();
        world = new RulePackFixture(registry, creation, entities, manager).create();
    }

    /** Remove disposable test rows, preserving production constraints and triggers. */
    @AfterEach
    void clear() {
        RulePackFixture.clear(jdbc);
    }

    /** Blocked, secret and unlinked places and a concealed actor are never named; learned abilities carry their refusal. */
    @Test
    void listsWhatThePlayerCouldDoNow() {
        var before = snapshot();
        var options = options();
        assertEquals(new Person(world.player(), "Player"), options.self());
        assertEquals("trailhead", options.location());
        assertEquals(List.of(new Destination("grove", 1_800)), options.destinations());
        assertEquals(List.of(new Person(world.warden(), "Warden")), options.people());
        assertEquals(List.of(new Ability("focus", "single", 1, List.of(new Cost("vigor", 3)), null),
                new Ability("quake", "area", 1, List.of(), Kind.TARGET_ILLEGAL),
                new Ability("rally", "self", 1, List.of(), Kind.PREREQUISITE_UNMET),
                new Ability("steady", "self", 1, List.of(), null),
                new Ability("surge", "self", 1, List.of(), Kind.PREREQUISITE_UNMET),
                new Ability("test:dep#mend", "self", 1, List.of(new Cost("vigor", 1)), Kind.RESOURCE_INSUFFICIENT),
                new Ability("test:dep#steady", "self", 1, List.of(), null),
                new Ability("volley", "multiple", 2, List.of(new Cost("vigor", 9)), Kind.RESOURCE_INSUFFICIENT)),
                options.abilities());
        assertEquals(List.of(new Item(kit(), "kit", 1, false, null, null, true)), options.items());
        // Both packs declare this quest, and a quest needs nothing of its pack's vocabulary, so the dependency's is offered as well.
        assertEquals(List.of(new Quest("survey", QuestStep.ACCEPT), new Quest("test:dep#survey", QuestStep.ACCEPT)), options.quests());
        assertEquals(List.of(new Pledge(world.warden(), true, List.of("survey", "test:dep#survey"), Promises.MAX_DUE)), options.pledges());
        assertEquals(List.of(), options.promises());
        // The dependency's rest restores a resource of its own vocabulary, which the player does not have.
        assertEquals(List.of(new Rest("breath", 600, 0, List.of(new Cost("vigor", 2)))), options.rests());
        assertEquals(List.of(), options.activities(), "this pack has nothing to spend time on");
        assertNull(options.moment(), "this pack has no moment");
        assertEquals(WorldClock.MAX_WAIT_SECONDS, options.maxWaitSeconds());
        assertEquals(before, snapshot());
    }

    /** Each listed option is admitted on the same state, and each refusal equals the one a submission meets. */
    @Test
    void agreesWithAdmission() {
        var options = options();
        var legal = new ArrayList<TypedCommand>();
        options.destinations().forEach(place -> legal.add(new TypedCommand.Move(place.destinationId())));
        options.people().forEach(person -> legal.add(new TypedCommand.Speak(person.actorId(), "Good morning")));
        options.abilities().stream().filter(ability -> ability.blocked() == null)
                .forEach(ability -> legal.add(probe(ability)));
        options.items().stream().filter(Item::giveable).forEach(item -> legal.add(new TypedCommand.TransferItem(
                item.itemInstanceId(), options.people().getFirst().actorId(), item.quantity())));
        options.quests().forEach(quest -> legal.add(quest.step().command(quest.questId())));
        options.rests().forEach(rest -> legal.add(new TypedCommand.Rest(rest.restId())));
        options.pledges().forEach(pledge -> {
            legal.add(promising(pledge, Kept.WORD, null));
            legal.add(promising(pledge, Kept.RETURN, null));
            pledge.quests().forEach(quest -> legal.add(promising(pledge, Kept.QUEST, quest)));
        });
        legal.add(new TypedCommand.Wait(options.maxWaitSeconds()));
        assertEquals(14, legal.size());
        for (TypedCommand command : legal) {
            assertEquals(Optional.empty(), refusal(command), command.toString());
            var admitted = submit(command);
            assertTrue(leases.release(world.adventure(), world.campaign(), admitted.operation().operationId(),
                    admitted.lease().token()));
        }
        var refused = new ArrayList<TypedCommand>(List.of(new TypedCommand.Move("ridge"), new TypedCommand.Move("cellar"),
                new TypedCommand.Move("tower"), new TypedCommand.Speak(world.lurker(), "Who is there?"),
                new TypedCommand.Speak(world.player(), "Hello"), new TypedCommand.UseAbility("ward", List.of()),
                new TypedCommand.UseItem(kit(), List.of()), new TypedCommand.EquipItem(kit()),
                new TypedCommand.TransferItem(kit(), world.lurker(), 1), new TypedCommand.SuspendQuest("survey"),
                new TypedCommand.Rest("test:dep#dep-breath"), new TypedCommand.ReleasePromise(UUID.randomUUID()),
                promising(options.pledges().getFirst(), Kept.QUEST, "nothing"),
                new TypedCommand.Wait(options.maxWaitSeconds() + 1)));
        options.abilities().stream().filter(ability -> ability.blocked() != null)
                .forEach(ability -> refused.add(probe(ability)));
        for (TypedCommand command : refused) {
            var kind = assertThrows(OperationAdmissionFailure.class, () -> submit(command)).kind();
            assertEquals(Optional.of(kind), refusal(command), command.toString());
        }
        for (Ability ability : options.abilities()) {
            assertEquals(Optional.ofNullable(ability.blocked()), refusal(probe(ability)), ability.abilityId());
        }
    }

    /** A concealed place or person appears only once a true claim about it is common knowledge. */
    @Test
    void namesAConcealedSubjectOnlyAfterItsReveal() {
        reveal("location:cellar", "actor:" + world.lurker());
        var options = options();
        assertEquals(List.of(new Destination("cellar", 0), new Destination("grove", 1_800)), options.destinations());
        assertEquals(Set.of(new Person(world.warden(), "Warden"), new Person(world.lurker(), "Lurker")),
                Set.copyOf(options.people()));
        assertEquals(Optional.empty(), refusal(new TypedCommand.Move("cellar")));
        assertEquals(Optional.empty(), refusal(new TypedCommand.Speak(world.lurker(), "I see you")));
    }

    /** Without a known location nothing is reachable and nobody is perceived or given to, but the rest remains. */
    @Test
    void aPlayerWithoutALocationStillHasAbilitiesAndTime() {
        jdbc.update("update actor set location_id = null, row_version = row_version + 1 where id = ?", world.player());
        var options = options();
        assertNull(options.location());
        assertEquals(List.of(), options.destinations());
        assertEquals(List.of(), options.people());
        assertEquals(8, options.abilities().size());
        assertEquals(List.of(new Item(kit(), "kit", 1, false, null, null, false)), options.items());
        assertEquals(List.of(new Quest("survey", QuestStep.ACCEPT), new Quest("test:dep#survey", QuestStep.ACCEPT)), options.quests());
        assertEquals(WorldClock.MAX_WAIT_SECONDS, options.maxWaitSeconds());
    }

    /** A use that creates units for every target is listed with the number of targets the gate still admits. */
    @Test
    void limitsTargetsByTheUnitsOneActionMayCreate() {
        assertEquals(8, ExplorationOptions.reach(creating(0)));
        assertEquals(8, ExplorationOptions.reach(creating(8)));
        assertEquals(7, ExplorationOptions.reach(creating(9)));
        assertEquals(1, ExplorationOptions.reach(creating(64)));
        // Too many units for a single target: the use itself is refused, so the limit stays a legal number.
        assertEquals(1, ExplorationOptions.reach(creating(99)));
    }

    /** An ability for up to eight targets that creates this many units for each of them. */
    private static CommandRuleCatalog.Ability creating(int units) {
        return new CommandRuleCatalog.Ability("test:rules", List.of(), Set.of(), Map.of(), "multiple", 8, units == 0 ? List.of()
                : List.of(new EffectProgram.CreateItem("post", "targets", "kit", units)));
    }

    /** When nobody may act the reading says why, with the category a submission would meet. */
    @Test
    void explainsWhyThereAreNoOptions() {
        var wait = new TypedCommand.Wait(60);
        assertEquals(Kind.DEPENDENCIES_MISSING, unavailable(CommandRuleCatalogs.Content.PAUSED));
        assertEquals(Optional.of(Kind.DEPENDENCIES_MISSING), refusal(CommandRuleCatalogs.Content.PAUSED, wait));
        assertEquals(Kind.CONTENT_UNAVAILABLE, unavailable(CommandRuleCatalogs.Content.UNAVAILABLE));
        jdbc.update("update campaign set pending_decision = '{\"kind\":\"unknown\"}'::jsonb, row_version = row_version + 1 "
                + "where id = ?", world.campaign());
        assertEquals(Kind.DECISION_UNAVAILABLE, unavailable(pinned()));
        assertEquals(Optional.of(Kind.DECISION_UNAVAILABLE), refusal(wait));
        jdbc.update("update campaign set mode = 'ENCOUNTER', row_version = row_version + 1 where id = ?", world.campaign());
        assertEquals(Kind.MODE_ILLEGAL, unavailable(pinned()));
        assertEquals(Kind.MODE_ILLEGAL, assertThrows(OperationAdmissionFailure.class, () -> submit(wait)).kind());
        assertThrows(IllegalArgumentException.class, () -> refusal(new TypedCommand.EndActivation()));
    }

    /** The promise one pledge offers, with the longest time it allows. */
    private static TypedCommand promising(Pledge pledge, Kept kept, String quest) {
        return new TypedCommand.Speak(pledge.actorId(), "I give you my word.", null,
                new TypedCommand.Promise(kept, quest, pledge.maxSeconds()));
    }

    /** The use that decides {@code blocked}: the player alone, or nobody for a self ability. */
    private TypedCommand.UseAbility probe(Ability ability) {
        return new TypedCommand.UseAbility(ability.abilityId(),
                ability.targetPolicy().equals("self") ? List.of() : List.of(world.player()));
    }

    /** The one item the player starts with. */
    private UUID kit() {
        return jdbc.queryForObject("select id from item_instance where campaign_id = ? and actor_id = ?", UUID.class,
                world.campaign(), world.player());
    }

    private ExplorationOptions.Options options() {
        var content = pinned();
        var reading = snapshotRead(() -> ExplorationOptions.read(jdbc, world.campaign(), content));
        assertNull(reading.unavailable());
        return reading.options();
    }

    private Kind unavailable(CommandRuleCatalogs.Content content) {
        var reading = snapshotRead(() -> ExplorationOptions.read(jdbc, world.campaign(), content));
        assertNull(reading.options());
        return reading.unavailable();
    }

    private Optional<Kind> refusal(TypedCommand command) {
        return refusal(pinned(), command);
    }

    private Optional<Kind> refusal(CommandRuleCatalogs.Content content, TypedCommand command) {
        return snapshotRead(() -> ExplorationOptions.refusal(jdbc, world.campaign(), content, command));
    }

    /** The catalog is loaded before the snapshot opens, as every caller must do. */
    private CommandRuleCatalogs.Content pinned() {
        return catalogs.pinned(world.owner(), world.adventure(), world.campaign());
    }

    /** Run a read as its callers do: one read-only repeatable-read snapshot, where any write or row lock would fail. */
    private <T> T snapshotRead(Supplier<T> read) {
        var snapshot = new TransactionTemplate(manager);
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return snapshot.execute(status -> read.get());
    }

    /** Submit one command at the campaign's current revision across the real admission transaction. */
    private OperationAdmissionService.Admission submit(TypedCommand command) {
        return admissions.submit(world.owner(), world.adventure(), world.campaign(), new OperationAdmissionService.Command(
                UUID.randomUUID().toString(), revision(), command.type(), command.payload()));
    }

    private long revision() {
        return jdbc.queryForObject("select state_revision from campaign where id = ?", Long.class, world.campaign());
    }

    /** Commit true, commonly known claims that the subjects exist, through the trusted commit path. */
    private void reveal(String... subjects) {
        long base = revision();
        var operation = new TransactionTemplate(manager).execute(status -> {
            var created = CampaignOperation.accept(world.campaign(), UUID.randomUUID().toString(), HASH, "options-test",
                    base, Instant.now());
            created.transitionTo(OperationStatus.PLANNING, Instant.now());
            created.transitionTo(OperationStatus.VALIDATING, Instant.now());
            entities.persist(created);
            return created;
        });
        long version = jdbc.queryForObject("select operation_version from operation_journal where id = ?", Long.class,
                operation.getId());
        var grant = leases.acquire(world.adventure(), world.campaign(), operation.getId(), operation.getId(),
                Duration.ofSeconds(60));
        var claims = new ArrayList<KnowledgeChange>();
        for (String subject : subjects) {
            claims.add(new KnowledgeChange.Claim(UUID.randomUUID(), subject, KnowledgeChange.Predicate.EXISTS, null, null,
                    null, null, null, KnowledgeChange.Disclosure.COMMON, KnowledgeChange.Truth.TRUE, null, 0));
        }
        commits.commit(new ResolvedCommit(new ResolvedCommit.Context(world.adventure(), world.campaign(), operation.getId(),
                world.revision(), HASH, base, version, grant.token()),
                new ResolvedCommit.WorldChange(false, 0, CampaignMode.EXPLORATION, null), List.of(),
                List.of(new ResolvedCommit.Event(null, null, EventVisibility.INTERNAL,
                        new CampaignEvent.Body("test-reveal", 1, 1, "{}"))),
                List.of(), "{}", false, ResolvedCommit.Preparation.NONE, null, List.of(), claims));
    }

    /** Exact rows of every table a command could touch. */
    private Map<String, String> snapshot() {
        return List.of("campaign", "actor", "actor_resource", "character_state", "learned_ability", "operation_journal",
                "campaign_mutation_lease", "campaign_event", "operation_random_draw", "knowledge_claim").stream()
                .collect(Collectors.toMap(table -> table, table -> jdbc.queryForObject("select coalesce(jsonb_agg("
                        + "to_jsonb(t) order by to_jsonb(t)::text), '[]'::jsonb)::text from " + table + " t", String.class),
                        (first, second) -> first, LinkedHashMap::new));
    }
}
