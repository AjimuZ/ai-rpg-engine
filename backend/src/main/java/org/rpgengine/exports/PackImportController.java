package org.rpgengine.exports;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import jakarta.servlet.http.HttpServletRequest;
import org.rpgengine.adventure.AdventureLibraryService;
import org.rpgengine.commands.CampaignCommandJson;
import org.rpgengine.content.PackException;
import org.rpgengine.content.PackWarning;
import org.rpgengine.identity.LocalHttpAdmission;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Owner HTTP adapter of {@link PackImports} (P16.2-D, docs/13 "Import and export routes"): read the held preview, upload
 * an archive for a preview, confirm it or discard it. {@link LocalHttpAdmission} has already checked owner, origin,
 * session and CSRF proof, and lets {@code application/zip} through only for the upload.
 *
 * <p>Failures carry a fixed code. {@code IMPORT_REFUSED} adds a {@code diagnostic} with the pack's stable code, its
 * explanation and a place inside the uploaded archive; no host path, stored value or exception text leaves here.
 */
@RestController
public class PackImportController {
    /** Most compiler warnings one report lists; {@code warningsTotal} counts them all. */
    static final int MAX_WARNINGS = 100;
    private static final int MAX_JSON_BYTES = 256;
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final PackImports imports;
    private final CampaignCommandJson decoder = new CampaignCommandJson();

    /** @param imports the held preview; a missing bean fails startup */
    public PackImportController(PackImports imports) {
        this.imports = Objects.requireNonNull(imports, "imports");
    }

    /**
     * Report the upload limit and the owner's undecided preview, if any.
     *
     * @return 200 {@code {maximumBytes, pending}}, with {@code pending} null when nothing is held
     */
    @GetMapping(LocalHttpAdmission.UPLOAD_PATH)
    public ResponseEntity<?> pending(HttpServletRequest request) {
        if (!(request.getAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE) instanceof UUID owner)) {
            return error(403, "LOCAL_ADMISSION_DENIED");
        }
        var body = new LinkedHashMap<String, Object>();
        body.put("maximumBytes", imports.maximumBytes());
        body.put("pending", imports.pending(owner).map(PackImportController::report).orElse(null));
        return ResponseEntity.ok(body);
    }

    /**
     * Check one uploaded archive and hold it for confirmation. Writes nothing.
     *
     * @param destination canonical UUID of an owned adventure, or absent for a new adventure
     * @return 200 with the report, also when {@code blocking} names a problem; 400 {@code IMPORT_INPUT_INVALID}; 404
     *     {@code IMPORT_DESTINATION_UNAVAILABLE}; 413 {@code IMPORT_TOO_LARGE}; 422 {@code IMPORT_REFUSED} for an archive
     *     that cannot be read; 429 {@code IMPORT_BUSY}; 503 {@code IMPORT_STORAGE_UNAVAILABLE}
     */
    @PostMapping(LocalHttpAdmission.UPLOAD_PATH)
    public ResponseEntity<?> stage(HttpServletRequest request, @RequestParam(required = false) String destination) {
        if (!(request.getAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE) instanceof UUID owner)) {
            return error(403, "LOCAL_ADMISSION_DENIED");
        }
        return answer(() -> {
            UUID target = destination == null ? null : CampaignCommandJson.uuid(destination);
            // A declared oversize is refused before the held preview is touched.
            if (request.getContentLengthLong() > imports.maximumBytes()) {
                return error(413, "IMPORT_TOO_LARGE");
            }
            return ResponseEntity.ok(report(imports.stage(owner, target, request.getInputStream())));
        });
    }

    /**
     * Import the previewed archive. The body is {@code {"sha256": "..."}} with the digest of the report. Repeating a
     * confirmation returns the same identities.
     *
     * @return 201 {@code {adventureId, adventureCreated, packs}}; 400; 404 {@code IMPORT_EXPIRED} or
     *     {@code IMPORT_DESTINATION_UNAVAILABLE}; 409 {@code IMPORT_CHANGED}; 422 {@code IMPORT_REFUSED}; 429; 503
     */
    @PostMapping(LocalHttpAdmission.UPLOAD_PATH + "/{importId}/confirm")
    public ResponseEntity<?> confirm(HttpServletRequest request, @PathVariable String importId) {
        if (!(request.getAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE) instanceof UUID owner)) {
            return error(403, "LOCAL_ADMISSION_DENIED");
        }
        return answer(() -> {
            UUID id = CampaignCommandJson.uuid(importId);
            byte[] bytes = request.getInputStream().readNBytes(MAX_JSON_BYTES + 1);
            JsonNode body = bytes.length > MAX_JSON_BYTES ? null : JSON.readTree(bytes);
            if (body == null || !body.isObject() || body.size() != 1 || !body.path("sha256").isString()
                    || !SHA256.matcher(body.path("sha256").asString()).matches()) {
                return error(400, "IMPORT_INPUT_INVALID");
            }
            var imported = imports.confirm(owner, id, body.path("sha256").asString());
            var reply = new LinkedHashMap<String, Object>();
            reply.put("adventureId", imported.adventureId());
            reply.put("adventureCreated", imported.adventureCreated());
            reply.put("packs", imported.packs().stream().map(pack -> {
                var entry = new LinkedHashMap<String, Object>();
                entry.put("id", pack.pack().id());
                entry.put("version", pack.pack().version());
                entry.put("revisionId", pack.revisionId());
                entry.put("created", pack.created());
                return entry;
            }).toList());
            return ResponseEntity.status(201).body(reply);
        });
    }

    /**
     * Forget the previewed archive. The body is the empty JSON object.
     *
     * @return 204; 400; 404 {@code IMPORT_EXPIRED}; 429 {@code IMPORT_BUSY}
     */
    @PostMapping(LocalHttpAdmission.UPLOAD_PATH + "/{importId}/discard")
    public ResponseEntity<?> discard(HttpServletRequest request, @PathVariable String importId) {
        if (!(request.getAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE) instanceof UUID owner)) {
            return error(403, "LOCAL_ADMISSION_DENIED");
        }
        return answer(() -> {
            UUID id = CampaignCommandJson.uuid(importId);
            decoder.decodeEmpty(request.getInputStream().readNBytes(MAX_JSON_BYTES + 1));
            imports.discard(owner, id);
            return ResponseEntity.noContent().build();
        });
    }

    /** One route body, whose failures all map to the same codes. */
    @FunctionalInterface
    private interface Route {
        /** @return the reply of a step that was not refused by an exception */
        ResponseEntity<?> run() throws IOException;
    }

    /** Run a route and translate its failures; a pack diagnostic comes before the general input failure it extends. */
    private static ResponseEntity<?> answer(Route route) {
        try {
            return route.run();
        } catch (PackException refused) {
            return ResponseEntity.status(422).body(Map.of("code", "IMPORT_REFUSED", "diagnostic", diagnostic(refused)));
        } catch (CampaignCommandJson.Malformed | JacksonException | IOException failure) {
            return error(400, "IMPORT_INPUT_INVALID");
        } catch (PackImports.Refusal refused) {
            return switch (refused.kind()) {
                case TOO_LARGE -> error(413, "IMPORT_TOO_LARGE");
                case EXPIRED -> error(404, "IMPORT_EXPIRED");
                case CHANGED -> error(409, "IMPORT_CHANGED");
            };
        } catch (ArchiveGate.Busy busy) {
            return error(429, "IMPORT_BUSY");
        } catch (AdventureLibraryService.ScopeUnavailable unavailable) {
            return error(404, "IMPORT_DESTINATION_UNAVAILABLE");
        } catch (DataAccessException | TransactionException | UncheckedIOException | IllegalStateException failure) {
            return error(503, "IMPORT_STORAGE_UNAVAILABLE");
        }
    }

    /** The exact wire fields of a preview. */
    private static Map<String, Object> report(PackImports.Staged staged) {
        var checked = staged.checked();
        var body = new LinkedHashMap<String, Object>();
        body.put("importId", staged.importId());
        body.put("sha256", checked.preview().sha256());
        body.put("expiresAt", staged.expiresAt().toString());
        body.put("kind", checked.kind().name());
        body.put("destination", staged.destination());
        body.put("packs", checked.preview().packs().stream().map(PackImportController::pack).toList());
        body.put("warnings", checked.warnings().stream().limit(MAX_WARNINGS).map(PackImportController::warning)
                .toList());
        body.put("warningsTotal", checked.warnings().size());
        body.put("blocking", checked.blocking() == null ? null : diagnostic(checked.blocking()));
        return body;
    }

    /** What the owner sees of one pack: author-declared text and the engine's own counts. */
    private static Map<String, Object> pack(AdventureBundles.PackSummary pack) {
        var provenance = new LinkedHashMap<String, Object>();
        provenance.put("source", pack.rights().provenanceSource());
        provenance.put("notice", pack.rights().provenanceNotice());
        List<Map<String, String>> dependencies = pack.dependencies().stream()
                .map(pin -> Map.of("id", pin.id(), "version", pin.version())).toList();
        var body = new LinkedHashMap<String, Object>();
        body.put("id", pack.pack().id());
        body.put("version", pack.pack().version());
        body.put("title", pack.title());
        body.put("summary", pack.summary());
        body.put("sourceLocale", pack.sourceLocale());
        body.put("overlays", pack.overlays());
        body.put("license", pack.rights().license());
        body.put("authors", pack.rights().authors());
        body.put("provenance", provenance);
        body.put("dependencies", dependencies);
        body.put("fileCount", pack.fileCount());
        body.put("bytes", pack.bytes());
        body.put("rulesetMatches", pack.rulesetMatches());
        body.put("standing", pack.standing().name());
        return body;
    }

    /** One compiler warning with its place inside the archive. */
    private static Map<String, Object> warning(PackWarning warning) {
        var body = new LinkedHashMap<String, Object>();
        body.put("code", warning.code());
        body.put("file", warning.location().file());
        body.put("line", warning.location().line());
        body.put("message", warning.message());
        return body;
    }

    /** One blocking problem with its place inside the archive; shared with the export routes. */
    static Map<String, Object> diagnostic(PackException problem) {
        var body = new LinkedHashMap<String, Object>();
        body.put("code", problem.code());
        body.put("file", problem.location().file());
        body.put("line", problem.location().line());
        body.put("column", problem.location().column());
        body.put("message", problem.explanation());
        return body;
    }

    /** @return a fixed public error code without request values or exception text */
    private static ResponseEntity<Map<String, String>> error(int status, String code) {
        return ResponseEntity.status(status).body(Map.of("code", code));
    }
}
