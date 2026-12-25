package org.rpgengine.panels;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

import jakarta.servlet.http.HttpServletRequest;
import org.rpgengine.commands.CampaignCommandJson;
import org.rpgengine.identity.LocalHttpAdmission;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;

/**
 * Owner HTTP adapter of the in-game book (P22.9, docs/13, "P22.9 in-game book"):
 * <ul>
 *   <li>{@code GET /api/v1/campaigns/{campaignId}/book/{section}?adventureId=...&q=...&cursor=...&limit=...} reads one part of an
 *       index;</li>
 *   <li>{@code GET /api/v1/campaigns/{campaignId}/book/{section}/page?adventureId=...&ref=...&before=...&limit=...} reads one page.</li>
 * </ul>
 * {@code section} is {@code places}, {@code things}, {@code quests}, {@code adversaries} or {@code chronicle}. Local admission (owner,
 * Host and Origin checks, session cookie) is enforced by {@link LocalHttpAdmission}; a GET needs no CSRF token and every response is
 * {@code no-store} through that filter.
 *
 * <p>Responses: 200 with {@link Book.Index} or {@link Book.Page}; 400 {@code CAMPAIGN_READ_INPUT_INVALID} for an unknown section, a
 * missing or noncanonical identity, an invalid cursor or limit, a missing or overlong {@code ref} or an overlong search; 404
 * {@code CAMPAIGN_SCOPE_UNAVAILABLE} for a missing, foreign or mismatched campaign; 404 {@code BOOK_PAGE_UNAVAILABLE} for a page the
 * character has none of, which never says whether such a thing exists; 503 {@code CAMPAIGN_READ_STORAGE_UNAVAILABLE} for storage
 * failures; 403 {@code LOCAL_ADMISSION_DENIED}. Reading the book never advances time, writes a row or starts work.
 */
@RestController
public class BookController {
    /** Longest reference of a page: two content identities with their pack. */
    private static final int MAX_REF = 600;
    private final Book book;

    /** @param book the book; a missing bean fails startup */
    public BookController(Book book) {
        this.book = Objects.requireNonNull(book, "book");
    }

    /**
     * Read one part of an index.
     *
     * @param request admitted HTTP request with the owner attribute
     * @param campaignId canonical campaign UUID
     * @param section public spelling of a section
     * @param adventureId canonical adventure UUID that must own the campaign
     * @param q words to search for; absent lists everything
     * @param cursor {@code next} of the part before; absent starts at the beginning
     * @param limit most entries
     * @return the part or a fixed error code
     */
    @GetMapping("/api/v1/campaigns/{campaignId}/book/{section}")
    public ResponseEntity<?> index(HttpServletRequest request, @PathVariable String campaignId, @PathVariable String section,
            @RequestParam(required = false) String adventureId, @RequestParam(required = false) String q,
            @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "" + Book.DEFAULT_PART) String limit) {
        return answer(request, owner -> ResponseEntity.ok(book.index(owner, CampaignCommandJson.uuid(adventureId),
                CampaignCommandJson.uuid(campaignId), section(section), q, position(cursor), Integer.parseInt(limit))));
    }

    /**
     * Read one page.
     *
     * @param request admitted HTTP request with the owner attribute
     * @param campaignId canonical campaign UUID
     * @param section public spelling of a section
     * @param adventureId canonical adventure UUID that must own the campaign
     * @param ref reference of an index entry, or the sequence of an event in the chronicle
     * @param before {@code nextBefore} of the page read before, for its older events
     * @param limit most events
     * @return the page or a fixed error code
     */
    @GetMapping("/api/v1/campaigns/{campaignId}/book/{section}/page")
    public ResponseEntity<?> page(HttpServletRequest request, @PathVariable String campaignId, @PathVariable String section,
            @RequestParam(required = false) String adventureId, @RequestParam(required = false) String ref,
            @RequestParam(required = false) String before, @RequestParam(defaultValue = "" + Book.DEFAULT_PART) String limit) {
        return answer(request, owner -> {
            if (ref == null || ref.isBlank() || ref.length() > MAX_REF) {
                throw new IllegalArgumentException("invalid page reference");
            }
            var page = book.page(owner, CampaignCommandJson.uuid(adventureId), CampaignCommandJson.uuid(campaignId), section(section), ref,
                    position(before), Integer.parseInt(limit));
            return page.isPresent() ? ResponseEntity.ok(page.get()) : error(404, "BOOK_PAGE_UNAVAILABLE");
        });
    }

    /** Answer an admitted owner, or give the fixed code of what went wrong. */
    private static ResponseEntity<?> answer(HttpServletRequest request, Function<UUID, ResponseEntity<?>> read) {
        if (!(request.getAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE) instanceof UUID owner)) {
            return error(403, "LOCAL_ADMISSION_DENIED");
        }
        try {
            return read.apply(owner);
        } catch (IllegalArgumentException malformed) {
            return error(400, "CAMPAIGN_READ_INPUT_INVALID");
        } catch (PlayPanels.ScopeUnavailable unavailable) {
            return error(404, "CAMPAIGN_SCOPE_UNAVAILABLE");
        } catch (DataAccessException | TransactionException | IllegalStateException | JacksonException failure) {
            return error(503, "CAMPAIGN_READ_STORAGE_UNAVAILABLE");
        }
    }

    private static Book.Section section(String wire) {
        return Book.Section.of(wire).orElseThrow(() -> new IllegalArgumentException("unknown section"));
    }

    /** @return a canonical positive number, or null for none */
    private static Long position(String text) {
        Long position = text == null ? null : Long.valueOf(text);
        if (position != null && !position.toString().equals(text)) {
            throw new IllegalArgumentException("noncanonical cursor");
        }
        return position;
    }

    /** @return a fixed public error code without request values or exception text */
    private static ResponseEntity<Map<String, String>> error(int status, String code) {
        return ResponseEntity.status(status).body(Map.of("code", code));
    }
}
