package org.rpgengine.combatai;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Single background thread of optional combat replies (P12.4-C.1). It runs only when {@code engine.combat.ai.replies.enabled=true}
 * and {@code engine.combat.ai.replies.worker.enabled} (default true) allow it, so the default installation starts no thread. A
 * queued reply wakes it at once, so the reply is usually asked for before the narration of the same step; the poll delay only
 * bounds how long a reply left by a restart waits. A failing pass is reported by exception class only and the next pass goes on;
 * the stored row, not this thread, decides what is owed. Suites drive {@link CombatReplyService#runNext} directly.
 */
@Component
public class CombatReplyWorker implements SmartLifecycle {
    private static final System.Logger LOG = System.getLogger(CombatReplyWorker.class.getName());

    private final CombatReplyService replies;
    private final boolean enabled;
    private final Duration poll;
    private ExecutorService executor;

    /**
     * @param replies reply service; its settings decide whether replies are enabled
     * @param workerEnabled whether this thread may run when replies are enabled
     * @param pollMillis longest wait between passes, 50..60000 milliseconds
     */
    public CombatReplyWorker(CombatReplyService replies,
            @Value("${engine.combat.ai.replies.worker.enabled:true}") boolean workerEnabled,
            @Value("${engine.combat.ai.replies.worker.poll-ms:1000}") long pollMillis) {
        this.replies = Objects.requireNonNull(replies, "replies");
        if (pollMillis < 50 || pollMillis > 60_000) {
            throw new IllegalArgumentException("engine.combat.ai.replies.worker.poll-ms must be 50..60000");
        }
        enabled = workerEnabled && replies.settings().replies();
        poll = Duration.ofMillis(pollMillis);
    }

    /** Start the daemon thread when enabled; repeated calls keep one thread. */
    @Override
    public synchronized void start() {
        if (!enabled || executor != null) {
            return;
        }
        executor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "combat-reply-worker");
            thread.setDaemon(true);
            return thread;
        });
        executor.execute(this::work);
    }

    /** Interrupt the thread and wait up to five seconds; the reply it was asking for ends without a line. */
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

    /** @return true while the background thread runs */
    @Override
    public synchronized boolean isRunning() {
        return executor != null;
    }

    /** Serve queued replies until the thread is interrupted. */
    private void work() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                replies.awaitQueued(poll);
                while (!Thread.currentThread().isInterrupted() && replies.runNext()) {
                    // The service ends every row it claims, so this loop ends with the queue.
                }
            } catch (InterruptedException stopping) {
                return;
            } catch (RuntimeException failure) {
                LOG.log(System.Logger.Level.WARNING, "combat reply worker pass failed: " + failure.getClass().getName());
            }
        }
    }
}
