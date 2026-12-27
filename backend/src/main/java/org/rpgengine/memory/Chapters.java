package org.rpgengine.memory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import org.rpgengine.memory.MemorySummaries.Kind;

/**
 * When summaries are retold as a chapter and chapters as a book, and how much of all of them a context tells (P22.13-C, ADR 0106).
 * Pure: no storage and no clock, so the same story always gives the same answer.
 */
final class Chapters {
    private Chapters() {
    }

    /**
     * A usable text that may become a part of a longer one.
     *
     * @param id stored summary or chapter
     * @param from first event it tells
     * @param to last event it tells
     * @param ends whether something ended in it that ends a chapter
     */
    record Part(UUID id, long from, long to, boolean ends) {
    }

    /** A stretch of events that needs no longer text now, because one tells it or because that failed too often. */
    record Span(long from, long to) {
        /** @return whether a part lies in this stretch */
        boolean holds(Part part) {
            return from <= part.from() && to >= part.to();
        }
    }

    /**
     * The parts that are retold next: the first consecutive ones no longer text tells, as far as {@link #due} says.
     *
     * @param parts usable parts by their first event, of those that begin together the longest first
     * @param told stretches that need nothing now
     * @param least fewest parts of a text that closes early
     * @param most most parts of a text
     * @return the parts, empty when nothing is due
     */
    static List<Part> next(List<Part> parts, List<Span> told, int least, int most) {
        var run = new ArrayList<Part>();
        boolean closed = false;
        long reached = 0;
        for (Part part : parts) {
            if (part.to() <= reached) {
                // Playthroughs older than P22.13-B can have two summaries of the same events.
                continue;
            }
            reached = part.to();
            if (told.stream().noneMatch(span -> span.holds(part))) {
                run.add(part);
            } else if (!run.isEmpty()) {
                closed = true;
                break;
            }
        }
        return List.copyOf(run.subList(0, due(run, closed, least, most)));
    }

    /**
     * How many parts the next longer text retells.
     *
     * @param run consecutive parts no longer text tells
     * @param closed whether a later stretch is already told, so that no part can join these
     * @param least fewest parts of a text that closes early
     * @param most most parts of a text
     * @return a closed run whole when it fits, and otherwise so many that the rest is no scrap; for an open one up to the last part in
     *         which something ended, else {@code most}, else 0 while there are fewer
     */
    private static int due(List<Part> run, boolean closed, int least, int most) {
        int size = run.size();
        if (closed) {
            return size <= most ? size : Math.min(most, size - least);
        }
        for (int taken = Math.min(size, most); taken >= least; taken--) {
            if (run.get(taken - 1).ends()) {
                return taken;
            }
        }
        return size >= most ? most : 0;
    }

    /** How a context tells one text of the story. */
    enum Form {
        /** Its title and one sentence; summaries have none. */
        LINE,
        /** All of it. */
        WHOLE
    }

    /**
     * A text of the story with what it costs.
     *
     * @param kind summary, chapter or book
     * @param line UTF-8 bytes of its line; ignored for a summary
     * @param whole UTF-8 bytes of all of it
     */
    record Piece(Kind kind, int line, int whole) {
    }

    /**
     * Choose how the texts of a story are told when there is not room for all of them. The newest chapter is told whole. Half of what
     * is left may go to the lines of the others, so that the summaries no chapter tells yet have room too; then come the lines that did
     * not fit, and what still remains makes the newest lines whole. Always the newest first, and each step stops at the first that does
     * not fit.
     *
     * @param pieces the texts, oldest first
     * @param most bytes they may take together
     * @return for each text its form, or null when it is left out
     */
    static List<Form> choose(List<Piece> pieces, int most) {
        var forms = new Form[pieces.size()];
        int left = most;
        for (int index = forms.length - 1; index >= 0; index--) {
            if (pieces.get(index).kind() == Kind.CHAPTER) {
                if (pieces.get(index).whole() <= left) {
                    forms[index] = Form.WHOLE;
                    left -= pieces.get(index).whole();
                }
                break;
            }
        }
        left -= lines(pieces, forms, left / 2);
        for (int index = forms.length - 1; index >= 0; index--) {
            Piece piece = pieces.get(index);
            if (piece.kind() == Kind.CONTINUITY) {
                if (piece.whole() > left) {
                    break;
                }
                forms[index] = Form.WHOLE;
                left -= piece.whole();
            }
        }
        left -= lines(pieces, forms, left);
        for (int index = forms.length - 1; index >= 0; index--) {
            if (forms[index] == Form.LINE) {
                int more = pieces.get(index).whole() - pieces.get(index).line();
                if (more > left) {
                    break;
                }
                forms[index] = Form.WHOLE;
                left -= more;
            }
        }
        return Collections.unmodifiableList(Arrays.asList(forms));
    }

    /** Tell chapters and books that have no form yet in one line, the newest first; returns the bytes used. */
    private static int lines(List<Piece> pieces, Form[] forms, int room) {
        int used = 0;
        for (int index = forms.length - 1; index >= 0; index--) {
            Piece piece = pieces.get(index);
            if (forms[index] == null && piece.kind() != Kind.CONTINUITY) {
                if (used + piece.line() > room) {
                    break;
                }
                forms[index] = Form.LINE;
                used += piece.line();
            }
        }
        return used;
    }
}
