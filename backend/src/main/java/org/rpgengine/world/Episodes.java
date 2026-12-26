package org.rpgengine.world;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import org.rpgengine.knowledge.KnowledgeLedger;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What each person of the world was part of or saw (P22.6-B, ADR 0081). A commit writes one row for each person and public event
 * they can remember; the event alone says what happened. Somebody without a row for an event does not remember it, so they can
 * neither tell it nor be told to have been there. What happened before these rows existed has none, and nothing guesses it.
 *
 * <p><b>Who.</b> The people an event names, and everybody of the world who stands where the player's character is. When a lost fight
 * brings the character somewhere else ({@link Left}, P22.12-D), what came before that is remembered by who was at the place of the fight,
 * and the rest by who is where the character came to. Somebody hidden
 * remembers too, and the row says that the player's character did not notice them. The dead remember nothing. Somebody a promise concerns learns how it ended wherever they are, as
 * the ledger lets both parties know it, and the row says that they were told.
 *
 * <p><b>What.</b> Public events only: what a person says reaches the player, so nobody remembers here what the player could not
 * know. Journeys, quests and what the player's character does with their own things are not remembered by anybody. Neither is an authored
 * moment that passes without a decision (P22.11-B).
 */
public final class Episodes {
    /** Most rows of one commit; whom something happened to comes before who only saw it. */
    static final int MAX_ROWS = 256;
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** How a person comes to remember something. The database pins the names. */
    public enum Role {
        /** It happened to this person, or with them. */
        TARGET,
        /** This person stood by. */
        WITNESS,
        /** It concerns this person, who was elsewhere. */
        TOLD
    }

    /** What is remembered. The database pins the names. */
    public enum Kind {
        /** Words said to somebody, without anything that says more about them in the same commit. */
        TALK(false, false),
        /** Somebody told a fact or a rumor. */
        LESSON(false, false),
        GIFT(true, false),
        /** The person was offered something and did not take it. */
        DECLINED(false, false),
        TRADE(false, false),
        /** An ability or a thing used on somebody. */
        DEED(false, false),
        PROMISE_MADE(true, false),
        PROMISE_KEPT(true, false),
        PROMISE_BROKEN(true, false),
        PROMISE_RELEASED(false, false),
        /** The bond between the two became something more. */
        DEEPENED(true, false),
        /** The player's character asked for more and did not get a yes (P22.7-D). */
        COURTED(false, false),
        /** The two took a step in a romance. */
        ROMANCE(true, false),
        /** The player's character ended the romance. */
        PARTED(true, false),
        TAKEN(true, true),
        FREED(true, true),
        WENT_AWAY(false, false),
        CAME_BACK(false, false),
        DIED(true, true),
        /** A fight that ended where the person stood. */
        FIGHT(false, false),
        /** An authored moment that only told something, with the person in it (P22.11-B). */
        SCENE(false, false),
        /** What the player's character decided in an authored moment with the person. */
        CHOICE(true, false),
        /** The person was won over, or will not be for now (P22.12-B). */
        CONTEST(true, false),
        /** The person began to travel with the player's character. */
        JOINED(true, false),
        /** The person stopped travelling with them. */
        LEFT(true, false);

        private final boolean ownPinned;
        private final boolean seenPinned;

        Kind(boolean ownPinned, boolean seenPinned) {
            this.ownPinned = ownPinned;
            this.seenPinned = seenPinned;
        }

        /** @return whether later memories never crowd this one out, for a person who has it in that role */
        boolean pinned(Role role) {
            return role == Role.WITNESS ? seenPinned : ownPinned;
        }

        /** @return whether it is worth remembering for who stood by although it names nobody of the world who is alive */
        boolean forWitnesses() {
            return this == DIED || this == FIGHT;
        }
    }

    /**
     * One public event as something to remember.
     *
     * @param sequence campaign sequence of the event
     * @param kind what it is
     * @param people the people it names, the player's character possibly among them
     * @param open whether somebody standing by notices it; the time of a promise runs out unseen
     */
    record Moment(long sequence, Kind kind, Set<UUID> people, boolean open) {
        /** Freeze the people. */
        Moment {
            Objects.requireNonNull(kind, "kind");
            people = Set.copyOf(people);
        }
    }

    /**
     * Somebody of the world an event names.
     *
     * @param here whether they stand where the player's character is
     * @param met whether they already remember something that happened to them
     */
    record Known(boolean here, boolean met) { }

    /**
     * The place a commit takes the player's character away from after something happened there.
     *
     * @param place canonical location ID
     * @param people everybody of the world who was there, in a fixed order; empty for a crowd nobody can be told apart in
     * @param noticed those of them the player's character saw
     */
    public record Left(String place, List<UUID> people, Set<UUID> noticed) {
        /** Freeze the people. */
        public Left {
            Objects.requireNonNull(place, "place");
            people = List.copyOf(people);
            noticed = Set.copyOf(noticed);
        }
    }

    /**
     * Somebody who began or stopped travelling with the player's character.
     *
     * @param person who
     * @param sequence the event that brought it about
     */
    record Bond(UUID person, long sequence) { }

    /**
     * One memory.
     *
     * @param person whose
     * @param sequence campaign sequence of the event
     * @param role how they come to it
     * @param kind what it is
     * @param noticed whether the player's character saw the person there
     * @param pinned whether later memories never crowd it out
     */
    record Row(UUID person, long sequence, Role role, Kind kind, boolean noticed, boolean pinned) { }

    /** Static transaction participant only. */
    private Episodes() { }

    /**
     * Read who is where the player's character still is, before a commit takes it away from there.
     *
     * @param jdbc JDBC access joined to the caller's locked transaction
     * @param campaign campaign whose row the caller has locked
     * @param player the player whose intention commits
     * @param perceived whom the player's character sees there
     * @return the place and its people, or null when the character is nowhere
     */
    public static Left leaving(JdbcTemplate jdbc, UUID campaign, UUID player, Set<UUID> perceived) {
        String place = place(jdbc, campaign, player);
        return place == null ? null : new Left(place, standing(jdbc, campaign, place), perceived);
    }

    private static String place(JdbcTemplate jdbc, UUID campaign, UUID player) {
        var located = jdbc.queryForList("select location_id from actor where campaign_id = ? and id = ?", String.class, campaign,
                player);
        return located.isEmpty() ? null : located.getFirst();
    }

    /** Everybody of the world at a place. Like the player's own perception, a crowd beyond the bound records nobody who only stood by. */
    private static List<UUID> standing(JdbcTemplate jdbc, UUID campaign, String place) {
        List<UUID> present = place == null ? List.of() : jdbc.queryForList("select id from actor where campaign_id = ? and "
                + "location_id = ? and kind = 'NPC' and life_status in ('ACTIVE', 'CAPTIVE') order by id limit ?", UUID.class,
                campaign, place, KnowledgeLedger.MAX_OBSERVED + 1);
        return present.size() > KnowledgeLedger.MAX_OBSERVED ? List.of() : present;
    }

    /**
     * Record what this commit gives people to remember.
     *
     * @param jdbc JDBC access joined to the caller's locked transaction, after the operation's events and every rule of the world, so
     *        that people stand where they are at the committed world time
     * @param campaign campaign whose row the caller has locked
     * @param player the player whose intention commits
     * @param perceived whom the player's character sees where it is now
     * @param left the place this commit took the character away from after something happened there, read by {@link #leaving} before it
     *        did, or null when everything happened where the character is now
     * @param at provenance of the committing operation
     */
    public static void recordWithin(JdbcTemplate jdbc, UUID campaign, UUID player, Set<UUID> perceived, Left left,
            KnowledgeLedger.Provenance at) {
        Objects.requireNonNull(campaign, "campaign");
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(at, "at");
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("episodes require the caller's transaction");
        }
        var moments = new ArrayList<Moment>();
        jdbc.query("select sequence, event_type, payload::text from campaign_event where campaign_id = ? and state_revision = ? and "
                + "visibility = 'PUBLIC' order by sequence", row -> {
                    var moment = moment(row.getLong(1), row.getString(2), JSON.readTree(row.getString(3)));
                    if (moment != null) {
                        moments.add(moment);
                    }
                }, campaign, at.revision());
        var bonds = new HashMap<Bond, Kind>();
        jdbc.query("select holder_actor_id, cause_event_sequence, membership from relationship_change where campaign_id = ? and "
                + "changed_revision = ? and subject_actor_id = ? and membership is not null order by ordinal", row -> {
                    bonds.put(new Bond(row.getObject(1, UUID.class), row.getLong(2)), Kind.valueOf(row.getString(3)));
                }, campaign, at.revision(), player);
        if (moments.isEmpty() && bonds.isEmpty()) {
            return;
        }
        String here = place(jdbc, campaign, player);
        var named = Stream.concat(moments.stream().flatMap(moment -> moment.people().stream()), bonds.keySet().stream().map(Bond::person))
                .distinct().map(UUID::toString).toArray(String[]::new);
        var people = new HashMap<UUID, Known>();
        jdbc.query("select a.id, coalesce(a.location_id = ?, false), exists(select 1 from actor_episode p where p.campaign_id = "
                + "a.campaign_id and p.actor_id = a.id and p.role = 'TARGET') from actor a where a.campaign_id = ? and a.kind = 'NPC' "
                + "and a.life_status <> 'DEAD' and a.id = any(cast(? as uuid[]))", row -> {
                    people.put(row.getObject(1, UUID.class), new Known(row.getBoolean(2), row.getBoolean(3)));
                }, here, campaign, named);
        // Everything up to the move that ends a lost fight happened where it began.
        var moved = left == null ? List.<Long>of() : jdbc.queryForList("select sequence from campaign_event where campaign_id = ? and "
                + "state_revision = ? and event_type = 'ACTOR_MOVED' and payload ->> 'actorId' = ? order by sequence limit 1", Long.class,
                campaign, at.revision(), player.toString());
        long until = moved.isEmpty() ? 0 : moved.getFirst();
        // Whoever died or went away in this very commit was there, and keeps no more of it than anybody else who does.
        var before = left == null ? null : new Left(left.place(), jdbc.queryForList("select id from actor where campaign_id = ? and "
                + "id = any(cast(? as uuid[])) and life_status in ('ACTIVE', 'CAPTIVE') order by id", UUID.class, campaign,
                left.people().stream().map(UUID::toString).toArray(String[]::new)), left.noticed());
        jdbc.batchUpdate("insert into actor_episode (campaign_id, actor_id, event_sequence, role, kind, noticed, pinned, location_id, "
                + "episode_revision, episode_world_time) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                rows(moments, people, standing(jdbc, campaign, here), perceived, bonds, before, until).stream().map(row -> new Object[] {
                        campaign, row.person(), row.sequence(), row.role().name(), row.kind().name(), row.noticed(), row.pinned(),
                        row.role() == Role.TOLD ? null : row.sequence() < until ? before.place() : here, at.revision(), at.worldTime()})
                        .toList());
    }

    /**
     * Decide who remembers what when the character may have been taken elsewhere in between.
     *
     * @param left where the character was at first, or null
     * @param until sequence of the event that took it away; what comes before happened at that place
     * @return the memories of both places, at most {@value #MAX_ROWS}, those of the first place before the others
     */
    static List<Row> rows(List<Moment> moments, Map<UUID, Known> people, List<UUID> present, Set<UUID> perceived,
            Map<Bond, Kind> bonds, Left left, long until) {
        if (left == null) {
            return rows(moments, people, present, perceived, bonds);
        }
        var there = new HashMap<UUID, Known>();
        people.forEach((person, known) -> there.put(person, new Known(left.people().contains(person), known.met())));
        var before = rows(moments.stream().filter(moment -> moment.sequence() < until).toList(), there, left.people(), left.noticed(),
                part(bonds, until, true));
        // Whoever the fight was the first thing with has met the character by now.
        var met = new HashMap<UUID, Known>();
        people.forEach((person, known) -> met.put(person, new Known(known.here(), known.met() || before.stream()
                .anyMatch(row -> row.person().equals(person) && row.role() == Role.TARGET))));
        var after = rows(moments.stream().filter(moment -> moment.sequence() >= until).toList(), met, present, perceived,
                part(bonds, until, false));
        return Stream.concat(before.stream(), after.stream()).limit(MAX_ROWS).toList();
    }

    private static Map<Bond, Kind> part(Map<Bond, Kind> bonds, long until, boolean before) {
        var part = new HashMap<Bond, Kind>();
        bonds.forEach((bond, kind) -> {
            if (bond.sequence() < until == before) {
                part.put(bond, kind);
            }
        });
        return part;
    }

    /**
     * Read one public event as something to remember.
     *
     * @param sequence campaign sequence
     * @param type event type
     * @param payload its body
     * @return the moment, or null when nobody of the world remembers such an event
     */
    static Moment moment(long sequence, String type, JsonNode payload) {
        return switch (type) {
            case "SPEECH_DELIVERED" -> new Moment(sequence, Kind.TALK, people(payload, "speakerActorId", "recipientActorId"), true);
            case "FACT_LEARNED", "RUMOR_HEARD" -> new Moment(sequence, Kind.LESSON, people(payload, "informantActorId"), true);
            case "ITEM_TRANSFERRED" -> new Moment(sequence, Kind.GIFT, people(payload, "fromActorId", "toActorId"), true);
            case "GIFT_DECLINED" -> new Moment(sequence, Kind.DECLINED, people(payload, "fromActorId", "toActorId"), true);
            case "BOND_DEEPENED" -> new Moment(sequence, Kind.DEEPENED, people(payload, "counterpartyActorId"), true);
            case "ROMANCE_ANSWERED" -> new Moment(sequence, "yes".equals(token(payload, "answer")) ? Kind.ROMANCE : Kind.COURTED,
                    people(payload, "counterpartyActorId"), true);
            // Somebody elsewhere is told, and nobody stands by.
            case "ROMANCE_ENDED" -> new Moment(sequence, Kind.PARTED, people(payload, "counterpartyActorId"),
                    payload.path("present").asBoolean(false));
            case "ITEM_TRADED" -> new Moment(sequence, Kind.TRADE, people(payload, "actorId", "counterpartyActorId"), true);
            case "ABILITY_USED", "ITEM_USED" -> new Moment(sequence, Kind.DEED, listed(payload, "targetActorIds"), true);
            // A moment that asks is remembered by how it ends, and one that passes is no memory (P22.11-B).
            case "MOMENT_BEGAN" -> payload.path("open").asBoolean(true) ? null
                    : new Moment(sequence, Kind.SCENE, listed(payload, "withActorIds"), true);
            case "MOMENT_ENDED" -> token(payload, "choice") == null ? null
                    : new Moment(sequence, Kind.CHOICE, listed(payload, "withActorIds"), true);
            // A debt is owed to whoever the author says, also when they are elsewhere (P22.12-D2).
            case "PROMISE_MADE" -> promise(sequence, Kind.PROMISE_MADE, payload, !"debt".equals(token(payload, "basis")));
            // Said or done before the person, unless a quest ended elsewhere keeps it.
            case "PROMISE_KEPT" -> promise(sequence, Kind.PROMISE_KEPT, payload, !"quest".equals(token(payload, "basis")));
            case "PROMISE_BROKEN" -> promise(sequence, Kind.PROMISE_BROKEN, payload, false);
            // Whoever could not come to a meeting does not know who was there, and two who travel together have nothing to remember of it
            // (P22.10-D). Whoever could not take what they were owed was not asked (P22.12-D2).
            case "PROMISE_RELEASED" -> Set.of("absent", "together", "gone").contains(String.valueOf(token(payload, "cause"))) ? null
                    : promise(sequence, Kind.PROMISE_RELEASED, payload, true);
            case "MEETING_DECLINED" -> new Moment(sequence, Kind.TALK, people(payload, "counterpartyActorId"), true);
            // Until it is decided a contest is talk between the two.
            case "CONTEST_STEP" -> new Moment(sequence, token(payload, "result") == null ? Kind.TALK : Kind.CONTEST,
                    people(payload, "counterpartyActorId"), true);
            case "LIFE_CHANGED" -> {
                var kind = life(token(payload, "before"), token(payload, "after"));
                yield kind == null ? null : new Moment(sequence, kind, people(payload, "subjectActorId"), true);
            }
            case "ENCOUNTER_SETTLED" -> new Moment(sequence, Kind.FIGHT, Set.of(), true);
            // Only whoever carried the character out knows how a lost fight went on; the others saw how it ended (P22.12-D).
            case "DEFEAT_SUFFERED" -> payload.has("byActorId") ? new Moment(sequence, Kind.FIGHT, people(payload, "byActorId"), false)
                    : null;
            default -> null;
        };
    }

    /**
     * Decide who remembers what.
     *
     * @param moments what there is to remember, in the order it happened
     * @param people the living people of the world the moments name; whoever is missing here remembers nothing of it
     * @param present everybody of the world where the player's character is, in a fixed order
     * @param perceived those of them the player's character sees
     * @param bonds who began or stopped travelling with the player's character, and by which event
     * @return the memories, at most {@value #MAX_ROWS}: first what happened to people, then what others saw, each in the order it
     *         happened
     */
    static List<Row> rows(List<Moment> moments, Map<UUID, Known> people, List<UUID> present, Set<UUID> perceived,
            Map<Bond, Kind> bonds) {
        var own = new ArrayList<Row>();
        var seen = new ArrayList<Row>();
        var all = new ArrayList<>(moments);
        // What begins or ends a journey together can be the end of a quest or a deed the person saw, which does not name them (P22.7-A).
        bonds.keySet().stream().sorted(Comparator.comparing(Bond::person)).filter(bond -> moments.stream()
                .noneMatch(moment -> moment.sequence() == bond.sequence() && moment.people().contains(bond.person())))
                .forEach(bond -> all.add(new Moment(bond.sequence(), bonds.get(bond), Set.of(bond.person()), false)));
        all.sort(Comparator.comparingLong(Moment::sequence));
        for (Moment moment : all) {
            var named = moment.people().stream().filter(people::containsKey).sorted().toList();
            if (named.isEmpty() && !moment.kind().forWitnesses()) {
                continue;
            }
            for (UUID person : named) {
                // Only the end of a promise, of what a bond hangs on, and a debt reach somebody elsewhere; the rest happened face to face.
                boolean there = people.get(person).here() || !(ends(moment.kind()) || moment.kind() == Kind.PROMISE_MADE && !moment.open());
                var role = there ? Role.TARGET : Role.TOLD;
                var kind = bonds.getOrDefault(new Bond(person, moment.sequence()), moment.kind());
                // What happens openly is dealt with face to face; the rest is noticed only in somebody who is seen (P22.7-C).
                own.add(new Row(person, moment.sequence(), role, kind, there && (moment.open() || perceived.contains(person)),
                        kind.pinned(role)));
            }
            if (moment.open()) {
                present.stream().filter(person -> !named.contains(person) && !bonds.containsKey(new Bond(person, moment.sequence())))
                        .forEach(person -> seen.add(new Row(person, moment.sequence(), Role.WITNESS, moment.kind(),
                                perceived.contains(person), moment.kind().pinned(Role.WITNESS))));
            }
        }
        return Stream.concat(meetings(telling(own), people).stream(), telling(seen).stream()).limit(MAX_ROWS).toList();
    }

    /** Leave out plain words of a person who has something more telling from the same commit: they belong to it. */
    private static List<Row> telling(List<Row> rows) {
        var more = new HashSet<UUID>();
        rows.stream().filter(row -> row.kind() != Kind.TALK).forEach(row -> more.add(row.person()));
        return rows.stream().filter(row -> row.kind() != Kind.TALK || !more.contains(row.person())).toList();
    }

    /** Pin the first thing that ever happened to a person: they met the player's character with it. */
    private static List<Row> meetings(List<Row> own, Map<UUID, Known> people) {
        var met = new HashSet<UUID>();
        return own.stream().map(row -> row.role() == Role.TARGET && !people.get(row.person()).met() && met.add(row.person())
                ? new Row(row.person(), row.sequence(), row.role(), row.kind(), row.noticed(), true) : row).toList();
    }

    private static boolean ends(Kind kind) {
        return kind == Kind.PROMISE_KEPT || kind == Kind.PROMISE_BROKEN || kind == Kind.PROMISE_RELEASED || kind == Kind.JOINED
                || kind == Kind.LEFT || kind == Kind.PARTED;
    }

    private static Moment promise(long sequence, Kind kind, JsonNode payload, boolean open) {
        return new Moment(sequence, kind, people(payload, "debtorActorId", "creditorActorId"), open);
    }

    /** What becomes of a person, or null for a payload that says no change. */
    private static Kind life(String before, String after) {
        return after == null ? null : switch (after) {
            case "dead" -> Kind.DIED;
            case "captive" -> Kind.TAKEN;
            case "away" -> Kind.WENT_AWAY;
            case "active" -> "captive".equals(before) ? Kind.FREED : Kind.CAME_BACK;
            default -> null;
        };
    }

    private static Set<UUID> people(JsonNode payload, String... fields) {
        var people = new LinkedHashSet<UUID>();
        for (String field : fields) {
            add(people, payload.path(field));
        }
        return people;
    }

    private static Set<UUID> listed(JsonNode payload, String field) {
        var people = new LinkedHashSet<UUID>();
        payload.path(field).forEach(person -> add(people, person));
        return people;
    }

    /** Add the person an identity names; a value that is none is left out, because a memory must not refuse a commit. */
    private static void add(Set<UUID> people, JsonNode identity) {
        if (identity.isString()) {
            try {
                people.add(UUID.fromString(identity.asString()));
            } catch (IllegalArgumentException notAPerson) {
                return;
            }
        }
    }

    private static String token(JsonNode payload, String field) {
        return payload.path(field).isString() ? payload.path(field).asString() : null;
    }
}
