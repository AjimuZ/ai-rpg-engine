package org.rpgengine.inference.contract;

import java.util.List;
import java.util.Objects;

/**
 * Trusted input of one chapter task (P22.13-C, docs/08 section 8): the consecutive summaries a chapter is written from, or the
 * consecutive chapters a book is written from, with the turning points of the events they tell.
 *
 * <p>The parts were written for the task's audience and are derived text. The milestones are stated from recorded events, so they win
 * where a part says otherwise. Parts may be in another language than the output, because a story keeps its summaries when it changes its
 * language.
 *
 * @param binding identity, generation, locale and glossary revisions of the task
 * @param book whether the parts are chapters and the output is a book, instead of a chapter made of summaries
 * @param parts what is retold, in the order it happened, 1..{@link #MAX_PARTS}
 * @param milestones turning points of the same events, oldest first, at most {@link #MAX_MILESTONES}
 * @param glossary selected-locale terminology
 * @param guard privileged phrases that must not appear
 */
public record ChapterContext(TaskBinding binding, boolean book, List<Part> parts, List<PublicFact> milestones,
        List<GlossaryTerm> glossary, DisclosureGuard guard) implements ContractContext {
    /** Most parts of one task: the chapters of a book. */
    public static final int MAX_PARTS = 10;
    /** Most turning points of one task. */
    public static final int MAX_MILESTONES = 24;
    /** Most glossary entries. */
    public static final int MAX_GLOSSARY = SummaryContext.MAX_GLOSSARY;

    /**
     * Freeze and bound every list.
     *
     * @throws IllegalArgumentException for out-of-bound or duplicate entries, or an identity shared between a part and a milestone
     */
    public ChapterContext {
        Objects.requireNonNull(binding, "binding");
        Objects.requireNonNull(guard, "guard");
        parts = ContextValues.distinct(parts, "parts", 1, MAX_PARTS, Part::id);
        milestones = ContextValues.distinct(milestones, "milestones", 0, MAX_MILESTONES, PublicFact::id);
        glossary = ContextValues.distinct(glossary, "glossary", 0, MAX_GLOSSARY, GlossaryTerm::termId);
        for (Part part : parts) {
            if (milestones.stream().anyMatch(milestone -> milestone.id().equals(part.id()))) {
                throw new IllegalArgumentException("part and milestone identities must be distinct");
            }
        }
    }

    /**
     * One text to retell.
     *
     * @param id short reference inside this task, for example {@code part:1}
     * @param text the summary, or the chapter with its title, at most {@link SummaryContract#MAX_SUMMARY} characters
     */
    public record Part(String id, String text) {
        /** @throws IllegalArgumentException for a malformed reference or unbounded text */
        public Part {
            ContextValues.reference(id, "part id");
            ContextValues.text(text, "part text", SummaryContract.MAX_SUMMARY);
        }
    }
}
