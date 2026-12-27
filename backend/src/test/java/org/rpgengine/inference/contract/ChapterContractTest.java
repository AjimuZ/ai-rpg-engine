package org.rpgengine.inference.contract;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.rpgengine.inference.scheduling.WorkClass;
import org.rpgengine.inference.session.AiRole;
import org.rpgengine.inference.session.Audience;
import org.rpgengine.presentation.SupportedLocale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.rpgengine.inference.contract.ContractFixtures.*;

/**
 * Chapter contract (P22.13-C): every part told, grounded numbers and quotations, public scope and direct EN/IT output. Each negative
 * case starts from a valid body and changes one aspect.
 */
class ChapterContractTest {
    private final ChapterContract contract = new ChapterContract();

    private static ChapterContext context(SupportedLocale locale) {
        boolean it = locale == SupportedLocale.IT;
        return new ChapterContext(binding(locale), false, List.of(
                new ChapterContext.Part("part:1", it ? "Mara ha promesso di mostrare il guado: \u201cPrima del tramonto.\u201d"
                        : "Mara promised to show the ford: \u201cBefore dusk.\u201d"),
                new ChapterContext.Part("part:2", it ? "Al guado aspettavano 3 lupi." : "At the ford 3 wolves were waiting.")),
                List.of(new PublicFact("event:9", it ? "Mara mantiene la promessa." : "Mara keeps the promise.")),
                glossary(locale), guard());
    }

    private static Map<String, Object> body(SupportedLocale locale) {
        boolean it = locale == SupportedLocale.IT;
        var body = new LinkedHashMap<String, Object>();
        body.put("title", it ? "Il guado prima del tramonto" : "The ford before dusk");
        body.put("text", it ? "Mara ha promesso di mostrare il guado e ha mantenuto la parola, anche se là aspettavano 3 lupi."
                : "Mara promised to show the ford and kept her word, although 3 wolves were waiting there.");
        body.put("line", it ? "Mara ha mostrato il guado che aveva promesso." : "Mara showed the ford she had promised.");
        body.put("parts", new ArrayList<>(List.of("part:1", "part:2")));
        body.put("reasonCode", null);
        return body;
    }

    private Validation<ChapterProposal> validate(SupportedLocale locale, Map<String, Object> body) {
        var context = context(locale);
        return contract.validate(context, output(contract, context, "proposed", body));
    }

    @ParameterizedTest
    @EnumSource(SupportedLocale.class)
    void acceptsAChapterThatTellsEveryPartInEachLocale(SupportedLocale locale) {
        var body = body(locale);
        var result = validate(locale, body);
        assertThat(result.accepted()).as(result.violations().toString()).isTrue();
        assertThat(result.value()).isEqualTo(new ChapterProposal.Told((String) body.get("title"), (String) body.get("text"),
                (String) body.get("line")));
    }

    @Test
    void everyPartIsToldAndNoOther() {
        var partial = body(SupportedLocale.EN);
        partial.put("parts", List.of("part:1"));
        assertThat(codes(validate(SupportedLocale.EN, partial))).containsExactly("part-not-covered");
        var invented = body(SupportedLocale.EN);
        invented.put("parts", List.of("part:1", "part:2", "part:3"));
        assertThat(codes(validate(SupportedLocale.EN, invented))).containsExactly("unknown-reference");
    }

    @Test
    void numbersAndQuotationsComeFromWhatWasSupplied() {
        var number = body(SupportedLocale.EN);
        number.put("line", "Mara met 5 wolves.");
        assertThat(codes(validate(SupportedLocale.EN, number))).containsExactly("unsupported-number");
        var numbered = body(SupportedLocale.EN);
        numbered.put("title", "Chapter 1");
        assertThat(codes(validate(SupportedLocale.EN, numbered))).containsExactly("unsupported-number");
        var quote = body(SupportedLocale.EN);
        quote.put("text", "Mara said \u201cnever again\u201d at the ford.");
        assertThat(codes(validate(SupportedLocale.EN, quote))).containsExactly("unsupported-quote");
        var grounded = body(SupportedLocale.EN);
        grounded.put("text", "Mara kept her word: \u201cBefore dusk.\u201d");
        assertThat(validate(SupportedLocale.EN, grounded).accepted()).isTrue();
    }

    @Test
    void scopeLanguageAndEmptyTextsAreEnforced() {
        var leak = body(SupportedLocale.EN);
        leak.put("title", "The " + SECRET);
        assertThat(codes(validate(SupportedLocale.EN, leak))).containsExactly("scope-leak");
        var wrongLanguage = body(SupportedLocale.IT);
        wrongLanguage.put("text", "Mara promised to show the ford and she kept her word there before the end of the day.");
        assertThat(codes(validate(SupportedLocale.IT, wrongLanguage))).contains("locale-mismatch");
        var empty = body(SupportedLocale.EN);
        empty.put("line", null);
        assertThat(validate(SupportedLocale.EN, empty).accepted()).isFalse();
        var long_ = body(SupportedLocale.EN);
        long_.put("title", "Ford ".repeat(17));
        assertThat(validate(SupportedLocale.EN, long_).accepted()).isFalse();
    }

    @Test
    void cannotCompleteCarriesOnlyAReason() {
        var context = context(SupportedLocale.EN);
        var body = new LinkedHashMap<String, Object>();
        body.put("title", null);
        body.put("text", null);
        body.put("line", null);
        body.put("parts", List.of());
        body.put("reasonCode", "missing-information");
        assertThat(contract.validate(context, output(contract, context, "cannot-complete", body)).value())
                .isEqualTo(new ChapterProposal.CannotTell("missing-information"));
        body.put("line", "Something happened.");
        assertThat(codes(contract.validate(context, output(contract, context, "cannot-complete", body))))
                .containsExactly("status-field-conflict");
    }

    @Test
    void chaptersAreBackgroundWorkForThePlayerAudience() {
        assertThat(TaskKind.CHAPTER.role()).isEqualTo(AiRole.SUMMARIZER);
        assertThat(TaskKind.CHAPTER.audience()).isEqualTo(Audience.PUBLIC);
        assertThat(TaskKind.CHAPTER.workClass()).isEqualTo(WorkClass.CONTINUITY);
        assertThat(contract.render(context(SupportedLocale.EN), List.of()).instructions()).contains("\"level\":\"chapter\"");
        var part = new ChapterContext.Part("part:1", "One.");
        assertThatThrownBy(() -> new ChapterContext(binding(SupportedLocale.EN), true, List.of(), List.of(), List.of(), guard()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ChapterContext(binding(SupportedLocale.EN), true, Collections.nCopies(2, part), List.of(),
                List.of(), guard())).isInstanceOf(IllegalArgumentException.class);
    }
}
