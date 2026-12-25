package org.rpgengine.intent;

import java.io.IOException;
import java.math.BigInteger;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.regex.Pattern;

import jakarta.servlet.http.HttpServletRequest;
import org.rpgengine.commands.CampaignCommandJson;
import org.rpgengine.content.PackTextParser;
import org.rpgengine.identity.LocalHttpAdmission;
import org.rpgengine.panels.PlayPanels;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Owner HTTP adapter of free-text interpretation (P08.8-E, docs/13 "P08.8 interpretation of typed words"), below
 * {@code /api/v1/campaigns/{campaignId}/interpretations}. {@link LocalHttpAdmission} enforces local admission, which for a
 * {@code POST} includes the CSRF proof, and makes every response {@code no-store}.
 *
 * <p>A reply is a {@link FreeTextActions.View} with status 200, also when the words led to nothing. Only a request that the runtime
 * has not answered yet gets 202. No route submits a command: the browser sends the one the player confirms to the command route.
 *
 * <p>Errors: 400 {@code COMMAND_INPUT_MALFORMED}; 413 {@code COMMAND_BODY_TOO_LARGE}; 404 {@code CAMPAIGN_SCOPE_UNAVAILABLE} and
 * {@code COMMAND_INTERPRETATION_UNKNOWN}; 409, 422 and 429 with the code a command would be refused with; 503
 * {@code COMMAND_STORAGE_UNAVAILABLE}; 403 {@code LOCAL_ADMISSION_DENIED}. No error repeats the words.
 */
@RestController
public class InterpretationsController {
    /** Largest accepted request body, as for a command, which carries the same words. */
    static final int MAX_BYTES = 16_384;
    private static final int MAX_CANCEL_BYTES = 64;
    private static final String PATH = "/api/v1/campaigns/{campaignId}/interpretations";
    private static final Pattern READING_ID = Pattern.compile("[a-z][a-z0-9-]{0,31}");
    private final FreeTextActions actions;
    private final PackTextParser parser = new PackTextParser();
    private final CampaignCommandJson commands = new CampaignCommandJson();

    /** @param actions the interpretation service; a missing bean fails startup */
    public InterpretationsController(FreeTextActions actions) {
        this.actions = Objects.requireNonNull(actions, "actions");
    }

    /**
     * Interpret words. The body has exactly {@code requestId}, {@code expectedRevision}, {@code text} and {@code reading}, which
     * is null or names the {@code interpretationId} and {@code readingId} of an earlier question. Repeating an equal request
     * returns the same interpretation.
     *
     * @param request admitted HTTP request with the owner attribute and the JSON body
     * @param campaignId canonical campaign UUID
     * @param adventureId canonical adventure UUID that must own the campaign
     * @return the interpretation or a fixed error code
     */
    @PostMapping(PATH)
    public ResponseEntity<?> interpret(HttpServletRequest request, @PathVariable String campaignId,
            @RequestParam(required = false) String adventureId) {
        FreeTextActions.Request asked;
        try {
            if (request.getContentLengthLong() > MAX_BYTES) {
                return error(413, "COMMAND_BODY_TOO_LARGE");
            }
            byte[] bytes = request.getInputStream().readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) {
                return error(413, "COMMAND_BODY_TOO_LARGE");
            }
            asked = decode(bytes);
        } catch (IllegalArgumentException | IOException malformed) {
            return error(400, "COMMAND_INPUT_MALFORMED");
        }
        var reply = answer(request, campaignId, adventureId, (owner, scope) -> actions.interpret(owner, scope.adventure(),
                scope.campaign(), asked));
        return reply.getBody() instanceof FreeTextActions.View view && view.status().equals(FreeTextActions.Status.PENDING.wire())
                ? ResponseEntity.accepted().body(view) : reply;
    }

    /**
     * Read one interpretation.
     *
     * @param request admitted HTTP request with the owner attribute
     * @param campaignId canonical campaign UUID
     * @param requestId identity of the request that asked for it
     * @param adventureId canonical adventure UUID that must own the campaign
     * @return the interpretation or a fixed error code
     */
    @GetMapping(PATH + "/{requestId}")
    public ResponseEntity<?> read(HttpServletRequest request, @PathVariable String campaignId, @PathVariable String requestId,
            @RequestParam(required = false) String adventureId) {
        return answer(request, campaignId, adventureId, (owner, scope) -> actions.read(owner, scope.adventure(), scope.campaign(),
                CampaignCommandJson.uuid(requestId)));
    }

    /**
     * Stop one interpretation; the body is exactly {@code {}}. Stopping one that has ended changes nothing.
     *
     * @param request admitted HTTP request with the owner attribute
     * @param campaignId canonical campaign UUID
     * @param requestId identity of the request that asked for it
     * @param adventureId canonical adventure UUID that must own the campaign
     * @return the interpretation or a fixed error code
     */
    @PostMapping(PATH + "/{requestId}/cancel")
    public ResponseEntity<?> cancel(HttpServletRequest request, @PathVariable String campaignId, @PathVariable String requestId,
            @RequestParam(required = false) String adventureId) {
        try {
            commands.decodeEmpty(request.getInputStream().readNBytes(MAX_CANCEL_BYTES + 1));
        } catch (IllegalArgumentException | IOException malformed) {
            return error(400, "COMMAND_INPUT_MALFORMED");
        }
        return answer(request, campaignId, adventureId, (owner, scope) -> actions.cancel(owner, scope.adventure(),
                scope.campaign(), CampaignCommandJson.uuid(requestId)));
    }

    /** Identities of one request. */
    private record Scope(UUID adventure, UUID campaign) { }

    /** Decode the identities, ask the service and map how it ended. */
    private static ResponseEntity<?> answer(HttpServletRequest request, String campaignId, String adventureId,
            BiFunction<UUID, Scope, FreeTextActions.View> ask) {
        if (!(request.getAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE) instanceof UUID owner)) {
            return error(403, "LOCAL_ADMISSION_DENIED");
        }
        try {
            return ResponseEntity.ok(ask.apply(owner, new Scope(CampaignCommandJson.uuid(adventureId),
                    CampaignCommandJson.uuid(campaignId))));
        } catch (CampaignCommandJson.Malformed malformed) {
            return error(400, "COMMAND_INPUT_MALFORMED");
        } catch (FreeTextActions.Refused refused) {
            return switch (refused.code()) {
                case "COMMAND_INTERPRETATION_UNKNOWN" -> error(404, "COMMAND_INTERPRETATION_UNKNOWN");
                case "COMMAND_REQUEST_CONFLICT", "COMMAND_STALE_REVISION", "COMMAND_DEPENDENCIES_MISSING" ->
                        error(409, refused.code());
                case "COMMAND_ADMISSION_LIMIT" -> error(429, "COMMAND_ADMISSION_LIMIT");
                default -> error(422, refused.code());
            };
        } catch (PlayPanels.ScopeUnavailable unavailable) {
            return error(404, "CAMPAIGN_SCOPE_UNAVAILABLE");
        } catch (DataAccessException | TransactionException | IllegalStateException failure) {
            return error(503, "COMMAND_STORAGE_UNAVAILABLE");
        }
    }

    /** Decode the only accepted body. The shared parser refuses repeated keys, invalid UTF-8 and deep nesting. */
    private FreeTextActions.Request decode(byte[] bytes) {
        // The fixed file name selects JSON; YAML is never accepted on the wire.
        if (parser.parse("interpretation-request.json", bytes).value() instanceof Map<?, ?> root
                && root.keySet().equals(Set.of("requestId", "expectedRevision", "text", "reading"))
                && root.get("expectedRevision") instanceof BigInteger revision && revision.signum() >= 0 && revision.bitLength() < 64
                && root.get("text") instanceof String text) {
            return new FreeTextActions.Request(CampaignCommandJson.uuid(root.get("requestId")), revision.longValue(), text,
                    root.get("reading") == null ? null : reading(root.get("reading")));
        }
        throw new IllegalArgumentException("an interpretation request holds words and the state they belong to");
    }

    private static FreeTextActions.Reading reading(Object value) {
        if (value instanceof Map<?, ?> reading && reading.keySet().equals(Set.of("interpretationId", "readingId"))
                && reading.get("readingId") instanceof String id && READING_ID.matcher(id).matches()) {
            return new FreeTextActions.Reading(CampaignCommandJson.uuid(reading.get("interpretationId")), id);
        }
        throw new IllegalArgumentException("a reading names a question and one of its answers");
    }

    /** @return a fixed public error code without request values or exception text */
    private static ResponseEntity<Map<String, String>> error(int status, String code) {
        return ResponseEntity.status(status).body(Map.of("code", code));
    }
}
