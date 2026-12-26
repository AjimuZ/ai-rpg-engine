package org.rpgengine.inference.contract;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.rpgengine.inference.session.Audience;

/**
 * Character-reply contract, version 1 (P22.6-C, ADR 0082, docs/21 section 15g): one person answers the words the player's character
 * said to them, from their own card, memories and knowledge.
 *
 * <p>The task runs in the player-facing {@code character-voice} role and the speaker's own audience ({@code character:<subject>}), so
 * the answer shares no runtime conversation with the public narrator or with anybody else. It takes the place of the narration of the
 * same operation.
 *
 * <p>A {@code proposed} output is accepted only when all of these hold:
 * <ul>
 *   <li>Bounds: {@code speech} of at most {@link #MAX_SPEECH} characters and {@code reaction} of at most {@link #MAX_REACTION}, at least
 *       one of them present, plain text only.</li>
 *   <li>Stance: the one it takes was offered ({@code stance-not-offered}).</li>
 *   <li>Grounding: every reference is a supplied identity ({@code unknown-reference}), everything heard is cited
 *       ({@code event-not-narrated}), and every number already occurs in supplied text ({@code unsupported-number}).</li>
 *   <li>Voice: the speech has none of the words the speaker never uses ({@code avoided-word}).</li>
 *   <li>Scope: no phrase the player's character has not learned, and no text of the persona word for word ({@code scope-leak});
 *       glossary and language checks as for narration.</li>
 * </ul>
 * There is no field for a gift, a promise, a fact taught or any other effect: those are the committed events the reply cites. That
 * free words imply one is beyond these mechanical checks and remains a human-rubric evaluation (docs/21 section 13).
 */
public final class CharacterReplyContract implements TaskContract<CharacterReplyContext, CharacterReplyProposal> {
    /** Classpath resource of the output schema. */
    static final String SCHEMA_RESOURCE = "/ai-contract/1/character-reply.schema.json";
    /** Ordered body fields; the schema drift test compares them with the bundled schema. */
    static final List<String> BODY_FIELDS = List.of("stance", "reaction", "speech", "references", "suggestions", "reasonCode");
    /** Ordered suggestion fields. */
    static final List<String> SUGGESTION_FIELDS = List.of("kind", "label", "draftText");
    static final Set<String> STATUSES = Set.of("proposed", "cannot-complete");
    static final Set<String> REASONS = Set.of("missing-information", "out-of-scope");
    static final Set<String> SUGGESTION_KINDS = Set.of("reply", "question");
    /** Longest speech: a few sentences, and room for a fact of the pack in the speaker's own words. */
    static final int MAX_SPEECH = 900;
    /** Longest reaction. */
    static final int MAX_REACTION = 300;
    /** Most cited identities. */
    static final int MAX_REFERENCES = 16;
    /** Most suggestions. */
    static final int MAX_SUGGESTIONS = 3;
    /** Longest suggestion label. */
    static final int MAX_LABEL = 80;
    /** Longest suggested words. */
    static final int MAX_DRAFT = 500;
    /** Shortest text of the persona whose repetition is refused; a shorter one is an ordinary phrase. */
    static final int MIN_RECITED = 12;

    static final String TASK_INSTRUCTION = """
            Task: character reply. Answer as CONTEXT.speaker, and only as this person, the words CONTEXT.listener has just said to \
            them. CONTEXT.heard holds those words and what came of them: it is final, the reply is about it, and references cites \
            every id of it. \
            Take one stance of CONTEXT.stances and let it be felt without naming it: warm is closer than usual; plain is this \
            person's ordinary manner; guarded says little and keeps a distance; cold shows that something is wrong between them; \
            refusing holds to one of speaker.boundaries whatever is offered, and fits only when the words ask for what it excludes. \
            speech is this person's own words, usually one to three sentences: speaker.voice says how they sound, none of its avoid \
            words may appear, and its lines are samples that are never repeated. reaction is one short description of what can be \
            seen of them. Give one or both. speaker.persona is who they are inside: let it decide what they say and hold back, and \
            never state it. Texts of the card may be in another language: never copy them. \
            An entry of heard that says somebody tells something is this person's answer: say it here in their own way, with nothing \
            added and nothing left out. A rumor is something they only heard: keep it uncertain, and never say whether it is true. \
            An entry that says a name is learned means that it is given in this answer. \
            Facts whose id starts with memory. or recent. are what this person remembers of earlier days and of the moments just \
            before, and those that start with belief. are what they know. They have no other memory of CONTEXT.listener, unless \
            memory.more says so. Asked about something CONTEXT does not contain, they do not invent it, confirm it or deny it: they \
            say in their own way that they cannot or will not say. Somebody who stands under a description is called by it: never \
            make a name up. \
            When scene.moment says that a scene waits for CONTEXT.listener to decide, this person may speak of it and leaves the decision \
            to them: they never take it for them and never say what would come of it. \
            Words are a promise only when an entry says so: never let anybody make, keep or break another one. This \
            person courts, flirts or speaks of love only when a fact says that there is something between them and CONTEXT.listener, \
            tenderly and never explicitly; to words of love without it they kindly say neither yes nor no. Give nothing, change \
            nothing, let nothing else happen, never speak or decide for CONTEXT.listener, and use only numbers present in CONTEXT. \
            Optionally add up to three short editable suggestions of what CONTEXT.listener might answer, a reply or a question. \
            If no reply fits these rules, return cannot-complete with a reasonCode and every other field null or empty.""";

    private final String schema = ContractEnvelope.resource(SCHEMA_RESOURCE);
    private final String templateHash = ContractEnvelope.sha256(ContractEnvelope.SHARED_INSTRUCTION + "\n"
            + TASK_INSTRUCTION + "\n" + schema);

    /** Load the bundled schema; fails at construction when it is missing from the package. */
    public CharacterReplyContract() {
    }

    /** @return {@link TaskKind#CHARACTER_REPLY} */
    @Override
    public TaskKind kind() {
        return TaskKind.CHARACTER_REPLY;
    }

    /** @return the speaker's audience, {@code character:<subject>} */
    @Override
    public Audience audience(CharacterReplyContext context) {
        return context.audience();
    }

    /** @return the bundled character-reply schema text */
    @Override
    public String outputSchema() {
        return schema;
    }

    /** @return SHA-256 of the shared instruction, task instruction and schema */
    @Override
    public String templateHash() {
        return templateHash;
    }

    /** {@inheritDoc} */
    @Override
    public RenderedTask render(CharacterReplyContext context, List<ContractViolation> repair) {
        return ContractEnvelope.render(kind(), audience(context), context, TASK_INSTRUCTION, data(context), repair);
    }

    /** Ordered context tree in supplied order, so equal contexts digest equally. The speaker's identity is in the audience only. */
    static Map<String, Object> data(CharacterReplyContext context) {
        var who = context.speaker();
        var speaker = new LinkedHashMap<String, Object>();
        speaker.put("name", who.name());
        speaker.put("role", who.role());
        speaker.put("description", who.description());
        speaker.put("heldCaptive", who.captive());
        Map<String, Object> voice = null;
        if (who.voice() != null) {
            voice = new LinkedHashMap<>();
            voice.put("manner", who.voice().manner());
            voice.put("avoid", who.voice().avoid());
            voice.put("address", who.voice().address());
            voice.put("lines", who.voice().lines());
        }
        speaker.put("voice", voice);
        Map<String, Object> persona = null;
        if (who.persona() != null) {
            persona = new LinkedHashMap<>();
            persona.put("traits", who.persona().traits());
            persona.put("values", who.persona().values());
            persona.put("fears", who.persona().fears());
            persona.put("never", who.persona().never());
        }
        speaker.put("persona", persona);
        speaker.put("boundaries", who.boundaries());
        var data = new LinkedHashMap<String, Object>();
        data.put("speaker", speaker);
        data.put("listener", context.listener());
        data.put("stances", context.stances().stream().map(CharacterStance::wire).toList());
        data.put("heard", context.heard().stream().map(f -> IntentContract.ordered("id", f.id(), "text", f.text())).toList());
        data.put("facts", context.facts().stream().map(f -> IntentContract.ordered("id", f.id(), "text", f.text())).toList());
        data.put("glossary", ContractEnvelope.glossary(context.glossary()));
        return data;
    }

    /** {@inheritDoc} */
    @Override
    public Validation<CharacterReplyProposal> validate(CharacterReplyContext context, String output) {
        var violations = new ArrayList<ContractViolation>();
        var warnings = new ArrayList<String>();
        var reader = new StrictJson(violations);
        String digest = ContractEnvelope.sha256(ContractEnvelope.json(data(context)));
        Map<String, Object> root = ContractEnvelope.root(reader, output, kind(), context.binding(), digest, STATUSES);
        if (root == null) {
            return Validation.rejected(violations, warnings);
        }
        Map<String, Object> body = reader.object(root.get("body"), "/body", Set.copyOf(BODY_FIELDS));
        Object status = root.get("status");
        if (body == null || !(status instanceof String) || !STATUSES.contains(status)) {
            return Validation.rejected(violations, warnings);
        }
        CharacterReplyProposal proposal;
        if (status.equals("cannot-complete")) {
            for (String field : List.of("stance", "reaction", "speech", "references", "suggestions")) {
                IntentContract.requireEmpty(reader, body, field);
            }
            String reason = reader.choice(body, "reasonCode", "/body", REASONS, false);
            proposal = reason == null ? null : new CharacterReplyProposal.CannotReply(reason);
        } else {
            proposal = replied(context, reader, body, warnings);
        }
        return violations.isEmpty() && proposal != null ? new Validation<>(proposal, violations, warnings)
                : Validation.rejected(violations.isEmpty()
                        ? List.of(ContractViolation.structural("unexpected-type", "/body")) : violations, warnings);
    }

    /** Validate a proposed reply; returns null when any part is invalid. */
    private static CharacterReplyProposal replied(CharacterReplyContext context, StrictJson reader, Map<String, Object> body,
            List<String> warnings) {
        IntentContract.requireEmpty(reader, body, "reasonCode");
        String named = reader.choice(body, "stance", "/body",
                Arrays.stream(CharacterStance.values()).map(CharacterStance::wire).collect(Collectors.toSet()), false);
        var stance = context.stances().stream().filter(offered -> offered.wire().equals(named)).findFirst().orElse(null);
        if (named != null && stance == null) {
            reader.semantic("stance-not-offered", "/body/stance");
        }
        String reaction = reader.text(body, "reaction", "/body", MAX_REACTION, true);
        String speech = reader.text(body, "speech", "/body", MAX_SPEECH, true);
        if (body.get("speech") == null && body.get("reaction") == null) {
            reader.structural("missing-value", "/body/speech");
        }
        List<String> references = references(context, reader, body);
        List<Object> entries = reader.array(body, "suggestions", "/body", 0, MAX_SUGGESTIONS);
        var texts = new ArrayList<PublicText.Located>();
        if (reaction != null) {
            texts.add(new PublicText.Located("/body/reaction", reaction));
        }
        if (speech != null) {
            texts.add(new PublicText.Located("/body/speech", speech));
        }
        var suggestions = new ArrayList<CharacterReplyProposal.Suggestion>();
        for (int index = 0; entries != null && index < entries.size(); index++) {
            String at = "/body/suggestions/" + index;
            var suggestion = suggestion(reader, entries.get(index), at);
            if (suggestion != null) {
                texts.add(new PublicText.Located(at + "/label", suggestion.label()));
                texts.add(new PublicText.Located(at + "/draftText", suggestion.draftText()));
                suggestions.add(suggestion);
            }
        }
        Set<String> numbers = permittedNumbers(context);
        List<String> inside = inside(context.speaker().persona());
        for (PublicText.Located located : texts) {
            if (TextChecks.numbers(located.text()).stream().anyMatch(number -> !numbers.contains(number))) {
                reader.semantic("unsupported-number", located.path());
            }
            String folded = TextChecks.fold(located.text());
            if (inside.stream().anyMatch(folded::contains)) {
                reader.semantic("scope-leak", located.path());
            }
        }
        if (speech != null && context.speaker().voice() != null && context.speaker().voice().avoid().stream()
                .anyMatch(phrase -> TextChecks.wholeWord(speech, phrase).find())) {
            reader.semantic("avoided-word", "/body/speech");
        }
        PublicText.check(reader, context, texts, List.of(), warnings);
        if (stance == null || references == null || entries == null || speech == null && reaction == null) {
            return null;
        }
        return new CharacterReplyProposal.Replied(stance, reaction, speech, references, suggestions);
    }

    /** Read the references, which name supplied facts only and everything that was heard. */
    private static List<String> references(CharacterReplyContext context, StrictJson reader, Map<String, Object> body) {
        List<String> references = reader.references(body, "references", "/body", MAX_REFERENCES);
        if (references == null) {
            return null;
        }
        var known = Stream.concat(context.heard().stream(), context.facts().stream()).map(PublicFact::id).collect(Collectors.toSet());
        for (int index = 0; index < references.size(); index++) {
            if (!known.contains(references.get(index))) {
                reader.semantic("unknown-reference", "/body/references/" + index);
            }
        }
        if (context.heard().stream().anyMatch(fact -> !references.contains(fact.id()))) {
            // Reported once at the list: naming the uncited identity in a pointer would mix context into it.
            reader.semantic("event-not-narrated", "/body/references");
        }
        return references;
    }

    /** Read one suggestion; returns null when a part is invalid. */
    private static CharacterReplyProposal.Suggestion suggestion(StrictJson reader, Object value, String at) {
        Map<String, Object> entry = reader.object(value, at, Set.copyOf(SUGGESTION_FIELDS));
        if (entry == null) {
            return null;
        }
        String kind = reader.choice(entry, "kind", at, SUGGESTION_KINDS, false);
        String label = reader.text(entry, "label", at, MAX_LABEL, false);
        String draft = reader.text(entry, "draftText", at, MAX_DRAFT, false);
        return kind == null || label == null || draft == null ? null
                : new CharacterReplyProposal.Suggestion(kind.equals("question"), label, draft);
    }

    /** @return the texts of a persona that no output may repeat, folded like the output and without the mark that ends them */
    private static List<String> inside(CharacterReplyContext.Persona persona) {
        return persona == null ? List.of() : Stream.of(persona.traits(), persona.values(), persona.fears(), persona.never())
                .flatMap(List::stream).map(text -> TextChecks.fold(text).replaceFirst("[.!?…]+$", ""))
                .filter(text -> text.length() >= MIN_RECITED).toList();
    }

    /** @return normalized numbers already present in supplied text, so restating one is never a violation */
    private static Set<String> permittedNumbers(CharacterReplyContext context) {
        var who = context.speaker();
        var sources = new ArrayList<String>();
        sources.add(who.name());
        sources.add(context.listener());
        sources.addAll(who.boundaries());
        if (who.role() != null) {
            sources.add(who.role());
        }
        if (who.description() != null) {
            sources.add(who.description());
        }
        context.heard().forEach(fact -> sources.add(fact.text()));
        context.facts().forEach(fact -> sources.add(fact.text()));
        context.glossary().forEach(term -> sources.add(term.rendering()));
        var numbers = new HashSet<String>();
        sources.forEach(text -> numbers.addAll(TextChecks.numbers(text)));
        return numbers;
    }
}
