package org.rpgengine.commands;

import java.util.Objects;
import java.util.UUID;

import org.rpgengine.world.Romances;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Stores what the player allows in matters of love in one campaign (P22.7-D, ADR 0091).
 *
 * <p>The player's, not the world's: it changes no revision, writes no event and starts no work. Turning it off takes effect at once,
 * also for a question that was admitted and is not committed yet, because the rule gate reads the settings again at commit under the same
 * campaign lock. What was recorded before stays, and shows again when the player turns it on again.
 */
@Service
public class RomanceSettings {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate write;
    private final CommandRuleCatalogs catalogs;

    /**
     * @param jdbc storage
     * @param manager transaction manager
     * @param catalogs pinned rule catalogs, which tell whether anybody can be interested
     */
    RomanceSettings(JdbcTemplate jdbc, PlatformTransactionManager manager, CommandRuleCatalogs catalogs) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.catalogs = Objects.requireNonNull(catalogs, "catalogs");
        write = new TransactionTemplate(Objects.requireNonNull(manager, "manager"));
        write.setTimeout(10);
    }

    /** What came of a request. */
    public enum Result {
        /** Stored, or already so. */
        STORED,
        /** No such campaign of this owner and adventure. */
        UNKNOWN,
        /** Nobody in the campaign's content can be interested, so there is nothing to turn on. */
        NOT_OFFERED
    }

    /**
     * Replace the settings. The same request again changes nothing, so a lost reply is safe to repeat.
     *
     * @param owner locally admitted owner
     * @param adventure adventure that must own the campaign
     * @param campaign campaign identity
     * @param wanted what the player allows
     * @param adult the player's word that the protagonist is an adult
     * @return what came of it
     * @throws IllegalArgumentException when it is turned on without that word
     * @throws IllegalStateException inside an ambient transaction
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public Result store(UUID owner, UUID adventure, UUID campaign, Romances.Settings wanted, boolean adult) {
        Objects.requireNonNull(wanted.farthest(), "farthest");
        if (wanted.on() && !adult) {
            throw new IllegalArgumentException("a romance needs an adult protagonist");
        }
        // Content loads in a transaction of its own; the pinned revision never changes.
        var content = catalogs.pinned(owner, adventure, campaign);
        return Objects.requireNonNull(write.execute(status -> {
            var revisions = jdbc.query("select c.content_revision_id from campaign c join adventure_workspace w on w.id = c.adventure_id "
                    + "where c.id = ? and c.adventure_id = ? and w.owner_id = ? for no key update of c",
                    (row, index) -> row.getObject(1, UUID.class), campaign, adventure, owner);
            if (revisions.isEmpty()) {
                return Result.UNKNOWN;
            }
            // Turning it off needs no content, so it also works while the pack is missing.
            if (wanted.on() && (content.catalog() == null || !Romances.offered(content.catalog().relationships()))) {
                return Result.NOT_OFFERED;
            }
            jdbc.update("insert into campaign_romance (campaign_id, enabled, adult_confirmed, farthest, reserved) values (?, ?, ?, ?, ?) "
                    + "on conflict (campaign_id) do update set enabled = excluded.enabled, adult_confirmed = excluded.adult_confirmed, "
                    + "farthest = excluded.farthest, reserved = excluded.reserved", campaign, wanted.on(), adult,
                    wanted.farthest().name(), wanted.reserved());
            return Result.STORED;
        }));
    }
}
