package org.rpgengine.panels;

import java.io.IOException;
import java.math.BigInteger;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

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
import tools.jackson.core.JacksonException;

/**
 * Owner HTTP adapter of the in-game book (P22.9, docs/13, "P22.9 in-game book"):
 * <ul>
 *   <li>{@code GET /api/v1/campaigns/{campaignId}/book/{section}?adventureId=...&q=...&cursor=...&limit=...} reads one part of an
 *       index;</li>
 *   <li>{@code GET /api/v1/campaigns/{campaignId}/book/chronicle/turning-points?adventureId=...&q=...&cursor=...&limit=...} reads one
 *       part of the chronicle with the turning points of the story alone;</li>
 *   <li>{@code GET /api/v1/campaigns/{campaignId}/book/{section}/page?adventureId=...&ref=...&before=...&limit=...} reads one page;</li>
 *   <li>{@code POST /api/v1/campaigns/{campaignId}/book/{section}/opened?adventureId=...} records how far the player has read;</li>
 *   <li>{@code POST /api/v1/campaigns/{campaignId}/book/{section}/mark?adventureId=...} replaces the bookmark and the note of a page.</li>
 * </ul>
 * {@code section} is the public spelling of a {@link Book.Section}. Local admission (owner, Host and Origin checks, session cookie) is
 * enforced by {@link LocalHttpAdmission}; a GET needs no CSRF token, a POST does, and every response is {@code no-store} through that
 * filter.
 *
 * <p>Responses: 200 with {@link Book.Index} or {@link Book.Page}; 400 {@code CAMPAIGN_READ_INPUT_INVALID} for an unknown section, a
 * missing or noncanonical identity, an invalid cursor or limit, a missing or overlong {@code ref} or an overlong search; 404
 * {@code CAMPAIGN_SCOPE_UNAVAILABLE} for a missing, foreign or mismatched campaign; 404 {@code BOOK_PAGE_UNAVAILABLE} for a page the
 * character has none of, which never says whether such a thing exists; 503 {@code CAMPAIGN_READ_STORAGE_UNAVAILABLE} for storage
 * failures; 403 {@code LOCAL_ADMISSION_DENIED}. Reading the book never advances time, writes a row or starts work.
 *
 * <p>The two writes ({@link BookMarks}) change nothing in the world and can be repeated. They use the same codes, and 409
 * {@code BOOK_MARK_CHANGED} for a mark that is no longer the one the caller has read, 409 {@code BOOK_NOTES_FULL} for one shared note too
 * many, and 413 {@code COMMAND_BODY_TOO_LARGE}. No error repeats a note.
 */
@RestController
public class BookController {
    /** Longest reference of a page: two content identities with their pack. */
    private static final int MAX_REF = 600;
    /** Largest accepted request body: a reference and a note whose characters are all escaped. */
    static final int MAX_BYTES = 6 * (MAX_REF + BookMarks.MAX_NOTE) + 256;
    private final Book book;
    private final BookMarks marks;
    private final PackTextParser parser = new PackTextParser();

    /**
     * @param book the book; a missing bean fails startup
     * @param marks what the player keeps beside it
     */
    public BookController(Book book, BookMarks marks) {
        this.book = Objects.requireNonNull(book, "book");
        this.marks = Objects.requireNonNull(marks, "marks");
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
     * Read one part of the turning points of the story.
     *
     * @param request admitted HTTP request with the owner attribute
     * @param campaignId canonical campaign UUID
     * @param adventureId canonical adventure UUID that must own the campaign
     * @param q words to search for; absent lists everything
     * @param cursor {@code next} of the part before; absent starts with the newest
     * @param limit most events
     * @return the part, in the form of the chronicle's index, or a fixed error code
     */
    @GetMapping("/api/v1/campaigns/{campaignId}/book/chronicle/turning-points")
    public ResponseEntity<?> turningPoints(HttpServletRequest request, @PathVariable String campaignId,
            @RequestParam(required = false) String adventureId, @RequestParam(required = false) String q,
            @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "" + Book.DEFAULT_PART) String limit) {
        return answer(request, owner -> ResponseEntity.ok(book.turningPoints(owner, CampaignCommandJson.uuid(adventureId),
                CampaignCommandJson.uuid(campaignId), q, position(cursor), Integer.parseInt(limit))));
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
            var page = book.page(owner, CampaignCommandJson.uuid(adventureId), CampaignCommandJson.uuid(campaignId), section(section),
                    reference(ref), position(before), Integer.parseInt(limit));
            return page.isPresent() ? ResponseEntity.ok(page.get()) : error(404, "BOOK_PAGE_UNAVAILABLE");
        });
    }

    /**
     * Record how far the player has read. The body is exactly {@code {"ref": ..., "revision": ...}}, where {@code ref} is null for the
     * whole section, which marks everything in it as read, and {@code revision} is the {@code stateRevision} of what was shown.
     *
     * @param request admitted HTTP request with the owner attribute and the JSON body
     * @param campaignId canonical campaign UUID
     * @param section public spelling of a section
     * @param adventureId canonical adventure UUID that must own the campaign
     * @return 200 {@code {"seen": revision}} with how far it now counts as read, or a fixed error code
     */
    @PostMapping("/api/v1/campaigns/{campaignId}/book/{section}/opened")
    public ResponseEntity<?> opened(HttpServletRequest request, @PathVariable String campaignId, @PathVariable String section,
            @RequestParam(required = false) String adventureId) {
        return answer(request, owner -> {
            var body = body(request, Set.of("ref", "revision"));
            var seen = marks.opened(owner, CampaignCommandJson.uuid(adventureId), CampaignCommandJson.uuid(campaignId), section(section),
                    body.get("ref") == null ? null : reference(body.get("ref")), number(body.get("revision")));
            return seen.isPresent() ? ResponseEntity.ok(Map.of("seen", seen.getAsLong())) : error(404, "BOOK_PAGE_UNAVAILABLE");
        });
    }

    /**
     * Replace the bookmark and the note of a page. The body is exactly {@code {"ref", "pinned", "note", "shared", "version"}}, where
     * {@code note} is null or text and {@code version} is the one of the mark the caller has read.
     *
     * @param request admitted HTTP request with the owner attribute and the JSON body
     * @param campaignId canonical campaign UUID
     * @param section public spelling of a section other than the chronicle
     * @param adventureId canonical adventure UUID that must own the campaign
     * @return 200 with the {@link BookMarks.Mark} the page has now, or a fixed error code
     */
    @PostMapping("/api/v1/campaigns/{campaignId}/book/{section}/mark")
    public ResponseEntity<?> mark(HttpServletRequest request, @PathVariable String campaignId, @PathVariable String section,
            @RequestParam(required = false) String adventureId) {
        return answer(request, owner -> {
            var body = body(request, Set.of("ref", "pinned", "note", "shared", "version"));
            if (!(body.get("pinned") instanceof Boolean pinned) || !(body.get("shared") instanceof Boolean shared)
                    || body.get("note") != null && !(body.get("note") instanceof String)) {
                throw new IllegalArgumentException("invalid mark");
            }
            try {
                var mark = marks.mark(owner, CampaignCommandJson.uuid(adventureId), CampaignCommandJson.uuid(campaignId), section(section),
                        reference(body.get("ref")), new BookMarks.Mark(pinned, (String) body.get("note"), shared,
                                number(body.get("version"))));
                return mark.isPresent() ? ResponseEntity.ok(mark.get()) : error(404, "BOOK_PAGE_UNAVAILABLE");
            } catch (BookMarks.Changed changed) {
                return error(409, "BOOK_MARK_CHANGED");
            } catch (BookMarks.Full full) {
                return error(409, "BOOK_NOTES_FULL");
            }
        });
    }

    /** Decode a body with exactly these members. The shared parser refuses repeated keys, invalid UTF-8 and deep nesting. */
    private Map<?, ?> body(HttpServletRequest request, Set<String> members) {
        byte[] bytes;
        try {
            bytes = request.getInputStream().readNBytes(MAX_BYTES + 1);
        } catch (IOException lost) {
            throw new IllegalArgumentException("the body did not arrive", lost);
        }
        if (bytes.length > MAX_BYTES) {
            throw new TooLarge();
        }
        // The fixed file name selects JSON; YAML is never accepted on the wire.
        if (parser.parse("book-mark.json", bytes).value() instanceof Map<?, ?> root && root.keySet().equals(members)) {
            return root;
        }
        throw new IllegalArgumentException("unexpected members");
    }

    /** The body is larger than any valid one; nothing of it was decoded. */
    private static final class TooLarge extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    /** @return a whole number that is not negative */
    private static long number(Object value) {
        if (value instanceof BigInteger number && number.signum() >= 0 && number.bitLength() < Long.SIZE) {
            return number.longValue();
        }
        throw new IllegalArgumentException("not a revision or version");
    }

    /** @return a reference that can name a page */
    private static String reference(Object value) {
        if (value instanceof String ref && !ref.isBlank() && ref.length() <= MAX_REF) {
            return ref;
        }
        throw new IllegalArgumentException("invalid page reference");
    }

    /** Answer an admitted owner, or give the fixed code of what went wrong. */
    private static ResponseEntity<?> answer(HttpServletRequest request, Function<UUID, ResponseEntity<?>> read) {
        if (!(request.getAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE) instanceof UUID owner)) {
            return error(403, "LOCAL_ADMISSION_DENIED");
        }
        try {
            return read.apply(owner);
        } catch (TooLarge large) {
            return error(413, "COMMAND_BODY_TOO_LARGE");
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
