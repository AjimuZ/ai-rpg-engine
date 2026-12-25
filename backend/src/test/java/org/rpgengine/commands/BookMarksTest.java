package org.rpgengine.commands;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.identity.LocalHttpAdmission;
import org.rpgengine.knowledge.KnowledgeChange;
import org.rpgengine.knowledge.KnowledgeChange.Acquisition;
import org.rpgengine.knowledge.KnowledgeChange.Disclosure;
import org.rpgengine.knowledge.KnowledgeChange.Predicate;
import org.rpgengine.knowledge.KnowledgeChange.Stance;
import org.rpgengine.knowledge.KnowledgeChange.Truth;
import org.rpgengine.narration.SharedNotes;
import org.rpgengine.panels.Book;
import org.rpgengine.panels.Book.Section;
import org.rpgengine.panels.BookController;
import org.rpgengine.panels.BookMarks;
import org.rpgengine.panels.BookMarks.Mark;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real PostgreSQL acceptance of what the player keeps beside the in-game book (P22.9-C, ADR 0090): what is new since a page was last read,
 * bookmarks, and notes, of which only a shared one reaches the narrator and none reaches the world.
 */
@SpringBootTest
class BookMarksTest extends NarrationCampaign {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final List<String> WORLD = List.of("campaign", "campaign_event", "operation_journal", "canonical_outbox", "actor",
            "knowledge_claim", "knowledge_belief", "relationship_change", "campaign_stream_message");
    @Autowired private Book book;
    @Autowired private BookMarks marks;
    @Autowired private BookController controller;

    /** Construct the injected fixture; missing database infrastructure fails startup. */
    BookMarksTest() { }

    /** A line is new until its page is read, and again only when the character learns something more of it, not when they come back. */
    @Test
    void aLineIsNewUntilItIsReadAndAgainWhenMoreIsKnown() {
        assertTrue(entry(Section.PLACES, "grove").fresh(), "never read");
        assertNull(page(Section.PLACES, "grove").seen());
        opened(Section.PLACES, "grove");
        assertFalse(entry(Section.PLACES, "grove").fresh());

        execute(new TypedCommand.Move("grove"));
        assertTrue(entry(Section.PLACES, "grove").fresh(), "the first arrival");
        long read = revision();
        opened(Section.PLACES, "grove");
        assertEquals(read, page(Section.PLACES, "grove").seen());
        execute(new TypedCommand.Move("trailhead"));
        execute(new TypedCommand.Move("grove"));
        assertFalse(entry(Section.PLACES, "grove").fresh(), "coming back tells nothing new");
        assertTrue(page(Section.PLACES, "grove").events().stream().anyMatch(event -> event.stateRevision() > read),
                "and the page still says which events are later than the last reading");

        learn("location:grove", "The waystone hums at night.");
        assertTrue(entry(Section.PLACES, "grove").fresh(), "a statement about it");
        assertTrue(index(Section.TALES).entries().getFirst().fresh(), "and the statement itself");
    }

    /** A section can be marked as read as a whole, which covers what is known by then and nothing later. */
    @Test
    void aWholeSectionCanBeMarkedAsRead() {
        execute(new TypedCommand.Speak(world.warden(), "Good morning"));
        var before = index(Section.PLACES);
        assertEquals(before.total(), before.fresh());
        opened(Section.PLACES, null);
        assertEquals(0, index(Section.PLACES).fresh());
        assertEquals(index(Section.PEOPLE).total(), index(Section.PEOPLE).fresh(), "another section is another matter");
        execute(new TypedCommand.Move("grove"));
        assertTrue(entry(Section.PLACES, "grove").fresh());

        assertNull(index(Section.CHRONICLE).seen());
        assertNull(index(Section.CHRONICLE).fresh());
        opened(Section.CHRONICLE, null);
        assertEquals(revision(), index(Section.CHRONICLE).seen());
    }

    /** Reading an older state later takes nothing back, and nobody can have read the future. */
    @Test
    void readingNeverGoesBack() {
        execute(new TypedCommand.Wait(60));
        long now = revision();
        assertEquals(now, open(Section.PLACES, "trailhead", now).orElseThrow());
        assertEquals(now, open(Section.PLACES, "trailhead", 0).orElseThrow());
        assertThrows(IllegalArgumentException.class, () -> open(Section.PLACES, "trailhead", now + 1));
        assertThrows(IllegalArgumentException.class, () -> open(Section.CHRONICLE, "1", now));
        assertTrue(open(Section.PEOPLE, world.lurker().toString(), now).isEmpty(), "somebody the character does not know of");
        assertThrows(org.rpgengine.panels.PlayPanels.ScopeUnavailable.class,
                () -> marks.opened(UUID.randomUUID(), world.adventure(), world.campaign(), Section.PLACES, null, 0));
    }

    /** Bookmarks come first, a note keeps its lines, and none of it touches the world. */
    @Test
    void bookmarksAndNotesStayBesideTheWorld() {
        execute(new TypedCommand.Wait(60));
        var before = tables();
        assertEquals("trailhead", index(Section.PLACES).entries().getFirst().ref());
        var kept = mark(Section.PLACES, "grove", new Mark(true, "  Look under the stone.\r\nTwice. ", false, 0));
        assertEquals(new Mark(true, "Look under the stone.\nTwice.", false, 1), kept);
        assertEquals(kept, page(Section.PLACES, "grove").mark());
        assertEquals("grove", index(Section.PLACES).entries().getFirst().ref());
        assertTrue(entry(Section.PLACES, "grove").pinned());
        assertTrue(entry(Section.PLACES, "grove").fresh(), "a note is no reading");
        opened(Section.PLACES, "grove");
        assertEquals(kept, page(Section.PLACES, "grove").mark(), "and reading leaves the note alone");
        assertEquals(new Mark(false, null, false, 2), mark(Section.PLACES, "grove", new Mark(false, " \n ", false, 1)));
        assertEquals(before, tables(), "the player's marks are no part of the world");
        assertNull(page(Section.CHRONICLE, Long.toString(index(Section.CHRONICLE).events().getFirst().sequence())).mark());
    }

    /** An older page cannot overwrite a newer note, and repeating a request whose reply was lost is harmless. */
    @Test
    void anOldPageDoesNotOverwriteANewerNote() {
        var first = new Mark(false, "Ask about the oil.", false, 0);
        assertEquals(1, mark(Section.PLACES, "trailhead", first).version());
        assertEquals(1, mark(Section.PLACES, "trailhead", first).version(), "the same words again");
        assertThrows(BookMarks.Changed.class, () -> mark(Section.PLACES, "trailhead", new Mark(true, null, false, 0)));
        assertEquals("Ask about the oil.", page(Section.PLACES, "trailhead").mark().note());
    }

    /** What cannot be a mark is refused before anything is stored. */
    @Test
    void whatCannotBeAMarkIsRefused() {
        for (Mark wrong : List.of(new Mark(false, "x".repeat(BookMarks.MAX_NOTE + 1), false, 0), new Mark(false, "bell\u0007", false, 0),
                new Mark(false, null, true, 0), new Mark(false, "x".repeat(SharedNotes.MAX_TEXT + 1), true, 0))) {
            assertThrows(IllegalArgumentException.class, () -> mark(Section.PLACES, "trailhead", wrong));
        }
        assertThrows(IllegalArgumentException.class, () -> mark(Section.CHRONICLE, "1", new Mark(true, null, false, 0)));
        assertTrue(marks.mark(world.owner(), world.adventure(), world.campaign(), Section.PEOPLE, world.lurker().toString(),
                new Mark(true, null, false, 0)).isEmpty(), "a page the character does not have");
        assertEquals(0, jdbc.queryForObject("select count(*) from book_page_mark", Integer.class));
    }

    /** The narrator is told a shared note as an opinion under the name the character knows, and never one that was not shared. */
    @Test
    void onlyASharedNoteReachesTheNarrator() {
        execute(new TypedCommand.Speak(world.warden(), "Good morning"));
        String warden = world.warden().toString();
        mark(Section.PLACES, "trailhead", new Mark(true, "Nobody must read this.", false, 0));
        mark(Section.PEOPLE, warden, new Mark(false, "Hides something\nabout the lantern.", true, 0));
        var told = facts(narrated(execute(new TypedCommand.Wait(60)))).stream().filter(fact -> fact.startsWith("note.")).toList();
        assertEquals(List.of("note.1|Opinion of the player, not an established fact, about Warden: \"Hides something about the lantern.\""),
                told);
        assertFalse(facts(narrated(execute(new TypedCommand.Wait(60)))).toString().contains("Nobody must read this"));

        mark(Section.PEOPLE, warden, new Mark(false, "Hides something\nabout the lantern.", false, 1));
        assertTrue(facts(narrated(execute(new TypedCommand.Wait(60)))).stream().noneMatch(fact -> fact.startsWith("note.")),
                "a note taken back is told no more");
    }

    /** One campaign shares a few notes; one more is refused until another is taken back. */
    @Test
    void onlyAFewNotesAreShared() {
        for (int number = 0; number <= SharedNotes.MAX; number++) {
            learn("location:trailhead", "Rumor " + number);
        }
        var tales = index(Section.TALES).entries().stream().map(Book.Entry::ref).toList();
        for (String tale : tales.subList(0, SharedNotes.MAX)) {
            mark(Section.TALES, tale, new Mark(false, "Doubtful.", true, 0));
        }
        String last = tales.getLast();
        assertThrows(BookMarks.Full.class, () -> mark(Section.TALES, last, new Mark(false, "Doubtful.", true, 0)));
        assertEquals(1, mark(Section.TALES, last, new Mark(false, "Doubtful.", false, 0)).version(), "keeping it private is possible");
        assertEquals(2, mark(Section.TALES, tales.getFirst(), new Mark(false, "Certain.", true, 1)).version(), "so is changing a shared one");
        mark(Section.TALES, tales.getFirst(), new Mark(false, "Certain.", false, 2));
        assertTrue(mark(Section.TALES, last, new Mark(false, "Doubtful.", true, 1)).shared());
    }

    /** The two writes answer with fixed codes and take exactly their documented members. */
    @Test
    void theWritesAnswerWithFixedCodes() {
        assertEquals(Map.of("seen", 0L), opened("places", "{\"ref\":\"trailhead\",\"revision\":0}").getBody());
        assertEquals(Map.of("seen", 0L), opened("chronicle", "{\"ref\":null,\"revision\":0}").getBody());
        var stored = marked("{\"ref\":\"trailhead\",\"pinned\":true,\"note\":null,\"shared\":false,\"version\":0}");
        assertEquals(200, stored.getStatusCode().value());
        assertEquals(new Mark(true, null, false, 1), stored.getBody());
        refused(409, "BOOK_MARK_CHANGED", marked("{\"ref\":\"trailhead\",\"pinned\":false,\"note\":null,\"shared\":false,\"version\":0}"));
        refused(404, "BOOK_PAGE_UNAVAILABLE", marked("{\"ref\":\"nowhere\",\"pinned\":true,\"note\":null,\"shared\":false,\"version\":0}"));
        refused(404, "BOOK_PAGE_UNAVAILABLE", opened("places", "{\"ref\":\"nowhere\",\"revision\":0}"));
        for (String body : List.of("", "[]", "{\"ref\":\"trailhead\"}", "{\"ref\":\"trailhead\",\"revision\":-1}",
                "{\"ref\":\"trailhead\",\"revision\":0.5}", "{\"ref\":\" \",\"revision\":0}", "{\"ref\":\"trailhead\",\"revision\":0,\"x\":1}",
                "{\"ref\":\"trailhead\",\"ref\":\"grove\",\"revision\":0}", "{\"ref\":\"trailhead\",\"revision\":99999999999999999999}")) {
            refused(400, "CAMPAIGN_READ_INPUT_INVALID", opened("places", body));
        }
        refused(400, "CAMPAIGN_READ_INPUT_INVALID", marked("{\"ref\":\"trailhead\",\"pinned\":\"yes\",\"note\":null,\"shared\":false,"
                + "\"version\":1}"));
        refused(413, "COMMAND_BODY_TOO_LARGE", marked("{\"ref\":\"trailhead\",\"pinned\":true,\"note\":\"" + "x".repeat(20_000) + "\"}"));
        refused(403, "LOCAL_ADMISSION_DENIED", controller.mark(new MockHttpServletRequest(), world.campaign().toString(), "places",
                world.adventure().toString()));
    }

    // --- helpers -------------------------------------------------------------------------------------------

    private static void refused(int status, String code, ResponseEntity<?> answer) {
        assertEquals(status, answer.getStatusCode().value(), code);
        assertEquals(Map.of("code", code), answer.getBody());
    }

    private ResponseEntity<?> opened(String section, String body) {
        return controller.opened(request(body), world.campaign().toString(), section, world.adventure().toString());
    }

    private ResponseEntity<?> marked(String body) {
        return controller.mark(request(body), world.campaign().toString(), "places", world.adventure().toString());
    }

    private MockHttpServletRequest request(String body) {
        var request = new MockHttpServletRequest();
        request.setAttribute(LocalHttpAdmission.OWNER_ATTRIBUTE, world.owner());
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        return request;
    }

    private java.util.OptionalLong open(Section section, String ref, long revision) {
        return marks.opened(world.owner(), world.adventure(), world.campaign(), section, ref, revision);
    }

    private void opened(Section section, String ref) {
        assertEquals(revision(), open(section, ref, revision()).orElseThrow());
    }

    private Mark mark(Section section, String ref, Mark wanted) {
        return marks.mark(world.owner(), world.adventure(), world.campaign(), section, ref, wanted).orElseThrow();
    }

    private Book.Index index(Section section) {
        return book.index(world.owner(), world.adventure(), world.campaign(), section, null, null, Book.MAX_PART);
    }

    private Book.Page page(Section section, String ref) {
        return book.page(world.owner(), world.adventure(), world.campaign(), section, ref, null, Book.MAX_PART).orElseThrow();
    }

    private Book.Entry entry(Section section, String ref) {
        return index(section).entries().stream().filter(entry -> entry.ref().equals(ref)).findFirst().orElseThrow();
    }

    /** Let the character learn one statement, in one commit for the statement and one for the belief. */
    private void learn(String subject, String statement) {
        UUID claim = UUID.randomUUID();
        internal(new KnowledgeChange.Claim(claim, subject, Predicate.STATEMENT, null, null, null, statement, "en", Disclosure.HOLDERS,
                Truth.TRUE, null, 0));
        internal(new KnowledgeChange.Belief(UUID.randomUUID(), world.player(), claim, Stance.RUMORED, Acquisition.TOLD, world.warden(), null,
                null, 0));
    }

    private Map<String, List<String>> tables() {
        var rows = new java.util.LinkedHashMap<String, List<String>>();
        for (String table : WORLD) {
            rows.put(table, jdbc.queryForList("select to_jsonb(t)::text from " + table + " t order by 1", String.class));
        }
        return rows;
    }
}
