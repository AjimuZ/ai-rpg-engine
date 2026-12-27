package org.rpgengine.panels;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.rpgengine.knowledge.KnowledgeRefs;
import org.rpgengine.world.LifeStatus;
import org.rpgengine.world.Romances;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The people of the world as the player's character knows them, for the in-game book (P22.9-B, ADR 0089).
 *
 * <p><b>Who is known.</b> Somebody the character has seen or dealt with, somebody another person told them something about, and somebody
 * whose existence was revealed to them. A person the pack keeps secret is known only when seen or revealed: a rumor about them is not
 * enough. Everybody else is absent, so the caller cannot count or find them.
 *
 * <p><b>As of the last time.</b> Where a person is, and what has become of them, is what the character saw last or was told since. The
 * stored place and status of a person are read only for the moment in which the character saw them. Somebody who has died, left or moved
 * unseen is therefore still where they were.
 *
 * <p>A person is identified by the actor, never by the ID of the pack: that ID can give the name away, and the page stays the same when
 * the name is learned. Everything is read in the caller's snapshot; nothing is written.
 */
final class KnownPeople {
    /** Most promises told of one person, the latest. */
    static final int MAX_VOWS = 100;

    private final JdbcTemplate jdbc;

    /** @param jdbc JDBC access joined to the caller's snapshot */
    KnownPeople(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    /** What the character has to do with somebody, the closest first. */
    enum Tie {
        /** They are where the character is. */
        HERE,
        /** The character has seen them or dealt with them. */
        SEEN,
        /** The character only knows of them. */
        HEARD
    }

    /**
     * Where the character last knew somebody to be.
     *
     * @param place canonical location
     * @param seconds world time of that moment
     * @param revision its commit
     * @param observed whether the character saw them there, and was not told
     * @param informant who told it, or null
     * @param missed when the character looked for them there again and did not find them, or null
     */
    record Sighting(String place, long seconds, long revision, boolean observed, UUID informant, Long missed) { }

    /**
     * The first thing the character and somebody were part of.
     *
     * @param sequence its public event
     * @param place where it was, or null
     */
    record Meeting(long sequence, long seconds, String place) { }

    /**
     * Somebody the character knows.
     *
     * @param definition canonical pack definition, only to look up public texts, or null
     * @param name what the character calls them
     * @param sighting null when the character neither saw them nor was told where they are
     * @param met null when nothing between the two is on record
     * @param changed revision in which what the character knows of them last grew: when the two met, when somebody said where they are, a
     *        stage of the bond, a promise made or ended, and a statement about them or by them; seeing them again is no such thing
     */
    record Person(UUID id, String definition, String name, Tie tie, Sighting sighting, Meeting met, long changed) {
        /** @return whether the character knows what they look like */
        boolean seen() {
            return tie != Tie.HEARD;
        }
    }

    /**
     * Read everybody the character knows.
     *
     * @param campaign authorized campaign
     * @param player the player's character
     * @param here where the character is, or null
     * @param disclosed canonical IDs of the definitions the pack does not keep secret
     * @param revealed typed references of what was revealed to the character
     * @return the people in the order of their identities
     */
    List<Person> all(UUID campaign, UUID player, String here, Set<String> disclosed, Set<String> revealed) {
        return jdbc.query("select a.id, a.definition_id, actor_name_for(?, a), s.location_id, s.observed_world_time, s.observed_revision, "
                + "s.acquisition = 'OBSERVED', s.informant_actor_id, s.absence_world_time, m.event_sequence, m.episode_world_time, "
                + "m.location_id, greatest(m.episode_revision, case when s.acquisition = 'TOLD' or m.event_sequence is null then "
                + "s.observed_revision end, (select max(e.state_revision) from campaign_event e where e.campaign_id = a.campaign_id and "
                + "e.event_type in ('BOND_DEEPENED', 'ROMANCE_ANSWERED', 'ROMANCE_ENDED') and " + Romances.MAY_BE_TOLD + " and "
                + "e.payload ->> 'counterpartyActorId' = a.id::text and e.payload ->> 'actorId' = cast(? as text)), (select "
                + "max(greatest(v.made_revision, v.resolved_revision)) from actor_commitment v where v.campaign_id = a.campaign_id and "
                + "(v.debtor_actor_id = a.id and v.creditor_actor_id = ? or v.debtor_actor_id = ? and "
                + "v.creditor_actor_id = a.id)), (select max(b.learned_revision) from knowledge_belief b join knowledge_claim c on "
                + "c.campaign_id = b.campaign_id and c.id = b.claim_id where b.campaign_id = a.campaign_id and b.holder_actor_id = ? and "
                + "b.superseded_revision is null and (b.informant_actor_id = a.id or c.subject_ref = 'actor:' || a.id)), (select "
                + "max(k.established_revision) from knowledge_claim k where k.campaign_id = a.campaign_id and k.disclosure = 'COMMON' and "
                + "k.superseded_revision is null and k.subject_ref = 'actor:' || a.id), 0) from actor a left join actor_sighting s on "
                + "s.campaign_id = a.campaign_id and s.observer_actor_id = ? and s.subject_actor_id = a.id left join lateral (select "
                + "p.event_sequence, p.episode_world_time, p.location_id, p.episode_revision from "
                + "actor_episode p where p.campaign_id = a.campaign_id and p.actor_id = a.id and p.noticed order by p.event_sequence "
                + "limit 1) m on true where a.campaign_id = ? and a.kind = 'NPC' and (s.subject_actor_id is not null or m.event_sequence "
                + "is not null or 'actor:' || a.id = any(cast(? as text[])) or exists(select 1 from knowledge_belief b join "
                + "knowledge_claim c on c.campaign_id = b.campaign_id and c.id = b.claim_id where b.campaign_id = a.campaign_id and "
                + "b.holder_actor_id = ? and b.superseded_revision is null and c.superseded_revision is null and c.subject_ref = "
                + "'actor:' || a.id)) order by a.id", (row, index) -> {
                    Sighting sighting = row.getString(4) == null ? null : new Sighting(row.getString(4), row.getLong(5), row.getLong(6),
                            row.getBoolean(7), row.getObject(8, UUID.class), (Long) row.getObject(9));
                    Long first = (Long) row.getObject(10);
                    var met = first == null ? null : new Meeting(first, row.getLong(11), row.getString(12));
                    return new Person(row.getObject(1, UUID.class), row.getString(2), row.getString(3), tie(sighting, met, here),
                            sighting, met, row.getLong(13));
                }, player, player, player, player, player, player, campaign, revealed.toArray(new String[0]), player).stream()
                .filter(person -> person.seen() || person.definition() != null && disclosed.contains(person.definition())
                        || revealed.contains(KnowledgeRefs.actor(person.id()))).toList();
    }

    private static Tie tie(Sighting sighting, Meeting met, String here) {
        boolean observed = sighting != null && sighting.observed();
        return observed && sighting.missed() == null && sighting.place().equals(here) ? Tie.HERE
                : observed || met != null ? Tie.SEEN : Tie.HEARD;
    }

    /**
     * What the character knows has become of somebody.
     *
     * @param campaign authorized campaign
     * @param player the player's character
     * @param person somebody of {@link #all}
     * @return the status they were last seen in or, since then, told to have; null when the character has neither seen nor heard any
     */
    LifeStatus life(UUID campaign, UUID player, Person person) {
        var changes = jdbc.query("select l.changed_revision, l.status_before, l.status_after, exists(select 1 from knowledge_claim c "
                + "where c.campaign_id = l.campaign_id and c.fact_ref = l.fact_ref and c.superseded_revision is null and (c.disclosure = "
                + "'COMMON' or exists(select 1 from knowledge_belief b where b.campaign_id = c.campaign_id and b.claim_id = c.id and "
                + "b.holder_actor_id = ? and b.superseded_revision is null and b.stance in ('KNOWS', 'BELIEVES')))) from "
                + "actor_life_change l where l.campaign_id = ? and l.actor_id = ? order by l.changed_revision", (row, index) ->
                        new Change(row.getLong(1), LifeStatus.valueOf(row.getString(2)), LifeStatus.valueOf(row.getString(3)),
                                row.getBoolean(4)), player, campaign, person.id());
        // Without a change a person still has the status the campaign began with, so the stored one is what the character saw.
        var start = !changes.isEmpty() ? changes.getFirst().before() : LifeStatus.valueOf(Objects.requireNonNull(jdbc.queryForObject(
                "select life_status from actor where campaign_id = ? and id = ?", String.class, campaign, person.id())));
        var sighting = person.sighting();
        return life(start, changes, sighting == null || !sighting.observed() ? null : sighting.revision());
    }

    /**
     * One change of a life.
     *
     * @param revision its commit
     * @param known whether the character knows the fact that tells it
     */
    record Change(long revision, LifeStatus before, LifeStatus after, boolean known) { }

    /**
     * What is known of a life.
     *
     * @param start status the campaign began with
     * @param changes every change, the oldest first
     * @param seen commit in which the character last saw the person, or null
     * @return the status at that moment, replaced by the last later change the character knows of; null for neither
     */
    static LifeStatus life(LifeStatus start, List<Change> changes, Long seen) {
        LifeStatus status = seen == null ? null : start;
        for (Change change : changes) {
            if (seen != null && change.revision() <= seen || change.known()) {
                status = change.after();
            }
        }
        return status;
    }

    /** A stage a bond has reached: the author's name for it, its language and the event that began it. */
    record Stage(String name, String locale, long sequence, long seconds) { }

    /** Every stage the bond with somebody has reached, the first one first; the character is there when a stage begins. */
    List<Stage> stages(UUID campaign, UUID player, UUID person) {
        return jdbc.query("select payload ->> 'name', payload ->> 'locale', sequence, world_time_seconds from campaign_event where "
                + "campaign_id = ? and event_type = 'BOND_DEEPENED' and payload ->> 'actorId' = ? and payload ->> 'counterpartyActorId' = "
                + "? order by sequence", (row, index) -> new Stage(row.getString(1), row.getString(2), row.getLong(3), row.getLong(4)),
                campaign, player.toString(), person.toString());
    }

    /**
     * Something promised between the character and somebody.
     *
     * @param kind {@code PROMISE}, {@code OBLIGATION} or {@code AGREEMENT}
     * @param owed whether the character owes it
     * @param status {@code OPEN}, {@code FULFILLED}, {@code BROKEN} or {@code RELEASED}
     * @param made world time it was made
     * @param due world time it is due by, or null
     * @param ended world time it ended, or null while it is open
     */
    record Vow(String kind, boolean owed, String terms, String locale, String status, long made, Long due, Long ended) { }

    /** What the two have promised each other, the latest first and at most {@value #MAX_VOWS}; both parties know of it. */
    List<Vow> vows(UUID campaign, UUID player, UUID person) {
        return jdbc.query("select kind, debtor_actor_id = ?, terms, terms_locale, status, made_world_time, due_world_time, "
                + "resolved_world_time from actor_commitment where campaign_id = ? and (debtor_actor_id = ? and creditor_actor_id = ? or "
                + "debtor_actor_id = ? and creditor_actor_id = ?) order by made_revision desc, id limit ?", (row, index) -> new Vow(
                        row.getString(1), row.getBoolean(2), row.getString(3), row.getString(4), row.getString(5), row.getLong(6),
                        (Long) row.getObject(7), (Long) row.getObject(8)), player, campaign, player, person, person, player, MAX_VOWS);
    }
}
