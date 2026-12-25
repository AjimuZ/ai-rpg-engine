package org.rpgengine.quests;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.rpgengine.world.RelationshipRules;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The committed facts of one player, for a predicate that is read outside the quest engine (P22.5-A), such as the condition of a
 * topic of conversation. It answers like the engine at the start of a command: the player's present place counts as visited, and
 * a quest that was never stored has the status its pack declares.
 *
 * @param rules pinned quest rules
 * @param stored stored quests, visits and faction clocks
 * @param items units held by canonical item definition
 * @param worldTime the world clock in seconds
 * @param reputation standings derived from the ended quests
 * @param social what is so between the player's character and the world
 */
public record QuestFacts(QuestRules rules, QuestStore.Stored stored, Map<String, Long> items, long worldTime,
        Reputation reputation, SocialFacts social) implements QuestPredicate.Facts {
    /** Require the parts and freeze the counts. */
    public QuestFacts {
        Objects.requireNonNull(rules, "rules");
        Objects.requireNonNull(stored, "stored");
        items = Map.copyOf(items);
        Objects.requireNonNull(reputation, "reputation");
        Objects.requireNonNull(social, "social");
    }

    /**
     * Read the facts.
     *
     * @param jdbc JDBC access joined to the caller's transaction, which gives one consistent view
     * @param campaign campaign already authorized by the caller
     * @param player the player's actor
     * @param rules quest rules of the campaign's pinned content
     * @param needs what its conditions ask of the social world
     * @param relationships its relationship rules by canonical NPC definition ID
     * @return the detached facts
     */
    public static QuestFacts read(JdbcTemplate jdbc, UUID campaign, UUID player, QuestRules rules, SocialFacts.Needs needs,
            Map<String, RelationshipRules> relationships) {
        var stored = QuestStore.read(jdbc, campaign, player);
        var visited = new HashSet<>(stored.visited());
        visited.addAll(jdbc.queryForList("select location_id from actor where campaign_id = ? and id = ? and location_id is not "
                + "null", String.class, campaign, player));
        var items = new HashMap<String, Long>();
        jdbc.query("select definition_id, sum(quantity) from item_instance where campaign_id = ? and actor_id = ? "
                + "group by definition_id", row -> {
                    items.put(row.getString(1), row.getLong(2));
                }, campaign, player);
        long clock = Objects.requireNonNull(jdbc.queryForObject("select world_time_seconds from campaign where id = ?",
                Long.class, campaign));
        var endings = new HashMap<String, String>();
        stored.states().forEach((quest, state) -> {
            if (state.outcomeId() != null) {
                endings.put(quest, state.outcomeId());
            }
        });
        return new QuestFacts(rules, new QuestStore.Stored(stored.states(), visited, stored.clocks()), items, clock,
                Reputation.of(rules, endings), SocialFacts.read(jdbc, campaign, player, needs, relationships));
    }

    @Override
    public boolean visited(String location) {
        return stored.visited().contains(location);
    }

    @Override
    public long possessed(String item) {
        return items.getOrDefault(item, 0L);
    }

    @Override
    public QuestStatus status(String quest) {
        var rule = rules.quests().get(quest);
        var state = stored.states().get(quest);
        return rule == null ? QuestStatus.UNDISCOVERED : state == null ? rule.initial() : state.status();
    }

    @Override
    public boolean satisfied(String quest, String objective) {
        var state = rules.quests().containsKey(quest) ? stored.states().get(quest) : null;
        return state != null && state.satisfied().contains(objective);
    }

    @Override
    public long reputation(String faction) {
        return reputation.toward(faction);
    }

    @Override
    public long clock(String faction, String clock) {
        return stored.clock(faction, clock);
    }
}
