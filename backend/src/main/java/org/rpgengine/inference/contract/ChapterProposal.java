package org.rpgengine.inference.contract;

/** Validated output of the chapter contract (P22.13-C). Derived text only: it never becomes a canonical fact. */
public sealed interface ChapterProposal {
    /**
     * An accepted chapter or book. That every supplied part is told is checked before it exists.
     *
     * @param title short name in the output locale
     * @param text the chapter in the output locale
     * @param line one sentence that stands for the whole once it is older
     */
    record Told(String title, String text, String line) implements ChapterProposal {
    }

    /**
     * The summarizer declined; nothing is stored.
     *
     * @param reasonCode {@code missing-information} or {@code out-of-scope}
     */
    record CannotTell(String reasonCode) implements ChapterProposal {
    }
}
