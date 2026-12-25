package org.rpgengine.inference.selection;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.RuntimeDetails;
import org.rpgengine.inference.SelectedRuntime;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Compares the selected narration runtime with the recorded one at startup and records a difference (P20.3-B,
 * ADR 0020 decision 4).
 *
 * <p><b>Ordering.</b> Lifecycle beans start after every {@code SmartInitializingSingleton} callback, so
 * {@link InferenceScheduler#recover()} has already settled the tasks of the earlier process and retired its AI
 * sessions: a new runtime never continues a session of the previous one. The phase, {@value #PHASE}, is below the
 * web server's, so a change is recorded before the first request.
 *
 * <p><b>Failure.</b> A storage failure stops the start, because running with an unrecorded runtime would leave a gap in
 * the audit trail. Without a configured runtime nothing is read or written, and the record of the earlier runtime stays.
 */
@Component
public class RuntimeSelectionRecorder implements SmartLifecycle {
    /** Lifecycle phase: after initialization callbacks, before memory reconciliation, the web server and the workers. */
    public static final int PHASE = Integer.MAX_VALUE - 4100;
    private static final System.Logger LOG = System.getLogger(RuntimeSelectionRecorder.class.getName());

    private final SelectedRuntime runtime;
    private final NarrationTaskPort port;
    private final InferenceScheduler scheduler;
    private final RuntimeSelectionStore store;
    private final Clock clock;
    private volatile boolean running;

    /**
     * @param runtime the selected runtime
     * @param port the installation's task port, read for the runtime's version only
     * @param scheduler holder of the account backoff
     * @param store the record
     */
    @Autowired
    public RuntimeSelectionRecorder(SelectedRuntime runtime, NarrationTaskPort port, InferenceScheduler scheduler,
            RuntimeSelectionStore store) {
        this(runtime, port, scheduler, store, Clock.systemUTC());
    }

    RuntimeSelectionRecorder(SelectedRuntime runtime, NarrationTaskPort port, InferenceScheduler scheduler,
            RuntimeSelectionStore store, Clock clock) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.port = Objects.requireNonNull(port, "port");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.store = Objects.requireNonNull(store, "store");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Record the runtime once per start; a later restart of the context compares again. */
    @Override
    public synchronized void start() {
        if (running) {
            return;
        }
        if (runtime.configured()) {
            compare();
        }
        running = true;
    }

    private void compare() {
        String name = runtime.name();
        String billing = runtime.billing().wire();
        String version = port.detailsOf(name).map(RuntimeDetails::version)
                .orElseThrow(() -> new IllegalStateException("the selected narration runtime reports no version"));
        Optional<RuntimeSelectionStore.Selection> recorded = store.current();
        if (recorded.filter(earlier -> earlier.runtime().equals(name) && earlier.version().equals(version)
                && earlier.billing().equals(billing)).isPresent()) {
            return;
        }
        // Before the first record only the default runtime can have run, and only with the owner's plan.
        boolean otherAccount = !recorded.map(RuntimeSelectionStore.Selection::runtime).orElse(SelectedRuntime.CODEX).equals(name)
                || !recorded.map(RuntimeSelectionStore.Selection::billing)
                        .orElse(SelectedRuntime.Billing.SUBSCRIPTION.wire()).equals(billing);
        if (otherAccount) {
            // First, so that a failure of either write stops the start and the next start repeats both.
            scheduler.clearSuspension();
        }
        Instant now = clock.instant();
        RuntimeSelectionStore.Change change = recorded.isEmpty() && !otherAccount ? null
                : new RuntimeSelectionStore.Change(recorded.map(RuntimeSelectionStore.Selection::runtime).orElse(null),
                        recorded.map(RuntimeSelectionStore.Selection::version).orElse(null), name, version, billing, now);
        store.save(new RuntimeSelectionStore.Selection(name, version, billing, now), change);
        if (change != null) {
            LOG.log(System.Logger.Level.INFO, "narration runtime changed from "
                    + (change.fromRuntime() == null ? "none recorded" : change.fromRuntime() + " " + change.fromVersion())
                    + " to " + name + " " + version + " (" + billing + ")");
        }
    }

    /** Nothing keeps running after start; stopping only clears the flag. */
    @Override
    public synchronized void stop() {
        running = false;
    }

    /** @return true after {@link #start} until {@link #stop} */
    @Override
    public boolean isRunning() {
        return running;
    }

    /** @return {@value #PHASE} */
    @Override
    public int getPhase() {
        return PHASE;
    }
}
