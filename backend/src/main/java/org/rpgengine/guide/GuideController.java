package org.rpgengine.guide;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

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
import tools.jackson.core.JacksonException;

/**
 * Owner HTTP adapter of the in-game help (P15.3-B, docs/13 "P15.3-B in-game help"): {@code GET} and {@code POST} of
 * {@code /api/v1/campaigns/{campaignId}/guide?adventureId=...}. {@link LocalHttpAdmission} enforces local admission, which for
 * the question includes the CSRF proof, and makes every response {@code no-store}.
 *
 * <p>Asking is a {@code POST} because the question must not appear in an address, and because it may start a paid task. It
 * changes nothing in the campaign, so repeating it is safe.
 *
 * <p>Errors: 400 {@code CAMPAIGN_READ_INPUT_INVALID} for a malformed identity, body or question; 404
 * {@code CAMPAIGN_SCOPE_UNAVAILABLE} for a missing, foreign or mismatched scope, and for a question while the help is off; 413
 * {@code COMMAND_BODY_TOO_LARGE}; 503 {@code CAMPAIGN_READ_STORAGE_UNAVAILABLE}; 403 {@code LOCAL_ADMISSION_DENIED}. A missing
 * written answer is no error: the reply then holds the matching entries only. No error repeats the question.
 */
@RestController
public class GuideController {
    /** Largest accepted request body; enough for a question of {@link GuideService#MAX_QUESTION} escaped characters. */
    static final int MAX_BYTES = 4096;
    private static final String PATH = "/api/v1/campaigns/{campaignId}/guide";
    private final GuideService guide;
    private final PackTextParser parser = new PackTextParser();

    /** @param guide the help service; a missing bean fails startup */
    public GuideController(GuideService guide) {
        this.guide = Objects.requireNonNull(guide, "guide");
    }

    /**
     * Read what the help section offers for one owned campaign.
     *
     * @param request admitted HTTP request with the owner attribute
     * @param campaignId canonical campaign UUID
     * @param adventureId canonical adventure UUID that must own the campaign
     * @return the topics and what may be asked, or a fixed error code
     */
    @GetMapping(PATH)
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
            return ResponseEntity.ok(body(guide.view(owner, adventure, campaign)));
        } catch (PlayPanels.ScopeUnavailable unavailable) {
            return error(404, "CAMPAIGN_SCOPE_UNAVAILABLE");
        } catch (DataAccessException | TransactionException | IllegalStateException | JacksonException failure) {
            return error(503, "CAMPAIGN_READ_STORAGE_UNAVAILABLE");
        }
    }

    /**
     * Ask one question. The body is exactly {@code {"question":"..."}}. The reply may take as long as the configured budget
     * when a written answer is requested.
     *
     * @param request admitted HTTP request with the owner attribute and the JSON body
     * @param campaignId canonical campaign UUID
     * @param adventureId canonical adventure UUID that must own the campaign
     * @return the matching entries with or without an answer, or a fixed error code
     */
    @PostMapping(PATH)
    public ResponseEntity<?> ask(HttpServletRequest request, @PathVariable String campaignId,
            @RequestParam(required = false) String adventureId) {
        if (!(request.getAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE) instanceof UUID owner)) {
            return error(403, "LOCAL_ADMISSION_DENIED");
        }
        UUID campaign;
        UUID adventure;
        String question;
        try {
            campaign = CampaignCommandJson.uuid(campaignId);
            adventure = CampaignCommandJson.uuid(adventureId);
            if (request.getContentLengthLong() > MAX_BYTES) {
                return error(413, "COMMAND_BODY_TOO_LARGE");
            }
            byte[] bytes = request.getInputStream().readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) {
                return error(413, "COMMAND_BODY_TOO_LARGE");
            }
            question = question(bytes);
        } catch (IllegalArgumentException | IOException malformed) {
            return error(400, "CAMPAIGN_READ_INPUT_INVALID");
        }
        try {
            return ResponseEntity.ok(body(guide.ask(owner, adventure, campaign, question)));
        } catch (PlayPanels.ScopeUnavailable unavailable) {
            return error(404, "CAMPAIGN_SCOPE_UNAVAILABLE");
        } catch (DataAccessException | TransactionException | IllegalStateException | JacksonException failure) {
            return error(503, "CAMPAIGN_READ_STORAGE_UNAVAILABLE");
        }
    }

    /** Decode the only accepted body. The shared parser refuses repeated keys, invalid UTF-8 and deep nesting. */
    private String question(byte[] bytes) {
        // The fixed file name selects JSON; YAML is never accepted on the wire.
        if (parser.parse("guide-question.json", bytes).value() instanceof Map<?, ?> root
                && root.keySet().equals(Set.of("question")) && root.get("question") instanceof String text) {
            return GuideService.question(text);
        }
        throw new IllegalArgumentException("a guide request holds one question");
    }

    /** The exact wire fields of the help section. */
    static Map<String, Object> body(GuideService.View view) {
        var body = new LinkedHashMap<String, Object>();
        body.put("scope", scope(view.scope()));
        body.put("locale", view.locale());
        body.put("mode", view.mode().wire());
        body.put("answers", view.answers().wire());
        body.put("topics", view.topics().stream().map(topic -> fields("id", topic.id(), "title", topic.title(), "text",
                topic.text())).toList());
        return body;
    }

    /** The exact wire fields of a reply; an entry's keywords and definition stay in the engine. */
    static Map<String, Object> body(GuideService.Reply reply) {
        var body = new LinkedHashMap<String, Object>();
        body.put("scope", scope(reply.scope()));
        body.put("outcome", reply.outcome().wire());
        GuideService.Answer answer = reply.answer();
        body.put("answer", answer == null ? null : fields("text", answer.text(), "uncertain", answer.uncertain(), "sources",
                sources(answer.sources()), "suggestions", sources(answer.suggestions())));
        body.put("matches", reply.matches().stream().map(entry -> fields("id", entry.id(), "kind", entry.kind().wire(), "title",
                entry.title(), "text", entry.text())).toList());
        return body;
    }

    private static Map<String, Object> scope(PlayPanels.Scope scope) {
        return fields("adventureId", scope.adventureId(), "campaignId", scope.campaignId(), "stateRevision",
                scope.stateRevision());
    }

    private static List<Map<String, Object>> sources(List<GuideService.Source> sources) {
        return sources.stream().map(source -> fields("id", source.id(), "label", source.label())).toList();
    }

    /** Alternating names and values, in the order given. */
    private static Map<String, Object> fields(Object... pairs) {
        var fields = new LinkedHashMap<String, Object>();
        for (int index = 0; index < pairs.length; index += 2) {
            fields.put((String) pairs[index], pairs[index + 1]);
        }
        return fields;
    }

    /** @return a fixed public error code without request values or exception text */
    private static ResponseEntity<Map<String, String>> error(int status, String code) {
        return ResponseEntity.status(status).body(Map.of("code", code));
    }
}
