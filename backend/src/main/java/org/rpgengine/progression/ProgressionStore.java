package org.rpgengine.progression;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * The stored side of advancement (P13.6-B, V39): reads and updates the record that {@code character_state} keeps for an
 * actor. Command checks, planning, commits and panels all use it, so they read the same rows in the same way. It applies no
 * rule; {@link Advancement} decides and the table's constraints refuse a record no rule could produce.
 */
public final class ProgressionStore {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Static entry points only. */
    private ProgressionStore() { }

    /**
     * The stored record of one actor.
     *
     * @param rowVersion version an {@link AdvancementChange} must name
     * @param standing experience, level and pending points
     * @param build base attributes, skill ranks and learned abilities
     */
    public record Stored(long rowVersion, Advancement.Standing standing, Advancement.Build build) { }

    /**
     * @param jdbc access to the campaign's rows, in the caller's transaction or snapshot
     * @param campaign the campaign
     * @param actor the actor
     * @return the record, or empty for an actor without a character record, such as an NPC
     * @throws org.springframework.dao.DataAccessException when storage is unavailable
     */
    public static Optional<Stored> read(JdbcTemplate jdbc, UUID campaign, UUID actor) {
        Set<String> abilities = new HashSet<>(jdbc.queryForList(
                "select definition_id from learned_ability where campaign_id = ? and actor_id = ?", String.class, campaign, actor));
        return jdbc.query("select row_version, attributes::text as attributes, skills::text as skills, experience, level, "
                + "training_points, attribute_points from character_state where campaign_id = ? and actor_id = ?",
                (row, index) -> new Stored(row.getLong("row_version"),
                        new Advancement.Standing(row.getLong("experience"), row.getInt("level"), row.getInt("training_points"),
                                row.getInt("attribute_points")),
                        new Advancement.Build(integers(row.getString("attributes")), integers(row.getString("skills")), abilities)),
                campaign, actor).stream().findFirst();
    }

    /**
     * @param jdbc access to the campaign's rows
     * @param campaign the campaign
     * @param recipientKey the recipient, which for a player is the actor ID as text
     * @return the source keys of the challenges and quest endings already paid to that recipient
     * @throws org.springframework.dao.DataAccessException when storage is unavailable
     */
    public static Set<String> settled(JdbcTemplate jdbc, UUID campaign, String recipientKey) {
        return Set.copyOf(jdbc.queryForList("select source_key from reward_settlement where campaign_id = ? and recipient_key = ? "
                + "and (source_key like 'challenge:%' or source_key like 'quest:%')", String.class, campaign, recipientKey));
    }

    /**
     * Write the standing and the changed attributes or ranks as one compare-and-set. Pool maxima and an unlocked ability
     * belong to other tables and are the commit's work.
     *
     * @param jdbc access inside the commit's transaction
     * @param campaign the campaign
     * @param change the planned change
     * @throws IllegalStateException when the record is missing or was changed since the plan was made
     * @throws org.springframework.dao.DataAccessException when a constraint refuses the record or storage is unavailable
     */
    public static void applyWithin(JdbcTemplate jdbc, UUID campaign, AdvancementChange change) {
        var after = change.after();
        int changed = jdbc.update("update character_state set attributes = coalesce(?::jsonb, attributes), "
                + "skills = coalesce(?::jsonb, skills), experience = ?, level = ?, training_points = ?, attribute_points = ?, "
                + "row_version = row_version + 1 where campaign_id = ? and actor_id = ? and row_version = ?",
                json(change.attributes()), json(change.skills()), after.xp(), after.level(), after.trainingPoints(),
                after.attributePoints(), campaign, change.actorId(), change.expectedRowVersion());
        if (changed != 1) {
            throw new IllegalStateException("stale or missing advancement record");
        }
    }

    /** @return the map as JSON text, or null to keep the stored value */
    private static String json(Map<String, Integer> values) {
        return values == null ? null : JSON.writeValueAsString(values);
    }

    /** Whole-number members of a stored object; any other value is omitted and so reads as unknown. */
    private static Map<String, Integer> integers(String object) {
        var values = new HashMap<String, Integer>();
        JSON.readTree(object).properties().forEach(entry -> {
            if (entry.getValue().isIntegralNumber() && entry.getValue().canConvertToInt()) {
                values.put(entry.getKey(), entry.getValue().intValue());
            }
        });
        return values;
    }
}
