package org.rpgengine.quests;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.rpgengine.world.RelationshipRules;
import org.rpgengine.world.Relationships;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * What a condition can read of the social world (P22.8, ADR 0086): whom the player's character met and spoke with, what the bonds have
 * become, who travels along, what was promised, what the character heard and knows, how fights and contests ended and what the player
 * chose in a moment.
 *
 * <p>These are the facts as committed. A command adds with {@link #with} what it says and settles itself; what a commit works out
 * afterwards, such as the value of a bond, counts from the next command, like a faction clock.
 *
 * <p>A bond is read as it is, not as the player last saw it, because a condition is the author's and not the player's.
 *
 * <p>Only what some condition of the pinned content asks for is read ({@link Needs}), so other adventures pay nothing.
 *
 * @param facts what is so
 * @param bonds current value of every bond a condition reads, the one it began with included
 * @param done how often the character did every activity a condition counts, by canonical ID (P22.10-C); one never done may be absent
 */
public record SocialFacts(Set<Fact> facts, Map<Bond, Integer> bonds, Map<String, Integer> done) {
    /** Nothing asked for, or nothing so. */
    public static final SocialFacts NONE = new SocialFacts(Set.of(), Map.of());

    /** Freeze the parts. */
    public SocialFacts {
        facts = Set.copyOf(facts);
        bonds = Map.copyOf(bonds);
        done = Map.copyOf(done);
    }

    /** Facts without activities, the shape used before P22.10-C. */
    public SocialFacts(Set<Fact> facts, Map<Bond, Integer> bonds) {
        this(facts, bonds, Map.of());
    }

    /** One thing that is so or not. People, places, facts, fights, moments and activities are named by their canonical ID. */
    public sealed interface Fact permits Met, SpokenWith, Companion, Stage, Promise, Heard, Learned, Fight, MomentOver, Chose,
            Succeeded, ContestOver { }

    /** The character has seen this person. */
    public record Met(String npc) implements Fact { }

    /** The character has said something to this person. */
    public record SpokenWith(String npc) implements Fact { }

    /** This person travels with the character. */
    public record Companion(String npc) implements Fact { }

    /** This stage of the bond with this person has begun; it is never taken back. */
    public record Stage(String npc, String stage) implements Fact { }

    /** The character has at least one promise to this person in this state. */
    public record Promise(String npc, PromiseState state) implements Fact { }

    /** The character holds this fact without knowing it, as a rumor. {@code fact} is the reference a claim stores. */
    public record Heard(String fact) implements Fact { }

    /** The character knows this fact. {@code fact} is the reference a claim stores. */
    public record Learned(String fact) implements Fact { }

    /**
     * A fight from this template was settled with this verdict.
     *
     * @param encounter canonical ID of the template
     * @param verdict enum name of the verdict, or null for any
     */
    public record Fight(String encounter, String verdict) implements Fact {
        /** @return the two facts a settled fight makes true */
        public static List<Fact> settled(String encounter, String verdict) {
            return List.of(new Fight(encounter, verdict), new Fight(encounter, null));
        }
    }

    /** This moment never comes back: the player chose, its default way out holds, or it only told something (P22.11). */
    public record MomentOver(String moment) implements Fact { }

    /** This is how that moment ended; the choice {@code otherwise} is its default way out. */
    public record Chose(String moment, String choice) implements Fact { }

    /** The character brought off this activity at least once, although it could have failed (P22.12-A). */
    public record Succeeded(String activity) implements Fact { }

    /**
     * A contest with a person ended like this at least once (P22.12-B).
     *
     * @param contest {@link #key}
     * @param result {@code won} or {@code lost}
     */
    public record ContestOver(String contest, String result) implements Fact {
        /**
         * Name a contest in a campaign. No ID of a definition has a slash, so the two parts stay apart.
         *
         * @param npc canonical ID of the person's definition
         * @param id identifier local to that person
         * @return the identity that events keep
         */
        public static String key(String npc, String id) {
            return npc + "/" + id;
        }

        /** @return the identifier local to the person in a {@link #key} */
        public static String local(String key) {
            return key.substring(key.lastIndexOf('/') + 1);
        }
    }

    /** One dimension of the bond with one person. */
    public record Bond(String npc, String dimension) { }

    /** Where a promise of the player's character stands. The pack writes the token. */
    public enum PromiseState {
        OPEN,
        /** Kept in a way the engine saw; one that only the character says it kept is not in this state (ADR 0079). */
        KEPT,
        BROKEN,
        RELEASED;

        /** @return the authored spelling */
        public String token() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }

        /** @return the state with that spelling; an unknown one is a defect of the compiler */
        static PromiseState of(String token) {
            return Stream.of(values()).filter(state -> state.token().equals(token)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("unknown promise state"));
        }
    }

    /**
     * What the conditions of some content ask for.
     *
     * @param facts every fact named
     * @param bonds every bond value named
     * @param activities every activity counted, by canonical ID
     */
    public record Needs(Set<Fact> facts, Set<Bond> bonds, Set<String> activities) {
        /** Freeze the parts. */
        public Needs {
            facts = Set.copyOf(facts);
            bonds = Set.copyOf(bonds);
            activities = Set.copyOf(activities);
        }

        /**
         * @param conditions conditions, whole
         * @return everything they name anywhere
         */
        public static Needs of(Stream<QuestPredicate> conditions) {
            var facts = new HashSet<Fact>();
            var bonds = new HashSet<Bond>();
            var activities = new HashSet<String>();
            conditions.flatMap(QuestPredicate::nodes).forEach(node -> {
                if (node instanceof QuestPredicate.Social social) {
                    facts.addAll(social.any());
                } else if (node instanceof QuestPredicate.BondValue value) {
                    bonds.add(value.bond());
                } else if (node instanceof QuestPredicate.TimesDone times) {
                    activities.add(times.activity());
                }
            });
            return new Needs(facts, bonds, activities);
        }

        /** The people named by one kind of fact. */
        private <T extends Fact> Set<String> people(Class<T> kind, java.util.function.Function<T, String> person) {
            return facts.stream().filter(kind::isInstance).map(kind::cast).map(person).collect(Collectors.toSet());
        }
    }

    /** @return whether that is so */
    public boolean has(Fact fact) {
        return facts.contains(fact);
    }

    /** @return the value of that bond, zero for one no condition asked for */
    public int bond(Bond bond) {
        return bonds.getOrDefault(bond, 0);
    }

    /**
     * @param more what a command itself makes so
     * @return these facts and those
     */
    public SocialFacts with(Collection<? extends Fact> more) {
        if (more.isEmpty()) {
            return this;
        }
        var all = new HashSet<>(facts);
        all.addAll(more);
        return new SocialFacts(all, bonds, done);
    }

    /** @return how often that activity was done, zero for one no condition asked for */
    public int times(String activity) {
        return done.getOrDefault(activity, 0);
    }

    /**
     * @param activity canonical ID of an activity a command itself does
     * @return these facts with that activity done once more
     */
    public SocialFacts did(String activity) {
        var all = new HashMap<>(done);
        all.merge(activity, 1, Integer::sum);
        return new SocialFacts(facts, bonds, all);
    }

    /**
     * Read what some conditions ask for.
     *
     * @param jdbc JDBC access joined to the caller's transaction, which gives one consistent view
     * @param campaign campaign already authorized by the caller
     * @param player the player's actor
     * @param needs what to read
     * @param rules relationship rules of the pinned content by canonical NPC definition ID
     * @return the facts
     */
    public static SocialFacts read(JdbcTemplate jdbc, UUID campaign, UUID player, Needs needs, Map<String, RelationshipRules> rules) {
        if (needs.facts().isEmpty() && needs.bonds().isEmpty() && needs.activities().isEmpty()) {
            return NONE;
        }
        var found = new HashSet<Fact>();
        var met = needs.people(Met.class, Met::npc);
        var spoken = needs.people(SpokenWith.class, SpokenWith::npc);
        var companions = needs.people(Companion.class, Companion::npc);
        var staged = needs.people(Stage.class, Stage::npc);
        var promised = needs.people(Promise.class, Promise::npc);
        var bound = needs.bonds().stream().map(Bond::npc).collect(Collectors.toSet());
        var actors = actors(jdbc, campaign, Stream.of(met, spoken, companions, staged, promised, bound).flatMap(Set::stream)
                .collect(Collectors.toSet()));
        if (!met.isEmpty()) {
            jdbc.query("select subject_actor_id from actor_sighting where campaign_id = ? and observer_actor_id = ? and "
                    + "subject_actor_id = any(cast(? as uuid[])) and acquisition = 'OBSERVED'", row -> {
                        found.add(new Met(actors.get(row.getObject(1, UUID.class))));
                    }, campaign, player, ids(actors, met));
        }
        if (!spoken.isEmpty()) {
            jdbc.query("select distinct payload ->> 'recipientActorId' from campaign_event where campaign_id = ? and actor_id = ? and "
                    + "event_type = 'SPEECH_DELIVERED' and payload ->> 'recipientActorId' = any(cast(? as text[]))", row -> {
                        found.add(new SpokenWith(actors.get(UUID.fromString(row.getString(1)))));
                    }, campaign, player, texts(actors, spoken));
        }
        for (UUID person : ids(actors, companions)) {
            if (Relationships.accompanies(jdbc, campaign, rules.get(actors.get(person)), person, player)) {
                found.add(new Companion(actors.get(person)));
            }
        }
        if (!staged.isEmpty()) {
            jdbc.query("select payload ->> 'counterpartyActorId', payload ->> 'stageId' from campaign_event where campaign_id = ? and "
                    + "event_type = 'BOND_DEEPENED' and payload ->> 'actorId' = ? and payload ->> 'counterpartyActorId' = any(cast(? as "
                    + "text[]))", row -> {
                        found.add(new Stage(actors.get(UUID.fromString(row.getString(1))), row.getString(2)));
                    }, campaign, player.toString(), texts(actors, staged));
        }
        if (!promised.isEmpty()) {
            jdbc.query("select distinct c.creditor_actor_id, c.status from actor_commitment c where c.campaign_id = ? and c.kind = "
                    + "'PROMISE' and c.debtor_actor_id = ? and c.creditor_actor_id = any(cast(? as uuid[])) and not exists (select 1 "
                    + "from campaign_event e where e.campaign_id = c.campaign_id and e.sequence = c.resolved_event_sequence and "
                    + "e.event_type = 'PROMISE_KEPT' and e.payload ->> 'basis' = 'word')", row -> {
                        found.add(new Promise(actors.get(row.getObject(1, UUID.class)), switch (row.getString(2)) {
                            case "OPEN" -> PromiseState.OPEN;
                            case "FULFILLED" -> PromiseState.KEPT;
                            case "BROKEN" -> PromiseState.BROKEN;
                            case "RELEASED" -> PromiseState.RELEASED;
                            default -> throw new IllegalStateException("stored promise status is unknown");
                        }));
                    }, campaign, player, ids(actors, promised));
        }
        var facts = Stream.concat(needs.people(Heard.class, Heard::fact).stream(), needs.people(Learned.class, Learned::fact).stream())
                .distinct().toArray(String[]::new);
        if (facts.length > 0) {
            jdbc.query("select c.fact_ref, b.stance from knowledge_belief b join knowledge_claim c on c.campaign_id = b.campaign_id and "
                    + "c.id = b.claim_id where b.campaign_id = ? and b.holder_actor_id = ? and b.superseded_revision is null and "
                    + "c.fact_ref = any(cast(? as text[]))", row -> {
                        found.add(row.getString(2).equals("KNOWS") ? new Learned(row.getString(1)) : new Heard(row.getString(1)));
                    }, campaign, player, facts);
        }
        var fights = needs.people(Fight.class, Fight::encounter);
        if (!fights.isEmpty()) {
            jdbc.query("select distinct f.template_id, e.payload ->> 'outcome' from campaign_event e join encounter f on f.campaign_id = "
                    + "e.campaign_id and f.id::text = e.payload ->> 'encounterId' where e.campaign_id = ? and e.actor_id = ? and "
                    + "e.event_type = 'ENCOUNTER_SETTLED' and f.template_id = any(cast(? as text[]))", row -> {
                        found.addAll(Fight.settled(row.getString(1), row.getString(2)));
                    }, campaign, player, fights.toArray(new String[0]));
        }
        var moments = Stream.concat(needs.people(MomentOver.class, MomentOver::moment).stream(),
                needs.people(Chose.class, Chose::moment).stream()).distinct().toArray(String[]::new);
        if (moments.length > 0) {
            // A moment without choices is over with the event that tells it.
            jdbc.query("select payload ->> 'momentId', payload ->> 'choiceId' from campaign_event where campaign_id = ? and actor_id = ? "
                    + "and (event_type = 'MOMENT_ENDED' and payload ->> 'over' = 'true' or event_type = 'MOMENT_BEGAN' and "
                    + "payload ->> 'open' = 'false') and payload ->> 'momentId' = any(cast(? as text[]))", row -> {
                        found.add(new MomentOver(row.getString(1)));
                        if (row.getString(2) != null) {
                            found.add(new Chose(row.getString(1), row.getString(2)));
                        }
                    }, campaign, player, moments);
        }
        var attempts = needs.people(Succeeded.class, Succeeded::activity);
        if (!attempts.isEmpty()) {
            jdbc.query("select distinct payload ->> 'activityId' from campaign_event where campaign_id = ? and actor_id = ? and "
                    + "event_type = 'ACTIVITY_DONE' and payload -> 'attempt' ->> 'success' = 'true' and payload ->> 'activityId' = "
                    + "any(cast(? as text[]))", row -> {
                        found.add(new Succeeded(row.getString(1)));
                    }, campaign, player, attempts.toArray(new String[0]));
        }
        var contests = needs.people(ContestOver.class, ContestOver::contest);
        if (!contests.isEmpty()) {
            jdbc.query("select distinct payload ->> 'contestId', payload ->> 'result' from campaign_event where campaign_id = ? and "
                    + "actor_id = ? and event_type = 'CONTEST_STEP' and payload ->> 'result' is not null and payload ->> 'contestId' = "
                    + "any(cast(? as text[]))", row -> {
                        found.add(new ContestOver(row.getString(1), row.getString(2)));
                    }, campaign, player, contests.toArray(new String[0]));
        }
        var done = new HashMap<String, Integer>();
        if (!needs.activities().isEmpty()) {
            jdbc.query("select payload ->> 'activityId', count(*) from campaign_event where campaign_id = ? and actor_id = ? and "
                    + "event_type = 'ACTIVITY_DONE' and payload ->> 'activityId' = any(cast(? as text[])) group by 1", row -> {
                        done.put(row.getString(1), row.getInt(2));
                    }, campaign, player, needs.activities().toArray(new String[0]));
        }
        return new SocialFacts(found, bonds(jdbc, campaign, player, needs.bonds(), actors, rules), done);
    }

    /** The people of the campaign with these definitions, each definition once. */
    private static Map<UUID, String> actors(JdbcTemplate jdbc, UUID campaign, Set<String> definitions) {
        var actors = new HashMap<UUID, String>();
        if (!definitions.isEmpty()) {
            jdbc.query("select distinct on (definition_id) id, definition_id from actor where campaign_id = ? and kind = 'NPC' and "
                    + "definition_id = any(cast(? as text[])) order by definition_id, id", row -> {
                        actors.put(row.getObject(1, UUID.class), row.getString(2));
                    }, campaign, definitions.toArray(new String[0]));
        }
        return actors;
    }

    /** The current value of each bond, which is the one it began with until something moved it. */
    private static Map<Bond, Integer> bonds(JdbcTemplate jdbc, UUID campaign, UUID player, Set<Bond> needed, Map<UUID, String> actors,
            Map<String, RelationshipRules> rules) {
        var values = new HashMap<Bond, Integer>();
        if (needed.isEmpty()) {
            return values;
        }
        for (Bond bond : needed) {
            var declared = rules.get(bond.npc());
            var dimension = declared == null ? null : declared.dimensions().get(bond.dimension());
            values.put(bond, dimension == null ? 0 : dimension.initial());
        }
        jdbc.query("select distinct on (holder_actor_id, dimension_id) holder_actor_id, dimension_id, value_after from "
                + "relationship_change where campaign_id = ? and subject_actor_id = ? and holder_actor_id = any(cast(? as uuid[])) order "
                + "by holder_actor_id, dimension_id, changed_revision desc, ordinal desc", row -> {
                    values.replace(new Bond(actors.get(row.getObject(1, UUID.class)), row.getString(2)), row.getInt(3));
                }, campaign, player, ids(actors, needed.stream().map(Bond::npc).collect(Collectors.toSet())));
        return values;
    }

    private static UUID[] ids(Map<UUID, String> actors, Set<String> definitions) {
        return actors.entrySet().stream().filter(actor -> definitions.contains(actor.getValue())).map(Map.Entry::getKey)
                .toArray(UUID[]::new);
    }

    private static String[] texts(Map<UUID, String> actors, Set<String> definitions) {
        return Stream.of(ids(actors, definitions)).map(UUID::toString).toArray(String[]::new);
    }
}
