package org.rpgengine.commands;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.world.RelationshipRules;
import org.rpgengine.world.RomanceRules;
import org.rpgengine.world.Romances;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * What a command does to a bond beyond the numbers (P22.7-B, ADR 0084): it begins a stage with the scene the player chose, it gives
 * something to somebody who has a taste, or it asks for a step of a romance or ends one (P22.7-D, ADR 0091). The numbers follow from the
 * committed events in {@link org.rpgengine.world.Relationships}.
 */
final class Bonds {
    /** Static reader only. */
    private Bonds() { }

    /**
     * What this command does.
     *
     * @param stageId stage that begins with the scene, local to the person, or null
     * @param name what the two are to each other from then on, with the stage only
     * @param locale language of the name
     * @param taste how the person takes the gift, or null when there is none or it is nothing special
     * @param romance what the person answers, or what ends, or null for any other command
     */
    record Turn(String stageId, String name, String locale, RelationshipRules.Taste taste, Romance romance) {
        /** A command that does none of it. */
        static final Turn NONE = new Turn(null, null, null, null);

        /** Without a romance, the shape used before P22.7-D. */
        Turn(String stageId, String name, String locale, RelationshipRules.Taste taste) {
            this(stageId, name, locale, taste, null);
        }
    }

    /**
     * One step of a romance.
     *
     * @param step the step asked for, or the one that ends
     * @param answer what the person says, or null for an ending, which nobody answers
     * @param together whether the two are in one place
     */
    record Romance(RomanceRules.Step step, RomanceRules.Answer answer, boolean together) { }

    /**
     * What a command about a romance comes to; the rule gate admitted it under the same locks.
     *
     * @param jdbc JDBC access joined to the caller's locked transaction
     * @param campaign campaign scope
     * @param player the player's character
     * @param command any command
     * @param catalog pinned rules
     * @return the answer or the ending, or {@link Turn#NONE} for another command
     */
    static Turn romance(JdbcTemplate jdbc, UUID campaign, UUID player, TypedCommand command, CommandRuleCatalog catalog) {
        UUID person = command instanceof TypedCommand.AskRomance ask ? ask.personActorId()
                : command instanceof TypedCommand.EndRomance end ? end.personActorId() : null;
        if (person == null) {
            return Turn.NONE;
        }
        String origin = jdbc.queryForObject("select definition_id from actor where campaign_id = ? and id = ?", String.class, campaign,
                person);
        if (command instanceof TypedCommand.AskRomance ask) {
            long now = Objects.requireNonNull(jdbc.queryForObject("select world_time_seconds from campaign where id = ?", Long.class,
                    campaign));
            return new Turn(null, null, null, null, new Romance(ask.step(), Romances.answer(jdbc, campaign, catalog.relationships(),
                    origin, person, player, ask.step(), now), true));
        }
        return new Turn(null, null, null, null, new Romance(seen(jdbc, campaign, player, person, catalog.relationships().get(origin))
                .step(), null, together(jdbc, campaign, player, person)));
    }

    /**
     * Where a romance stands as far as the player's character knows (ADR 0085): as it is with somebody present, who shows it, and as of
     * the last time the two dealt with each other with somebody elsewhere.
     *
     * @param jdbc JDBC access joined to the caller's transaction or snapshot
     * @param campaign campaign scope
     * @param player the player's character
     * @param person the other person
     * @param rules rules of that person, with a romance
     * @return the standing
     */
    static Romances.Standing seen(JdbcTemplate jdbc, UUID campaign, UUID player, UUID person, RelationshipRules rules) {
        return Romances.standing(jdbc, campaign, rules, person, player, together(jdbc, campaign, player, person) ? null
                : jdbc.queryForObject("select coalesce(max(episode_revision), 0) from actor_episode where campaign_id = ? and actor_id "
                        + "= ? and role = 'TARGET' and noticed", Long.class, campaign, person));
    }

    /** Whether the two are in one place. */
    private static boolean together(JdbcTemplate jdbc, UUID campaign, UUID player, UUID person) {
        return Boolean.TRUE.equals(jdbc.queryForObject("select coalesce(a.location_id = p.location_id, false) from actor a join actor p "
                + "on p.campaign_id = a.campaign_id and p.id = ? where a.campaign_id = ? and a.id = ?", Boolean.class, player, campaign,
                person));
    }

    /**
     * The stage a scene begins; the rule gate admitted it under the same locks.
     *
     * @param topic the scene, or any other topic
     * @param locale the campaign's language
     * @return the stage, or {@link Turn#NONE}
     */
    static Turn scene(TopicRules.Topic topic, String locale) {
        if (topic.deepens() == null) {
            return Turn.NONE;
        }
        var name = topic.deepens().name().get(locale);
        return new Turn(topic.deepens().id(), name.text(), name.locale(), null);
    }

    /**
     * How somebody takes an item.
     *
     * @param jdbc JDBC access joined to the caller's locked transaction
     * @param campaign campaign scope
     * @param person who is offered it
     * @param item canonical item definition ID
     * @param catalog pinned rules
     * @return the taste, or {@link Turn#NONE}
     */
    static Turn gift(JdbcTemplate jdbc, UUID campaign, UUID person, String item, CommandRuleCatalog catalog) {
        String origin = jdbc.queryForObject("select definition_id from actor where campaign_id = ? and id = ?", String.class, campaign,
                person);
        var rules = origin == null ? null : catalog.relationships().get(origin);
        var taste = rules == null ? null : rules.tastes().get(item);
        return taste == null ? Turn.NONE : new Turn(null, null, null, taste);
    }

    /**
     * Read an NPC's validated tastes and match them with every item of the closure. An item named outright decides over its tags; among
     * tags what the person refuses or dislikes decides over what they like, because one bad part spoils a gift.
     *
     * @param snapshot compiled closure
     * @param pack pack that declares the NPC
     * @param declared the {@code tastes} value, or null
     * @return the taste for each item that has one, by canonical ID
     */
    static Map<String, RelationshipRules.Taste> tastes(CampaignPackSnapshot snapshot, CompiledPack pack, Object declared) {
        if (!(declared instanceof Map<?, ?> tastes)) {
            return Map.of();
        }
        var items = new HashMap<String, RelationshipRules.Taste>();
        var tags = new HashMap<String, RelationshipRules.Taste>();
        for (var taste : RelationshipRules.Taste.values()) {
            for (Object entry : tastes.get(taste.token()) instanceof List<?> entries ? entries : List.of()) {
                var named = (Map<?, ?>) entry;
                if (named.get("item") instanceof String item) {
                    items.put(snapshot.resolve(pack, item, "item").id(), taste);
                } else {
                    tags.put((String) named.get("tag"), taste);
                }
            }
        }
        var found = new HashMap<String, RelationshipRules.Taste>();
        for (CompiledPack source : snapshot.packs().values()) {
            for (var definition : source.definitions()) {
                if (definition.kind().equals("item") && definition.data().get("tags") instanceof List<?> marks) {
                    Set<RelationshipRules.Taste> matched = new HashSet<>();
                    marks.stream().filter(tags::containsKey).forEach(mark -> matched.add(tags.get(mark)));
                    List.of(RelationshipRules.Taste.REFUSED, RelationshipRules.Taste.DISLIKED, RelationshipRules.Taste.LOVED,
                            RelationshipRules.Taste.LIKED).stream().filter(matched::contains).findFirst()
                            .ifPresent(taste -> found.put(snapshot.resolve(source, definition.id(), "item").id(), taste));
                }
            }
        }
        found.putAll(items);
        return found;
    }
}
