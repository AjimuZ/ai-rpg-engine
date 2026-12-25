package org.rpgengine.combatai;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.rpgengine.inference.contract.TaskBinding;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Reads what binds the tasks of one operation in a fight to its campaign (P12.3-B.2): the recovery generation, the committed
 * revision, the pinned content and the presentation settings, the same columns the narration context is bound to. One
 * statement reads them all, so the values belong together; the running operation holds the campaign's mutation lease, so no
 * commit moves the revision while its tasks run.
 */
@Component
public class CombatBindings {
    private final JdbcTemplate jdbc;

    /** @param jdbc local persistence */
    public CombatBindings(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
    }

    /**
     * The campaign's values at one moment.
     *
     * @param generation recovery generation
     * @param revision committed state revision
     * @param packHash pinned content hash
     * @param locale narrative language
     * @param localeRevision narrative-language revision
     * @param glossaryRevision glossary revision
     */
    public record Bound(long generation, long revision, String packHash, SupportedLocale locale, long localeRevision,
            long glossaryRevision) {
        /**
         * Bind one task.
         *
         * @param taskId task identity
         * @param adventure adventure of the campaign
         * @param campaign the campaign
         * @param policyHash hash of the policy the task's context was built with
         * @return the binding
         */
        public TaskBinding bind(UUID taskId, UUID adventure, UUID campaign, String policyHash) {
            return new TaskBinding(taskId, adventure, campaign, generation, revision, locale, localeRevision, glossaryRevision,
                    packHash, policyHash);
        }
    }

    /**
     * Read the values of one campaign.
     *
     * @param adventure adventure that must own the campaign
     * @param campaign the campaign
     * @return the values, or empty when the scope does not match or the campaign has no presentation settings
     */
    public Optional<Bound> read(UUID adventure, UUID campaign) {
        return jdbc.query("select c.recovery_generation, c.state_revision, r.content_hash, s.narrative_locale, "
                + "s.locale_revision, s.glossary_revision from campaign c join content_revision r on r.id = c.content_revision_id "
                + "and r.adventure_id = c.adventure_id join presentation_campaign_settings s on s.campaign_id = c.id "
                + "where c.id = ? and c.adventure_id = ?",
                (row, index) -> new Bound(row.getLong(1), row.getLong(2), row.getString(3),
                        SupportedLocale.fromTag(row.getString(4)), row.getLong(5), row.getLong(6)), campaign, adventure)
                .stream().findFirst();
    }
}
