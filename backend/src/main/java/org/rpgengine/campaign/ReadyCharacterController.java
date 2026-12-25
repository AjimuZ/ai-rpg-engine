package org.rpgengine.campaign;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import org.rpgengine.identity.LocalHttpAdmission;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Expose the ready-made characters of a sealed revision through a locally admitted GET (docs/13, ADR 0072). It uses the error
 * codes of the installed-pack listing, because the same screen reads both.
 */
@RestController
public class ReadyCharacterController {
    private final ReadyCharacterService service;

    /** Require the read service; a missing dependency fails application construction. */
    public ReadyCharacterController(ReadyCharacterService service) {
        this.service = Objects.requireNonNull(service, "service");
    }

    /**
     * List the ready-made characters of one revision.
     *
     * @return 200 {@code {contentRevisionId, locale, characters}}; 400 {@code PACK_READ_INPUT_INVALID} for a missing or
     *         malformed control; 403 without admission; 404 {@code PACK_SCOPE_UNAVAILABLE} for a missing, foreign or unsealed
     *         revision; 503 {@code PACK_READ_STORAGE_UNAVAILABLE} or {@code PACK_READ_CONTENT_UNAVAILABLE}
     */
    @GetMapping("/api/v1/packs/{contentRevisionId}/characters")
    public ResponseEntity<?> list(HttpServletRequest request, @PathVariable String contentRevisionId,
            @RequestParam(required = false) String adventureId, @RequestParam(required = false) String locale) {
        if (!(request.getAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE) instanceof UUID owner)) {
            return error(403, "LOCAL_ADMISSION_DENIED");
        }
        try {
            UUID revision = id(contentRevisionId);
            UUID adventure = id(adventureId);
            if (locale == null) {
                throw new IllegalArgumentException("missing language");
            }
            var language = SupportedLocale.fromTag(locale);
            return ResponseEntity.ok(new Reply(revision, language.tag(), service.list(owner, adventure, revision, language)));
        } catch (CampaignCreationFailure failure) {
            return error(404, "PACK_SCOPE_UNAVAILABLE");
        } catch (IllegalArgumentException failure) {
            return error(400, "PACK_READ_INPUT_INVALID");
        } catch (DataAccessException | TransactionException failure) {
            return error(503, "PACK_READ_STORAGE_UNAVAILABLE");
        } catch (IllegalStateException failure) {
            // Unreadable content must never look like an adventure without ready-made characters.
            return error(503, "PACK_READ_CONTENT_UNAVAILABLE");
        }
    }

    /** Require a lowercase canonical UUID; a missing or ambiguous form is an input error. */
    private static UUID id(String value) {
        if (value == null) {
            throw new IllegalArgumentException("missing identity");
        }
        UUID parsed = UUID.fromString(value);
        if (!parsed.toString().equals(value)) {
            throw new IllegalArgumentException("noncanonical identity");
        }
        return parsed;
    }

    /** Return a fixed JSON code without echoing request values or diagnostics. */
    private static ResponseEntity<Map<String, String>> error(int status, String code) {
        return ResponseEntity.status(status).body(Map.of("code", code));
    }

    /**
     * One reply.
     *
     * @param contentRevisionId the revision asked about
     * @param locale the language asked for
     * @param characters the ready-made characters, possibly none
     */
    public record Reply(UUID contentRevisionId, String locale, List<ReadyCharacters.ReadyCharacter> characters) {
        /** Detach the list. */
        public Reply {
            characters = List.copyOf(characters);
        }
    }
}
