package org.rpgengine.inference.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.rpgengine.inference.contract.ContractFixtures.JSON;
import static org.rpgengine.inference.contract.ContractFixtures.MARA;
import static org.rpgengine.inference.contract.ContractFixtures.SECRET;
import static org.rpgengine.inference.contract.ContractFixtures.binding;
import static org.rpgengine.inference.contract.ContractFixtures.codes;
import static org.rpgengine.inference.contract.ContractFixtures.guard;
import static org.rpgengine.inference.contract.ContractFixtures.output;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.rpgengine.inference.InferenceSlot;
import org.rpgengine.inference.contract.CharacterReplyContext.Persona;
import org.rpgengine.inference.contract.CharacterReplyContext.Speaker;
import org.rpgengine.inference.contract.CharacterReplyContext.Voice;
import org.rpgengine.inference.scheduling.SchedulerFixtures;
import org.rpgengine.inference.scheduling.WorkClass;
import org.rpgengine.inference.session.AiRole;
import org.rpgengine.inference.session.Audience;
import org.rpgengine.inference.session.ScopedSessions;
import org.rpgengine.presentation.SupportedLocale;

/**
 * Character-reply contract (P22.6-C, docs/21 section 15g): a person's answer in either language is accepted; each answer that takes a
 * stance the engine did not offer, leaves out what came of the words, uses a word the person never uses, recites who they are or tells
 * a secret is rejected with one code; and a scripted runtime shows the single repair in the person's own session.
 */
class CharacterReplyContractTest {
    private static final List<String> CITED = List.of("event.41", "event.42");
    private static final List<CharacterStance> OFFERED = List.of(CharacterStance.WARM, CharacterStance.PLAIN,
            CharacterStance.REFUSING);

    final CharacterReplyContract contract = new CharacterReplyContract();
    final ContractRunnerTest.MutableClock clock = new ContractRunnerTest.MutableClock();
    final ScriptedTaskPort port = new ScriptedTaskPort();
    final ScopedSessions sessions = new ScopedSessions(port, ScopedSessions.DEFAULT_CAPACITY);
    final ContractRunner runner = new ContractRunner(SchedulerFixtures.scheduler(sessions, port, clock), clock);

    /** An innkeeper with a whole card, who will not talk about her guests. */
    static Speaker mara(SupportedLocale locale) {
        boolean it = locale == SupportedLocale.IT;
        return new Speaker(MARA, "Mara", false, it ? "Locandiera" : "Innkeeper",
                it ? "Asciuga sempre lo stesso bicchiere." : "Wipes the same glass all evening.",
                new Voice(it ? "Frasi corte." : "Short sentences.", List.of(it ? "tesoro" : "never mind", it ? "ecco" : "dear"),
                        it ? "lei" : null, List.of(it ? "Si sieda dove vuole." : "Sit where you like.")),
                new Persona(List.of(it ? "Conta due volte ogni moneta." : "Counts every coin twice."),
                        List.of(it ? "Il buon nome della figlia." : "Her daughter's good name."),
                        List.of(it ? "Teme un'altra piena." : "Fears another flood."), List.of()),
                List.of(it ? "Non dice chi dorme di sopra." : "Will not say who sleeps upstairs."));
    }

    /** The question of the player's character and the fact it brought out. */
    static CharacterReplyContext context(SupportedLocale locale, List<CharacterStance> stances) {
        boolean it = locale == SupportedLocale.IT;
        return new CharacterReplyContext(binding(locale), mara(locale), "Aria", stances,
                List.of(new PublicFact("event.41", it ? "Aria dice a Mara: \"Dov'è il mulino?\"" : "Aria says to Mara: \"Where is the mill?\""),
                        new PublicFact("event.42", it ? "Mara dice a Aria: \"Il mulino è a 2 ore di cammino.\""
                                : "Mara tells Aria: \"The mill is 2 hours away.\"")),
                List.of(new PublicFact("scene.time", it ? "Ora del mondo: giorno 3, sera." : "World time: day 3, evening."),
                        new PublicFact("memory.1", it ? "Ricordo del giorno 1: Aria dice a Mara: \"Buonasera.\""
                                : "Memory of day 1: Aria says to Mara: \"Good evening.\"")),
                List.of(), guard());
    }

    static Map<String, Object> body(String stance, String reaction, String speech, List<String> references) {
        var body = new LinkedHashMap<String, Object>();
        body.put("stance", stance);
        body.put("reaction", reaction);
        body.put("speech", speech);
        body.put("references", new ArrayList<>(references));
        body.put("suggestions", new ArrayList<>());
        body.put("reasonCode", null);
        return body;
    }

    static Map<String, Object> suggestion(String kind, String label, String draft) {
        var suggestion = new LinkedHashMap<String, Object>();
        suggestion.put("kind", kind);
        suggestion.put("label", label);
        suggestion.put("draftText", draft);
        return suggestion;
    }

    Validation<CharacterReplyProposal> validate(Map<String, Object> body) {
        var context = context(SupportedLocale.EN, OFFERED);
        return contract.validate(context, output(contract, context, "proposed", body));
    }

    List<String> codesOf(String speech) {
        return codes(validate(body("plain", null, speech, CITED)));
    }

    /** The request holds the whole card, what was heard and what the engine offers; no identity and no guarded phrase. */
    @Test
    void rendersTheCardAndWhatWasHeard() {
        var context = context(SupportedLocale.EN, OFFERED);
        String instructions = contract.render(context, List.of()).instructions();
        assertThat(instructions).doesNotContain(SECRET).contains("\"role\":\"character-voice\"")
                .contains("\"audience\":\"character:actor:" + MARA + "\"");
        var data = JSON.readTree(instructions.substring(instructions.indexOf("CONTEXT (JSON")).lines().skip(1).findFirst().orElseThrow());
        assertThat(new ArrayList<>(data.propertyNames()))
                .containsExactly("speaker", "listener", "stances", "heard", "facts", "glossary");
        assertThat(data.toString()).doesNotContain(MARA.toString());
        assertThat(new ArrayList<>(data.path("speaker").propertyNames())).containsExactly("name", "role", "description", "heldCaptive",
                "voice", "persona", "boundaries");
        assertThat(data.path("stances").toString()).isEqualTo("[\"warm\",\"plain\",\"refusing\"]");
        assertThat(data.path("speaker").path("voice").path("address").isNull()).isTrue();
        assertThat(data.path("speaker").path("persona").path("fears").get(0).asString()).isEqualTo("Fears another flood.");
        assertThat(data.path("heard").get(1).path("text").asString()).isEqualTo("Mara tells Aria: \"The mill is 2 hours away.\"");
    }

    /** Words and a reaction, or either alone, with suggestions of what to answer, are accepted in each locale. */
    @ParameterizedTest
    @EnumSource(SupportedLocale.class)
    void acceptsAnAnswer(SupportedLocale locale) {
        boolean it = locale == SupportedLocale.IT;
        var context = context(locale, OFFERED);
        String reaction = it ? "Mara posa il bicchiere." : "Mara puts the glass down.";
        String speech = it ? "Il mulino? Sono 2 ore a piedi, se non piove." : "The mill? 2 hours on foot, if the rain holds off.";
        var body = body("warm", reaction, speech, List.of("event.41", "event.42", "memory.1"));
        ContractFixtures.list(body, "suggestions").add(suggestion("question", it ? "Chiedi della pioggia" : "Ask about the rain",
                it ? "Pioverà?" : "Will it rain?"));
        var result = contract.validate(context, output(contract, context, "proposed", body));
        assertThat(result.accepted()).as(result.violations().toString()).isTrue();
        assertThat(result.value()).isEqualTo(new CharacterReplyProposal.Replied(CharacterStance.WARM, reaction, speech,
                List.of("event.41", "event.42", "memory.1"), List.of(new CharacterReplyProposal.Suggestion(true,
                        it ? "Chiedi della pioggia" : "Ask about the rain", it ? "Pioverà?" : "Will it rain?"))));

        for (String field : List.of("reaction", "speech")) {
            var one = body("refusing", reaction, speech, CITED);
            one.put(field, null);
            assertThat(contract.validate(context, output(contract, context, "proposed", one)).accepted()).as(field).isTrue();
        }
        var none = body(null, null, null, List.of());
        none.put("reasonCode", "out-of-scope");
        assertThat(contract.validate(context, output(contract, context, "cannot-complete", none)).value())
                .isEqualTo(new CharacterReplyProposal.CannotReply("out-of-scope"));
    }

    /** Every other answer is rejected with the code of the one rule it breaks. */
    @Test
    void rejectsWhatBreaksOneRule() {
        assertThat(codes(validate(body("cold", null, "Go away.", CITED)))).as("not offered").containsExactly("stance-not-offered");
        assertThat(codes(validate(body(null, null, "Go away.", CITED)))).as("no stance").hasSize(1);
        assertThat(codes(validate(body("plain", null, "Up the road.", List.of("event.41"))))).as("what came of the words")
                .containsExactly("event-not-narrated");
        assertThat(codes(validate(body("plain", null, "Up the road.", List.of("event.41", "event.42", "memory.9")))))
                .containsExactly("unknown-reference");
        assertThat(codes(validate(body("plain", null, null, CITED)))).containsExactly("missing-value");
        assertThat(codesOf("That makes 5 coins.")).containsExactly("unsupported-number");
        assertThat(codesOf("Ask the " + SECRET + ".")).containsExactly("scope-leak");
        assertThat(codesOf("a".repeat(CharacterReplyContract.MAX_SPEECH + 1))).containsExactly("out-of-bounds");
        assertThat(codes(validate(body("plain", "b".repeat(CharacterReplyContract.MAX_REACTION + 1), null, CITED))))
                .containsExactly("out-of-bounds");
        var wrong = body("plain", null, "Up the road.", CITED);
        ContractFixtures.list(wrong, "suggestions").add(suggestion("action", "Go to the mill", "I go to the mill."));
        assertThat(codes(validate(wrong))).as("a suggestion never acts").hasSize(1);
        var gift = body("plain", null, "Take this.", CITED);
        gift.put("gives", "lantern");
        assertThat(codes(validate(gift))).as("no field can give anything").containsExactly("field-set");
    }

    /** Words the person never uses are refused as whole words and only in what they say. */
    @Test
    void refusesWordsThePersonNeverUses() {
        assertThat(codesOf("Never mind the mill.")).containsExactly("avoided-word");
        assertThat(codesOf("The mill, my DEAR, is far.")).containsExactly("avoided-word");
        assertThat(codesOf("Grain got dearer at the mill.")).isEmpty();
        assertThat(codes(validate(body("plain", "Mara smiles as to a dear friend.", "Up the road.", CITED)))).isEmpty();
    }

    /** Who somebody is inside is never recited, in any field; what they refuse may be said aloud. */
    @Test
    void refusesToReciteThePersona() {
        assertThat(codesOf("I am one who counts  every coin twice, you see.")).containsExactly("scope-leak");
        assertThat(codes(validate(body("plain", "Mara fears another flood.", null, CITED)))).containsExactly("scope-leak");
        assertThat(codes(validate(body("refusing", null, "Mara will not say who sleeps upstairs.", CITED)))).isEmpty();
    }

    /** Refusing needs something to refuse, two stances are the least, and one identity names one fact. */
    @Test
    void refusesAContextThatCannotBeAnswered() {
        var whole = context(SupportedLocale.EN, OFFERED);
        var who = whole.speaker();
        var open = new Speaker(who.actorId(), who.name(), false, null, null, null, null, List.of());
        assertThatThrownBy(() -> new CharacterReplyContext(whole.binding(), open, "Aria", OFFERED, whole.heard(), whole.facts(),
                List.of(), whole.guard())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> context(SupportedLocale.EN, List.of(CharacterStance.PLAIN)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CharacterReplyContext(whole.binding(), who, "Aria", OFFERED, whole.heard(), whole.heard(),
                List.of(), whole.guard())).isInstanceOf(IllegalArgumentException.class);
        assertThat(contract.render(new CharacterReplyContext(whole.binding(), open, "Aria", OFFERED.subList(0, 2), whole.heard(),
                List.of(), List.of(), whole.guard()), List.of()).instructions()).as("anybody can answer")
                .contains("\"voice\":null,\"persona\":null,\"boundaries\":[]");
    }

    /** A runtime that is wrong twice gets one repair with fixed codes only, both attempts in the person's own session. */
    @Test
    void aScriptedRuntimeIsRepairedOnceInThePersonsSession() throws Exception {
        var context = context(SupportedLocale.IT, OFFERED);
        port.completes(output(contract, context, "proposed", body("cold", null, "Se ne vada.", CITED)))
                .completes(output(contract, context, "proposed", body("plain", null, "Ecco, tesoro.", CITED)));
        var outcome = runner.start(contract, context, InferenceSlot.STANDARD, TaskKind.CHARACTER_REPLY.defaultBudget()).outcome()
                .toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertThat(outcome).isInstanceOf(ContractOutcome.Rejected.class);
        assertThat(outcome.attempts()).extracting(ContractOutcome.Attempt::violationCodes)
                .containsExactly(List.of("stance-not-offered"), List.of("avoided-word"));
        assertThat(port.requests).hasSize(2);
        assertThat(port.requests.get(1).instructions()).contains("- stance-not-offered at /body/stance").doesNotContain("Se ne vada");
        UUID own = sessions.activeSession(TaskKind.CHARACTER_REPLY.scope(context.binding(), Audience.character("actor:" + MARA)))
                .orElseThrow();
        assertThat(port.requests).allSatisfy(request -> assertThat(request.sessionId()).isEqualTo(own));
    }

    /** The kind is interactive work of the person's own audience: never public, never privileged. */
    @Test
    void theKindRunsInThePersonsOwnAudience() {
        assertThat(TaskKind.CHARACTER_REPLY.wire()).isEqualTo("character-reply");
        assertThat(TaskKind.CHARACTER_REPLY.role()).isEqualTo(AiRole.CHARACTER_VOICE);
        assertThat(TaskKind.CHARACTER_REPLY.workClass()).isEqualTo(WorkClass.INTERACTIVE);
        assertThat(TaskKind.CHARACTER_REPLY.characterAudience()).isTrue();
        assertThat(contract.audience(context(SupportedLocale.EN, OFFERED))).isEqualTo(Audience.character("actor:" + MARA));
        assertThat(contract.templateHash()).matches("[0-9a-f]{64}").isNotEqualTo(new CombatReplyContract().templateHash());
    }
}
