package org.rpgengine.memory;

import java.time.Duration;
import java.util.Objects;

import org.rpgengine.inference.InferenceSlot;
import org.springframework.core.env.Environment;

/**
 * Validated limits of checkpoints and continuity summaries (P09.3, docs/08 sections 8 and 9), read
 * from {@code engine.memory.*}. An out-of-range value fails startup with the property name only.
 *
 * <p>Summaries cost background inference, so they are <b>off in every campaign</b> until its player turns the story memory on
 * ({@link StoryMemory}, P22.13-D). {@code engine.memory.summaries.enabled} says whether that is offered at all. Since P09.4 session
 * rehydration ({@link SessionRehydration}) includes a usable summary when one exists; without
 * one it rests on the verified checkpoint and the bounded recent-event window. Operational checkpoints are deterministic database work without
 * inference and follow the worker switch alone.
 *
 * @param summariesEnabled whether summary jobs may be requested and run in the campaigns whose story memory is on
 * @param slot logical inference slot of summary tasks
 * @param budget total budget of one attempt's contract call, including its single repair; it must
 *        leave {@link #WAIT_MARGIN} inside the job lease
 * @param lease summary-job lease length, 30..300 seconds
 * @param maxAttempts attempts per summary job, 1..5
 * @param timeToLive how long a queued job stays claimable, 60..86,400 seconds
 * @param pressure public events told by no summary after which one is requested, 1..32 (P22.13-B, ADR 0105): 32 is what one
 *        summary may tell, and the default of 16 is what a renewed session has room for beside a summary. The end of a scene
 *        requests one from half of it on
 * @param dailyAttempts attempts at a summary one campaign may use in 24 hours, 1..1,000
 * @param maxPending installation-wide bound on unfinished summary jobs, 1..1,024; further requests
 *        are refused as throttled and retried by a later pass
 * @param checkpointRetention newest operational checkpoints kept per campaign, 2..64; older ones
 *        are deleted by the maintenance pass (a checkpoint is a resume aid, not a backup)
 */
public record MemorySettings(boolean summariesEnabled, InferenceSlot slot, Duration budget, Duration lease,
        int maxAttempts, Duration timeToLive, int pressure, int dailyAttempts, int maxPending, int checkpointRetention) {
    /** Wait beyond the contract budget for the port's own terminal result. */
    public static final Duration WAIT_MARGIN = Duration.ofSeconds(10);
    /** Default {@link #pressure}. {@link SessionRehydration#budget} is made for as many events. */
    static final int PRESSURE = 16;
    private static final String PREFIX = "engine.memory.";

    /** @throws IllegalArgumentException naming the first out-of-range setting */
    public MemorySettings {
        Objects.requireNonNull(slot, "slot");
        require(lease != null && lease.getNano() == 0 && lease.compareTo(Duration.ofSeconds(30)) >= 0
                && lease.compareTo(Duration.ofSeconds(300)) <= 0, "lease-seconds");
        require(budget != null && budget.compareTo(Duration.ofSeconds(1)) >= 0
                && budget.compareTo(Duration.ofSeconds(180)) <= 0 && budget.plus(WAIT_MARGIN).compareTo(lease) < 0,
                "budget-seconds");
        require(maxAttempts >= 1 && maxAttempts <= 5, "max-attempts");
        require(timeToLive != null && timeToLive.getNano() == 0 && timeToLive.compareTo(Duration.ofSeconds(60)) >= 0
                && timeToLive.compareTo(Duration.ofDays(1)) <= 0, "time-to-live-seconds");
        require(pressure >= 1 && pressure <= MemorySummaries.MAX_RANGE, "summary-pressure");
        require(dailyAttempts >= 1 && dailyAttempts <= 1000, "daily-attempts");
        require(maxPending >= 1 && maxPending <= 1024, "max-pending");
        require(checkpointRetention >= 2 && checkpointRetention <= 64, "checkpoint-retention");
    }

    /**
     * Defaults: summaries offered to every campaign; {@code light} slot; 60-second budget; 120-second lease; three
     * attempts; one-hour claim window; a summary when 16 events are told by none; 40 attempts a day per campaign; 256
     * unfinished jobs installation-wide; eight checkpoints per campaign.
     *
     * @return the default settings
     */
    public static MemorySettings defaults() {
        return new MemorySettings(true, InferenceSlot.LIGHT, Duration.ofSeconds(60), Duration.ofSeconds(120), 3,
                Duration.ofHours(1), PRESSURE, 40, 256, 8);
    }

    /** @return these settings with summaries offered or not */
    public MemorySettings withSummaries(boolean value) {
        return new MemorySettings(value, slot, budget, lease, maxAttempts, timeToLive, pressure, dailyAttempts, maxPending,
                checkpointRetention);
    }

    /** @return these settings with another installation-wide job bound */
    public MemorySettings withMaxPending(int value) {
        return new MemorySettings(summariesEnabled, slot, budget, lease, maxAttempts, timeToLive, pressure, dailyAttempts, value,
                checkpointRetention);
    }

    /** @return these settings with another attempt bound */
    public MemorySettings withAttempts(int value) {
        return new MemorySettings(summariesEnabled, slot, budget, lease, value, timeToLive, pressure, dailyAttempts, maxPending,
                checkpointRetention);
    }

    /** @return these settings with another number of untold events that need a summary */
    public MemorySettings withPressure(int value) {
        return new MemorySettings(summariesEnabled, slot, budget, lease, maxAttempts, timeToLive, value, dailyAttempts, maxPending,
                checkpointRetention);
    }

    /** @return these settings with another daily ceiling per campaign */
    public MemorySettings withDailyAttempts(int value) {
        return new MemorySettings(summariesEnabled, slot, budget, lease, maxAttempts, timeToLive, pressure, value, maxPending,
                checkpointRetention);
    }

    /**
     * Read and validate {@code engine.memory.*} over {@link #defaults()}.
     *
     * @param environment Spring environment
     * @return validated settings
     * @throws IllegalArgumentException for a malformed or out-of-range value
     */
    public static MemorySettings from(Environment environment) {
        MemorySettings base = defaults();
        try {
            return new MemorySettings(
                    environment.getProperty(PREFIX + "summaries.enabled", Boolean.class, base.summariesEnabled()),
                    InferenceSlot.valueOf(environment.getProperty(PREFIX + "slot", base.slot().name()).toUpperCase()),
                    Duration.ofSeconds(environment.getProperty(PREFIX + "budget-seconds", Long.class,
                            base.budget().toSeconds())),
                    Duration.ofSeconds(environment.getProperty(PREFIX + "lease-seconds", Long.class,
                            base.lease().toSeconds())),
                    environment.getProperty(PREFIX + "max-attempts", Integer.class, base.maxAttempts()),
                    Duration.ofSeconds(environment.getProperty(PREFIX + "time-to-live-seconds", Long.class,
                            base.timeToLive().toSeconds())),
                    environment.getProperty(PREFIX + "summary-pressure", Integer.class, base.pressure()),
                    environment.getProperty(PREFIX + "daily-attempts", Integer.class, base.dailyAttempts()),
                    environment.getProperty(PREFIX + "max-pending", Integer.class, base.maxPending()),
                    environment.getProperty(PREFIX + "checkpoint-retention", Integer.class, base.checkpointRetention()));
        } catch (RuntimeException malformed) {
            // Conversion failures can quote the value; report only that the memory settings are invalid.
            if (malformed.getMessage() != null && malformed.getMessage().startsWith(PREFIX)) {
                throw malformed;
            }
            throw new IllegalArgumentException(PREFIX + "* contains a malformed value");
        }
    }

    /** Fail with the property name only. */
    private static void require(boolean valid, String name) {
        if (!valid) {
            throw new IllegalArgumentException(PREFIX + name + " is out of range");
        }
    }
}
