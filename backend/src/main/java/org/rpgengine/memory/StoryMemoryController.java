package org.rpgengine.memory;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import org.rpgengine.commands.CampaignCommandJson;
import org.rpgengine.content.PackTextParser;
import org.rpgengine.identity.LocalHttpAdmission;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Owner HTTP adapter of the story memory of one campaign (P22.13-D, docs/13 "P22.13-D story memory"):
 * {@code GET} and {@code POST /api/v1/campaigns/{campaignId}/story-memory?adventureId=...}. {@link LocalHttpAdmission} enforces local
 * admission and, for the {@code POST}, the CSRF token, and every response is {@code no-store} through that filter.
 *
 * <p>The body of a {@code POST} is exactly {@code {"on"}}, a boolean. Both answer 200 with
 * {@code {"scope":{adventureId,campaignId},"offered","on","attempts":{"used","limit"}}}, what is in force now ({@link StoryMemory.View}).
 *
 * <p>Refusals: 400 {@code CAMPAIGN_READ_INPUT_INVALID} for a malformed request; 404 {@code CAMPAIGN_SCOPE_UNAVAILABLE} for a missing,
 * foreign or mismatched campaign; 409 {@code STORY_MEMORY_NOT_OFFERED} when it is turned on in an installation that does not offer it; 413
 * {@code COMMAND_BODY_TOO_LARGE}; 503 {@code CAMPAIGN_READ_STORAGE_UNAVAILABLE} for storage failures; 403 {@code LOCAL_ADMISSION_DENIED}.
 */
@RestController
public class StoryMemoryController {
    /** Largest accepted request body; a valid one is far smaller. */
    static final int MAX_BYTES = 512;
    private final StoryMemory memory;
    private final PackTextParser parser = new PackTextParser();

    /** @param memory stores what the player decided; a missing bean fails startup */
    public StoryMemoryController(StoryMemory memory) {
        this.memory = Objects.requireNonNull(memory, "memory");
    }

    /**
     * Read what is in force.
     *
     * @param request admitted HTTP request with the owner attribute
     * @param campaignId canonical campaign UUID
     * @param adventureId canonical adventure UUID that must own the campaign
     * @return 200 with what is in force, or a fixed error code
     */
    @GetMapping("/api/v1/campaigns/{campaignId}/story-memory")
    public ResponseEntity<?> read(HttpServletRequest request, @PathVariable String campaignId,
            @RequestParam(required = false) String adventureId) {
        return answer(request, campaignId, adventureId, false);
    }

    /**
     * Turn the story memory on or off.
     *
     * @param request admitted HTTP request with the owner attribute and the JSON body
     * @param campaignId canonical campaign UUID
     * @param adventureId canonical adventure UUID that must own the campaign
     * @return 200 with what is in force now, or a fixed error code
     */
    @PostMapping("/api/v1/campaigns/{campaignId}/story-memory")
    public ResponseEntity<?> store(HttpServletRequest request, @PathVariable String campaignId,
            @RequestParam(required = false) String adventureId) {
        return answer(request, campaignId, adventureId, true);
    }

    private ResponseEntity<?> answer(HttpServletRequest request, String campaignId, String adventureId, boolean stores) {
        if (!(request.getAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE) instanceof UUID owner)) {
            return error(403, "LOCAL_ADMISSION_DENIED");
        }
        try {
            UUID campaign = CampaignCommandJson.uuid(campaignId);
            UUID adventure = CampaignCommandJson.uuid(adventureId);
            Optional<StoryMemory.View> view;
            if (stores) {
                byte[] bytes = request.getInputStream().readNBytes(MAX_BYTES + 1);
                if (bytes.length > MAX_BYTES) {
                    return error(413, "COMMAND_BODY_TOO_LARGE");
                }
                // The fixed file name selects JSON; YAML is never accepted on the wire.
                if (!(parser.parse("story-memory.json", bytes).value() instanceof Map<?, ?> body) || !body.keySet().equals(Set.of("on"))
                        || !(body.get("on") instanceof Boolean on)) {
                    return error(400, "CAMPAIGN_READ_INPUT_INVALID");
                }
                view = memory.store(owner, adventure, campaign, on);
                if (on && view.isPresent() && !view.get().offered()) {
                    return error(409, "STORY_MEMORY_NOT_OFFERED");
                }
            } else {
                view = memory.read(owner, adventure, campaign);
            }
            if (view.isEmpty()) {
                return error(404, "CAMPAIGN_SCOPE_UNAVAILABLE");
            }
            var reply = new LinkedHashMap<String, Object>();
            reply.put("scope", Map.of("adventureId", adventure.toString(), "campaignId", campaign.toString()));
            reply.put("offered", view.get().offered());
            reply.put("on", view.get().on());
            reply.put("attempts", Map.of("used", view.get().attempts(), "limit", view.get().limit()));
            return ResponseEntity.ok(reply);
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
