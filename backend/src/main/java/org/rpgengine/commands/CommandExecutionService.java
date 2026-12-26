package org.rpgengine.commands;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import org.rpgengine.combat.CombatReplyQueue;
import org.rpgengine.combat.CombatTactics;
import org.rpgengine.combat.CombatTacticsSource;
import org.rpgengine.combat.EncounterWriter;
import org.rpgengine.inventory.InventoryModel;
import org.rpgengine.knowledge.KnownNames;
import org.rpgengine.progression.ProgressionRules;
import org.rpgengine.progression.ProgressionStore;
import org.rpgengine.quests.QuestStore;
import org.rpgengine.quests.SocialFacts;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Local execution of registered player intentions (P07.4): admission, deterministic
 * calculation, durable draws and one canonical commit, with every outcome recorded in the
 * operation journal. It runs in the caller's thread with no network client or background
 * worker; narration becomes a durable post-commit presentation job that the presentation
 * worker settles later (P07.5).
 *
 * <p>Since P12.3-B.2 a tactical intention resolves with the tactics of a {@link CombatTacticsSource}, which may ask a runtime
 * for the choices of non-player participants when the owner enabled it. That wait happens in the resolve step, outside every
 * transaction and lock, it is bounded far below the lease, and it always ends in a decision: a runtime that is off, slow or
 * wrong leaves those activations to the scheduler's fixed tactic, never the operation without a result.
 *
 * <p>Since P12.4-C.1 every committed tactical intention is announced to a {@link CombatReplyQueue}, which may let the addressed
 * participant answer later. The operation has its result by then, so nothing the queue does can change or delay it.
 *
 * <p>Since P10.3 the prepare step also reads the stored quest rows and the player's visits when the pinned
 * content has quests, so the resolver can run the quest engine over the facts the command produces, and the
 * commit writes quest rows and one-time reward settlements beside the events that announce them.
 *
 * <p>Since P11.1 the prepare step also reads the player's worn items, and an {@code ENGAGE} commit stores the frozen
 * encounter beside the event that announces it. Since P11.2 a tactical intention reads the active encounter's
 * tactical state in the same prepare transaction, and its commit writes the scheduler's progress.
 *
 * <p>Since P13.2-C.5 an {@code ENGAGE} that names a prepared fight reads its stored plan in the prepare transaction, and the
 * resolver enters that fight only when it still freezes to the definition the plan was admitted with (ADR 0065).
 *
 * <p>Since P10.2 the same pipeline executes the item commands: the prepare step also reads every
 * participant's item stacks, and the commit applies the resolved {@link org.rpgengine.inventory.ItemPlan}.
 *
 * <p>Since P13.6-C the prepare step also reads the player's advancement record and the rewards already paid when the pinned
 * content declares progression, and the commit applies the experience the intention earned.
 *
 * <p>Sequence for a fresh request, each step its own bounded transaction:
 * <ol>
 *   <li>{@link OperationAdmissionService#submit} journals the operation as ACCEPTED and grants
 *       the campaign mutation lease atomically (or replays/rejects without writes).</li>
 *   <li><em>Prepare</em> locks campaign then journal, moves the operation to VALIDATING, re-runs
 *       {@link CommandSemantics} and {@link CommandRules} on current rows and reads a detached
 *       snapshot. A rule failure here commits REJECTED and releases the lease.</li>
 *   <li>{@link LocalActionResolver} calculates the effects; every die reserves one durable draw
 *       through {@link RandomDrawService}, which commits each reservation independently.</li>
 *   <li>{@link CanonicalCommitService#commit} rechecks revision, lease, typed evidence, semantics
 *       and rules, applies every effect, writes events, receipt and outbox, and releases the lease.</li>
 * </ol>
 * After durable admission an execution failure is never reported as "nothing happened": a rule
 * failure at commit records REJECTED, any other failure records FAILED_BEFORE_COMMIT, and the
 * lease is released in both cases. Reserved draws always survive, bound to that operation, so a
 * later diagnosis can see them and the operation can never be re-resolved with new values.
 * If even that bookkeeping fails, the original error propagates and the lease expiry plus
 * admission cleanup or startup reconciliation move the operation to FAILED_BEFORE_COMMIT.
 *
 * <p>A matching retry only replays: it returns the stored status and receipt and never resumes
 * or re-executes an earlier attempt, because the admission journal intentionally stores the
 * payload hash and not the payload.
 *
 * <p>Cancellation (P07.5, {@link OperationCancellationService}) races these steps under the
 * campaign lock. When it wins, the operation is CANCELLED and its permit fenced, so the next
 * prepare, draw or commit here fails its status/version/lease check; the bookkeeping above then
 * leaves the terminal status untouched and this method reports CANCELLED. When the commit wins,
 * this method reports the commit. Every status change is announced on the public stream by the
 * journal trigger, never by this class.
 */
@Service
public class CommandExecutionService {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final System.Logger LOG = System.getLogger(CommandExecutionService.class.getName());

    private final OperationAdmissionService admissions;
    private final CommandRuleCatalogs catalogs;
    private final RandomDrawService draws;
    private final CanonicalCommitService commits;
    private final EntityManager entities;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final CombatTacticsSource tactics;
    private final CombatReplyQueue replies;

    /**
     * Command pipeline whose non-player participants always use the scheduler's fixed tactic and never answer.
     *
     * @param admissions durable admission and status lookup
     * @param catalogs pinned rule-fact loader used outside locks
     * @param draws durable draw reservation
     * @param commits canonical commit boundary
     * @param entities JPA context for journal transitions
     * @param jdbc JDBC access joined to the bounded transactions
     * @param manager shared transaction manager
     */
    public CommandExecutionService(OperationAdmissionService admissions, CommandRuleCatalogs catalogs,
            RandomDrawService draws, CanonicalCommitService commits, EntityManager entities, JdbcTemplate jdbc,
            PlatformTransactionManager manager) {
        this(admissions, catalogs, draws, commits, entities, jdbc, manager, CombatTacticsSource.FIXED, CombatReplyQueue.NONE);
    }

    /**
     * Wire the command pipeline; missing infrastructure fails application startup.
     *
     * @param admissions durable admission and status lookup
     * @param catalogs pinned rule-fact loader used outside locks
     * @param draws durable draw reservation
     * @param commits canonical commit boundary
     * @param entities JPA context for journal transitions
     * @param jdbc JDBC access joined to the bounded transactions
     * @param manager shared transaction manager
     * @param tactics who decides for the non-player participants of a fight
     * @param replies who is told of every committed step of a fight
     */
    @Autowired
    public CommandExecutionService(OperationAdmissionService admissions, CommandRuleCatalogs catalogs,
            RandomDrawService draws, CanonicalCommitService commits, EntityManager entities, JdbcTemplate jdbc,
            PlatformTransactionManager manager, CombatTacticsSource tactics, CombatReplyQueue replies) {
        this.admissions = Objects.requireNonNull(admissions, "admissions");
        this.catalogs = Objects.requireNonNull(catalogs, "catalogs");
        this.draws = Objects.requireNonNull(draws, "draws");
        this.commits = Objects.requireNonNull(commits, "commits");
        this.entities = Objects.requireNonNull(entities, "entities");
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.tactics = Objects.requireNonNull(tactics, "tactics");
        this.replies = Objects.requireNonNull(replies, "replies");
        transaction = new TransactionTemplate(Objects.requireNonNull(manager, "manager"));
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setTimeout(10);
    }

    /**
     * Admit and locally resolve one command, or replay an earlier identical request.
     *
     * @param owner locally admitted owner
     * @param adventure adventure that must own the campaign
     * @param campaign target campaign
     * @param command structurally validated envelope
     * @return final operation view (COMMITTED, REJECTED, FAILED_BEFORE_COMMIT or CANCELLED for a
     *         fresh request; the stored progress for a replay) and the player-safe receipt when committed
     * @throws OperationAdmissionFailure for admission outcomes; nothing was journaled
     * @throws IllegalArgumentException if the command cannot be canonicalized within bounds
     * @throws IllegalStateException if called inside an ambient transaction
     * @throws RuntimeException storage failures that also prevented recording the outcome
     */
    public Execution execute(UUID owner, UUID adventure, UUID campaign, OperationAdmissionService.Command command) {
        var admission = admissions.submit(owner, adventure, campaign, command);
        UUID operation = admission.operation().operationId();
        if (admission.replayed()) {
            return current(owner, adventure, campaign, operation, true);
        }
        var token = admission.lease().token();
        try {
            // Rebuild typed evidence from the same canonical bytes admission hashed.
            var intent = CommandIntent.from(owner, command);
            var content = catalogs.preload(owner, adventure, campaign, intent.command().type());
            Prepared prepared = Objects.requireNonNull(transaction.execute(status ->
                    prepare(owner, adventure, campaign, operation, token, intent, content)));
            if (prepared.context() != null) {
                var context = prepared.context();
                var assistance = intent.command() instanceof TypedCommand.Tactical
                        ? tactics.open(adventure, campaign, operation) : CombatTactics.FIXED;
                var resolution = LocalActionResolver.resolve(intent.command(), prepared.snapshot(), prepared.catalog(),
                        (ordinal, sides) -> draws.reserve(context, ordinal, sides).value(), assistance);
                var committed = commits.commit(new ResolvedCommit(context, resolution.world(), resolution.resources(),
                        resolution.events(), resolution.rewards(), resolution.receiptDetails(), true,
                        new ResolvedCommit.Preparation(resolution.queryScopes(), List.of()), intent,
                        resolution.placements(), resolution.knowledge(), resolution.items(), resolution.quests(),
                        resolution.conditions(), resolution.encounter(), resolution.progress(), resolution.recipe(),
                        resolution.lives(), resolution.advancement()));
                if (intent.command() instanceof TypedCommand.Tactical tactical) {
                    announce(adventure, campaign, operation, committed.stateRevision(), tactical);
                }
            }
        } catch (OperationAdmissionFailure rejected) {
            // Current state changed after admission in a way the rules refuse; nothing was applied.
            settle(adventure, campaign, operation, token, OperationStatus.REJECTED, null);
        } catch (RuntimeException failure) {
            settle(adventure, campaign, operation, token, OperationStatus.FAILED_BEFORE_COMMIT, failure);
        }
        return current(owner, adventure, campaign, operation, false);
    }

    /**
     * Tell the reply queue of a committed step. The operation has its result, so a failure is logged here and must not reach the
     * handling of a failed operation.
     */
    private void announce(UUID adventure, UUID campaign, UUID operation, long revision, TypedCommand.Tactical step) {
        try {
            replies.committed(adventure, campaign, operation, revision, step.intent());
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "operation " + operation + " committed and gets no combat reply: "
                    + failure.getClass().getName());
        }
    }

    /**
     * Read one operation's status and, once committed, its player-safe receipt. Read-only;
     * foreign and missing identities are indistinguishable.
     *
     * @throws OperationAdmissionFailure {@code SCOPE_UNAVAILABLE} for missing or foreign identities
     */
    public Execution status(UUID owner, UUID adventure, UUID campaign, UUID operation) {
        return current(owner, adventure, campaign, operation, false);
    }

    /** Scoped status read followed by the write-once receipt of a committed operation. */
    private Execution current(UUID owner, UUID adventure, UUID campaign, UUID operation, boolean replayed) {
        var view = admissions.status(owner, adventure, campaign, operation);
        Map<String, Object> receipt = null;
        if (view.committedRevision() != null) {
            // Scope is already authorized; a committed receipt can never change afterwards.
            String stored = jdbc.queryForObject("select receipt::text from operation_journal where id = ? "
                    + "and campaign_id = ?", String.class, operation, campaign);
            receipt = CommandReceipts.project(stored);
        }
        return new Execution(view, replayed, receipt);
    }

    /**
     * Move the admitted operation to VALIDATING and capture the snapshot, or record REJECTED.
     * Runs inside one transaction holding campaign then journal locks; returns a prepared
     * value whose context is null when the operation was rejected (that outcome commits).
     */
    private Prepared prepare(UUID owner, UUID adventure, UUID campaign, UUID operation,
            MutationLeaseService.Token token, CommandIntent intent, CommandRuleCatalogs.Content content) {
        MutationLeaseService.lockScope(jdbc, adventure, campaign, operation);
        CampaignOperation journal = entities.find(CampaignOperation.class, operation);
        var pinned = jdbc.queryForObject("select state_revision, content_revision_id from campaign where id = ?",
                (row, index) -> Map.entry(row.getLong(1), row.getObject(2, UUID.class)), campaign);
        if (journal.getStatus() != OperationStatus.ACCEPTED || journal.getBaseRevision() != pinned.getKey()) {
            throw new IllegalStateException("operation is no longer awaiting local resolution");
        }
        Instant now = Instant.now();
        journal.transitionTo(OperationStatus.PLANNING, now);
        journal.transitionTo(OperationStatus.VALIDATING, now);
        entities.flush();
        var context = new ResolvedCommit.Context(adventure, campaign, operation, pinned.getValue(),
                journal.getPayloadHash(), journal.getBaseRevision(), journal.getOperationVersion(), token);
        MutationLeaseService.requireHeld(jdbc, context);
        try {
            // Admission's checks are not a reusable stamp: re-derive every premise under this lock.
            UUID player = CommandSemantics.requireEligible(jdbc, owner, adventure, campaign, intent.command());
            Set<UUID> participants = CommandRules.require(jdbc, campaign, player, intent.command(), content);
            var catalog = legalWithoutCatalog(intent.command()) ? content.optional(pinned.getValue())
                    : needsCatalog(intent.command()) ? content.require(pinned.getValue()) : null;
            var facts = snapshot(jdbc, campaign, player, participants, catalog, operation, intent.command());
            if (intent.command() instanceof TypedCommand.Engage engage && engage.planId() != null) {
                facts = facts.withPlan(EncounterPlans.enterable(jdbc, campaign, engage.planId()).orElseThrow(
                        () -> new IllegalStateException("validated entry has no prepared fight")));
            }
            return new Prepared(context, catalog, facts);
        } catch (OperationAdmissionFailure rejected) {
            journal.transitionTo(OperationStatus.REJECTED, now);
            MutationLeaseService.releaseHeld(jdbc, campaign, operation, token);
            entities.flush();
            return new Prepared(null, null, null);
        }
    }

    /**
     * Read the detached facts {@link LocalActionResolver} needs, under the prepare locks.
     * Character state may be absent for legacy saves; an expression that then reads an
     * attribute fails closed during calculation instead of reading zero.
     *
     * @param jdbc access joined to the caller's transaction
     * @param campaign campaign whose rows the caller has locked, or reads at one revision
     * @param player acting player
     * @param participants actors the intention involves, the player among them
     * @param catalog pinned rule facts, or null when the intention needs none
     * @param operation operation that seeds new identities
     * @param command the intention, which decides what else is read, or null for a planner that only reads
     * @return the detached facts
     */
    static LocalActionResolver.Snapshot snapshot(JdbcTemplate jdbc, UUID campaign, UUID player, Set<UUID> participants,
            CommandRuleCatalog catalog, UUID operation, TypedCommand command) {
        boolean tactical = command instanceof TypedCommand.Tactical;
        // Nothing that waits for a condition is looked at by a planner that only reads, by a step of a fight that goes on or by a
        // purchase; a settlement is looked at like any other command (P22.8).
        boolean still = command == null || !LocalActionResolver.evaluates(command);
        var actor = jdbc.queryForObject("select location_id, row_version from actor where campaign_id = ? and id = ?",
                (row, index) -> Map.entry(java.util.Optional.ofNullable(row.getString(1)), row.getLong(2)),
                campaign, player);
        var state = jdbc.query("select attributes::text, skills::text from character_state "
                + "where campaign_id = ? and actor_id = ?", (row, index) -> new String[] {row.getString(1),
                row.getString(2)}, campaign, player);
        var pools = new LinkedHashMap<UUID, Map<String, LocalActionResolver.Pool>>();
        var vocabularies = new HashMap<UUID, String>();
        for (UUID participant : participants.stream().sorted().toList()) {
            var byKey = new LinkedHashMap<String, LocalActionResolver.Pool>();
            jdbc.query("select resource_key, id, row_version, minimum_value, current_value, maximum_value "
                    + "from actor_resource where campaign_id = ? and actor_id = ? order by resource_key", row -> {
                        byKey.put(row.getString(1), new LocalActionResolver.Pool(row.getObject(2, UUID.class),
                                row.getLong(3), row.getLong(4), row.getLong(5), row.getLong(6)));
                    }, campaign, participant);
            pools.put(participant, byKey);
            String origin = jdbc.queryForObject("select definition_id from actor where campaign_id = ? and id = ?",
                    String.class, campaign, participant);
            String pack = catalog == null || origin == null ? null : catalog.actorPacks().get(origin);
            if (pack != null) {
                vocabularies.put(participant, pack);
            }
        }
        // Every participant's stacks: transfers and creations merge into the recipients' open stacks.
        var stacks = new java.util.ArrayList<InventoryModel.Stack>();
        for (UUID participant : participants.stream().sorted().toList()) {
            jdbc.query("select id, definition_id, quantity, maximum_stack, row_version from item_instance "
                    + "where campaign_id = ? and actor_id = ? order by id", row -> {
                        stacks.add(new InventoryModel.Stack(row.getObject(1, UUID.class), participant, row.getString(2),
                                row.getInt(3), row.getInt(4), row.getLong(5)));
                    }, campaign, participant);
        }
        // Quest state and visits are read only when something in the content depends on them, so other adventures pay nothing.
        var stored = catalog != null && catalog.remembersDeeds()
                ? QuestStore.read(jdbc, campaign, player) : QuestStore.Stored.NONE;
        // The committed clock and the player's active conditions, read under the same locks (P10.4).
        long clock = jdbc.queryForObject("select world_time_seconds from campaign where id = ?", Long.class, campaign);
        var conditions = new java.util.HashSet<>(jdbc.queryForList("select condition_id from actor_condition "
                + "where campaign_id = ? and actor_id = ?", String.class, campaign, player));
        // Worn items, which an encounter entry records in the player's frozen profile (P11.1).
        var worn = jdbc.queryForList("select i.definition_id from equipment_assignment e join item_instance i "
                + "on i.campaign_id = e.campaign_id and i.id = e.item_instance_id where e.campaign_id = ? "
                + "and e.actor_id = ? order by i.definition_id", String.class, campaign, player);
        // Learned abilities, whose combat forms an encounter entry freezes (P11.4).
        var learned = new java.util.HashSet<>(jdbc.queryForList("select definition_id from learned_ability "
                + "where campaign_id = ? and actor_id = ?", String.class, campaign, player));
        // The worn instances themselves, so readying in a fight knows which stacks stay spendable (P11.5).
        var wornInstances = new java.util.HashSet<>(jdbc.queryForList("select item_instance_id from equipment_assignment "
                + "where campaign_id = ? and actor_id = ?", UUID.class, campaign, player));
        // The active encounter's tactical state, read only for a tactical intention (P11.2).
        var encounter = tactical ? EncounterWriter.state(jdbc, campaign).orElseThrow(
                () -> new IllegalStateException("validated tactical intention has no active encounter")) : null;
        // Learned recipes, whose next version a learning adds and whose latest versions an entry freezes (P15.4-B).
        var recipes = tactical ? List.<LearnedRecipes.Stored>of() : LearnedRecipes.latest(jdbc, campaign, player);
        var introductions = new ArrayList<KnownNames.Introduction>();
        var lessons = List.<Lessons.Lesson>of();
        var bond = Bonds.romance(jdbc, campaign, player, command, catalog);
        if (command instanceof TypedCommand.Speak speech) {
            UUID person = speech.recipientActorId();
            // The name of the person spoken to, when the player does not know it yet (P22.4-B).
            KnownNames.introduction(jdbc, campaign, player, person).ifPresent(introductions::add);
            if (speech.topicId() != null) {
                // What the chosen topic still teaches; the rule gate admitted it under the same locks (P22.5-A).
                var topic = catalog.topics().get(jdbc.queryForObject("select definition_id from actor where campaign_id = ? and id = ?",
                        String.class, campaign, person)).topic(speech.topicId()).orElseThrow();
                introductions.addAll(KnownNames.told(jdbc, campaign, player, person, topic.names()));
                lessons = Lessons.of(jdbc, campaign, player, person, topic, catalog);
                bond = Bonds.scene(topic, Lessons.locale(jdbc, campaign));
            }
        }
        if (command instanceof TypedCommand.DoActivity activity) {
            // What it would find out; an attempt that fails finds nothing (P22.12-C).
            lessons = Lessons.known(jdbc, campaign, player, catalog.activities().get(activity.activityId()).reveals(), catalog);
        }
        if (command instanceof TypedCommand.TransferItem gift) {
            String item = stacks.stream().filter(stack -> stack.id().equals(gift.itemInstanceId())).findFirst().orElseThrow().definition();
            bond = Bonds.gift(jdbc, campaign, gift.recipientActorId(), item, catalog);
        }
        // What the player promised, which a command may make, keep or run out of time for; a fight leaves it as it is (P22.5-C).
        var promises = Promises.Ledger.NONE;
        if (!still) {
            var open = Promises.open(jdbc, campaign, player);
            promises = new Promises.Ledger(open, Lessons.locale(jdbc, campaign), command instanceof TypedCommand.ArrangeMeeting ask
                    ? Meetings.answer(jdbc, campaign, player, ask, catalog, clock) : null, catalog == null ? Set.of()
                            : Promises.along(jdbc, campaign, player, open, catalog.relationships()));
        }
        // Everybody whose life can still change; a fight changes nobody's (P22.6-A).
        var people = still || catalog == null ? List.<Lives.Person>of() : Lives.people(jdbc, campaign, player, catalog);
        // What the conditions ask of the social world, and whom or which fight this command is about (P22.8).
        var society = still || catalog == null || !catalog.remembersDeeds() ? LocalActionResolver.Society.NONE
                : new LocalActionResolver.Society(SocialFacts.read(jdbc, campaign, player, catalog.conditions(), catalog.relationships()),
                        command instanceof TypedCommand.Speak speech ? jdbc.queryForObject("select definition_id from actor where "
                                + "campaign_id = ? and id = ?", String.class, campaign, speech.recipientActorId()) : null,
                        tactical ? EncounterWriter.active(jdbc, campaign).orElseThrow().templateId() : null);
        // The dated events already told; nothing is read for content that writes none on its calendar (P22.10-B).
        var announced = still || catalog == null || catalog.calendar().events().isEmpty() ? Set.<String>of()
                : Set.copyOf(jdbc.queryForList("select payload ->> 'eventId' from campaign_event where campaign_id = ? and event_type = "
                        + "'DATED_EVENT'", String.class, campaign));
        // What became of the authored moments; a step of a fight and content without any read nothing (P22.11).
        var moments = still || catalog == null ? Moments.Stage.NONE : Moments.read(jdbc, campaign, player, catalog, clock);
        // The figures of an attempt, worked out as they were shown (P22.12-A); the rule gate admitted it under the same locks.
        var check = command instanceof TypedCommand.DoActivity activity ? catalog.activities().get(activity.activityId()).check() : null;
        var attempt = check == null ? null : Attempts.read(jdbc, campaign, player, check, catalog);
        // So is the contest a step belongs to, as it stands and with what can be tried (P22.12-B).
        var contest = command instanceof TypedCommand.ContestStep step ? Contests.open(jdbc, campaign, player, Contests.named(
                catalog.contests().get(jdbc.queryForObject("select definition_id from actor where campaign_id = ? and id = ?", String.class,
                        campaign, step.personActorId())), step.contestId()), catalog, clock) : null;
        // How a loss goes on is settled when the fight begins, and read back from there when it ends (P22.12-D).
        var defeat = command instanceof TypedCommand.Engage entry ? Defeats.now(jdbc, campaign, player, entry.encounterId(), catalog)
                : command instanceof TypedCommand.SettleEncounter ? EncounterWriter.active(jdbc, campaign).map(fight ->
                        Defeats.begun(jdbc, campaign, player, fight.id(), fight.templateId(), catalog)).orElse(null) : null;
        return new LocalActionResolver.Snapshot(player, actor.getKey().orElse(null), actor.getValue(),
                state.isEmpty() ? Map.of() : integers(state.getFirst()[0]),
                state.isEmpty() ? Map.of() : integers(state.getFirst()[1]), pools, vocabularies, operation, stacks,
                stored, clock, conditions, worn, encounter, learned, wornInstances, recipes, introductions, lessons, promises,
                people, bond, society, growth(jdbc, campaign, player, actor.getKey().orElse(null), catalog, command), null,
                command instanceof TypedCommand.Shopping deal ? catalog.merchants().get(jdbc.queryForObject("select definition_id "
                        + "from actor where campaign_id = ? and id = ?", String.class, campaign, deal.merchantActorId())) : null,
                announced, moments, attempt, contest, defeat);
    }

    /**
     * The advancement facts one intention can need (P13.6-C). Content that declares no progression costs no read, and
     * neither does a tactical step other than a settlement, because no other step ends a fight or a quest. The lots left at
     * the player's location are read only for a claim (P13.6-E).
     */
    private static LocalActionResolver.Growth growth(JdbcTemplate jdbc, UUID campaign, UUID player, String location,
            CommandRuleCatalog catalog, TypedCommand command) {
        boolean settlement = command instanceof TypedCommand.SettleEncounter;
        if (catalog == null || catalog.progression().equals(ProgressionRules.NONE)
                || command instanceof TypedCommand.Tactical && !settlement) {
            return LocalActionResolver.Growth.NONE;
        }
        String template = settlement
                ? EncounterWriter.active(jdbc, campaign).map(EncounterWriter.Stored::templateId).orElse(null) : null;
        return new LocalActionResolver.Growth(ProgressionStore.read(jdbc, campaign, player).orElse(null),
                ProgressionStore.settled(jdbc, campaign, player.toString()), template,
                command instanceof TypedCommand.ClaimLoot
                        ? ProgressionStore.openLots(jdbc, campaign, location, catalog.progression()) : List.of());
    }

    /**
     * Whether the command is legal without definitions and only uses them, when they can be read, to look at what waits for a
     * condition: a clock that passed (P10.4), somebody spoken to, or a fight that ended (P22.8), whose challenge they also pay
     * (P13.6-C). A campaign whose legacy content cannot be read can therefore still talk, wait and leave a fight.
     */
    private static boolean legalWithoutCatalog(TypedCommand command) {
        return command instanceof TypedCommand.Wait || command instanceof TypedCommand.SettleEncounter
                || command instanceof TypedCommand.Speak speech && speech.topicId() == null;
    }

    /**
     * Whether resolving the intention cannot do without pinned definitions: abilities, every item command, the
     * quest commands, rest, and movement (a new visit or its duration can satisfy a quest objective). A topic is pinned pack
     * data too (P22.5-A). A tactical intention
     * (P11.2) reads only the frozen encounter, so a fight in progress never depends on reloading the pinned
     * pack. The exceptions are the two item intentions of a fight: using an item (P11.3), whose use contract is
     * pinned pack data like outside a fight, and readying one (P11.5), whose slot, hands and combat data are too;
     * and using a draft (P15.4-B), previewed against the pinned creative profile.
     */
    private static boolean needsCatalog(TypedCommand command) {
        return command instanceof TypedCommand.CombatUseItem || command instanceof TypedCommand.ReadyItem
                || command instanceof TypedCommand.CombatUseDraft || !(command instanceof TypedCommand.Tactical);
    }

    /** Integral members of a stored JSON object; other values are omitted and so read as unknown. */
    private static Map<String, Long> integers(String object) {
        var values = new HashMap<String, Long>();
        JSON.readTree(object).properties().forEach(entry -> {
            if (entry.getValue().isIntegralNumber() && entry.getValue().canConvertToLong()) {
                values.put(entry.getKey(), entry.getValue().longValue());
            }
        });
        return values;
    }

    /**
     * Record a terminal pre-commit outcome and release this operation's lease. A committed or
     * already terminal operation is left unchanged, so a failure that raced a successful commit
     * still reports the commit. If recording fails, the original failure (or, for a rejection,
     * the recording failure) propagates with the other suppressed.
     */
    private void settle(UUID adventure, UUID campaign, UUID operation, MutationLeaseService.Token token,
            OperationStatus outcome, RuntimeException cause) {
        try {
            transaction.executeWithoutResult(status -> {
                MutationLeaseService.lockScope(jdbc, adventure, campaign, operation);
                CampaignOperation journal = entities.find(CampaignOperation.class, operation);
                Instant now = Instant.now();
                switch (journal.getStatus()) {
                    // REJECTED is reachable only from VALIDATING; earlier failures are infrastructure failures.
                    case VALIDATING -> journal.transitionTo(outcome, now);
                    case ACCEPTED, PLANNING -> journal.transitionTo(OperationStatus.FAILED_BEFORE_COMMIT, now);
                    default -> { }
                }
                MutationLeaseService.releaseHeld(jdbc, campaign, operation, token);
                entities.flush();
            });
        } catch (RuntimeException recording) {
            if (cause == null) {
                throw recording;
            }
            cause.addSuppressed(recording);
            throw cause;
        }
    }

    /**
     * Output of the prepare transaction.
     *
     * @param context commit snapshot tokens, or null when the operation was rejected
     * @param catalog pinned rule facts, or null when the intention needs none or a legacy save has none
     * @param snapshot detached facts for calculation, or null when rejected
     */
    private record Prepared(ResolvedCommit.Context context, CommandRuleCatalog catalog,
            LocalActionResolver.Snapshot snapshot) { }

    /**
     * Detached result of {@link #execute} or {@link #status}.
     *
     * @param operation current durable operation view
     * @param replayed true when an identical earlier request was found (nothing was written)
     * @param receipt player-safe receipt projection of a committed operation, otherwise null
     */
    public record Execution(OperationAdmissionService.OperationView operation, boolean replayed,
            Map<String, Object> receipt) {
        /** Freeze the projection. */
        public Execution {
            Objects.requireNonNull(operation, "operation");
            receipt = receipt == null ? null : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(receipt));
        }
    }
}
