package org.rpgengine.encounters;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Single background thread of optional encounter preparation (P13.2-C.4). It runs only when
 * {@code engine.encounters.enabled=true} and {@code engine.encounters.worker.enabled} (default true) allow it, so the default
 * installation starts no thread. Each pass runs at most one job that a player asked for, and may hold the thread for the
 * contract budget plus margin. A failing pass is reported by exception class only and the next pass goes on; the stored job,
 * not this thread, decides what is owed. Suites drive {@link EncounterPlanning} and {@link #pass} directly.
 */
@Component
public class EncounterPlanWorker implements SmartLifecycle {
    private static final System.Logger LOG = System.getLogger(EncounterPlanWorker.class.getName());

    private final EncounterPlanning planning;
    private final boolean enabled;
    private final long pollMillis;
    private final UUID holder = UUID.randomUUID();
    private ScheduledExecutorService executor;

    /**
     * @param planning preparation service; its settings decide whether preparation is enabled
     * @param workerEnabled whether this thread may run when preparation is enabled
     * @param pollMillis delay between passes, 100..60000 milliseconds
     */
    public EncounterPlanWorker(EncounterPlanning planning,
            @Value("${engine.encounters.worker.enabled:true}") boolean workerEnabled,
            @Value("${engine.encounters.worker.poll-ms:1000}") long pollMillis) {
        this.planning = Objects.requireNonNull(planning, "planning");
        if (pollMillis < 100 || pollMillis > 60_000) {
            throw new IllegalArgumentException("engine.encounters.worker.poll-ms must be 100..60000");
        }
        this.enabled = workerEnabled && planning.settings().enabled();
        this.pollMillis = pollMillis;
    }

    /** Start the daemon thread when enabled; repeated calls keep one thread. */
    @Override
    public synchronized void start() {
        if (!enabled || executor != null) {
            return;
        }
        executor = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "encounter-plan-worker");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(this::pass, pollMillis, pollMillis, TimeUnit.MILLISECONDS);
    }

    /** Stop scheduling and wait up to five seconds; an unfinished lease expires and the player may ask again. */
    @Override
    public synchronized void stop() {
        if (executor == null) {
            return;
        }
        executor.shutdownNow();
        try {
            executor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        executor = null;
    }

    /** @return true while the background thread is scheduled */
    @Override
    public synchronized boolean isRunning() {
        return executor != null;
    }

    /** One bounded pass, also callable directly by embedders and suites; failures never escape. */
    public void pass() {
        try {
            planning.processNext(holder);
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "encounter plan worker pass failed: " + failure.getClass().getName());
        }
    }
}
