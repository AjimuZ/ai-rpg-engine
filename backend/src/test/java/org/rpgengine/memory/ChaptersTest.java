package org.rpgengine.memory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.memory.Chapters.Part;
import org.rpgengine.memory.Chapters.Piece;
import org.rpgengine.memory.Chapters.Span;
import org.rpgengine.memory.MemorySummaries.Kind;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.rpgengine.memory.Chapters.Form.LINE;
import static org.rpgengine.memory.Chapters.Form.WHOLE;

/** When summaries become a chapter and what a context tells of a long story (P22.13-C, ADR 0106), without a database. */
class ChaptersTest {
    private final List<Part> parts = new ArrayList<>();

    /** Six summaries fill a chapter, and what follows waits for the next one. */
    @Test
    void aChapterClosesWhenItIsFull() {
        summaries(5);
        assertEquals(0, next().size());
        summaries(1);
        assertEquals(parts, next());
        summaries(4);
        assertEquals(parts.subList(0, 6), next());
        assertEquals(0, next(told(1, 6)).size(), "four more are not enough");
    }

    /** A quest that ended closes a chapter from the third summary on, and the chapter stops there. */
    @Test
    void aChapterClosesWhereAQuestEnded() {
        summaries(1);
        ending();
        assertEquals(0, next().size(), "two summaries are no chapter");
        summaries(1);
        assertEquals(0, next().size(), "the end of the second is past");
        ending();
        assertEquals(4, next().size());
        summaries(1);
        assertEquals(4, next().size(), "without what came after it");
        parts.clear();
        summaries(3);
        ending();
        ending();
        summaries(3);
        assertEquals(5, next().size(), "the last end that fits");
    }

    /** What a correction took away is retold in the same place, whole or in two chapters of some length. */
    @Test
    void aHoleBetweenTwoChaptersIsFilled() {
        summaries(12);
        assertEquals(parts.subList(0, 6), next(told(7, 12)));
        assertEquals(parts.subList(2, 4), next(told(1, 2), told(5, 12)), "nothing can join these two");
        assertEquals(parts.subList(0, 4), next(told(8, 12)), "seven are four and three, not six and one");
        assertEquals(parts.subList(4, 7), next(told(1, 4), told(8, 12)));
    }

    /** A stretch left out after it failed counts as told, and so does a summary inside an older, longer one. */
    @Test
    void whatIsToldAlreadyIsNoPart() {
        summaries(6);
        assertEquals(0, next(new Span(1, 60)).size());
        parts.add(1, new Part(UUID.randomUUID(), 1, 5, true));
        assertEquals(6, next().size());
        assertEquals(List.of(10L, 20L, 30L, 40L, 50L, 60L), next().stream().map(Part::to).toList());
    }

    /** Ten chapters are a book, and nothing in them closes it earlier. */
    @Test
    void aBookHasTenChapters() {
        summaries(9);
        assertEquals(0, book().size());
        summaries(1);
        assertEquals(10, book().size());
        summaries(4);
        assertEquals(parts.subList(0, 6), book(told(12, 14)), "eleven between two books are six and five");
    }

    /** With room for all of it, the whole story is told. */
    @Test
    void aShortStoryIsToldWhole() {
        assertEquals(List.of(), Chapters.choose(List.of(), 1_000));
        assertEquals(List.of(WHOLE, WHOLE, WHOLE), Chapters.choose(List.of(chapter(), chapter(), summary(300)), 3_000));
        assertEquals(List.of(WHOLE, WHOLE), Chapters.choose(List.of(summary(500), summary(500)), 1_000));
    }

    /** The newest chapter stays whole, older ones become a line, and the summaries after it keep some room. */
    @Test
    void aLongStoryIsToldInLines() {
        var story = List.of(new Piece(Kind.BOOK, 100, 1_000), chapter(), chapter(), chapter(), summary(300), summary(300));
        assertEquals(List.of(LINE, LINE, LINE, WHOLE, WHOLE, WHOLE), Chapters.choose(story, 2_100));
        assertEquals(List.of(LINE, LINE, WHOLE, WHOLE, WHOLE, WHOLE), Chapters.choose(story, 3_000));
        assertEquals(Arrays.asList(null, LINE, LINE, WHOLE, null, WHOLE), Chapters.choose(story, 1_500),
                "the newest summary goes before the oldest line");
        assertEquals(Arrays.asList(LINE, LINE, LINE, WHOLE, null, null), Chapters.choose(story, 1_350));
        assertEquals(Arrays.asList(null, null, LINE, LINE, null, null), Chapters.choose(story, 250), "not even one whole");
    }

    /** The newest chapter is told whole although a book already tells it too. */
    @Test
    void theNewestChapterIsWholeBesideItsBook() {
        assertEquals(List.of(LINE, WHOLE), Chapters.choose(List.of(new Piece(Kind.BOOK, 100, 1_000), chapter()), 1_500));
    }

    private void summaries(int count) {
        for (int index = 0; index < count; index++) {
            add(false);
        }
    }

    private void ending() {
        add(true);
    }

    /** Each part tells ten events. */
    private void add(boolean ends) {
        long from = parts.isEmpty() ? 1 : parts.getLast().to() + 1;
        parts.add(new Part(UUID.randomUUID(), from, from + 9, ends));
    }

    /** What a chapter over some parts, counted from one, tells. */
    private Span told(int first, int last) {
        return new Span(parts.get(first - 1).from(), parts.get(last - 1).to());
    }

    private List<Part> next(Span... told) {
        return Chapters.next(parts, List.of(told), Kind.CHAPTER.least(), Kind.CHAPTER.most());
    }

    private List<Part> book(Span... told) {
        return Chapters.next(parts, List.of(told), Kind.BOOK.least(), Kind.BOOK.most());
    }

    private static Piece chapter() {
        return new Piece(Kind.CHAPTER, 100, 1_000);
    }

    private static Piece summary(int bytes) {
        return new Piece(Kind.CONTINUITY, 0, bytes);
    }
}
