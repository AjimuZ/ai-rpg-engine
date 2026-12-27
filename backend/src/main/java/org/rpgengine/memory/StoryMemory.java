package org.rpgengine.memory;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Whether a campaign has a story memory: whether a model may be asked for summaries, chapters and books of it in the background
 * (P22.13-D, ADR 0107). It is off until the player turns it on, because every text costs requests to the model.
 *
 * <p>The player's, not the world's: it changes no revision and writes no event. Turning it off cancels what waits. A text that is being
 * written at that moment may still be finished, and everything written so far goes on being used, because that costs nothing more.
 */
@Service
public class StoryMemory {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate write;
    private final MemorySummaries summaries;

    /**
     * @param jdbc storage
     * @param manager transaction manager
     * @param summaries the jobs that are asked for, with the installation's settings
     */
    public StoryMemory(JdbcTemplate jdbc, PlatformTransactionManager manager, MemorySummaries summaries) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.summaries = Objects.requireNonNull(summaries, "summaries");
        write = new TransactionTemplate(Objects.requireNonNull(manager, "manager"));
        write.setTimeout(10);
    }

    /**
     * What is in force for one campaign.
     *
     * @param offered whether the installation lets a campaign have a story memory
     * @param on what the player decided; without {@code offered} it has no effect
     * @param attempts attempts made in the last 24 hours. One asks the model once, or twice when the first answer cannot be used
     * @param limit most attempts in 24 hours
     */
    public record View(boolean offered, boolean on, int attempts, int limit) {
    }

    /**
     * Read what is in force. Reading writes nothing and starts nothing.
     *
     * @param owner locally admitted owner
     * @param adventure adventure that must own the campaign
     * @param campaign campaign identity
     * @return what is in force, or empty when there is no such campaign of this owner and adventure
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public Optional<View> read(UUID owner, UUID adventure, UUID campaign) {
        return jdbc.query("select coalesce(s.enabled, false) from campaign c join adventure_workspace w on w.id = c.adventure_id left join "
                + "campaign_story_memory s on s.campaign_id = c.id where c.id = ? and c.adventure_id = ? and w.owner_id = ?",
                (row, index) -> row.getBoolean(1), campaign, adventure, owner).stream().findFirst().map(on -> new View(
                        summaries.settings().summariesEnabled(), on, summaries.attempts(campaign), summaries.settings().dailyAttempts()));
    }

    /**
     * Store the player's decision. The same request again changes nothing, so a lost reply is safe to repeat.
     *
     * @param owner locally admitted owner
     * @param adventure adventure that must own the campaign
     * @param campaign campaign identity
     * @param on whether the story is to be told in summaries from now on
     * @return what is in force now, or empty when there is no such campaign of this owner and adventure. Where it is not
     *         {@link View#offered()} it is not turned on, and nothing is stored
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public Optional<View> store(UUID owner, UUID adventure, UUID campaign, boolean on) {
        return Objects.requireNonNull(write.execute(status -> {
            // Whoever asks for a summary holds this lock too, so nobody who still read the old decision can queue one after this.
            summaries.lockJobs();
            var before = read(owner, adventure, campaign);
            if (before.isEmpty() || on && !before.get().offered()) {
                return before;
            }
            jdbc.update("insert into campaign_story_memory (campaign_id, enabled) values (?, ?) on conflict (campaign_id) do update set "
                    + "enabled = excluded.enabled", campaign, on);
            if (!on) {
                summaries.cancelWaiting(campaign);
            }
            return read(owner, adventure, campaign);
        }));
    }
}
