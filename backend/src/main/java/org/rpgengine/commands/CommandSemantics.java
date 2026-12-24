package org.rpgengine.commands;

import java.util.UUID;

import org.rpgengine.campaign.StartingDecision;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Database-only common semantic gate shared by admission and canonical commit. The
 * caller holds the campaign lock in its bounded transaction. No validation stamp from
 * an earlier snapshot grants permission: mode, pending decision and player binding are
 * read again at use. {@link CommandRules} then applies the P07.3 reachability, perception,
 * ownership, prerequisite and resource rules in the same transaction. Since P11.2 the mode
 * decides the vocabulary: exploration intentions need {@code EXPLORATION}, the
 * {@link TypedCommand.Tactical tactical} intentions need {@code ENCOUNTER}; any other pairing is
 * {@code MODE_ILLEGAL}, so no exploration action can bypass the combat scheduler and no tactical
 * action exists outside a fight.
 */
final class CommandSemantics {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Static transaction participant, with no independent lifecycle or external clients. */
    private CommandSemantics() { }

    /**
     * Authorize the campaign and resolve its immutable creation player, then reject
     * unsupported scheduling/decisions or a foreign/missing speech target. Returns the
     * acting player identity for trusted resolvers. Null decisions allow exploration;
     * the exact version-1 starting marker also permits input. Unknown decisions fail
     * closed, including future versions or markers with unrecognized fields.
     */
    static UUID requireEligible(JdbcTemplate jdbc, UUID owner, UUID adventure, UUID campaign, TypedCommand command) {
        var states = jdbc.query("select c.mode, c.pending_decision::text, cc.actor_id, a.kind from campaign c "
                        + "join adventure_workspace w on w.id = c.adventure_id "
                        + "left join campaign_creation cc on cc.campaign_id = c.id "
                        + "left join actor a on a.campaign_id = c.id and a.id = cc.actor_id "
                        + "where c.id = ? and c.adventure_id = ? and w.owner_id = ? for update of c",
                (row, index) -> new State(row.getString(1), row.getString(2), row.getObject(3, UUID.class),
                        row.getString(4)), campaign, adventure, owner);
        if (states.isEmpty()) { fail(OperationAdmissionFailure.Kind.SCOPE_UNAVAILABLE); }
        State state = states.getFirst();
        String mode = command instanceof TypedCommand.Tactical ? "ENCOUNTER" : "EXPLORATION";
        OperationAdmissionFailure.Kind refusal = refusal(state, mode);
        if (refusal != null) { fail(refusal); }
        if (command instanceof TypedCommand.Speak speech
                && !Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from actor "
                        + "where campaign_id = ? and id = ?)", Boolean.class, campaign, speech.recipientActorId()))) {
            fail(OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE);
        }
        return state.player();
    }

    /**
     * The player who could submit an exploration intention now, read without a lock for a projection (P13.2-B): the same
     * mode, decision and player-binding rules as {@link #requireEligible} for a non-tactical command, but answered with null
     * instead of a refusal, so a read model can offer nothing rather than fail.
     *
     * @param jdbc JDBC access joined to the caller's (possibly read-only) transaction
     * @param campaign campaign already authorized by the caller
     * @return the creation player, or null outside {@code EXPLORATION}, under an unsupported decision, or without a bound
     *         character
     */
    static UUID explorer(JdbcTemplate jdbc, UUID campaign) {
        return exploration(jdbc, campaign).player();
    }

    /**
     * {@link #explorer} with the reason when nobody may act, for a projection that explains an empty list.
     *
     * @param jdbc JDBC access joined to the caller's (possibly read-only) transaction
     * @param campaign campaign already authorized by the caller
     * @return the player, or the category an exploration command would be refused with now
     */
    static Explorer exploration(JdbcTemplate jdbc, UUID campaign) {
        var states = jdbc.query("select c.mode, c.pending_decision::text, cc.actor_id, a.kind from campaign c "
                        + "left join campaign_creation cc on cc.campaign_id = c.id "
                        + "left join actor a on a.campaign_id = c.id and a.id = cc.actor_id where c.id = ?",
                (row, index) -> new State(row.getString(1), row.getString(2), row.getObject(3, UUID.class),
                        row.getString(4)), campaign);
        if (states.isEmpty()) { return new Explorer(null, OperationAdmissionFailure.Kind.SCOPE_UNAVAILABLE); }
        State state = states.getFirst();
        OperationAdmissionFailure.Kind refusal = refusal(state, "EXPLORATION");
        return new Explorer(refusal == null ? state.player() : null, refusal);
    }

    /** The first eligibility rule the state breaks for a command of this mode, or null when the bound player may act. */
    private static OperationAdmissionFailure.Kind refusal(State state, String mode) {
        if (!mode.equals(state.mode())) { return OperationAdmissionFailure.Kind.MODE_ILLEGAL; }
        if (state.decision() != null && !StartingDecision.supports(JSON.readTree(state.decision()))) {
            return OperationAdmissionFailure.Kind.DECISION_UNAVAILABLE;
        }
        if (state.player() == null || !"CHARACTER".equals(state.kind())) {
            return OperationAdmissionFailure.Kind.ACTOR_UNAVAILABLE;
        }
        return null;
    }

    /** Throw a sanitized category; escaping the caller's transaction guarantees rollback. */
    private static void fail(OperationAdmissionFailure.Kind kind) { throw new OperationAdmissionFailure(kind); }

    /**
     * Result of {@link #exploration}; exactly one component is present.
     *
     * @param player the creation player who may act
     * @param refusal why no exploration command is eligible
     */
    record Explorer(UUID player, OperationAdmissionFailure.Kind refusal) { }

    /** Call-local committed eligibility fields; never exposed through a public projection. */
    private record State(String mode, String decision, UUID player, String kind) { }
}
