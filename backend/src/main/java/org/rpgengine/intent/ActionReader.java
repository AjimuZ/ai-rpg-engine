package org.rpgengine.intent;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

import org.rpgengine.commands.CommandRuleCatalogs;
import org.rpgengine.commands.ExplorationOptions;
import org.rpgengine.commands.OperationAdmissionFailure;
import org.rpgengine.commands.TypedCommand;
import org.rpgengine.knowledge.KnownNames;
import org.rpgengine.panels.PlayPanels;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.world.Romances;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the exploration options of one owned campaign in a single read-only repeatable-read snapshot, so the scope, the
 * revision and every option describe the same committed state. It writes nothing and takes no campaign lock.
 */
@Component
public class ActionReader {
    private static final JsonMapper JSON = JsonMapper.builder().build();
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
     * @param generation recovery generation, which a restore increments
     * @param contentHash hash of the pinned content revision
     * @param localeRevision how often the narrative language was set
     * @param glossaryRevision how often the terminology was set
     */
    record Head(UUID contentRevisionId, long stateRevision, SupportedLocale locale, long generation, String contentHash,
            long localeRevision, long glossaryRevision) { }

    /** The options, or why there are none, at the head's revision. */
    record Snapshot(Head head, ExplorationOptions.Reading reading) { }

    /**
     * One passage of the narration the player read last.
     *
     * @param speaker what the player calls who says it now, or null for the narrator's prose
     * @param text the passage, in the language it was told in
     */
    record Line(String speaker, String text) { }

    /**
     * The options, and the narration the player read last.
     *
     * @param snapshot the options
     * @param story the passages, in their order; empty before the first narration or without options
     * @param romance whether the player allows romance, so that the story may tell of one
     */
    record Scene(Snapshot snapshot, List<Line> story, boolean romance) {
        /** Freeze the passages. */
        Scene {
            story = List.copyOf(story);
        }
    }

    /**
     * What an interpretation is judged on.
     *
     * @param head the campaign as it is now
     * @param refusal why the command would be refused now, or null
     */
    record Verdict(Head head, OperationAdmissionFailure.Kind refusal) { }

    /**
     * Authorize the scope and read the options.
     *
     * @param content the campaign's pinned catalog, loaded before this call by {@link CommandRuleCatalogs#pinned}
     * @throws PlayPanels.ScopeUnavailable for a missing, foreign or mismatched scope
     * @throws IllegalStateException inside an ambient transaction
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    Snapshot read(UUID owner, UUID adventure, UUID campaign, CommandRuleCatalogs.Content content) {
        return within(() -> new Snapshot(head(owner, adventure, campaign), ExplorationOptions.read(jdbc, campaign, content)));
    }

    /**
     * Authorize the scope and read the options with the narration the player read last. Failures and parameters are those of
     * {@link #read}.
     */
    Scene scene(UUID owner, UUID adventure, UUID campaign, CommandRuleCatalogs.Content content) {
        return within(() -> {
            var seen = new Snapshot(head(owner, adventure, campaign), ExplorationOptions.read(jdbc, campaign, content));
            var options = seen.reading().options();
            return new Scene(seen, options == null ? List.of()
                    : story(campaign, options.self().actorId(), seen.head().stateRevision()), Romances.settings(jdbc, campaign).on());
        });
    }

    /**
     * Authorize the scope and judge a command with the rules a submission meets first. Failures and the other parameters are those
     * of {@link #read}.
     *
     * @param command an exploration command, or null to read the head alone
     */
    Verdict judge(UUID owner, UUID adventure, UUID campaign, CommandRuleCatalogs.Content content, TypedCommand command) {
        return within(() -> new Verdict(head(owner, adventure, campaign), command == null ? null
                : ExplorationOptions.refusal(jdbc, campaign, content, command).orElse(null)));
    }

    /** Run one read in a snapshot of its own. */
    private <T> T within(Supplier<T> read) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("the action listing requires an independent snapshot");
        }
        return Objects.requireNonNull(snapshot.execute(status -> {
            jdbc.execute("set local statement_timeout = '5s'");
            return read.get();
        }));
    }

    /**
     * The passages of the newest published narration, whatever language it was told in; none when it told something of a romance and the
     * player has turned romance off since, because an older one is not what the typed words go on from.
     */
    private List<Line> story(UUID campaign, UUID player, long revision) {
        record Told(UUID speaker, String text) { }
        var told = new ArrayList<Told>();
        jdbc.query("select n.passages::text from (select p.campaign_id, p.operation_id, p.passages from narration_publication p where "
                + "p.campaign_id = ? and p.committed_revision <= ? order by p.committed_revision desc limit 1) n where "
                + Romances.NARRATION_MAY_BE_TOLD, row -> {
            for (JsonNode passage : JSON.readTree(row.getString(1))) {
                String speaker = passage.path("speakerActorId").asString("");
                told.add(new Told(speaker.isEmpty() ? null : UUID.fromString(speaker), passage.path("text").asString("")));
            }
        }, campaign, revision);
        var names = KnownNames.of(jdbc, campaign, player, told.stream().map(Told::speaker).filter(Objects::nonNull).toList());
        return told.stream().map(line -> new Line(line.speaker() == null ? null : names.get(line.speaker()), line.text())).toList();
    }

    /** Read the head of an owned campaign; every other scope is the same refusal. */
    private Head head(UUID owner, UUID adventure, UUID campaign) {
        return jdbc.query("select c.content_revision_id, c.state_revision, coalesce(p.narrative_locale, w.source_locale), "
                + "c.recovery_generation, r.content_hash, coalesce(p.locale_revision, 0), coalesce(p.glossary_revision, 0) "
                + "from campaign c join content_revision r on r.id = c.content_revision_id "
                + "join adventure_workspace w on w.id = c.adventure_id "
                + "left join presentation_campaign_settings p on p.campaign_id = c.id "
                + "where c.id = ? and c.adventure_id = ? and w.owner_id = ?",
                (row, index) -> new Head(row.getObject(1, UUID.class), row.getLong(2),
                        SupportedLocale.fromTag(row.getString(3)), row.getLong(4), row.getString(5), row.getLong(6),
                        row.getLong(7)), campaign, adventure, owner)
                .stream().findFirst().orElseThrow(PlayPanels.ScopeUnavailable::new);
    }
}
