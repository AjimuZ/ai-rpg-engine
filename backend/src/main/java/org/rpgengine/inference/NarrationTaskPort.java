package org.rpgengine.inference;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Runtime-neutral boundary for every inference task of the engine (ADR 0020 decision 5).
 * Exactly one implementation is the installation's port: the selected runtime's adapter,
 * {@link UnavailableTaskPort} when none is configured, or {@link SlotRoutingTaskPort} in front of the
 * adapters when the local backend is configured too. Domain and application services depend
 * on this interface and the neutral records of this package only.
 *
 * <p>Contract for implementations:
 * <ul>
 *   <li>{@link #submit} never blocks on inference and never throws for runtime conditions:
 *       admission refusals, unavailability and failures arrive as a {@link TaskResult}. It
 *       throws only for programming errors (null request).</li>
 *   <li>Queues are bounded; when full, a submission ends {@link TaskResult.Status#REJECTED}
 *       with {@code queue-full} instead of waiting.</li>
 *   <li>Settings are explicit on every task: the effective model and effort come from
 *       {@link SlotAssignments} for each task and are never inherited from an earlier one.</li>
 *   <li>An uncertain outcome is reported as UNRESOLVED and reconciled by the adapter before
 *       further work, never retried silently; there is no automatic failover to another
 *       runtime or model (ADR 0020 decision 3). Until the reconciliation succeeds,
 *       {@link RuntimeStatus#active()} counts the unconfirmed work, so the scheduler keeps the
 *       turn permit (P08.6).</li>
 *   <li>Implementations hold no canonical authority and never touch the database.</li>
 *   <li>Engine work reaches the port only through the fair scheduler
 *       ({@code org.rpgengine.inference.scheduling.InferenceScheduler}, P08.6), which forwards at
 *       most its qualified number of tasks at a time (one, P01.7) and keeps the durable ledger;
 *       the port's own queue is therefore a hand-off, not the engine's admission policy.</li>
 * </ul>
 */
public interface NarrationTaskPort {
    /**
     * Admit one task.
     *
     * @param request validated request
     * @return handle whose result stage completes exactly once
     */
    TaskHandle submit(TaskRequest request);

    /**
     * Forget the runtime conversation bound to a logical session, so the next task of that
     * session starts a fresh one (renewal and retirement, ADR 0005). Idempotent; a task already
     * running keeps its conversation until it ends. Engine code reaches this only through
     * {@code org.rpgengine.inference.session.ScopedSessions}, which retires sessions it renews,
     * supersedes or evicts.
     *
     * @param sessionId logical session to retire
     */
    void retireSession(UUID sessionId);

    /** @return current non-sensitive readiness */
    RuntimeStatus status();

    /**
     * Readiness of one backend, for probes of a slot assigned to it.
     *
     * @param backend protocol adapter name
     * @return its status when this port runs that backend, otherwise empty
     */
    default Optional<RuntimeStatus> statusOf(String backend) {
        RuntimeStatus status = status();
        return status.runtime().equals(backend) ? Optional.of(status) : Optional.empty();
    }

    /**
     * What one backend's adapter knows about its runtime beyond the readiness, for the owner's status view.
     * It answers from what the adapter already holds, so it never blocks and sends nothing.
     *
     * @param backend protocol adapter name
     * @return the details when this port runs that backend and its adapter gives any, otherwise empty
     */
    default Optional<RuntimeDetails> detailsOf(String backend) {
        Objects.requireNonNull(backend, "backend");
        return Optional.empty();
    }

    /**
     * Whether a backend's own model list names a model, for probes of a slot assigned to it.
     *
     * @param backend protocol adapter name
     * @param model model ID exactly as the owner assigned it
     * @return {@code true} or {@code false} when this port runs that backend, it is ready and it
     *         enumerates its models; empty when the answer is unknown (no such backend, not ready,
     *         or a backend with no enumerable list, such as the Codex runtime)
     */
    default Optional<Boolean> listsModel(String backend, String model) {
        Objects.requireNonNull(backend, "backend");
        Objects.requireNonNull(model, "model");
        return Optional.empty();
    }

    /**
     * The models a backend offers now, for showing the owner a choice. Answers from what the backend
     * said when it was last read, so it never blocks and sends nothing.
     *
     * @param backend protocol adapter name
     * @return the offers in the backend's order, possibly none, when this port runs that backend and it
     *         is ready; empty when the answer is unknown (no such backend, not ready, or one that
     *         enumerates nothing)
     */
    default Optional<List<ModelOffer>> availableModels(String backend) {
        Objects.requireNonNull(backend, "backend");
        return Optional.empty();
    }

    /**
     * Tell a backend that the owner's model files changed, so that {@link #listsModel} and {@link #availableModels} name a
     * new model soon afterwards. It returns at once and promises nothing: a backend without a directory of models, or one
     * that cannot answer now, ignores it.
     *
     * @param backend protocol adapter name
     */
    default void refreshModels(String backend) {
        Objects.requireNonNull(backend, "backend");
    }

    /**
     * Ask a backend now whether it can serve a model, for a check the owner requested. Unlike the methods above it
     * may block, within the time limits of the adapter, so it is never called on a dispatcher's path.
     *
     * @param backend protocol adapter name
     * @param settings model and effort of the assignment under test
     * @param live {@code false} asks only what costs nothing, such as the backend's list of models; {@code true}
     *        sends one short task without any game content, which can be billed and is therefore sent only on the
     *        owner's explicit request
     * @return the verdict when this port runs that backend and the backend has a check of its own; otherwise empty,
     *         and nothing was sent
     */
    default Optional<BackendCheck> check(String backend, EffectiveSettings settings, boolean live) {
        Objects.requireNonNull(backend, "backend");
        Objects.requireNonNull(settings, "settings");
        return Optional.empty();
    }

    /**
     * Attach the scheduler's write-ahead journal (P08.6). A port that can leave work running in
     * an external runtime records an opaque reference through it before starting each task and
     * starts nothing when the record fails; the latest attached journal wins. Ports without
     * external work (the unavailable port, deterministic doubles) ignore it.
     *
     * @param journal journal to call before every runtime start
     */
    default void attachJournal(DispatchJournal journal) {
        Objects.requireNonNull(journal, "journal");
    }

    /**
     * Treat each reference recorded by an earlier backend process as possibly still running
     * (P08.6 restart reconciliation). Never blocks: before the port starts any further work it
     * must confirm, for every reference, that nothing runs under it any more (interrupting and
     * awaiting the terminal status of anything that does). Until then {@link #status()} reports
     * a non-zero {@code active} count, so the scheduler keeps the turn permit. Unknown references
     * are confirmed idle. Ports without external work ignore the call.
     *
     * @param references opaque references previously given to {@link DispatchJournal#recordStart}
     */
    default void reconcile(Collection<String> references) {
        Objects.requireNonNull(references, "references");
    }
}
