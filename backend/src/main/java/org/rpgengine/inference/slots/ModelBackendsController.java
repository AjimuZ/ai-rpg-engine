package org.rpgengine.inference.slots;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import jakarta.servlet.http.HttpServletRequest;
import org.rpgengine.identity.LocalHttpAdmission;
import org.rpgengine.inference.HostedDestinations;
import org.rpgengine.inference.ImageGenerationPort;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.RuntimeStatus;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Owner HTTP adapter for the state of every backend a slot may name (P21.3-E.5, docs/34 section 12): {@code GET
 * /api/v1/models/backends}. Reading it costs nothing: it asks the adapters what they already know and the gateway for
 * its own status, and it contacts no provider.
 *
 * <p>The body names backends, fixed codes and call counts. It never contains a key, an address or a model. Admission is
 * enforced by {@link LocalHttpAdmission}; a request without the owner attribute is refused here as well.
 */
@RestController
public class ModelBackendsController {
    private final ObjectProvider<NarrationTaskPort> tasks;
    private final ObjectProvider<ImageGenerationPort> images;
    private final ObjectProvider<HostedDestinations> gateway;

    /**
     * @param tasks provider of the installation's task port
     * @param images provider of the installed image backends, possibly none
     * @param gateway provider of the gateway's status; none when this start has no gateway
     */
    public ModelBackendsController(ObjectProvider<NarrationTaskPort> tasks, ObjectProvider<ImageGenerationPort> images,
            ObjectProvider<HostedDestinations> gateway) {
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.images = Objects.requireNonNull(images, "images");
        this.gateway = Objects.requireNonNull(gateway, "gateway");
    }

    /** What is known of one backend; {@code code} explains {@code unavailable} and {@code starting}. */
    private record State(String name, String code) {
        private static final State NOT_INSTALLED = new State("not-installed", null);
        /** An image backend is present and nothing known stands in its way; only a check of the slot says more. */
        private static final State INSTALLED = new State("installed", null);
    }

    /**
     * @param request admitted HTTP request
     * @return 200 {@code {"gateway": "...", "backends": [...]}} with every backend, text before images: its state, and the
     *         key state and used calls of its gateway destination, both null for a backend without one
     */
    @GetMapping("/api/v1/models/backends")
    public ResponseEntity<?> backends(HttpServletRequest request) {
        if (!(request.getAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE) instanceof UUID)) {
            return ResponseEntity.status(403).body(Map.of("code", "LOCAL_ADMISSION_DENIED"));
        }
        HostedDestinations status = gateway.getIfAvailable();
        // Read once, so that every backend of the answer is judged on the same status.
        Optional<List<HostedDestinations.Destination>> configured = status == null ? Optional.empty() : status.read();
        NarrationTaskPort port = tasks.getObject();
        Set<String> installedImages = images.stream().map(ImageGenerationPort::backend).collect(Collectors.toSet());

        List<Object> backends = new ArrayList<>();
        for (String backend : SlotBackends.TEXT_IN_ORDER) {
            backends.add(render(backend, port.statusOf(backend).map(ModelBackendsController::state)
                    .orElse(State.NOT_INSTALLED), configured));
        }
        for (String backend : SlotBackends.IMAGE_IN_ORDER) {
            backends.add(render(backend, installedImages.contains(backend) ? imageState(backend, configured)
                    : State.NOT_INSTALLED, configured));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("gateway", status == null ? "not-configured" : configured.isEmpty() ? "unreachable" : "ready");
        body.put("backends", backends);
        return ResponseEntity.ok(body);
    }

    private static State state(RuntimeStatus status) {
        return switch (status.state()) {
            case READY -> new State("ready", null);
            case STARTING -> new State("starting", status.reasonCode());
            case UNAVAILABLE, STOPPING, STOPPED -> new State("unavailable", status.reasonCode());
            case DISABLED -> State.NOT_INSTALLED;
        };
    }

    /** The packaged worker needs no gateway, so nothing is known of it here. */
    private static State imageState(String backend, Optional<List<HostedDestinations.Destination>> configured) {
        if (!SlotBackends.HOSTED.contains(backend)) {
            return State.INSTALLED;
        }
        return HostedDestinations.problem(configured, backend).map(problem -> new State("unavailable", problem))
                .orElse(State.INSTALLED);
    }

    private static Map<String, Object> render(String backend, State state,
            Optional<List<HostedDestinations.Destination>> configured) {
        Optional<HostedDestinations.Destination> own = configured.orElse(List.of()).stream()
                .filter(destination -> destination.id().equals(backend) && backend.equals(destination.protocol())).findFirst();
        Map<String, Object> rendered = new LinkedHashMap<>();
        rendered.put("backend", backend);
        rendered.put("state", state.name());
        rendered.put("code", state.code());
        rendered.put("key", own.map(destination -> destination.key().name().toLowerCase(Locale.ROOT)).orElse(null));
        rendered.put("budget", own.filter(destination -> destination.daily() != null)
                .map(destination -> Map.of("daily", usage(destination.daily()), "monthly", usage(destination.monthly())))
                .orElse(null));
        return rendered;
    }

    private static Map<String, Object> usage(HostedDestinations.Usage usage) {
        Map<String, Object> rendered = new LinkedHashMap<>();
        rendered.put("cap", usage.cap());
        rendered.put("used", usage.used());
        return rendered;
    }
}
