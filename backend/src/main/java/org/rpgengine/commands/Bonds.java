package org.rpgengine.commands;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.rpgengine.content.CampaignPackSnapshot;
import org.rpgengine.content.CompiledPack;
import org.rpgengine.world.RelationshipRules;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * What a command does to a bond beyond the numbers (P22.7-B, ADR 0084): it begins a stage with the scene the player chose, or it gives
 * something to somebody who has a taste. The numbers follow from the committed events in {@link org.rpgengine.world.Relationships}.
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
     */
    record Turn(String stageId, String name, String locale, RelationshipRules.Taste taste) {
        /** A command that does neither. */
        static final Turn NONE = new Turn(null, null, null, null);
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
