package org.rpgengine.inference.slots;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.servlet.http.HttpServletRequest;
import org.rpgengine.content.PackException;
import org.rpgengine.content.PackTextParser;
import org.rpgengine.identity.LocalHttpAdmission;
import org.rpgengine.inference.ModelDownloads;
import org.rpgengine.inference.NarrationTaskPort;
import org.rpgengine.inference.catalog.AdviceReport;
import org.rpgengine.inference.catalog.CatalogEntry;
import org.rpgengine.inference.catalog.ModelCatalog;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Owner HTTP adapter for downloads of catalog models (P21.3-F.10, ADR 0063, docs/34 section 5): {@code GET} and {@code POST
 * /api/v1/models/downloads} and {@code POST /api/v1/models/downloads/cancel}. The engine downloads nothing itself: it shows
 * the bundled catalog and passes a confirmed request to {@link ModelDownloads}.
 *
 * <p>A request names a catalog ID and repeats the license ID that was shown, and nothing else can be passed. Responses hold
 * catalog facts, states, byte counts and fixed codes, never a path. Admission (owner, same origin, CSRF token, JSON content
 * type) is enforced by {@link LocalHttpAdmission}; a request without the owner attribute is refused here as well.
 */
@RestController
public class ModelDownloadController {
    private static final int MAX_BYTES = 1024;
    private static final String LOCAL_TEXT = "local";

    /** The body is not the documented object. */
    private static final class Malformed extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Malformed() {
            super("malformed", null, false, false);
        }
    }

    private final ModelCatalog catalog = ModelCatalog.bundled();
    private final PackTextParser parser = new PackTextParser();
    private final ObjectProvider<ModelDownloads> downloads;
    private final ObjectProvider<NarrationTaskPort> tasks;
    /** The last completed download that the local text server was told about. */
    private final AtomicReference<String> announced = new AtomicReference<>();

    /**
     * @param downloads provider of the download service; none when this start has no local backend
     * @param tasks provider of the installation's task port
     */
    public ModelDownloadController(ObjectProvider<ModelDownloads> downloads, ObjectProvider<NarrationTaskPort> tasks) {
        this.downloads = Objects.requireNonNull(downloads, "downloads");
        this.tasks = Objects.requireNonNull(tasks, "tasks");
    }

    /**
     * @param request admitted HTTP request
     * @return 200 {@code {"service": "...", "freeBytes": ..., "models": [...], "job": ...}} with every catalog model in
     *         catalog order. {@code service} is {@code not-configured}, {@code unreachable} or {@code ready}; unless it is
     *         {@code ready}, the free space, the job and every model's state are null
     */
    @GetMapping("/api/v1/models/downloads")
    public ResponseEntity<?> downloads(HttpServletRequest request) {
        if (!admitted(request)) {
            return error(403, "LOCAL_ADMISSION_DENIED");
        }
        ModelDownloads service = downloads.getIfAvailable();
        Optional<ModelDownloads.Status> status = service == null ? Optional.empty() : service.read();
        ModelDownloads.Job job = status.map(ModelDownloads.Status::job).orElse(null);
        announce(job);
        List<Object> models = new ArrayList<>();
        for (CatalogEntry entry : catalog.entries()) {
            models.add(render(entry, status.map(ModelDownloads.Status::models).map(states -> states.get(entry.id()))
                    .orElse(null)));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("service", service == null ? "not-configured" : status.isEmpty() ? "unreachable" : "ready");
        body.put("freeBytes", status.map(ModelDownloads.Status::freeBytes).orElse(null));
        body.put("models", models);
        body.put("job", job == null ? null : render(job));
        return ResponseEntity.ok(body);
    }

    /**
     * @param request admitted HTTP request whose body is {@code {"model": "...", "license": "..."}}, where {@code license} is
     *        the license ID that was shown for the model
     * @return 202 {@code {"job": {...}}} with the running download; 400 {@code MODEL_DOWNLOAD_INVALID}; 404 {@code
     *         MODEL_DOWNLOAD_UNKNOWN_MODEL}; 409 {@code MODEL_DOWNLOAD_LICENSE_CHANGED}, {@code MODEL_DOWNLOAD_BUSY},
     *         {@code MODEL_DOWNLOAD_INSTALLED} or {@code MODEL_DOWNLOAD_FILE_CONFLICT}; 503 {@code
     *         MODEL_DOWNLOAD_UNAVAILABLE}, after which a read shows whether the request was accepted
     */
    @PostMapping("/api/v1/models/downloads")
    public ResponseEntity<?> start(HttpServletRequest request) {
        if (!admitted(request)) {
            return error(403, "LOCAL_ADMISSION_DENIED");
        }
        try {
            Map<?, ?> root = object(request);
            if (root.size() != 2 || !(root.get("model") instanceof String model)
                    || !(root.get("license") instanceof String license)) {
                return error(400, "MODEL_DOWNLOAD_INVALID");
            }
            Optional<CatalogEntry> entry = catalog.entry(model);
            if (entry.isEmpty()) {
                return error(404, "MODEL_DOWNLOAD_UNKNOWN_MODEL");
            }
            if (!entry.get().license().id().equals(license)) {
                return error(409, "MODEL_DOWNLOAD_LICENSE_CHANGED");
            }
            ModelDownloads service = downloads.getIfAvailable();
            return service == null ? error(503, "MODEL_DOWNLOAD_UNAVAILABLE") : answer(service.start(model, license));
        } catch (Malformed | IOException failure) {
            return error(400, "MODEL_DOWNLOAD_INVALID");
        }
    }

    /**
     * @param request admitted HTTP request whose body is {@code {}}
     * @return 202 {@code {"job": {...}}} with the download that was asked to stop; 400 {@code MODEL_DOWNLOAD_INVALID}; 409
     *         {@code MODEL_DOWNLOAD_NOT_RUNNING}; 503 {@code MODEL_DOWNLOAD_UNAVAILABLE}
     */
    @PostMapping("/api/v1/models/downloads/cancel")
    public ResponseEntity<?> cancel(HttpServletRequest request) {
        if (!admitted(request)) {
            return error(403, "LOCAL_ADMISSION_DENIED");
        }
        try {
            if (!object(request).isEmpty()) {
                return error(400, "MODEL_DOWNLOAD_INVALID");
            }
            ModelDownloads service = downloads.getIfAvailable();
            return service == null ? error(503, "MODEL_DOWNLOAD_UNAVAILABLE") : answer(service.cancel());
        } catch (Malformed | IOException failure) {
            return error(400, "MODEL_DOWNLOAD_INVALID");
        }
    }

    /** The local text server reads its directory only when it is told to; the image worker reads it at every question. */
    private void announce(ModelDownloads.Job job) {
        if (job == null || job.state() != ModelDownloads.JobState.COMPLETED
                || job.id().equals(announced.getAndSet(job.id()))) {
            return;
        }
        if (catalog.entry(job.model()).filter(entry -> entry.kind() == CatalogEntry.Kind.TEXT).isPresent()) {
            tasks.getObject().refreshModels(LOCAL_TEXT);
        }
    }

    private static ResponseEntity<?> answer(ModelDownloads.Outcome outcome) {
        if (outcome.refusal() == null) {
            return ResponseEntity.status(202).body(Map.of("job", render(outcome.job())));
        }
        return switch (outcome.refusal()) {
            case UNKNOWN_MODEL -> error(404, "MODEL_DOWNLOAD_UNKNOWN_MODEL");
            case LICENSE_CHANGED -> error(409, "MODEL_DOWNLOAD_LICENSE_CHANGED");
            case BUSY -> error(409, "MODEL_DOWNLOAD_BUSY");
            case INSTALLED -> error(409, "MODEL_DOWNLOAD_INSTALLED");
            case FILE_CONFLICT -> error(409, "MODEL_DOWNLOAD_FILE_CONFLICT");
            case NOT_RUNNING -> error(409, "MODEL_DOWNLOAD_NOT_RUNNING");
            case UNAVAILABLE -> error(503, "MODEL_DOWNLOAD_UNAVAILABLE");
        };
    }

    private static Map<String, Object> render(CatalogEntry entry, ModelDownloads.ModelState state) {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("id", entry.id());
        model.put("kind", AdviceReport.wire(entry.kind()));
        model.put("name", entry.displayName());
        model.put("state", state == null ? null : AdviceReport.wire(state));
        model.put("bytes", entry.files().stream().mapToLong(CatalogEntry.ModelFile::bytes).sum());
        model.put("license", Map.of("id", entry.license().id(), "class", AdviceReport.wire(entry.license().licenseClass()),
                "url", entry.license().url().toString()));
        model.put("source", entry.source().page().toString());
        model.put("attribution", entry.attribution());
        model.put("notes", entry.contentNotes());
        return model;
    }

    private static Map<String, Object> render(ModelDownloads.Job job) {
        Map<String, Object> rendered = new LinkedHashMap<>();
        rendered.put("id", job.id());
        rendered.put("model", job.model());
        rendered.put("state", AdviceReport.wire(job.state()));
        rendered.put("receivedBytes", job.receivedBytes());
        rendered.put("totalBytes", job.totalBytes());
        rendered.put("error", job.error());
        return rendered;
    }

    private Map<?, ?> object(HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readNBytes(MAX_BYTES + 1);
        if (body.length > MAX_BYTES) {
            throw new Malformed();
        }
        try {
            // The fixed filename selects JSON; the shared parser rejects duplicate keys and bad UTF-8.
            if (parser.parse("model-download.json", body).value() instanceof Map<?, ?> root) {
                return root;
            }
        } catch (PackException failure) {
            // Answered like any other body outside the format.
        }
        throw new Malformed();
    }

    private static boolean admitted(HttpServletRequest request) {
        return request.getAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE) instanceof UUID;
    }

    private static ResponseEntity<Map<String, String>> error(int status, String code) {
        return ResponseEntity.status(status).body(Map.of("code", code));
    }
}
