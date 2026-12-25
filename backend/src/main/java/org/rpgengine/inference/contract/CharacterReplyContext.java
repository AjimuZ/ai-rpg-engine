package org.rpgengine.inference.contract;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.rpgengine.inference.session.Audience;

/**
 * Trusted input of one character reply (P22.6-C, ADR 0082): what one person of the world needs to answer the words the player's
 * character just said to them, and nothing else.
 *
 * <p><b>Knowledge scope.</b> The caller supplies the person's own card, which nobody else is told; what they remember themselves; and
 * of what they know only what the player's character knows too, because everything they say reaches the player and only an event
 * teaches the player something new. The contract never filters visibility itself.
 *
 * @param binding identity, generation and locale of the task; the base revision is the commit that delivered the words
 * @param speaker who answers
 * @param listener what the player's character is called
 * @param stances the stances the engine offers, 2..{@value #MAX_STANCES}; refusing needs a boundary to hold to
 * @param heard public statements of what was said and of what came of it, every one of which the reply is about
 * @param facts the place and the time, who else is there, what is open between the two, what the speaker remembers and knows
 * @param glossary selected-locale terminology
 * @param guard phrases the player's character has not learned; never rendered
 */
public record CharacterReplyContext(TaskBinding binding, Speaker speaker, String listener, List<CharacterStance> stances,
        List<PublicFact> heard, List<PublicFact> facts, List<GlossaryTerm> glossary, DisclosureGuard guard)
        implements ContractContext {
    /** Most stances offered. */
    public static final int MAX_STANCES = 3;
    /** Most statements a reply is about. */
    public static final int MAX_HEARD = 8;
    /** Most background facts. */
    public static final int MAX_FACTS = 48;
    /** Longest text of a card. */
    public static final int MAX_TEXT = 1_000;

    /**
     * Who answers.
     *
     * @param actorId canonical identity
     * @param name what the player calls them
     * @param captive whether they are held here
     * @param role public role, or null
     * @param description public description, or null
     * @param voice how they speak, or null when the pack does not say
     * @param persona who they are inside, or null when the pack does not say
     * @param boundaries what they refuse, possibly nothing
     */
    public record Speaker(UUID actorId, String name, boolean captive, String role, String description, Voice voice,
            Persona persona, List<String> boundaries) {
        /** Require an identity and a name, and bound every text. */
        public Speaker {
            Objects.requireNonNull(actorId, "actorId");
            ContextValues.text(name, "speaker name", KnownActor.MAX_NAME);
            optional(role, "role");
            optional(description, "description");
            boundaries = texts(boundaries, "boundaries");
        }
    }

    /**
     * How somebody speaks.
     *
     * @param manner rhythm and choice of words
     * @param avoid words and phrases they never use, in the language of the reply
     * @param address Italian form of address ({@code tu}, {@code lei} or {@code voi}), or null
     * @param lines sample lines, in the language of the reply
     */
    public record Voice(String manner, List<String> avoid, String address, List<String> lines) {
        /** Bound every text. */
        public Voice {
            ContextValues.text(manner, "manner", MAX_TEXT);
            avoid = texts(avoid, "avoid");
            optional(address, "address");
            lines = texts(lines, "lines");
        }
    }

    /**
     * Who somebody is inside. The player is never told any of it, so a reply that recites one of these texts is refused.
     *
     * @param traits what they are like
     * @param values what matters to them
     * @param fears what they fear
     * @param never what they never become
     */
    public record Persona(List<String> traits, List<String> values, List<String> fears, List<String> never) {
        /** Bound every text. */
        public Persona {
            traits = texts(traits, "traits");
            values = texts(values, "values");
            fears = texts(fears, "fears");
            never = texts(never, "never");
        }
    }

    /**
     * Freeze and bound the context.
     *
     * @throws IllegalArgumentException for too few or too many entries, a stance offered twice, refusing without a boundary, or one
     *         fact identity used twice
     */
    public CharacterReplyContext {
        Objects.requireNonNull(binding, "binding");
        Objects.requireNonNull(speaker, "speaker");
        ContextValues.text(listener, "listener", KnownActor.MAX_NAME);
        stances = ContextValues.distinct(stances, "stances", 2, MAX_STANCES, stance -> stance);
        if (stances.contains(CharacterStance.REFUSING) && speaker.boundaries().isEmpty()) {
            throw new IllegalArgumentException("nobody refuses without a boundary");
        }
        heard = ContextValues.distinct(heard, "heard", 1, MAX_HEARD, PublicFact::id);
        facts = ContextValues.distinct(facts, "facts", 0, MAX_FACTS, PublicFact::id);
        glossary = List.copyOf(glossary);
        Objects.requireNonNull(guard, "guard");
        var ids = new HashSet<String>();
        heard.forEach(fact -> ids.add(fact.id()));
        if (facts.stream().anyMatch(fact -> !ids.add(fact.id()))) {
            throw new IllegalArgumentException("heard and fact identities must be distinct");
        }
    }

    /** @return the stable reference of the speaker, the subject of the task's own audience */
    public String subject() {
        return "actor:" + speaker.actorId();
    }

    /** @return the audience of the task: the speaker's, shared with nobody */
    Audience audience() {
        return Audience.character(subject());
    }

    /** Accept a missing text and bound any other. */
    private static void optional(String text, String name) {
        if (text != null) {
            ContextValues.text(text, name, MAX_TEXT);
        }
    }

    /** Freeze a list of bounded texts. */
    private static List<String> texts(List<String> texts, String name) {
        texts.forEach(text -> ContextValues.text(text, name, MAX_TEXT));
        return List.copyOf(texts);
    }
}
