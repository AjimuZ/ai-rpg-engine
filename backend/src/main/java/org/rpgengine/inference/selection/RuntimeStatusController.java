package org.rpgengine.inference.selection;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import org.rpgengine.identity.LocalHttpAdmission;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.RuntimeDetails;
import org.rpgengine.inference.RuntimeStatus;
import org.rpgengine.inference.SelectedRuntime;
import org.rpgengine.inference.UnavailableTaskPort;
import org.rpgengine.inference.scheduling.InferenceScheduler;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Owner HTTP adapter of the narration runtime's state (P20.3-C, ADR 0020 decision 4): {@code GET
 * /api/v1/runtime/status}. It only reads, answers from what the adapter already knows and sends nothing to the runtime.
 * The runtime is changed through the launcher, never here.
 *
 * <p>The state is that of the selected runtime alone, also while other backends serve some slots. The body holds fixed
 * words, counts and times: no account, credential, endpoint, path, model or text of the runtime. Admission is enforced
 * by {@link LocalHttpAdmission}; a request without the owner attribute is refused here as well.
 */
@RestController
public class RuntimeStatusController {
    private static final int MICRO_DIGITS = 6;

    private final SelectedRuntime runtime;
    private final NarrationTaskPort port;
    private final InferenceScheduler scheduler;
    private final RuntimeSelectionStore store;

    /**
     * @param runtime the selected runtime
     * @param port the installation's task port
     * @param scheduler holder of the account backoff
     * @param store record of the runtime's changes
     */
    public RuntimeStatusController(SelectedRuntime runtime, NarrationTaskPort port, InferenceScheduler scheduler,
            RuntimeSelectionStore store) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.port = Objects.requireNonNull(port, "port");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.store = Objects.requireNonNull(store, "store");
    }

    /**
     * @param request admitted HTTP request
     * @return 200 with the runtime, its version and billing, its readiness, the backoff of background work and the last
     *         recorded change; {@code runtime} is {@code none} when the engine runs without one. 503
     *         {@code RUNTIME_STATUS_UNAVAILABLE} when the record cannot be read
     */
    @GetMapping("/api/v1/runtime/status")
    public ResponseEntity<?> status(HttpServletRequest request) {
        if (!(request.getAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE) instanceof UUID)) {
            return error(403, "LOCAL_ADMISSION_DENIED");
        }
        Optional<RuntimeSelectionStore.Change> change;
        try {
            change = store.lastChange();
        } catch (DataAccessException | TransactionException failure) {
            return error(503, "RUNTIME_STATUS_UNAVAILABLE");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        port.statusOf(runtime.name()).ifPresentOrElse(state -> describe(body, state), () -> describeNone(body));
        body.put("suspension", suspension());
        body.put("lastChange", change.map(RuntimeStatusController::render).orElse(null));
        return ResponseEntity.ok(body);
    }

    private void describe(Map<String, Object> body, RuntimeStatus state) {
        Optional<RuntimeDetails> details = port.detailsOf(runtime.name());
        body.put("runtime", runtime.name());
        body.put("version", details.map(RuntimeDetails::version).orElse(null));
        body.put("billing", runtime.billing().wire());
        body.put("experimental", runtime.experimental());
        body.put("state", state.state().name().toLowerCase(Locale.ROOT));
        body.put("reason", state.reasonCode());
        body.put("signIn", details.map(RuntimeDetails::signIn).orElse(null));
        body.put("loginExpiresAt", time(details.map(RuntimeDetails::loginExpiresAt).orElse(null)));
        body.put("unavailableUntil", time(details.map(RuntimeDetails::unavailableUntil).orElse(null)));
        // Text, because a client's binary number could not hold every amount exactly.
        body.put("estimatedCostUsd", details.map(RuntimeDetails::estimatedCostMicroUsd)
                .map(micros -> BigDecimal.valueOf(micros, MICRO_DIGITS).toPlainString()).orElse(null));
        body.put("queued", state.queued());
        body.put("active", state.active());
    }

    /** The same members for an engine without a narration runtime, which may still use other backends. */
    private static void describeNone(Map<String, Object> body) {
        body.put("runtime", "none");
        body.put("version", null);
        body.put("billing", null);
        body.put("experimental", false);
        body.put("state", "disabled");
        body.put("reason", UnavailableTaskPort.REASON);
        body.put("signIn", null);
        body.put("loginExpiresAt", null);
        body.put("unavailableUntil", null);
        body.put("estimatedCostUsd", null);
        body.put("queued", 0);
        body.put("active", 0);
    }

    private Map<String, Object> suspension() {
        InferenceScheduler.Status now = scheduler.status();
        if (now.suspension() == null) {
            return null;
        }
        Map<String, Object> suspension = new LinkedHashMap<>();
        suspension.put("code", now.suspension());
        suspension.put("until", time(now.suspendedUntil()));
        return suspension;
    }

    private static Map<String, Object> render(RuntimeSelectionStore.Change change) {
        Map<String, Object> rendered = new LinkedHashMap<>();
        rendered.put("from", change.fromRuntime() == null ? null : named(change.fromRuntime(), change.fromVersion()));
        rendered.put("to", named(change.toRuntime(), change.toVersion()));
        rendered.put("billing", change.billing());
        rendered.put("at", time(change.at()));
        return rendered;
    }

    private static Map<String, String> named(String runtime, String version) {
        return Map.of("runtime", runtime, "version", version);
    }

    private static String time(Instant instant) {
        return instant == null ? null : instant.toString();
    }

    private static ResponseEntity<?> error(int status, String code) {
        return ResponseEntity.status(status).body(Map.of("code", code));
    }
}
