package org.rpgengine.intent;

import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import org.rpgengine.commands.CampaignCommandJson;
import org.rpgengine.commands.RomanceSettings;
import org.rpgengine.content.PackTextParser;
import org.rpgengine.identity.LocalHttpAdmission;
import org.rpgengine.world.RomanceRules;
import org.rpgengine.world.Romances;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Owner HTTP adapter of the romance settings of one campaign (P22.7-D, docs/13 "P22.7-D romance"):
 * {@code POST /api/v1/campaigns/{campaignId}/romance?adventureId=...}. The action listing ({@link ActionLists.Romance}) reads them.
 * {@link LocalHttpAdmission} enforces local admission and the CSRF token, and every response is {@code no-store} through that filter.
 *
 * <p>The body is exactly {@code {"on", "adult", "farthest", "reserved"}}. {@code adult} is the player's word that the protagonist is an
 * adult, without which {@code on} is refused as malformed.
 *
 * <p>Responses: 204 when it is stored; 400 {@code CAMPAIGN_READ_INPUT_INVALID} for a malformed request; 404
 * {@code CAMPAIGN_SCOPE_UNAVAILABLE} for a missing, foreign or mismatched campaign; 409 {@code ROMANCE_NOT_OFFERED} when nobody in the
 * content can be interested; 413 {@code COMMAND_BODY_TOO_LARGE}; 503 {@code CAMPAIGN_READ_STORAGE_UNAVAILABLE} for storage failures; 403
 * {@code LOCAL_ADMISSION_DENIED}.
 */
@RestController
public class RomanceController {
    /** Largest accepted request body; a valid one is far smaller. */
    static final int MAX_BYTES = 512;
    private final RomanceSettings settings;
    private final PackTextParser parser = new PackTextParser();

    /** @param settings stores what the player allows; a missing bean fails startup */
    public RomanceController(RomanceSettings settings) {
        this.settings = Objects.requireNonNull(settings, "settings");
    }

    /**
     * Replace what the player allows.
     *
     * @param request admitted HTTP request with the owner attribute and the JSON body
     * @param campaignId canonical campaign UUID
     * @param adventureId canonical adventure UUID that must own the campaign
     * @return 204 or a fixed error code
     */
    @PostMapping("/api/v1/campaigns/{campaignId}/romance")
    public ResponseEntity<?> store(HttpServletRequest request, @PathVariable String campaignId,
            @RequestParam(required = false) String adventureId) {
        if (!(request.getAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE) instanceof UUID owner)) {
            return error(403, "LOCAL_ADMISSION_DENIED");
        }
        try {
            UUID campaign = CampaignCommandJson.uuid(campaignId);
            UUID adventure = CampaignCommandJson.uuid(adventureId);
            byte[] bytes = request.getInputStream().readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) {
                return error(413, "COMMAND_BODY_TOO_LARGE");
            }
            // The fixed file name selects JSON; YAML is never accepted on the wire.
            if (!(parser.parse("romance.json", bytes).value() instanceof Map<?, ?> body)
                    || !body.keySet().equals(Set.of("on", "adult", "farthest", "reserved"))
                    || !(body.get("on") instanceof Boolean on) || !(body.get("adult") instanceof Boolean adult)
                    || !(body.get("reserved") instanceof Boolean reserved) || !(body.get("farthest") instanceof String step)
                    || RomanceRules.Step.of(step) == null) {
                return error(400, "CAMPAIGN_READ_INPUT_INVALID");
            }
            return switch (settings.store(owner, adventure, campaign, new Romances.Settings(on, RomanceRules.Step.of(step), reserved),
                    adult)) {
                case STORED -> ResponseEntity.noContent().build();
                case UNKNOWN -> error(404, "CAMPAIGN_SCOPE_UNAVAILABLE");
                case NOT_OFFERED -> error(409, "ROMANCE_NOT_OFFERED");
            };
        } catch (IllegalArgumentException | IOException malformed) {
            return error(400, "CAMPAIGN_READ_INPUT_INVALID");
        } catch (DataAccessException | TransactionException | IllegalStateException failure) {
            return error(503, "CAMPAIGN_READ_STORAGE_UNAVAILABLE");
        }
    }

    /** @return a fixed public error code without request values or exception text */
    private static ResponseEntity<Map<String, String>> error(int status, String code) {
        return ResponseEntity.status(status).body(Map.of("code", code));
    }
}
