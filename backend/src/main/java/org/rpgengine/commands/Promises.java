package org.rpgengine.commands;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.rpgengine.commands.TypedCommand.Promise.Kept;
import org.rpgengine.knowledge.KnowledgeRefs;
import org.rpgengine.rules.WorldClock;
import org.rpgengine.world.RelationshipRules;
import org.rpgengine.world.Relationships;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The promises of the player's character (P22.5-C, ADR 0079): what each one waits for and when it ends. A promise is made only when
 * the player says so with the command; no word, whoever wrote it, is ever read as one.
 *
 * <p>The condition is the subject of the stored commitment: the person for a promise to come back, the quest for a promise to finish
 * it, and none for a promise on the character's word. The engine ends the first two when the fact happens, and every promise the
 * character owes once its time is over. It never ends what somebody else owes.
 *
 * <p>A meeting is a promise too (P22.10-D, ADR 0096): its subject is the place, it has a beginning beside its end, and the engine keeps it
 * when the character is there in between ({@link Meetings}).
 *
 * <p>So is a debt (P22.12-D2, ADR 0103), the one promise the player does not say: a lost fight leaves it, as was shown before the fight.
 * Its subject is the item, it is kept by handing the units over, and nobody lets the character off it.
 */
public final class Promises {
    /** Longest wording of a promise, so that it can be repeated whole when the promise ends. */
    static final int MAX_WORDS = 500;
    /** Most open promises the character owes to one person, and to everybody. */
    static final int MAX_TO_ONE = 3;
    static final int MAX_OPEN = 8;
    /** Shortest and longest time a promise may set, in world seconds: one minute and thirty days. */
    static final long MIN_DUE = WorldClock.MINUTE;
    static final long MAX_DUE = 30 * WorldClock.DAY;

    private static final String DEFINITION = "definition:";
    /** The event that left a debt, joined to its commitment {@code c}. */
    private static final String INCURRED = "campaign_event i on i.campaign_id = c.campaign_id and i.sequence = c.made_event_sequence and "
            + "i.event_type = 'PROMISE_MADE' and i.payload ->> 'basis' = 'debt'";

    /** Static reader only. */
    private Promises() { }

    /**
     * One open promise as read under the campaign lock.
     *
     * @param id its commitment
     * @param rowVersion storage version the commit must still observe
     * @param debtor who promised
     * @param creditor who was promised
     * @param subjectRef what it is about, or null
     * @param terms the exact words
     * @param locale their language
     * @param due world time it must be kept by, or null
     * @param travelled whether the player's character travelled since it was made
     * @param meeting the place and the time of a meeting, or null for any other promise
     * @param debt what has to be handed over, or null for a promise that is no debt
     */
    record Open(UUID id, long rowVersion, UUID debtor, UUID creditor, String subjectRef, String terms, String locale, Long due,
            boolean travelled, Meetings.Arranged meeting, Debt debt) {
        /** A promise that is no meeting, the shape used before P22.10-D. */
        Open(UUID id, long rowVersion, UUID debtor, UUID creditor, String subjectRef, String terms, String locale, Long due,
                boolean travelled) {
            this(id, rowVersion, debtor, creditor, subjectRef, terms, locale, due, travelled, null);
        }

        /** A promise that is no debt, the shape used before P22.12-D2. */
        Open(UUID id, long rowVersion, UUID debtor, UUID creditor, String subjectRef, String terms, String locale, Long due,
                boolean travelled, Meetings.Arranged meeting) {
            this(id, rowVersion, debtor, creditor, subjectRef, terms, locale, due, travelled, meeting, null);
        }

        /** Require every part except the subject, the time, the meeting and the debt. */
        Open {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(debtor, "debtor");
            Objects.requireNonNull(creditor, "creditor");
            Objects.requireNonNull(terms, "terms");
            Objects.requireNonNull(locale, "locale");
        }

        /** Whether its time is over at that moment; the last second still counts. */
        boolean late(long worldSeconds) {
            return due != null && worldSeconds > due;
        }

        /** The quest it waits for, or null. */
        String questId() {
            return Promises.questId(subjectRef);
        }

        /**
         * What keeps it.
         *
         * @param quests quests of the pinned packs, by canonical ID
         */
        Kept kept(Map<String, ?> quests) {
            return debt != null ? Kept.DEBT : Promises.kept(creditor, subjectRef, meeting != null, quests.keySet());
        }

        /** The other party of the promise. */
        UUID other(UUID player) {
            return player.equals(debtor) ? creditor : debtor;
        }
    }

    /**
     * What an open debt asks for (P22.12-D2).
     *
     * @param item canonical item ID
     * @param quantity units to hand over
     * @param free whether whoever is owed them is alive, not away and nobody's captive
     */
    record Debt(String item, int quantity, boolean free) {
        /** Require an item and at least one unit. */
        Debt {
            Objects.requireNonNull(item, "item");
            if (quantity < 1) {
                throw new IllegalArgumentException("a debt asks for at least one unit");
            }
        }
    }

    /**
     * The open promises a command reads and may end.
     *
     * @param open open promises the player is party to, in the order they were made
     * @param locale language the campaign is told in, which is the language of a new promise
     * @param proposal the meeting this command proposes, with the answer (P22.10-D), or null
     * @param along the people of the open meetings who travel with the player already ({@link #along})
     */
    record Ledger(List<Open> open, String locale, Meetings.Proposal proposal, Set<UUID> along) {
        /** No promise, for a calculation that cannot make or end one. */
        static final Ledger NONE = new Ledger(List.of(), "en");

        /** What a command that proposes no meeting reads. */
        Ledger(List<Open> open, String locale) {
            this(open, locale, null, Set.of());
        }

        /** Freeze the collections. */
        Ledger {
            open = List.copyOf(open);
            along = Set.copyOf(along);
            Objects.requireNonNull(locale, "locale");
        }
    }

    /**
     * What keeps a stored promise that is no debt ({@link #debts}). A subject the engine cannot watch, such as a place without a time,
     * leaves it to the character's word.
     *
     * @param creditor who was promised
     * @param subjectRef subject of the commitment, or null
     * @param meeting whether it has a beginning, so that it is a meeting (P22.10-D)
     * @param quests canonical IDs of the quests of the pinned packs
     * @return the condition
     */
    public static Kept kept(UUID creditor, String subjectRef, boolean meeting, Collection<String> quests) {
        if (meeting) {
            return Kept.MEETING;
        }
        String quest = questId(subjectRef);
        return KnowledgeRefs.actor(creditor).equals(subjectRef) ? Kept.RETURN
                : quest != null && quests.contains(quest) ? Kept.QUEST : Kept.WORD;
    }

    /**
     * The definition a commitment is about.
     *
     * @param subjectRef subject of the commitment, or null
     * @return its canonical ID, which is a quest for a promise kept by {@link Kept#QUEST}, or null for any other subject
     */
    public static String questId(String subjectRef) {
        return subjectRef != null && subjectRef.startsWith(DEFINITION) ? subjectRef.substring(DEFINITION.length()) : null;
    }

    /** @return the subject of a debt of this item */
    static String item(String definition) {
        return KnowledgeRefs.require(DEFINITION + definition, "subjectRef");
    }

    /**
     * Which open promises are debts (P22.12-D2). The event that made one says so, because nothing the player says makes one.
     *
     * @param jdbc JDBC access joined to the caller's transaction or snapshot
     * @param campaign campaign scope
     * @param player the player's actor
     * @return the commitments
     */
    public static Set<UUID> debts(JdbcTemplate jdbc, UUID campaign, UUID player) {
        return Set.copyOf(jdbc.queryForList("select c.id from actor_commitment c join " + INCURRED + " where c.campaign_id = ? and "
                + "c.status = 'OPEN' and c.kind = 'PROMISE' and c.debtor_actor_id = ?", UUID.class, campaign, player));
    }

    /**
     * Whether the character can owe that person one more promise: there is room for it, and none about the same subject is open.
     *
     * @param open open promises the player is party to
     * @param player the player's actor
     * @param person who would be promised
     * @param subject subject of the new promise, or null for the character's word
     */
    static boolean room(List<Open> open, UUID player, UUID person, String subject) {
        var owed = open.stream().filter(promise -> promise.debtor().equals(player)).toList();
        var toPerson = owed.stream().filter(promise -> promise.creditor().equals(person)).toList();
        return owed.size() < MAX_OPEN && toPerson.size() < MAX_TO_ONE
                && (subject == null || toPerson.stream().noneMatch(promise -> subject.equals(promise.subjectRef())));
    }

    /**
     * Longest time a promise made now may set, or 0 when the world clock leaves none.
     *
     * @param now world time in seconds
     */
    static long longestTime(long now) {
        long left = Math.min(MAX_DUE, WorldClock.END_SECONDS - now);
        return left < MIN_DUE ? 0 : left;
    }

    /**
     * Subject of a promise that the player makes now.
     *
     * @param promise the promise of the command
     * @param person who is promised
     * @return the typed reference that says what keeps it, or null for the character's word
     */
    static String subject(TypedCommand.Promise promise, UUID person) {
        return switch (promise.kept()) {
            case WORD -> null;
            case RETURN -> KnowledgeRefs.actor(person);
            case QUEST -> KnowledgeRefs.require(DEFINITION + promise.questId(), "subjectRef");
            case MEETING, DEBT -> throw new IllegalArgumentException("a meeting is arranged and a debt incurred, and neither is said");
        };
    }

    /**
     * Who of those the player is to meet travels along by now. They agreed before they joined, so the meeting has lost its purpose and
     * nobody misses it.
     *
     * @param jdbc JDBC access joined to the caller's transaction
     * @param campaign campaign scope
     * @param player the player's actor
     * @param open open promises the player is party to
     * @param relationships relationship rules by canonical NPC definition ID
     * @return their actors; nothing is read without an open meeting
     */
    static Set<UUID> along(JdbcTemplate jdbc, UUID campaign, UUID player, List<Open> open, Map<String, RelationshipRules> relationships) {
        return open.stream().filter(promise -> promise.meeting() != null).map(Open::creditor).distinct().filter(person -> {
            var origin = jdbc.queryForList("select definition_id from actor where campaign_id = ? and id = ? and definition_id is not null",
                    String.class, campaign, person);
            return !origin.isEmpty() && Relationships.accompanies(jdbc, campaign, relationships.get(origin.getFirst()), person, player);
        }).collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Read the open promises between the player's character and other people, in the order they were made. Agreements and
     * obligations are not promises and stay as they are.
     *
     * @param jdbc JDBC access joined to the caller's transaction
     * @param campaign campaign scope
     * @param player the player's actor
     * @return the promises the character owes and those owed to it
     */
    static List<Open> open(JdbcTemplate jdbc, UUID campaign, UUID player) {
        return jdbc.query("select c.id, c.row_version, c.debtor_actor_id, c.creditor_actor_id, c.subject_ref, c.terms, c.terms_locale, "
                + "c.due_world_time, exists(select 1 from campaign_event e where e.campaign_id = c.campaign_id and e.event_type = "
                + "'ACTOR_MOVED' and e.actor_id = ? and e.sequence > c.made_event_sequence), c.from_world_time, (select a.life_status = "
                + "'ACTIVE' from actor a where a.campaign_id = c.campaign_id and a.id = c.creditor_actor_id), i.payload ->> "
                + "'definitionId', cast(i.payload ->> 'quantity' as integer) from actor_commitment c left join " + INCURRED + " where "
                + "c.campaign_id = ? and c.status = 'OPEN' and c.kind = 'PROMISE' and (c.debtor_actor_id = ? or "
                + "c.creditor_actor_id = ?) order by c.made_event_sequence, c.id", (row, index) -> new Open(
                        row.getObject(1, UUID.class), row.getLong(2), row.getObject(3, UUID.class), row.getObject(4, UUID.class),
                        row.getString(5), row.getString(6), row.getString(7), row.getObject(8, Long.class), row.getBoolean(9),
                        row.getObject(10) == null ? null : new Meetings.Arranged(Meetings.location(row.getString(5)), row.getLong(10),
                                row.getLong(8), row.getBoolean(11)),
                        row.getString(12) == null ? null : new Debt(row.getString(12), row.getInt(13), row.getBoolean(11))),
                player, campaign, player, player);
    }
}
