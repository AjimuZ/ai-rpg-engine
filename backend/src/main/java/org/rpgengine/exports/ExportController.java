package org.rpgengine.exports;

import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import org.rpgengine.adventure.AdventureLibraryService;
import org.rpgengine.commands.CampaignCommandJson;
import org.rpgengine.content.PackException;
import org.rpgengine.identity.LocalHttpAdmission;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Owner downloads of {@link AdventureBundles} and {@link CampaignExports} (P16.2-D, docs/13 "Import and export routes").
 * Both are GET requests because they change no state. A file answers with its SHA-256 in {@code X-Content-SHA256}, which
 * a restore or a careful recipient can compare; a failure answers with a fixed code.
 */
@RestController
public class ExportController {
    private final ArchiveGate gate;
    private final AdventureBundles bundles;
    private final CampaignExports exports;

    /** Require the shared permit and both services; a missing bean fails startup. */
    public ExportController(ArchiveGate gate, AdventureBundles bundles, CampaignExports exports) {
        this.gate = Objects.requireNonNull(gate, "gate");
        this.bundles = Objects.requireNonNull(bundles, "bundles");
        this.exports = Objects.requireNonNull(exports, "exports");
    }

    /**
     * Download one sealed revision with its dependencies as an adventure bundle.
     *
     * @param contentRevisionId canonical UUID of the revision
     * @param adventureId canonical UUID of the owned adventure that holds it
     * @return 200 {@code application/zip}; 400 {@code EXPORT_INPUT_INVALID}; 404 {@code EXPORT_SCOPE_UNAVAILABLE}; 422
     *     {@code EXPORT_REFUSED} with a {@code diagnostic}; 429 {@code EXPORT_BUSY}; 503
     *     {@code EXPORT_STORAGE_UNAVAILABLE}
     */
    @GetMapping("/api/v1/packs/{contentRevisionId}/bundle")
    public ResponseEntity<?> bundle(HttpServletRequest request, @PathVariable String contentRevisionId,
            @RequestParam(required = false) String adventureId) {
        if (!(request.getAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE) instanceof UUID owner)) {
            return error(403, "LOCAL_ADMISSION_DENIED");
        }
        return answer(() -> {
            UUID revision = CampaignCommandJson.uuid(contentRevisionId);
            UUID adventure = CampaignCommandJson.uuid(adventureId);
            var bundle = gate.exclusively(() -> bundles.export(owner, adventure, revision));
            return file(MediaType.parseMediaType("application/zip"), bundle.root().id() + "-" + bundle.root().version()
                    + ".zip", bundle.sha256(), bundle.archive());
        });
    }

    /**
     * Download one campaign for a named audience. There is no default audience: {@code full-owner} contains the
     * campaign's secrets, so the owner must choose.
     *
     * @param campaignId canonical campaign UUID
     * @param adventureId canonical UUID of the adventure that must own the campaign
     * @param audience {@code player} or {@code full-owner}
     * @return 200 {@code application/json}; the failures of {@link #bundle}, with 422 beyond a size bound
     */
    @GetMapping("/api/v1/campaigns/{campaignId}/export")
    public ResponseEntity<?> campaign(HttpServletRequest request, @PathVariable String campaignId,
            @RequestParam(required = false) String adventureId, @RequestParam(required = false) String audience) {
        if (!(request.getAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE) instanceof UUID owner)) {
            return error(403, "LOCAL_ADMISSION_DENIED");
        }
        return answer(() -> {
            UUID campaign = CampaignCommandJson.uuid(campaignId);
            UUID adventure = CampaignCommandJson.uuid(adventureId);
            var chosen = Arrays.stream(CampaignExports.Audience.values())
                    .filter(value -> value.wireName().equals(audience)).findFirst();
            if (chosen.isEmpty()) {
                return error(400, "EXPORT_INPUT_INVALID");
            }
            var export = gate.exclusively(() -> exports.export(owner, adventure, campaign, chosen.get()));
            return file(MediaType.APPLICATION_JSON, "playthrough-" + campaignId.substring(0, 8) + "-r"
                    + export.stateRevision() + "-" + export.audience().wireName() + ".json", export.sha256(),
                    export.document());
        });
    }

    /** One route body, whose failures all map to the same codes. */
    @FunctionalInterface
    private interface Route {
        /** @return the reply of a request that was not refused by an exception */
        ResponseEntity<?> run();
    }

    /** Run a route and translate its failures; a size bound comes before the storage failure it extends. */
    private static ResponseEntity<?> answer(Route route) {
        try {
            return route.run();
        } catch (PackException refused) {
            return ResponseEntity.status(422).body(Map.of("code", "EXPORT_REFUSED", "diagnostic",
                    PackImportController.diagnostic(refused)));
        } catch (CampaignExports.LimitExceeded refused) {
            return error(422, "EXPORT_REFUSED");
        } catch (CampaignCommandJson.Malformed failure) {
            return error(400, "EXPORT_INPUT_INVALID");
        } catch (ArchiveGate.Busy busy) {
            return error(429, "EXPORT_BUSY");
        } catch (AdventureLibraryService.ScopeUnavailable | CampaignExports.ScopeUnavailable unavailable) {
            return error(404, "EXPORT_SCOPE_UNAVAILABLE");
        } catch (DataAccessException | TransactionException | UncheckedIOException | IllegalStateException failure) {
            return error(503, "EXPORT_STORAGE_UNAVAILABLE");
        }
    }

    /** A download whose name can neither leave its header nor name a folder: other characters become a dash. */
    private static ResponseEntity<byte[]> file(MediaType type, String name, String sha256, byte[] bytes) {
        return ResponseEntity.ok().contentType(type)
                .header("Content-Disposition", "attachment; filename=\"" + name.replaceAll("[^A-Za-z0-9._-]", "-") + "\"")
                .header("X-Content-SHA256", sha256).body(bytes);
    }

    /** @return a fixed public error code without request values or exception text */
    private static ResponseEntity<Map<String, String>> error(int status, String code) {
        return ResponseEntity.status(status).body(Map.of("code", code));
    }
}
