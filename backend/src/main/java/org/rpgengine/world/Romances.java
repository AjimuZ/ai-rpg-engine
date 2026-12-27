package org.rpgengine.world;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.rpgengine.rules.CanonicalJson;
import org.rpgengine.rules.WorldClock;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Reads what is between the player's character and the people of the world in matters of love (P22.7-D, ADR 0091), and what somebody
 * answers now. Nothing here writes.
 *
 * <p><b>Two switches.</b> The pack enables the module and the player turns it on for one campaign, confirming that their character is
 * an adult ({@code campaign_romance}, migration V50). Without the row, or with it turned off, there is no romance: nothing is offered,
 * asked or told, and what was recorded before stays as it is. Whoever reads events or narrations to tell them again asks
 * {@link #MAY_BE_TOLD} or {@link #NARRATION_MAY_BE_TOLD} (ADR 0108).
 *
 * <p><b>The record.</b> The public events {@code ROMANCE_ANSWERED} and {@code ROMANCE_ENDED} of the player's commands are the only record
 * of a step. A person steps back when the bond falls below what they set for it. A rule of the world cannot add an event to a commit, so
 * this is read from the recorded change that crossed the line, and like an ending it stays: a value that rises again brings nothing back.
 */
public final class Romances {
    /** The person answered a question of the player's character: {@code step}, {@code answer} and, for "not yet", {@code reason}. */
    public static final String ANSWERED = "ROMANCE_ANSWERED";
    /** The player's character stepped back. */
    public static final String ENDED = "ROMANCE_ENDED";
    /** Whether the player allows romance in the campaign of an event {@code e}; what {@link Settings#on} is for one campaign. */
    public static final String ALLOWED = "exists(select 1 from campaign_romance r where r.campaign_id = e.campaign_id and r.enabled and "
            + "r.adult_confirmed)";
    /** Whether an event {@code e} may be told now, to the player or to a model: one of a romance only while the player allows it. */
    public static final String MAY_BE_TOLD = "(e.event_type not in ('" + ANSWERED + "', '" + ENDED + "') or " + ALLOWED + ")";
    /** Whether the narration {@code n} may be told again now, because everything that happened in its command may. */
    public static final String NARRATION_MAY_BE_TOLD = "not exists(select 1 from campaign_event e where e.campaign_id = n.campaign_id and "
            + "e.operation_id = n.operation_id and not " + MAY_BE_TOLD + ")";

    /** Static readers only. */
    private Romances() { }

    /**
     * What the player allows in a campaign.
     *
     * @param on whether there can be a romance at all; only with an adult protagonist
     * @param farthest the last step the player wants to be offered
     * @param reserved whether it is told with words and small gestures only
     */
    public record Settings(boolean on, RomanceRules.Step farthest, boolean reserved) {
        /** What holds until the player decides. */
        public static final Settings OFF = new Settings(false, RomanceRules.Step.COMMITTED, false);
    }

    /** How a romance ended. */
    public enum Ending {
        /** The player's character stepped back. */
        ENDED,
        /** The person stepped back. */
        LEFT
    }

    /**
     * Where a romance stands.
     *
     * @param step what the two are to each other, or null when it did not begin or is over
     * @param ending how the last one ended, or null when there was none or a new one has begun
     * @param refused whether the person said no for good
     * @param since world time of the last step or ending, 0 before anything happened
     * @param asked world time of the last "not yet" since then, or null
     */
    public record Standing(RomanceRules.Step step, Ending ending, boolean refused, long since, Long asked) {
        /** Before anything happened. */
        static final Standing NONE = new Standing(null, null, false, 0, null);

        /** @return the word for it that pages and events use, or null before anything happened */
        public String token() {
            return step != null ? step.token() : ending == null ? null : ending == Ending.ENDED ? "ended" : "left";
        }

        /**
         * The step the player can ask for. The question is there again on the next world day after a "not yet", and never after a no.
         *
         * @param settings what the player allows
         * @param now world time
         * @return the next step, or null when nothing can be asked now
         */
        public RomanceRules.Step open(Settings settings, long now) {
            var next = step == null ? RomanceRules.Step.INTERESTED : step.next();
            return !settings.on() || refused || next == null || next.compareTo(settings.farthest()) > 0
                    || asked != null && asked / WorldClock.DAY == now / WorldClock.DAY ? null : next;
        }
    }

    /**
     * Whether a campaign has anything to turn on.
     *
     * @param rules relationship rules of the pinned content, by canonical NPC definition ID
     * @return whether somebody in it can be interested
     */
    public static boolean offered(Map<String, RelationshipRules> rules) {
        return rules.values().stream().anyMatch(known -> known.romance() != null && known.romance().dimension() != null);
    }

    /**
     * Read what the player allows. A stored row that no adult protagonist was confirmed for counts as off; the database refuses one that
     * is on.
     *
     * @param jdbc JDBC access joined to the caller's transaction or snapshot
     * @param campaign campaign scope
     * @return the settings, {@link Settings#OFF} without a decision
     */
    public static Settings settings(JdbcTemplate jdbc, UUID campaign) {
        return jdbc.query("select enabled and adult_confirmed, farthest, reserved from campaign_romance where campaign_id = ?",
                (row, index) -> new Settings(row.getBoolean(1), RomanceRules.Step.valueOf(row.getString(2)), row.getBoolean(3)),
                campaign).stream().findFirst().orElse(Settings.OFF);
    }

    /**
     * Bind the audience policy of a model's task to whether its context may hold something of a romance. A conversation belongs to one
     * policy hash, so one that may know of a romance is never gone on with by a task that may not, however late the first of them was
     * sent (ADR 0108).
     *
     * @param policyHash hash of the audience policy
     * @param told whether the player allows romance, or the task is about a command that has an event of one
     * @return the hash of the task's binding
     */
    public static String policy(String policyHash, boolean told) {
        return told ? CanonicalJson.sha256(policyHash + "|romance") : policyHash;
    }

    /**
     * Read where a romance stands.
     *
     * @param jdbc JDBC access joined to the caller's transaction or snapshot
     * @param campaign campaign scope
     * @param rules rules of the person, with a romance
     * @param person who
     * @param player the player's character
     * @param until last world revision whose changes of the bond count, or null for all; an answer always counts
     * @return the standing
     */
    public static Standing standing(JdbcTemplate jdbc, UUID campaign, RelationshipRules rules, UUID person, UUID player, Long until) {
        var romance = rules.romance();
        var standing = new Standing[] {Standing.NONE};
        jdbc.query("select r.kind, r.step, r.answer, r.happened from (select e.state_revision as revision, 0 as later, e.sequence as "
                + "position, e.event_type as kind, e.payload ->> 'step' as step, e.payload ->> 'answer' as answer, e.world_time_seconds "
                + "as happened from campaign_event e where e.campaign_id = ? and e.event_type in ('ROMANCE_ANSWERED', 'ROMANCE_ENDED') "
                + "and e.payload ->> 'counterpartyActorId' = ? and e.payload ->> 'actorId' = ? union all select c.changed_revision, 1, "
                + "c.ordinal, 'FELL', null, null, c.changed_world_time from relationship_change c where c.campaign_id = ? and "
                + "c.holder_actor_id = ? and c.subject_actor_id = ? and c.dimension_id = ? and c.value_after < ? and (cast(? as bigint) "
                + "is null or c.changed_revision <= ?)) r order by r.revision, r.later, r.position", row -> {
                    standing[0] = after(standing[0], row.getString(1), RomanceRules.Step.of(row.getString(2)), row.getString(3),
                            row.getLong(4));
                }, campaign, person.toString(), player.toString(), campaign, person, player, romance.dimension(), romance.endsBelow(),
                until, until);
        return standing[0];
    }

    /** What one recorded thing makes of a standing. */
    static Standing after(Standing before, String kind, RomanceRules.Step step, String answer, long time) {
        return switch (kind) {
            case ENDED -> before.step() == null ? before : new Standing(null, Ending.ENDED, before.refused(), time, null);
            // The person can only step back from something.
            case "FELL" -> before.step() == null ? before : new Standing(null, Ending.LEFT, before.refused(), time, null);
            default -> switch (answer) {
                case "yes" -> new Standing(step, null, before.refused(), time, null);
                case "no" -> new Standing(before.step(), before.ending(), true, before.since(), null);
                default -> new Standing(before.step(), before.ending(), before.refused(), before.since(), time);
            };
        };
    }

    /**
     * Answer the question for a step, from the person's rules and the committed state.
     *
     * @param jdbc JDBC access joined to the caller's transaction
     * @param campaign campaign scope
     * @param rules every relationship rule of the pinned content, by canonical NPC definition ID
     * @param origin definition of the person, whose rules have a romance
     * @param person who is asked
     * @param player the player's character
     * @param step the step asked for
     * @param now world time
     * @return the answer
     */
    public static RomanceRules.Answer answer(JdbcTemplate jdbc, UUID campaign, Map<String, RelationshipRules> rules, String origin,
            UUID person, UUID player, RomanceRules.Step step, long now) {
        var bond = rules.get(origin);
        var romance = bond.romance();
        if (romance.dimension() == null) {
            return RomanceRules.Answer.NO;
        }
        var stages = Relationships.standing(jdbc, campaign, bond, person, player);
        var standing = standing(jdbc, campaign, bond, person, player, null);
        return romance.answer(step, new RomanceRules.Situation(
                Relationships.value(jdbc, campaign, bond, person, player, romance.dimension()),
                stages == null ? Set.of() : stages.reached(), stages != null && bond.strained(stages.reached(), stages.value()),
                taken(jdbc, campaign, rules, person, romance.exclusive(), player),
                standing.token() == null ? null : now / WorldClock.DAY - standing.since() / WorldClock.DAY));
    }

    /** Whether the character is a couple with somebody else who is alive, and that person or the one asked wants to be the only one. */
    private static boolean taken(JdbcTemplate jdbc, UUID campaign, Map<String, RelationshipRules> rules, UUID person,
            boolean exclusive, UUID player) {
        var others = new HashMap<UUID, RelationshipRules>();
        jdbc.query("select a.id, a.definition_id from actor a where a.campaign_id = ? and a.kind = 'NPC' and a.id <> ? and "
                + "a.life_status <> 'DEAD' and a.id::text in (select e.payload ->> 'counterpartyActorId' from campaign_event e where "
                + "e.campaign_id = ? and e.event_type = 'ROMANCE_ANSWERED' and e.payload ->> 'answer' = 'yes' and e.payload ->> "
                + "'actorId' = ?)", row -> {
                    var known = rules.get(row.getString(2));
                    if (known != null && known.romance() != null && (exclusive || known.romance().exclusive())) {
                        others.put(row.getObject(1, UUID.class), known);
                    }
                }, campaign, person, campaign, player.toString());
        return others.entrySet().stream().anyMatch(other -> {
            var step = standing(jdbc, campaign, other.getValue(), other.getKey(), player, null).step();
            return step != null && step.compareTo(RomanceRules.Step.TOGETHER) >= 0;
        });
    }
}
