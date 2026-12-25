package org.rpgengine.narration;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.world.RelationshipRules;
import org.rpgengine.world.Relationships;
import org.rpgengine.world.Romances;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * What the player may know of the bonds between their character and the people of the world (P22.7-C, ADR 0085), for the page and for the
 * narrator alike.
 *
 * <p><b>As of the last time.</b> A bond can change while the two are apart: a quest ends elsewhere, a promise runs out. The player sees it
 * as it was the last time the two dealt with each other face to face, which is the latest commit with a noticed {@code TARGET} row of
 * {@code actor_episode} for that person. Whoever the character never dealt with has no bond here, and a change the player could not
 * have noticed shows only at the next meeting, when the person shows it too.
 *
 * <p><b>Words, not points.</b> No value, no dimension and no deed is handed out, because they are the author's instruments. A reason says
 * what happened and whether it did the bond good; one whose cause is not a public event is left out.
 *
 * <p>Nothing here writes. A campaign whose content declares no relationship rules has no bonds.
 */
public final class BondView {
    /** Most people listed, those the character dealt with last. */
    public static final int MAX_PEOPLE = 100;
    /** Most reasons told of one bond, the latest. */
    public static final int MAX_REASONS = 3;
    /** Most tastes told of one person, those discovered last. */
    public static final int MAX_TASTES = 64;
    /** The people and the revision each was last dealt with, to be joined with their rows. */
    private static final String DEALT = "unnest(cast(? as uuid[]), cast(? as bigint[])) d(person, revision)";

    /** Static readers only. */
    private BondView() { }

    /**
     * What a bond has become.
     *
     * @param name the author's name for the stage, in the language the campaign had when it began
     * @param locale that language
     */
    public record Stage(String name, String locale) { }

    /**
     * How two people stand with each other.
     *
     * @param person the person of the world
     * @param companion whether they travel with the player's character now
     * @param stage what the bond has become, or null while no stage has begun
     * @param strained whether something stands between the two since that stage
     * @param romance what is or was between the two in love ({@link Romances.Standing#token}, P22.7-D), or null for nothing and while the
     *        player has romance turned off
     */
    public record Standing(UUID person, boolean companion, Stage stage, boolean strained, String romance) { }

    /** Whether something did the bond good. */
    public enum Effect {
        BETTER,
        WORSE,
        /** One side of the bond gained and another lost. */
        MIXED
    }

    /**
     * Something that changed a bond.
     *
     * @param cause the kind of thing it was
     * @param effect whether it did the bond good
     * @param quest canonical ID of the quest whose end it was, or null for anything else
     * @param worldSeconds world time of the latest change like this
     */
    public record Reason(RelationshipRules.Trigger cause, Effect effect, String quest, long worldSeconds) { }

    /**
     * How a person takes an item, as the player found out by giving or offering it.
     *
     * @param item canonical item ID
     * @param taste how they took it the last time
     */
    public record Taste(String item, RelationshipRules.Taste taste) { }

    /**
     * Everything the page shows of one bond.
     *
     * @param standing how the two stand
     * @param reasons the latest reasons, the newest first
     * @param tastes the tastes discovered, what they love first
     */
    public record Bond(Standing standing, List<Reason> reasons, List<Taste> tastes) {
        /** Freeze the lists. */
        public Bond {
            reasons = List.copyOf(reasons);
            tastes = List.copyOf(tastes);
        }

        /** @return whether there is anything to tell */
        private boolean tells() {
            return standing.companion() || standing.stage() != null || standing.romance() != null || !reasons.isEmpty()
                    || !tastes.isEmpty();
        }
    }

    /** Somebody the character dealt with: their rules, the revision of the last time, and whether they are where the character is. */
    private record Person(UUID id, RelationshipRules rules, long revision, boolean here) { }

    /** Somebody along one dimension. */
    private record Side(UUID person, String dimension) { }

    /**
     * Read the relationship rules of a closure, as far as this view needs them: what a deed stands for and the tastes nobody has
     * discovered yet are left out.
     *
     * @param snapshot compiled closure
     * @return the rules of every NPC that has any, by canonical definition ID
     */
    public static Map<String, RelationshipRules> rules(CampaignPackSnapshot snapshot) {
        var rules = new HashMap<String, RelationshipRules>();
        for (CompiledPack pack : snapshot.packs().values()) {
            for (var definition : pack.definitions()) {
                if (definition.kind().equals("npc") && definition.data().get("relationship") instanceof Map<?, ?> declared) {
                    rules.put(snapshot.resolve(pack, definition.id(), "npc").id(), RelationshipRules.of(declared).romantic(
                            definition.data()));
                }
            }
        }
        return Map.copyOf(rules);
    }

    /**
     * Read every bond there is something to tell about.
     *
     * @param jdbc JDBC access joined to the caller's snapshot
     * @param campaign authorized campaign
     * @param player the player's character
     * @param rules {@link #rules} of the pinned closure
     * @return at most {@value #MAX_PEOPLE} bonds: companions first, then whoever the character dealt with last
     */
    public static List<Bond> all(JdbcTemplate jdbc, UUID campaign, UUID player, Map<String, RelationshipRules> rules) {
        return bonds(jdbc, campaign, player, people(jdbc, campaign, player, rules, null));
    }

    /**
     * Read the bond with one person.
     *
     * @param jdbc JDBC access joined to the caller's snapshot
     * @param campaign authorized campaign
     * @param player the player's character
     * @param rules {@link #rules} of the pinned closure
     * @param person whom to read
     * @return the bond, or empty when there is nothing to tell about
     */
    public static Optional<Bond> about(JdbcTemplate jdbc, UUID campaign, UUID player, Map<String, RelationshipRules> rules, UUID person) {
        return bonds(jdbc, campaign, player, people(jdbc, campaign, player, rules, List.of(person))).stream().findFirst();
    }

    /** What there is to tell of the bonds with some people, companions first. */
    private static List<Bond> bonds(JdbcTemplate jdbc, UUID campaign, UUID player, List<Person> people) {
        if (people.isEmpty()) {
            return List.of();
        }
        var standings = standings(jdbc, campaign, player, people);
        var reasons = reasons(jdbc, campaign, player, people);
        var tastes = tastes(jdbc, campaign, player, people);
        return standings.stream().map(standing -> new Bond(standing, reasons.getOrDefault(standing.person(), List.of()),
                tastes.getOrDefault(standing.person(), List.of()))).filter(Bond::tells)
                .sorted(Comparator.comparing((Bond bond) -> !bond.standing().companion())).toList();
    }

    /**
     * Read how some people stand with the player's character.
     *
     * @param jdbc JDBC access joined to the caller's snapshot
     * @param campaign authorized campaign
     * @param player the player's character
     * @param rules {@link #rules} of the pinned closure
     * @param people whom to read
     * @return those among them the character has dealt with and whose content has relationship rules, the latest first
     */
    static List<Standing> of(JdbcTemplate jdbc, UUID campaign, UUID player, Map<String, RelationshipRules> rules,
            Collection<UUID> people) {
        return people.isEmpty() ? List.of() : standings(jdbc, campaign, player, people(jdbc, campaign, player, rules, people));
    }

    /** The people with rules the character has dealt with, the latest first; {@code only} limits them to some, or is null. */
    private static List<Person> people(JdbcTemplate jdbc, UUID campaign, UUID player, Map<String, RelationshipRules> rules,
            Collection<UUID> only) {
        if (rules.isEmpty()) {
            return List.of();
        }
        UUID[] asked = only == null ? null : only.toArray(new UUID[0]);
        return jdbc.query("select a.id, a.definition_id, d.revision, coalesce(a.location_id = p.location_id, false) from actor a join "
                + "actor p on p.campaign_id = a.campaign_id and p.id = ? cross join lateral (select e.episode_revision as revision, "
                + "e.event_sequence from actor_episode e where e.campaign_id = a.campaign_id and e.actor_id = a.id and e.role = 'TARGET' "
                + "and e.noticed order by e.event_sequence desc limit 1) d where a.campaign_id = ? and a.kind = 'NPC' and "
                + "a.definition_id = any(cast(? as text[])) and (cast(? as uuid[]) is null or a.id = any(cast(? as uuid[]))) order by "
                + "d.event_sequence desc, a.id limit ?", (row, index) -> new Person(row.getObject(1, UUID.class),
                        rules.get(row.getString(2)), row.getLong(3), row.getBoolean(4)), player, campaign,
                rules.keySet().toArray(new String[0]), asked, asked, MAX_PEOPLE);
    }

    /** How each of these people stands with the character, in the same order. */
    private static List<Standing> standings(JdbcTemplate jdbc, UUID campaign, UUID player, List<Person> people) {
        if (people.isEmpty()) {
            return List.of();
        }
        var values = new HashMap<Side, Integer>();
        jdbc.query("select distinct on (c.holder_actor_id, c.dimension_id) c.holder_actor_id, c.dimension_id, c.value_after from "
                + DEALT + " join relationship_change c on c.campaign_id = ? and c.holder_actor_id = d.person and c.subject_actor_id = ? "
                + "and c.changed_revision <= d.revision order by c.holder_actor_id, c.dimension_id, c.changed_revision desc, "
                + "c.ordinal desc", row -> {
                    values.put(new Side(row.getObject(1, UUID.class), row.getString(2)), row.getInt(3));
                }, ids(people), revisions(people), campaign, player);
        var reached = new HashMap<UUID, Set<String>>();
        var stages = new HashMap<UUID, Stage>();
        // The character is there when a stage begins, so every one is known.
        jdbc.query("select payload ->> 'counterpartyActorId', payload ->> 'stageId', payload ->> 'name', payload ->> 'locale' from "
                + "campaign_event where campaign_id = ? and event_type = 'BOND_DEEPENED' and payload ->> 'actorId' = ? and payload ->> "
                + "'counterpartyActorId' = any(cast(? as text[])) order by sequence", row -> {
                    UUID person = UUID.fromString(row.getString(1));
                    reached.computeIfAbsent(person, id -> new LinkedHashSet<>()).add(row.getString(2));
                    stages.put(person, new Stage(row.getString(3), row.getString(4)));
                }, campaign, player.toString(), people.stream().map(person -> person.id().toString()).toArray(String[]::new));
        boolean romance = people.stream().anyMatch(person -> person.rules().romance() != null)
                && Romances.settings(jdbc, campaign).on();
        return people.stream().map(person -> {
            var rules = person.rules();
            var companion = rules.companion();
            // What the player saw and what is true must agree: a companion who has just turned away elsewhere travels with nobody.
            boolean travels = companion != null && person.here() && companion.holds(value(values, person, companion.dimension()))
                    && Relationships.accompanies(jdbc, campaign, rules, person.id(), player);
            return new Standing(person.id(), travels, stages.get(person.id()), rules.stages() != null && rules.strained(
                    reached.getOrDefault(person.id(), Set.of()), value(values, person, rules.stages().dimension())),
                    // Somebody who has stepped back shows it as soon as the two stand before each other.
                    !romance || rules.romance() == null ? null : Romances.standing(jdbc, campaign, rules, person.id(), player,
                            person.here() ? null : person.revision()).token());
        }).toList();
    }

    /** The value the player has seen last, or the one the bond began with. */
    private static int value(Map<Side, Integer> values, Person person, String dimension) {
        return values.getOrDefault(new Side(person.id(), dimension), person.rules().dimensions().get(dimension).initial());
    }

    /** The latest reasons for each of these people; the same kind of thing with the same effect is told once. */
    private static Map<UUID, List<Reason>> reasons(JdbcTemplate jdbc, UUID campaign, UUID player, List<Person> people) {
        var rules = new HashMap<UUID, RelationshipRules>();
        people.forEach(person -> rules.put(person.id(), person.rules()));
        var reasons = new LinkedHashMap<UUID, List<Reason>>();
        var told = new HashSet<List<Object>>();
        jdbc.query("select r.person, r.cause, r.quest, r.moved, max(r.happened) from (select d.person, c.cause, case when c.cause = "
                + "'QUEST_ENDED' then c.cause_ref end as quest, c.cause_event_sequence, max(c.changed_world_time) as happened, "
                + "string_agg(distinct case when c.delta > 0 then '+' else '-' end || c.dimension_id, ' ') as moved from " + DEALT
                + " join relationship_change c on c.campaign_id = ? and c.holder_actor_id = d.person and c.subject_actor_id = ? and "
                + "c.changed_revision <= d.revision join campaign_event e on e.campaign_id = c.campaign_id and e.sequence = "
                + "c.cause_event_sequence and e.visibility = 'PUBLIC' group by 1, 2, 3, 4) r group by 1, 2, 3, 4 order by "
                + "max(r.cause_event_sequence) desc, r.cause, r.quest", row -> {
                    UUID person = row.getObject(1, UUID.class);
                    var reason = new Reason(RelationshipRules.Trigger.valueOf(row.getString(2)),
                            effect(rules.get(person), row.getString(4)), row.getString(3), row.getLong(5));
                    var known = reasons.computeIfAbsent(person, id -> new ArrayList<>());
                    var kind = new ArrayList<Object>(List.of(person, reason.cause(), reason.effect()));
                    kind.add(Objects.requireNonNullElse(reason.quest(), ""));
                    if (known.size() < MAX_REASONS && told.add(kind)) {
                        known.add(reason);
                    }
                }, ids(people), revisions(people), campaign, player);
        return reasons;
    }

    /**
     * Whether some changes did a bond good.
     *
     * @param rules rules of the person
     * @param moved the dimensions that moved, separated by blanks, each after {@code +} or {@code -}
     * @return the effect of all of them together
     */
    static Effect effect(RelationshipRules rules, String moved) {
        var good = new HashSet<Boolean>();
        for (String side : moved.split(" ")) {
            good.add(rules.good(side.substring(1), side.charAt(0) == '+' ? 1 : -1));
        }
        return good.size() > 1 ? Effect.MIXED : good.contains(true) ? Effect.BETTER : Effect.WORSE;
    }

    /** What each of these people was seen to think of a gift, by the last time each item was given or offered. */
    private static Map<UUID, List<Taste>> tastes(JdbcTemplate jdbc, UUID campaign, UUID player, List<Person> people) {
        var tastes = new HashMap<UUID, List<Taste>>();
        // The rows of a person are found by their memories: a gift can also be what made them join or leave.
        jdbc.query("select t.person, t.item, t.taste from (select distinct on (p.actor_id, e.payload ->> 'definitionId') p.actor_id as "
                + "person, e.payload ->> 'definitionId' as item, case when e.event_type = 'GIFT_DECLINED' then ? else e.payload ->> "
                + "'reception' end as taste, e.sequence from actor_episode p join campaign_event e on e.campaign_id = p.campaign_id and "
                + "e.sequence = p.event_sequence where p.campaign_id = ? and p.actor_id = any(cast(? as uuid[])) and p.role = 'TARGET' "
                + "and p.noticed and p.kind in ('GIFT', 'DECLINED', 'JOINED', 'LEFT') and e.event_type in ('ITEM_TRANSFERRED', "
                + "'GIFT_DECLINED') and e.payload ->> 'fromActorId' = ? order by p.actor_id, e.payload ->> 'definitionId', e.sequence "
                + "desc) t where t.taste is not null and t.item is not null order by t.sequence desc", row -> {
                    var known = tastes.computeIfAbsent(row.getObject(1, UUID.class), id -> new ArrayList<>());
                    var taste = RelationshipRules.Taste.of(row.getString(3));
                    if (known.size() < MAX_TASTES && taste != null) {
                        known.add(new Taste(row.getString(2), taste));
                    }
                }, RelationshipRules.Taste.REFUSED.token(), campaign, ids(people), player.toString());
        tastes.values().forEach(known -> known.sort(Comparator.comparing(Taste::taste)));
        return tastes;
    }

    private static UUID[] ids(List<Person> people) {
        return people.stream().map(Person::id).toArray(UUID[]::new);
    }

    private static Long[] revisions(List<Person> people) {
        return people.stream().map(Person::revision).toArray(Long[]::new);
    }
}
