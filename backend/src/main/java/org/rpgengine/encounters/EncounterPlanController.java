package org.rpgengine.encounters;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import org.rpgengine.commands.CampaignCommandJson;
import org.rpgengine.identity.LocalHttpAdmission;
import org.rpgengine.panels.CombatPanels;
import org.rpgengine.panels.PlayPanels;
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
 * Owner HTTP adapter of fight preparation (P13.2-C.6, ADR 0065, docs/13 "P13.2-C.6 preparing a fight"): {@code GET} reads and
 * {@code POST} asks at {@code /api/v1/campaigns/{campaignId}/encounter/plan?adventureId=...}. {@link LocalHttpAdmission}
 * enforces local admission, which for asking includes the CSRF proof, and makes every response {@code no-store}.
 *
 * <p>Asking may start a paid task, so it is a {@code POST}. It never waits for the preparation and never starts the fight:
 * the player enters a ready plan with {@code ENGAGE}. Repeating it is safe, see {@link EncounterPlanning#request}.
 *
 * <p>A ready fight is shown exactly as an authored offer is (ADR 0042), except that it names no opening targets, because
 * {@code ENGAGE} takes a plan or an opening strike and not both. No reply tells why a preparation ended as it did, what the
 * opponents cost or whether a runtime took part.
 *
 * <p>Errors: 400 {@code CAMPAIGN_READ_INPUT_INVALID} for a malformed identity or body; 404 {@code CAMPAIGN_SCOPE_UNAVAILABLE}
 * for a missing, foreign or mismatched scope; 413 {@code COMMAND_BODY_TOO_LARGE}; 503
 * {@code CAMPAIGN_READ_STORAGE_UNAVAILABLE}; 403 {@code LOCAL_ADMISSION_DENIED}. A failed preparation is a state, not an error.
 */
@RestController
public class EncounterPlanController {
    /** Largest accepted request body; the only content is an empty object. */
    static final int MAX_BYTES = 1024;
    private static final String PATH = "/api/v1/campaigns/{campaignId}/encounter/plan";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final EncounterPlanning planning;

    /** @param planning the preparation service; a missing bean fails startup */
    public EncounterPlanController(EncounterPlanning planning) {
        this.planning = Objects.requireNonNull(planning, "planning");
    }

    /**
     * Read where the preparation of the campaign's present revision stands, without asking for one.
     *
     * @param request admitted HTTP request with the owner attribute
     * @param campaignId canonical campaign UUID
     * @param adventureId canonical adventure UUID that must own the campaign
     * @return 200 with the state, or a fixed error code
     */
    @GetMapping(PATH)
    public ResponseEntity<?> read(HttpServletRequest request, @PathVariable String campaignId,
            @RequestParam(required = false) String adventureId) {
        return answer(request, campaignId, adventureId, false);
    }

    /**
     * Ask for a preparation of the campaign's present revision. With preparation switched off this only reads.
     *
     * @param request admitted HTTP request with the owner attribute; its body is empty or an empty JSON object
     * @param campaignId canonical campaign UUID
     * @param adventureId canonical adventure UUID that must own the campaign
     * @return 202 while the preparation is queued or runs, 200 with any other state, or a fixed error code
     */
    @PostMapping(PATH)
    public ResponseEntity<?> ask(HttpServletRequest request, @PathVariable String campaignId,
            @RequestParam(required = false) String adventureId) {
        return answer(request, campaignId, adventureId, true);
    }

    /** Authorize, validate and serve one read or one ask. */
    private ResponseEntity<?> answer(HttpServletRequest request, String campaignId, String adventureId, boolean ask) {
        if (!(request.getAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE) instanceof UUID owner)) {
            return error(403, "LOCAL_ADMISSION_DENIED");
        }
        UUID campaign;
        UUID adventure;
        try {
            campaign = CampaignCommandJson.uuid(campaignId);
            adventure = CampaignCommandJson.uuid(adventureId);
            if (ask) {
                if (request.getContentLengthLong() > MAX_BYTES) {
                    return error(413, "COMMAND_BODY_TOO_LARGE");
                }
                byte[] bytes = request.getInputStream().readNBytes(MAX_BYTES + 1);
                if (bytes.length > MAX_BYTES) {
                    return error(413, "COMMAND_BODY_TOO_LARGE");
                }
                if (!empty(bytes)) {
                    return error(400, "CAMPAIGN_READ_INPUT_INVALID");
                }
            }
        } catch (CampaignCommandJson.Malformed | JacksonException | IOException malformed) {
            return error(400, "CAMPAIGN_READ_INPUT_INVALID");
        }
        try {
            var view = ask ? planning.request(owner, adventure, campaign) : planning.view(owner, adventure, campaign);
            boolean running = ask && view.state() == EncounterPlanning.State.PREPARING;
            return ResponseEntity.status(running ? 202 : 200).body(body(adventure, campaign, view));
        } catch (PlayPanels.ScopeUnavailable unavailable) {
            return error(404, "CAMPAIGN_SCOPE_UNAVAILABLE");
        } catch (DataAccessException | TransactionException | IllegalStateException | JacksonException failure) {
            return error(503, "CAMPAIGN_READ_STORAGE_UNAVAILABLE");
        }
    }

    /** @return whether the body is absent or an empty JSON object, the only two an ask may have */
    private static boolean empty(byte[] bytes) {
        if (bytes.length == 0) {
            return true;
        }
        JsonNode body = JSON.readTree(bytes);
        return body != null && body.isObject() && body.isEmpty();
    }

    /** The fixed reply shape; {@code planId} and {@code offer} are null unless the state is {@code ready}. */
    static Map<String, Object> body(UUID adventure, UUID campaign, EncounterPlanning.View view) {
        var scope = new LinkedHashMap<String, Object>();
        scope.put("adventureId", adventure);
        scope.put("campaignId", campaign);
        scope.put("stateRevision", view.revision());
        var body = new LinkedHashMap<String, Object>();
        body.put("scope", scope);
        body.put("capability", view.enabled() ? "enabled" : "disabled");
        body.put("state", switch (view.state()) {
            case NONE -> "none";
            case PREPARING -> "preparing";
            case READY -> "ready";
            case NO_ENCOUNTER -> "no-encounter";
            case FAILED -> "failed";
        });
        body.put("planId", view.planId());
        body.put("offer", view.encounter() == null ? null : withoutTargets(CombatPanels.offer(view.encounter(), null)));
        return body;
    }

    private static CombatPanels.Offer withoutTargets(CombatPanels.Offer offer) {
        return new CombatPanels.Offer(offer.templateId(), offer.playerZone(), offer.participants(), offer.escapeZones(),
                offer.objectives(), offer.openingPolicy(), List.of(), null);
    }

    private static ResponseEntity<?> error(int status, String code) {
        return ResponseEntity.status(status).body(Map.of("code", code));
    }
}
