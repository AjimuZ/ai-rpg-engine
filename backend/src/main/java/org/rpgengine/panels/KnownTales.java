package org.rpgengine.panels;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * What the player's character has learned in words, for the in-game book (P22.9-B, ADR 0089): facts, rumors and what everybody knows.
 *
 * <p>These are the statements the panels list under "What you know", by the same rule: the current beliefs of the character, and common
 * knowledge they hold no belief about. Whether a statement is true is not read, so nothing here can tell it. Everything is read in the
 * caller's snapshot; nothing is written.
 */
final class KnownTales {
    /** The stance of a statement everybody knows and the character has no belief about. */
    static final String COMMON = "COMMON";

    private final JdbcTemplate jdbc;

    /** @param jdbc JDBC access joined to the caller's snapshot */
    KnownTales(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    /**
     * One statement.
     *
     * @param id identity of the claim, which stays the same when the character changes their mind about it
     * @param stance {@code KNOWS}, {@code BELIEVES}, {@code RUMORED}, {@code SUSPECTS}, {@code DOUBTS} or {@value KnownTales#COMMON}
     * @param acquisition {@code OBSERVED}, {@code TOLD}, {@code READ} or {@code INFERRED}, or null for common knowledge
     * @param informant who told it, or null
     * @param subject typed reference of what it is about
     * @param statement the words
     * @param locale their language
     * @param seconds world time the character learned it, or null for common knowledge
     * @param revision commit in which they learned it, or in which it became common knowledge
     */
    record Tale(UUID id, String stance, String acquisition, UUID informant, String subject, String statement, String locale,
            Long seconds, long revision) { }

    /**
     * Read every statement the character knows.
     *
     * @param campaign authorized campaign
     * @param player the player's character
     * @return the statements, the one learned last first
     */
    List<Tale> all(UUID campaign, UUID player) {
        return jdbc.query("select c.id, b.stance, b.acquisition, b.informant_actor_id, c.subject_ref, c.statement, c.statement_locale, "
                + "b.learned_world_time, b.learned_revision as learned from knowledge_belief b join knowledge_claim c on c.campaign_id = "
                + "b.campaign_id and c.id = b.claim_id where b.campaign_id = ? and b.holder_actor_id = ? and b.superseded_revision is null "
                + "and c.statement is not null union all select c.id, '" + COMMON + "', null, null, c.subject_ref, c.statement, "
                + "c.statement_locale, null, c.established_revision from knowledge_claim c where c.campaign_id = ? and c.disclosure = "
                + "'COMMON' and c.superseded_revision is null and c.statement is not null and not exists(select 1 from knowledge_belief b "
                + "where b.campaign_id = c.campaign_id and b.claim_id = c.id and b.holder_actor_id = ? and b.superseded_revision is null) "
                + "order by learned desc, id", (row, index) -> new Tale(row.getObject(1, UUID.class), row.getString(2), row.getString(3),
                        row.getObject(4, UUID.class), row.getString(5), row.getString(6), row.getString(7), (Long) row.getObject(8),
                        row.getLong(9)),
                campaign, player, campaign, player);
    }
}
