package org.rpgengine.campaign;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.rpgengine.content.PackRegistry;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Read the ready-made characters of one sealed revision for its owner (P22.1-B, ADR 0072).
 *
 * <p>The revision's closure is loaded and compiled again as creation does, in one read-only snapshot, so what is listed is what
 * the same revision creates. Nothing is written and nothing is cached.
 */
@Service
public class ReadyCharacterService {
    private final JdbcTemplate jdbc;
    private final PackRegistry packs;
    private final TransactionTemplate reads;

    /** Wire the scope check and the sealed registry; missing infrastructure fails construction. */
    public ReadyCharacterService(JdbcTemplate jdbc, PackRegistry packs, PlatformTransactionManager manager) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.packs = Objects.requireNonNull(packs, "packs");
        reads = new TransactionTemplate(Objects.requireNonNull(manager, "manager"));
        reads.setReadOnly(true);
        reads.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        reads.setTimeout(30);
    }

    /**
     * List the ready-made characters of an owned, sealed revision.
     *
     * @param owner the admitted owner; never taken from the client
     * @param adventure the adventure the caller names
     * @param revision a sealed revision of that adventure
     * @param locale language of the names
     * @return the characters in authored order, possibly none
     * @throws CampaignCreationFailure {@code SCOPE_UNAVAILABLE} for a missing, foreign or unsealed revision
     * @throws IllegalStateException when the sealed content cannot be loaded or cannot create one of them
     */
    public List<ReadyCharacters.ReadyCharacter> list(UUID owner, UUID adventure, UUID revision, SupportedLocale locale) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(adventure, "adventure");
        Objects.requireNonNull(revision, "revision");
        Objects.requireNonNull(locale, "locale");
        return Objects.requireNonNull(reads.execute(status -> {
            jdbc.execute("set local statement_timeout = '15s'");
            // One answer for a missing, foreign or unsealed revision, decided before any pack byte is read.
            if (!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from content_revision c "
                    + "join adventure_workspace w on w.id = c.adventure_id "
                    + "join content_revision_report r on r.content_revision_id = c.id "
                    + "where c.id = ? and c.adventure_id = ? and w.owner_id = ?)", Boolean.class, revision, adventure, owner))) {
                throw new CampaignCreationFailure(CampaignCreationFailure.Kind.SCOPE_UNAVAILABLE);
            }
            try {
                return ReadyCharacters.of(packs.loadForCampaign(adventure, revision), locale);
            } catch (IllegalArgumentException broken) {
                // A sealed revision compiled once; if it no longer does, the caller's input is not to blame.
                throw new IllegalStateException("sealed content cannot be read back", broken);
            }
        }));
    }
}
