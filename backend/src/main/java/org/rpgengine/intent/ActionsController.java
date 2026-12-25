package org.rpgengine.intent;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import org.rpgengine.commands.CampaignCommandJson;
import org.rpgengine.identity.LocalHttpAdmission;
import org.rpgengine.panels.PlayPanels;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Owner HTTP adapter of the action listing (P08.8-B, docs/13 "P08.8 exploration actions"):
 * {@code GET /api/v1/campaigns/{campaignId}/actions?adventureId=...}. {@link LocalHttpAdmission} enforces local admission; a
 * GET needs no CSRF token and every response is {@code no-store} through that filter.
 *
 * <p>Responses: 200 with the {@link ActionLists.Listing}, also when nothing can be done now; 400
 * {@code CAMPAIGN_READ_INPUT_INVALID} for missing or noncanonical identities; 404 {@code CAMPAIGN_SCOPE_UNAVAILABLE} for a
 * missing, foreign or mismatched scope; 503 {@code CAMPAIGN_READ_STORAGE_UNAVAILABLE} for storage failures; 403
 * {@code LOCAL_ADMISSION_DENIED}. Reading the listing writes nothing and starts no work, so repeating it is always safe.
 */
@RestController
public class ActionsController {
    private final ActionLists lists;
    private final FreeTextActions freeText;

    /**
     * @param lists the listing service; a missing bean fails startup
     * @param freeText tells whether typed words can be interpreted now
     */
    public ActionsController(ActionLists lists, FreeTextActions freeText) {
        this.lists = Objects.requireNonNull(lists, "lists");
        this.freeText = Objects.requireNonNull(freeText, "freeText");
    }

    /**
     * List what the player of one owned campaign can do now.
     *
     * @param request admitted HTTP request with the owner attribute
     * @param campaignId canonical campaign UUID
     * @param adventureId canonical adventure UUID that must own the campaign
     * @return the listing or a fixed error code
     */
    @GetMapping("/api/v1/campaigns/{campaignId}/actions")
    public ResponseEntity<?> read(HttpServletRequest request, @PathVariable String campaignId,
            @RequestParam(required = false) String adventureId) {
        if (!(request.getAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE) instanceof UUID owner)) {
            return error(403, "LOCAL_ADMISSION_DENIED");
        }
        UUID campaign;
        UUID adventure;
        try {
            campaign = CampaignCommandJson.uuid(campaignId);
            adventure = CampaignCommandJson.uuid(adventureId);
        } catch (CampaignCommandJson.Malformed malformed) {
            return error(400, "CAMPAIGN_READ_INPUT_INVALID");
        }
        try {
            return ResponseEntity.ok(lists.read(owner, adventure, campaign, freeText.capability()));
        } catch (PlayPanels.ScopeUnavailable unavailable) {
            return error(404, "CAMPAIGN_SCOPE_UNAVAILABLE");
        } catch (DataAccessException | TransactionException | IllegalStateException failure) {
            return error(503, "CAMPAIGN_READ_STORAGE_UNAVAILABLE");
        }
    }

    /** @return a fixed public error code without request values or exception text */
    private static ResponseEntity<Map<String, String>> error(int status, String code) {
        return ResponseEntity.status(status).body(Map.of("code", code));
    }
}
