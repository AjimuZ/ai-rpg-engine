package org.rpgengine.intent;

import java.util.Objects;
import java.util.UUID;

import org.rpgengine.commands.CommandRuleCatalogs;
import org.rpgengine.commands.ExplorationOptions;
import org.rpgengine.panels.PlayPanels;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Reads the exploration options of one owned campaign in a single read-only repeatable-read snapshot, so the scope, the
 * revision and every option describe the same committed state. It writes nothing and takes no campaign lock.
 */
@Component
public class ActionReader {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate snapshot;

    /**
     * @param jdbc storage
     * @param manager transaction manager
     */
    public ActionReader(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        snapshot = new TransactionTemplate(Objects.requireNonNull(manager, "manager"));
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        snapshot.setTimeout(15);
    }

    /**
     * What the snapshot is a snapshot of.
     *
     * @param contentRevisionId the campaign's pinned content revision
     * @param stateRevision committed state revision
     * @param locale the campaign's narrative language, or the adventure's source language without a setting
     */
    record Head(UUID contentRevisionId, long stateRevision, SupportedLocale locale) { }

    /** The options, or why there are none, at the head's revision. */
    record Snapshot(Head head, ExplorationOptions.Reading reading) { }

    /**
     * Authorize the scope and read the options.
     *
     * @param content the campaign's pinned catalog, loaded before this call by {@link CommandRuleCatalogs#pinned}
     * @throws PlayPanels.ScopeUnavailable for a missing, foreign or mismatched scope
     * @throws IllegalStateException inside an ambient transaction
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    Snapshot read(UUID owner, UUID adventure, UUID campaign, CommandRuleCatalogs.Content content) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("the action listing requires an independent snapshot");
        }
        return Objects.requireNonNull(snapshot.execute(status -> {
            jdbc.execute("set local statement_timeout = '5s'");
            return new Snapshot(head(owner, adventure, campaign), ExplorationOptions.read(jdbc, campaign, content));
        }));
    }

    /** Read the head of an owned campaign; every other scope is the same refusal. */
    private Head head(UUID owner, UUID adventure, UUID campaign) {
        return jdbc.query("select c.content_revision_id, c.state_revision, coalesce(p.narrative_locale, w.source_locale) "
                + "from campaign c join adventure_workspace w on w.id = c.adventure_id "
                + "left join presentation_campaign_settings p on p.campaign_id = c.id "
                + "where c.id = ? and c.adventure_id = ? and w.owner_id = ?",
                (row, index) -> new Head(row.getObject(1, UUID.class), row.getLong(2),
                        SupportedLocale.fromTag(row.getString(3))), campaign, adventure, owner)
                .stream().findFirst().orElseThrow(PlayPanels.ScopeUnavailable::new);
    }
}
