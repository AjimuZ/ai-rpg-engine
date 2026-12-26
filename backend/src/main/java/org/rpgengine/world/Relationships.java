package org.rpgengine.world;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.rpgengine.knowledge.KnowledgeLedger;
import org.rpgengine.rules.WorldClock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Applies the relationship rules of the pinned content inside one canonical commit (P15.1-B). Like
 * {@link NpcWorld} it is a static transaction participant: the caller holds the campaign row lock, and has already
 * written and flushed the operation's events and knowledge changes, so this reads the committing state and every
 * write rolls back with the operation.
 *
 * <p>In this order:
 * <ol>
 *   <li><b>Following.</b> Each companion of the acting player that stood where the player's {@code ACTOR_MOVED}
 *       event started moves to where it ended, guarded by the actor's row version. Those are the companions before this commit:
 *       who travels along sees what happens on arrival, and who joins there was not on the road (P22.7-A).</li>
 *   <li><b>Causes.</b> The typed facts of this revision that a rule can name are read in event-sequence order:
 *       the acting player's {@code SPEECH_DELIVERED}, {@code ITEM_TRANSFERRED} and {@code ITEM_TRADED} events toward
 *       an NPC, and every commitment resolved FULFILLED or BROKEN at this revision whose creditor is an NPC, except a promise
 *       that is kept only because the player says so (P22.5-C). Since P22.7-A the end of a quest or of a fight is one too, for
 *       every NPC whose rules name it, and for those who stand where the player is when it is marked with a deed they judge; what comes
 *       before a move in the same revision is judged where that move began (P22.12-D). For
 *       each cause the NPC's rules declare, the value of that dimension toward the other actor moves by the declared
 *       delta, paced and limited by {@link RelationshipRules#share} and clamped to its bounds. A change that leaves the value as it
 *       was is not recorded. Every recorded change is one immutable {@code relationship_change} row that cites its cause event (and,
 *       for a promise, the commitment, for an ending what ended or the deed), with the value before and after; the database refuses
 *       a cited event of another revision.</li>
 *   <li><b>Membership.</b> A change that brings a companion dimension to its threshold toward that actor is marked
 *       JOINED, and one that takes it below is marked LEFT. Membership is never stored apart from these rows: an NPC
 *       is a companion of the player exactly while the latest recorded value is at least the threshold. Its schedule is
 *       suspended while it is one, so the returned set must be passed to {@link NpcWorld}.</li>
 * </ol>
 * The stages of a bond (P22.7-B, ADR 0084) are not written here: the player's command begins one with a {@code BOND_DEEPENED} event, and
 * {@link #standing} reads those events back. A campaign whose pinned content declares no relationship rules returns before any query and writes nothing, so a
 * pack that does not enable the module behaves exactly as before the module existed. Reads never call this class.
 */
public final class Relationships {
    /** Most changes one commit records: everybody at one place judging one deed. Later ones are left out, never the command. */
    public static final int MAX_CHANGES = 256;

    /** Static transaction participant only. */
    private Relationships() { }

    /**
     * What the commit changed.
     *
     * @param scopes query scopes written ({@code relationships:<npc>} for a recorded change, {@code actor:<npc>} for a
     *        companion that followed the player), in first-touch order
     * @param companions NPC actors that are companions of the acting player after this commit; their schedules do
     *        not apply
     */
    public record Outcome(Set<String> scopes, Set<UUID> companions) {
        /** Nothing changed and nobody follows the player. */
        public static final Outcome NONE = new Outcome(Set.of(), Set.of());

        /** Freeze both sets, keeping their order. */
        public Outcome {
            scopes = Collections.unmodifiableSet(new LinkedHashSet<>(scopes));
            companions = Collections.unmodifiableSet(new LinkedHashSet<>(companions));
        }
    }

    /** One NPC actor with relationship rules, read under the campaign lock. */
    private static final class Npc {
        private final UUID id;
        private final RelationshipRules rules;
        /** Whether it can travel along; somebody away, held or dead keeps the bond and stays behind (P22.6-A). */
        private final boolean free;
        private long rowVersion;
        private String location;

        private Npc(UUID id, RelationshipRules rules, String location, long rowVersion, boolean free) {
            this.id = id;
            this.rules = rules;
            this.location = location;
            this.rowVersion = rowVersion;
            this.free = free;
        }
    }

    /**
     * One typed fact of this revision that may cause a change. {@code commitment} is set for promises only. The end of a quest or of a
     * fight has no holder, because everybody whose rules name it holds it, and says what ended and how. The end of a contest says the same,
     * and concerns only the person it was with (P22.12-B). A gift says how it was taken.
     */
    private record Occurrence(long sequence, RelationshipRules.Trigger trigger, UUID holder, UUID subject,
            UUID commitment, String ended, String how) {
        /** Something done to one NPC. */
        private Occurrence(long sequence, RelationshipRules.Trigger trigger, UUID holder, UUID subject, UUID commitment) {
            this(sequence, trigger, holder, subject, commitment, null, null);
        }
    }

    /** One move of the acting player in this revision. */
    private record Move(long sequence, String from, String to) { }

    /**
     * Where the acting player went in this revision, and where everybody stood before anybody followed.
     *
     * @param moves the moves, in event-sequence order
     * @param stood locations by NPC; whoever is nowhere is missing
     */
    private record Scene(List<Move> moves, Map<UUID, String> stood) {
        /**
         * @param sequence an event of this revision
         * @param holder somebody who may have been there
         * @param here where the player is after the commit's moves, or null
         * @return whether that person stood where it happened: what comes before a move happened where the move began
         */
        private boolean saw(long sequence, Npc holder, String here) {
            for (Move move : moves) {
                if (sequence < move.sequence()) {
                    return move.from() != null && move.from().equals(stood.get(holder.id));
                }
            }
            return here != null && here.equals(holder.location);
        }
    }

    /** Relationship key: who holds it, toward whom, along which dimension. */
    private record Key(UUID holder, UUID subject, String dimension) { }

    /**
     * Record this commit's relationship changes and move the acting player's companions with it.
     *
     * @param jdbc JDBC access joined to the caller's locked transaction
     * @param campaign campaign whose row the caller has locked
     * @param rules relationship rules by canonical NPC definition ID, from the campaign's pinned catalog
     * @param actingPlayer the player whose registered intention commits, or null when the operation has none (then
     *        only resolved commitments can cause changes and nobody follows)
     * @param at provenance of the committing operation
     * @return the written scopes and the acting player's companions; {@link Outcome#NONE} when no rules exist
     * @throws IllegalStateException when more than {@link NpcWorld#MAX_ACTORS} NPC actors have relationship rules, or a companion
     *         row changed since it was read
     */
    public static Outcome applyWithin(JdbcTemplate jdbc, UUID campaign, Map<String, RelationshipRules> rules,
            UUID actingPlayer, KnowledgeLedger.Provenance at) {
        Objects.requireNonNull(campaign, "campaign");
        Objects.requireNonNull(at, "at");
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("relationship rules require the caller's transaction");
        }
        if (rules.isEmpty()) {
            return Outcome.NONE;
        }
        Map<UUID, Npc> npcs = load(jdbc, campaign, rules);
        if (npcs.isEmpty()) {
            return Outcome.NONE;
        }
        var scopes = new LinkedHashSet<String>();
        var values = new HashMap<Key, Integer>();
        var walking = companions(jdbc, campaign, npcs, actingPlayer, values);
        var scene = new Scene(actingPlayer == null ? List.of() : moves(jdbc, campaign, actingPlayer, at), npcs.values().stream()
                .filter(npc -> npc.location != null).collect(java.util.stream.Collectors.toMap(npc -> npc.id, npc -> npc.location)));
        follow(jdbc, campaign, npcs, walking, scene.moves(), scopes);
        record(jdbc, campaign, npcs, occurrences(jdbc, campaign, actingPlayer, at), values, scene, at, scopes);
        return new Outcome(scopes, companions(jdbc, campaign, npcs, actingPlayer, values));
    }

    /** The companions of a player by the values known so far; none without a player. */
    private static Set<UUID> companions(JdbcTemplate jdbc, UUID campaign, Map<UUID, Npc> npcs, UUID player, Map<Key, Integer> values) {
        var companions = new LinkedHashSet<UUID>();
        for (Npc npc : npcs.values()) {
            var companion = npc.rules.companion();
            if (player != null && companion != null && npc.free
                    && companion.holds(value(jdbc, campaign, npc, player, companion.dimension(), values))) {
                companions.add(npc.id);
            }
        }
        return companions;
    }

    /**
     * Whether an NPC travels with a player now, by the same rule as after a commit.
     *
     * @param jdbc JDBC access joined to the caller's transaction
     * @param campaign campaign scope
     * @param rules what the pinned content declares for that NPC, or null
     * @param npc NPC actor
     * @param player player actor
     * @return true while the recorded value is at least the companion threshold and the NPC lives its life; false without a
     *         threshold
     */
    public static boolean accompanies(JdbcTemplate jdbc, UUID campaign, RelationshipRules rules, UUID npc, UUID player) {
        return rules != null && rules.companion() != null && Boolean.TRUE.equals(jdbc.queryForObject(
                "select life_status = 'ACTIVE' from actor where campaign_id = ? and id = ?", Boolean.class, campaign, npc))
                && rules.companion().holds(value(jdbc, campaign, new Npc(npc, rules, null, 0, true), player,
                        rules.companion().dimension(), new HashMap<>()));
    }

    /**
     * Which way an NPC's bond with a player leans now; see {@link RelationshipRules#leaning}.
     *
     * @param jdbc JDBC access joined to the caller's transaction or snapshot
     * @param campaign campaign scope
     * @param rules what the pinned content declares for that NPC, or null
     * @param npc NPC actor
     * @param player player actor
     * @return 1, 0 or -1; 0 without rules
     */
    public static int leaning(JdbcTemplate jdbc, UUID campaign, RelationshipRules rules, UUID npc, UUID player) {
        if (rules == null) {
            return 0;
        }
        var values = new HashMap<String, Integer>();
        jdbc.query("select distinct on (dimension_id) dimension_id, value_after from relationship_change where campaign_id = ? and "
                + "holder_actor_id = ? and subject_actor_id = ? order by dimension_id, changed_revision desc, ordinal desc",
                row -> {
                    values.put(row.getString(1), row.getInt(2));
                }, campaign, npc, player);
        var standing = standing(jdbc, campaign, rules, npc, player);
        return standing != null && rules.strained(standing.reached(), standing.value()) ? -1 : rules.leaning(values);
    }

    /**
     * Where a bond with stages stands.
     *
     * @param value current value of the stages' dimension
     * @param reached the stages that have begun, in the order they did
     * @param since world time of the latest one, 0 without any
     */
    public record Standing(int value, Set<String> reached, long since) {
        /** Freeze the stages, keeping their order. */
        public Standing {
            reached = Collections.unmodifiableSet(new LinkedHashSet<>(reached));
        }
    }

    /**
     * Read where an NPC's bond with a player stands.
     *
     * @param jdbc JDBC access joined to the caller's transaction or snapshot
     * @param campaign campaign scope
     * @param rules what the pinned content declares for that NPC, or null
     * @param npc NPC actor
     * @param player player actor
     * @return the standing, or null for a bond without stages
     */
    public static Standing standing(JdbcTemplate jdbc, UUID campaign, RelationshipRules rules, UUID npc, UUID player) {
        if (rules == null || rules.stages() == null) {
            return null;
        }
        var reached = new LinkedHashSet<String>();
        long[] since = {0};
        jdbc.query("select payload ->> 'stageId', world_time_seconds from campaign_event where campaign_id = ? and event_type = "
                + "'BOND_DEEPENED' and payload ->> 'counterpartyActorId' = ? and payload ->> 'actorId' = ? order by sequence", row -> {
                    reached.add(row.getString(1));
                    since[0] = row.getLong(2);
                }, campaign, npc.toString(), player.toString());
        return new Standing(value(jdbc, campaign, new Npc(npc, rules, null, 0, true), player, rules.stages().dimension(),
                new HashMap<>()), reached, since[0]);
    }

    /**
     * Whether the scene that begins a stage can be played now; see {@link RelationshipRules#ready}.
     *
     * @param jdbc JDBC access joined to the caller's transaction or snapshot
     * @param campaign campaign scope
     * @param rules what the pinned content declares for that NPC, or null
     * @param npc NPC actor
     * @param player player actor
     * @param stage the stage the scene begins
     * @param now world time
     * @return true when it is the next one and everything it needs is there
     */
    public static boolean ready(JdbcTemplate jdbc, UUID campaign, RelationshipRules rules, UUID npc, UUID player, String stage,
            long now) {
        var standing = standing(jdbc, campaign, rules, npc, player);
        return standing != null && rules.ready(stage, standing.reached(), standing.value(), standing.since(), now);
    }

    /** Read every living NPC actor whose definition has relationship rules, in identity order. */
    private static Map<UUID, Npc> load(JdbcTemplate jdbc, UUID campaign, Map<String, RelationshipRules> rules) {
        var npcs = new LinkedHashMap<UUID, Npc>();
        jdbc.query("select id, definition_id, location_id, row_version, life_status = 'ACTIVE' from actor where campaign_id = ? "
                + "and kind = 'NPC' and definition_id is not null and life_status <> 'DEAD' order by id", row -> {
                    RelationshipRules declared = rules.get(row.getString(2));
                    if (declared != null) {
                        if (npcs.size() == NpcWorld.MAX_ACTORS) {
                            throw new IllegalStateException("more NPC actors with relationship rules than one commit "
                                    + "evaluates");
                        }
                        UUID id = row.getObject(1, UUID.class);
                        npcs.put(id, new Npc(id, declared, row.getString(3), row.getLong(4), row.getBoolean(5)));
                    }
                }, campaign);
        return npcs;
    }

    /** The typed facts of this revision a cause can name, in event-sequence order. */
    private static List<Occurrence> occurrences(JdbcTemplate jdbc, UUID campaign, UUID player,
            KnowledgeLedger.Provenance at) {
        var found = new ArrayList<Occurrence>();
        if (player != null) {
            jdbc.query("select sequence, event_type, case event_type "
                    + "when 'SPEECH_DELIVERED' then payload ->> 'recipientActorId' "
                    + "when 'ITEM_TRANSFERRED' then payload ->> 'toActorId' "
                    + "else payload ->> 'counterpartyActorId' end, payload ->> 'reception' from campaign_event "
                    + "where campaign_id = ? and state_revision = ? and actor_id = ? "
                    + "and event_type in ('SPEECH_DELIVERED', 'ITEM_TRANSFERRED', 'ITEM_TRADED') order by sequence",
                    row -> {
                        String other = row.getString(3);
                        if (other != null) {
                            var trigger = switch (row.getString(2)) {
                                case "SPEECH_DELIVERED" -> RelationshipRules.Trigger.SPOKEN_TO;
                                case "ITEM_TRANSFERRED" -> RelationshipRules.Trigger.GIFT;
                                default -> RelationshipRules.Trigger.TRADE;
                            };
                            found.add(new Occurrence(row.getLong(1), trigger, UUID.fromString(other), player, null, null,
                                    row.getString(4)));
                        }
                    }, campaign, at.revision(), player);
            // A moment that only passes for now names no choice, so it is no ending (P22.11).
            jdbc.query("select e.sequence, e.event_type, coalesce(e.payload ->> 'questId', e.payload ->> 'momentId', f.template_id), "
                    + "coalesce(e.payload ->> 'outcomeId', e.payload ->> 'choiceId', e.payload ->> 'outcome') from campaign_event e left "
                    + "join encounter f on f.campaign_id = e.campaign_id and f.id::text = e.payload ->> 'encounterId' where "
                    + "e.campaign_id = ? and e.state_revision = ? and e.actor_id = ? and e.event_type in ('QUEST_COMPLETED', "
                    + "'QUEST_FAILED', 'ENCOUNTER_SETTLED', 'MOMENT_ENDED') order by e.sequence", row -> {
                        if (row.getString(3) != null && row.getString(4) != null) {
                            var trigger = switch (row.getString(2)) {
                                case "ENCOUNTER_SETTLED" -> RelationshipRules.Trigger.ENCOUNTER_ENDED;
                                case "MOMENT_ENDED" -> RelationshipRules.Trigger.MOMENT_CHOSEN;
                                default -> RelationshipRules.Trigger.QUEST_ENDED;
                            };
                            found.add(new Occurrence(row.getLong(1), trigger, null, player, null, row.getString(3), row.getString(4)));
                        }
                    }, campaign, at.revision(), player);
            // Only the step that decides a contest names a result (P22.12-B).
            jdbc.query("select sequence, payload ->> 'counterpartyActorId', payload ->> 'contestId', payload ->> 'result' from "
                    + "campaign_event where campaign_id = ? and state_revision = ? and actor_id = ? and event_type = 'CONTEST_STEP' and "
                    + "payload ->> 'result' is not null order by sequence", row -> {
                        String contest = row.getString(3);
                        found.add(new Occurrence(row.getLong(1), RelationshipRules.Trigger.CONTEST_ENDED, UUID.fromString(row.getString(2)),
                                player, null, contest.substring(contest.lastIndexOf('/') + 1), row.getString(4)));
                    }, campaign, at.revision(), player);
        }
        // A promise that only the debtor says is kept moves no value (P22.5-C, ADR 0079): the engine did not see it kept.
        jdbc.query("select c.resolved_event_sequence, c.status, c.creditor_actor_id, c.debtor_actor_id, c.id from "
                + "actor_commitment c where c.campaign_id = ? and c.resolved_revision = ? and c.status in ('FULFILLED', 'BROKEN') "
                + "and not exists(select 1 from campaign_event e where e.campaign_id = c.campaign_id and e.sequence = "
                + "c.resolved_event_sequence and e.event_type = 'PROMISE_KEPT' and e.payload ->> 'basis' = 'word') "
                + "order by c.resolved_event_sequence, c.id", row -> {
                    found.add(new Occurrence(row.getLong(1), "FULFILLED".equals(row.getString(2))
                            ? RelationshipRules.Trigger.PROMISE_KEPT : RelationshipRules.Trigger.PROMISE_BROKEN,
                            row.getObject(3, UUID.class), row.getObject(4, UUID.class), row.getObject(5, UUID.class)));
                }, campaign, at.revision());
        found.sort(Comparator.comparingLong(Occurrence::sequence).thenComparing(Occurrence::trigger)
                .thenComparing(occurrence -> occurrence.commitment() == null ? "" : occurrence.commitment().toString()));
        return found;
    }

    /** Apply every declared cause of every occurrence, recording the changes that move a value. */
    private static void record(JdbcTemplate jdbc, UUID campaign, Map<UUID, Npc> npcs, List<Occurrence> occurrences,
            Map<Key, Integer> values, Scene scene, KnowledgeLedger.Provenance at, Set<String> scopes) {
        int ordinal = 0;
        String here = occurrences.stream().noneMatch(occurrence -> occurrence.holder() == null) ? null
                : jdbc.queryForObject("select location_id from actor where campaign_id = ? and id = ?", String.class, campaign,
                        occurrences.stream().filter(occurrence -> occurrence.holder() == null).findFirst().orElseThrow().subject());
        for (Occurrence occurrence : occurrences) {
            var holders = occurrence.holder() == null ? npcs.values()
                    : npcs.containsKey(occurrence.holder()) ? List.of(npcs.get(occurrence.holder())) : List.<Npc>of();
            for (Npc holder : holders) {
                if (holder.id.equals(occurrence.subject())) {
                    continue;
                }
                var causes = occurrence.ended() != null
                        ? holder.rules.causesOf(occurrence.trigger(), occurrence.ended(), occurrence.how())
                        : occurrence.trigger() == RelationshipRules.Trigger.GIFT ? holder.rules.given(occurrence.how())
                        : holder.rules.causesOf(occurrence.trigger());
                for (RelationshipRules.Cause cause : causes) {
                    // A deed is judged by who sees it; what the author names reaches the person wherever they are.
                    if (ordinal == MAX_CHANGES || cause.on() == RelationshipRules.Trigger.DEED
                            && !scene.saw(occurrence.sequence(), holder, here)) {
                        continue;
                    }
                    if (change(jdbc, campaign, holder, occurrence, cause, values, at, ordinal)) {
                        scopes.add(scope(holder.id));
                        ordinal++;
                    }
                }
            }
        }
    }

    /** Record what one cause changes, if it still changes anything. */
    private static boolean change(JdbcTemplate jdbc, UUID campaign, Npc holder, Occurrence occurrence, RelationshipRules.Cause cause,
            Map<Key, Integer> values, KnowledgeLedger.Provenance at, int ordinal) {
        int delta = share(jdbc, campaign, holder.id, occurrence, cause, at);
        int before = value(jdbc, campaign, holder, occurrence.subject(), cause.dimension(), values);
        int after = holder.rules.dimensions().get(cause.dimension()).clamp((long) before + delta);
        if (after == before) {
            return false;
        }
        String membership = null;
        var companion = holder.rules.companion();
        if (companion != null && companion.dimension().equals(cause.dimension())
                && companion.holds(before) != companion.holds(after)) {
            membership = companion.holds(after) ? "JOINED" : "LEFT";
        }
        jdbc.update("insert into relationship_change (campaign_id, changed_revision, ordinal, holder_actor_id, subject_actor_id, "
                + "dimension_id, cause, cause_ref, cause_event_sequence, commitment_id, delta, value_before, value_after, membership, "
                + "changed_world_time) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", campaign, at.revision(), ordinal,
                holder.id, occurrence.subject(), cause.dimension(), cause.on().name(), cause.about(), occurrence.sequence(),
                occurrence.commitment(), delta, before, after, membership, at.worldTime());
        values.put(new Key(holder.id, occurrence.subject(), cause.dimension()), after);
        return true;
    }

    /**
     * What is left of a change after what the same cause already did today and in all. All gifts share the pace of a day; a limit counts
     * what moved the value the same way, so a gift the person dislikes uses up nothing of what a good one may still do.
     */
    private static int share(JdbcTemplate jdbc, UUID campaign, UUID holder, Occurrence occurrence, RelationshipRules.Cause cause,
            KnowledgeLedger.Provenance at) {
        var earlier = jdbc.queryForObject("select count(distinct cause_event_sequence) filter (where changed_world_time >= ? and "
                + "cause_event_sequence <> ?), coalesce(sum(abs(value_after - value_before)) filter (where dimension_id = ? and "
                + "(delta > 0) = ?), 0) from "
                + "relationship_change where campaign_id = ? and holder_actor_id = ? and subject_actor_id = ? and cause = ? and "
                + "cause_ref is not distinct from ?", (row, index) -> new int[] {row.getInt(1), row.getInt(2)},
                at.worldTime() / WorldClock.DAY * WorldClock.DAY, occurrence.sequence(), cause.dimension(), cause.delta() > 0, campaign, holder,
                occurrence.subject(), cause.on().name(), cause.about());
        return RelationshipRules.share(cause, earlier[0], earlier[1]);
    }

    /** The recorded value of one relationship, else its initial one. */
    static int value(JdbcTemplate jdbc, UUID campaign, RelationshipRules rules, UUID npc, UUID player, String dimension) {
        return value(jdbc, campaign, new Npc(npc, rules, null, 0, true), player, dimension, new HashMap<>());
    }

    /** Current value of one relationship: this commit's latest change, else the latest recorded one, else initial. */
    private static int value(JdbcTemplate jdbc, UUID campaign, Npc holder, UUID subject, String dimension,
            Map<Key, Integer> values) {
        return values.computeIfAbsent(new Key(holder.id, subject, dimension), key -> {
            var recorded = jdbc.queryForList("select value_after from relationship_change where campaign_id = ? "
                    + "and holder_actor_id = ? and subject_actor_id = ? and dimension_id = ? "
                    + "order by changed_revision desc, ordinal desc limit 1", Integer.class, campaign, holder.id,
                    subject, dimension);
            return recorded.isEmpty() ? holder.rules.dimensions().get(dimension).initial() : recorded.getFirst();
        });
    }

    /** The acting player's own moves of this revision, in event-sequence order. */
    private static List<Move> moves(JdbcTemplate jdbc, UUID campaign, UUID player, KnowledgeLedger.Provenance at) {
        return jdbc.query("select sequence, payload ->> 'from', payload ->> 'to' from campaign_event where campaign_id = ? "
                + "and state_revision = ? and actor_id = ? and event_type = 'ACTOR_MOVED' and payload ->> 'actorId' = ? order by sequence",
                (row, index) -> new Move(row.getLong(1), row.getString(2), row.getString(3)), campaign, at.revision(), player,
                player.toString());
    }

    /** Move each companion that stood at the start of one of the player's moves in this revision to its end. */
    private static void follow(JdbcTemplate jdbc, UUID campaign, Map<UUID, Npc> npcs, Set<UUID> companions, List<Move> moves,
            Set<String> scopes) {
        for (Move move : moves) {
            for (UUID id : companions) {
                Npc npc = npcs.get(id);
                if (move.from() == null || move.to() == null || !move.from().equals(npc.location)) {
                    continue;
                }
                if (jdbc.update("update actor set location_id = ?, row_version = row_version + 1 where campaign_id = ? "
                        + "and id = ? and row_version = ?", move.to(), campaign, npc.id, npc.rowVersion) != 1) {
                    throw new IllegalStateException("companion changed while it followed the player");
                }
                npc.location = move.to();
                npc.rowVersion++;
                scopes.add("actor:" + npc.id);
            }
        }
    }

    /**
     * @param holder NPC actor that holds relationships
     * @return query scope of every relationship that actor holds
     */
    public static String scope(UUID holder) {
        return "relationships:" + Objects.requireNonNull(holder, "holder");
    }
}
