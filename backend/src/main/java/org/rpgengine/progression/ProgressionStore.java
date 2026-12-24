package org.rpgengine.progression;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.rpgengine.combat.EncounterState;
import org.rpgengine.combat.EncounterTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * The stored side of advancement (P13.6-B, V39): reads and updates the record that {@code character_state} keeps for an
 * actor. Command checks, planning, commits and panels all use it, so they read the same rows in the same way. It applies no
 * rule; {@link Advancement} decides and the table's constraints refuse a record no rule could produce. Since P13.6-E it also
 * finds the lots that settled fights left at a location ({@link #openLots}), which {@link EncounterLoot} opens.
 */
public final class ProgressionStore {
    /** Settled fights at one location that a read of open lots considers, newest first. */
    public static final int MAX_FIGHTS = 64;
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
     * One lot that can be claimed now.
     *
     * @param templateId canonical template of the fight that left it
     * @param loot everything that fight left, from which the claim is taken
     * @param lot the available lot
     */
    public record OpenLot(String templateId, EncounterLoot.Loot loot, EncounterLoot.Lot lot) {
        /** @return whether it is this lot of this fight */
        public boolean is(UUID encounterId, String lotId) {
            return loot.encounterId().equals(encounterId) && lot.holding().lotId().equals(lotId);
        }
    }

    /** One settled fight while its roster is read. */
    private static final class Fight {
        private final String template;
        private final List<EncounterLoot.Standing> standings = new ArrayList<>();
        /** False until the player's own row says the player kept the field. */
        private boolean kept;

        private Fight(String template) { this.template = template; }
    }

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
     * The lots that settled fights left at a location and nobody has claimed (P13.6-E). It reads only. A lot belongs to its
     * template, not to one fight: a template won again offers a lot once, from the newest fight that left it, and a lot claimed
     * after any of its fights is gone for good, because a pack declares things that exist once in the adventure.
     *
     * @param jdbc access to the campaign's rows, in the caller's transaction or snapshot
     * @param campaign the campaign
     * @param location the player's current location, or null for none
     * @param rules what the pinned content declares
     * @return the open lots, newest fight first and in authored order within a fight; empty when the content declares none.
     *         Only the newest {@link #MAX_FIGHTS} settled fights at the location are considered
     * @throws org.springframework.dao.DataAccessException when storage is unavailable
     */
    public static List<OpenLot> openLots(JdbcTemplate jdbc, UUID campaign, String location, ProgressionRules rules) {
        if (location == null || rules.holdings().isEmpty()) {
            return List.of();
        }
        var fights = new LinkedHashMap<UUID, Fight>();
        jdbc.query("select e.id, e.template_id, p.participant_id, p.side, p.status from (select id, template_id, started_revision "
                + "from encounter where campaign_id = ? and location_id = ? and phase in ('SETTLED', 'NARRATIVE_RESUME') "
                + "and template_id = any(cast(? as text[])) order by started_revision desc, id limit ?) e "
                + "join encounter_participant p on p.campaign_id = ? and p.encounter_id = e.id "
                + "order by e.started_revision desc, e.id, p.ordinal", row -> {
                    String template = row.getString(2);
                    var fight = fights.computeIfAbsent(row.getObject(1, UUID.class), id -> new Fight(template));
                    var side = EncounterTemplate.Side.valueOf(row.getString(4));
                    var status = EncounterState.Status.valueOf(row.getString(5));
                    if (side == EncounterTemplate.Side.PLAYER) {
                        fight.kept = EncounterLoot.kept(status);
                    } else {
                        fight.standings.add(new EncounterLoot.Standing(row.getString(3), side, status));
                    }
                }, campaign, location, rules.holdings().keySet().toArray(new String[0]), MAX_FIGHTS, campaign);
        if (fights.isEmpty()) {
            return List.of();
        }
        // A claim's key is 'loot:', the 36 characters of the encounter's identity, ':' and the lot, whichever fight it names.
        Set<Map.Entry<String, String>> taken = new HashSet<>(jdbc.query(
                "select e.template_id, substring(r.source_key from 43) from reward_settlement r "
                + "join encounter e on e.campaign_id = r.campaign_id and e.id::text = substring(r.source_key from 6 for 36) "
                + "where r.campaign_id = ? and r.source_key like 'loot:%'",
                (row, index) -> Map.entry(row.getString(1), row.getString(2)), campaign));
        var open = new ArrayList<OpenLot>();
        fights.forEach((id, fight) -> {
            var present = new HashSet<String>();
            fight.standings.forEach(standing -> present.add(standing.participantId()));
            // Content updated since the fight may name a participant the frozen roster never had; that one left nothing.
            var loot = EncounterLoot.open(id, fight.kept, fight.standings, rules.holdings().get(fight.template).stream()
                    .filter(holding -> present.contains(holding.participantId())).toList());
            for (var lot : loot.available()) {
                if (taken.add(Map.entry(fight.template, lot.holding().lotId()))) {
                    open.add(new OpenLot(fight.template, loot, lot));
                }
            }
        });
        return List.copyOf(open);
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
