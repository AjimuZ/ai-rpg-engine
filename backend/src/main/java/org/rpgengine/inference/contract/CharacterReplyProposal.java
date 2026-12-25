package org.rpgengine.inference.contract;

import java.util.List;
import java.util.Objects;

/**
 * Typed result of the character-reply contract (P22.6-C): presentation text only. Nothing in it can give, promise, teach or change
 * anything, and who speaks comes from the trusted context, never from the output.
 */
public sealed interface CharacterReplyProposal {
    /**
     * A validated reply.
     *
     * @param stance the offered stance it takes
     * @param reaction one short description of what can be seen of the speaker, or null
     * @param speech the speaker's own words, or null when they only react
     * @param references cited identities; everything that was heard is among them
     * @param suggestions zero to {@value CharacterReplyContract#MAX_SUGGESTIONS} things the player's character might answer
     */
    record Replied(CharacterStance stance, String reaction, String speech, List<String> references, List<Suggestion> suggestions)
            implements CharacterReplyProposal {
        /** Require words or a reaction and freeze the lists. */
        public Replied {
            Objects.requireNonNull(stance, "stance");
            if (speech == null && reaction == null) {
                throw new IllegalArgumentException("a reply has words or a reaction");
            }
            references = List.copyOf(references);
            suggestions = List.copyOf(suggestions);
        }
    }

    /**
     * One editable answer. Choosing it only fills the composer.
     *
     * @param question whether it asks something
     * @param label short label
     * @param draftText editable words of the player's character
     */
    record Suggestion(boolean question, String label, String draftText) {
        /** Require both texts. */
        public Suggestion {
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(draftText, "draftText");
        }
    }

    /**
     * The runtime declined to answer within the rules.
     *
     * @param reasonCode {@code missing-information} or {@code out-of-scope}
     */
    record CannotReply(String reasonCode) implements CharacterReplyProposal {
        /** Require the reason. */
        public CannotReply {
            Objects.requireNonNull(reasonCode, "reasonCode");
        }
    }
}
