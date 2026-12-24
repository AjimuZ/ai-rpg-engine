package org.rpgengine.narration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentKind;
import org.rpgengine.memory.TokenEstimator;
import org.rpgengine.narration.SceneCard.Person;
import org.rpgengine.narration.SceneCard.Promise;
import org.rpgengine.narration.SceneCard.Scene;
import org.rpgengine.narration.SceneCard.Text;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.rules.WorldClock;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure proof of the wording, order and budget of the scene card (P22.2, ADR 0073). What may enter a scene is proven on a real
 * campaign by {@code NarrationSceneTest}.
 */
class SceneCardTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID ARIA = new UUID(0, 1);
    private static final UUID MARA = new UUID(0, 2);
    private static final long NOON = WorldClock.DAY + 12 * WorldClock.HOUR;

    /** Every part has its own fact, in the fixed order, with the description right after what it describes. */
    @Test
    void statesEveryPartInOrder() {
        var scene = new Scene(SupportedLocale.EN, "Aria", NOON, en("Ford Camp"), en("A ring of stones."),
                List.of(new Person(MARA, "Mara", en("Ferry keeper"), en("She wears an oilskin coat."))),
                List.of(new Promise(CommitmentKind.PROMISE, MARA, "Mara", ARIA, "Aria", en("I will row you across."), null)),
                List.of(en("Cross the Ford")), List.of(en("Chilled"), en("Dazed")));
        assertEquals(List.of("scene.place|Place: Ford Camp.", "scene.place.about|About the place: A ring of stones.",
                "scene.time|World time: day 2, afternoon.", "scene.person.1|Present: Mara, Ferry keeper.",
                "scene.person.1.about|About Mara: She wears an oilskin coat.",
                "scene.promise.1|Open promise of Mara to Aria: \"I will row you across.\".",
                "scene.quest.1|Quest under way: Cross the Ford.", "scene.conditions|Conditions of Aria: Chilled, Dazed."),
                rendered(scene));
    }

    /** An Italian card is worded in Italian and says which texts exist only in English. */
    @Test
    void wordsItalianAndNamesTheLanguageOfUntranslatedText() {
        var scene = new Scene(SupportedLocale.IT, "Aria", 0, it("Campo del guado"), en("A ring of stones."),
                List.of(new Person(MARA, "Mara", en("Ferry keeper"), it("Indossa una cerata."))),
                List.of(new Promise(CommitmentKind.AGREEMENT, ARIA, "Aria", MARA, "Mara", en("Half now."), null)),
                List.of(it("Attraversa il guado")), List.of(en("Chilled")));
        assertEquals(List.of("scene.place|Luogo: Campo del guado.",
                "scene.place.about|Descrizione del luogo (testo in inglese): A ring of stones.",
                "scene.time|Tempo del mondo: giorno 1, notte.",
                "scene.person.1|Presente: Mara, Ferry keeper (testo in inglese).",
                "scene.person.1.about|Descrizione di Mara: Indossa una cerata.",
                "scene.promise.1|Accordo aperto tra Aria e Mara (testo in inglese): \"Half now.\".",
                "scene.quest.1|Missione in corso: Attraversa il guado.",
                "scene.conditions|Condizioni di Aria: Chilled (testo in inglese)."), rendered(scene));
    }

    /** The hour is a part of the day, so its digits never become numbers the narrator may state. */
    @Test
    void tellsTheHourInWords() {
        var parts = new LinkedHashMap<Integer, String>();
        for (int hour = 0; hour < 24; hour++) {
            parts.put(hour, only(empty(SupportedLocale.EN, hour * WorldClock.HOUR + 59 * WorldClock.MINUTE)));
        }
        for (var part : parts.entrySet()) {
            int hour = part.getKey();
            String expected = hour < 5 || hour >= 22 ? "night" : hour < 12 ? "morning" : hour < 18 ? "afternoon" : "evening";
            assertEquals("World time: day 1, " + expected + ".", part.getValue());
        }
    }

    /** A due time is told by day, and as passed only after its last second. */
    @Test
    void tellsWhenAPromiseIsDue() {
        assertTrue(promised(NOON, NOON).endsWith(" It is due by day 2."));
        assertTrue(promised(NOON, NOON - 1).endsWith(" Its time has passed."));
        assertTrue(promised(NOON, null).endsWith("\"Terms.\"."));
    }

    /** Limits of each list, and a scene without anything still has its time. */
    @Test
    void boundsEveryList() {
        var scene = new Scene(SupportedLocale.EN, "Aria", 0, null, en("Not stated without a name."),
                IntStream.range(0, 9).mapToObj(n -> new Person(new UUID(1, n), "Person " + n, null, null)).toList(),
                IntStream.range(0, 9).mapToObj(n -> new Promise(CommitmentKind.OBLIGATION, ARIA, "Aria", MARA, "Mara",
                        en("Term " + n), null)).toList(),
                IntStream.range(0, 9).mapToObj(n -> en("Quest " + n)).toList(),
                IntStream.range(0, 9).mapToObj(n -> en("Condition " + n)).toList());
        var ids = SceneCard.facts(scene).stream().map(PublicFact::id).toList();
        assertEquals(List.of("scene.time", "scene.person.1", "scene.person.2", "scene.person.3", "scene.person.4",
                "scene.promise.1", "scene.promise.2", "scene.promise.3", "scene.promise.4", "scene.quest.1", "scene.quest.2",
                "scene.quest.3", "scene.quest.4", "scene.conditions"), ids);
        assertTrue(rendered(scene).getLast().endsWith("Condition 5."));
        assertEquals(List.of("scene.time|World time: day 1, night."), rendered(empty(SupportedLocale.EN, 0)));
    }

    /**
     * With more than fits, every short fact stays and descriptions are given up from the last person backwards; the rendered
     * facts stay within 1,200 estimated tokens.
     */
    @Test
    void givesUpDescriptionsBeforeAnyShortFact() {
        String long400 = "Word ".repeat(79) + "ends.";
        assertEquals(SceneCard.MAX_DESCRIPTION, long400.length());
        var people = IntStream.range(1, 5).mapToObj(n -> new Person(new UUID(1, n), "Person " + n, en("Role " + n),
                en(long400))).toList();
        var promises = IntStream.range(0, 4).mapToObj(n -> new Promise(CommitmentKind.PROMISE, ARIA, "Aria", MARA, "Mara",
                en("Promise " + n + " " + "x".repeat(120)), null)).toList();
        var scene = new Scene(SupportedLocale.EN, "Aria", 0, en("Ford Camp"), en(long400), people, promises,
                List.of(en("Cross the Ford")), List.of(en("Chilled")));
        var facts = SceneCard.facts(scene);
        var ids = facts.stream().map(PublicFact::id).toList();
        assertEquals(List.of("scene.place", "scene.place.about", "scene.time", "scene.person.1", "scene.person.1.about",
                "scene.person.2", "scene.person.3", "scene.person.4", "scene.promise.1", "scene.promise.2",
                "scene.promise.3", "scene.promise.4", "scene.quest.1", "scene.conditions"), ids);
        assertTrue(tokens(facts) <= 1_200, "estimated tokens " + tokens(facts));
    }

    /** Even names, roles and promises at their longest never pass the budget; what comes last is left out. */
    @Test
    void neverPassesTheBudget() {
        String wide = "è".repeat(5_000);
        var people = IntStream.range(0, 4).mapToObj(n -> new Person(new UUID(1, n), wide, en(wide), en(wide))).toList();
        var promises = IntStream.range(0, 4).mapToObj(n -> new Promise(CommitmentKind.PROMISE, ARIA, wide, MARA, wide,
                en(wide), 0L)).toList();
        var full = List.of(en(wide), en(wide), en(wide), en(wide), en(wide), en(wide));
        var facts = SceneCard.facts(new Scene(SupportedLocale.IT, wide, 1, en(wide), en(wide), people, promises, full, full));
        var ids = facts.stream().map(PublicFact::id).toList();
        assertTrue(tokens(facts) <= 1_200, "estimated tokens " + tokens(facts));
        assertEquals(List.of("scene.place", "scene.time", "scene.person.1", "scene.person.2"), ids.subList(0, 4));
        assertFalse(ids.contains("scene.conditions"));
    }

    /** Descriptions end at a sentence; other texts are cut at a word and marked, so a lost condition of a promise shows. */
    @Test
    void cutsLongTextsVisibly() {
        String sentences = "A".repeat(250) + ". " + "B".repeat(100) + ". " + "C".repeat(100) + ".";
        assertEquals("A".repeat(250) + ". " + "B".repeat(100) + ".", SceneCard.excerpt(sentences));
        assertEquals("one two…", SceneCard.shorten("one two three", 10));
        assertEquals("aaaaaaaaa…", SceneCard.shorten("a".repeat(20), 10));
        // The cut never separates the two halves of one character.
        assertEquals("aaaaaaaa…", SceneCard.shorten("a".repeat(8) + "😀".repeat(5), 10));
        assertEquals("exact", SceneCard.shorten("exact", 5));
    }

    /** Authored text becomes one plain line; text without anything readable counts as missing. */
    @Test
    void readsTextAsOneLine() {
        assertEquals("two lines and a tab", SceneCard.line("  two\nlines\r\n and\ta \u0007 tab "));
        assertNull(SceneCard.line(" \n\t "));
        assertNull(SceneCard.line(null));
        assertNull(SceneCard.line("half " + "😀".charAt(0)));
        assertEquals("whole 😀", SceneCard.line("whole 😀"));
    }

    /** The one promise of a scene at a world time. */
    private static String promised(long now, Long due) {
        var scene = new Scene(SupportedLocale.EN, "Aria", now, null, null, List.of(), List.of(new Promise(
                CommitmentKind.PROMISE, ARIA, "Aria", MARA, "Mara", en("Terms."), due)), List.of(), List.of());
        return SceneCard.facts(scene).getLast().text();
    }

    private static Scene empty(SupportedLocale locale, long now) {
        return new Scene(locale, "Aria", now, null, null, List.of(), List.of(), List.of(), List.of());
    }

    private static String only(Scene scene) {
        var facts = SceneCard.facts(scene);
        assertEquals(1, facts.size());
        return facts.getFirst().text();
    }

    private static List<String> rendered(Scene scene) {
        return SceneCard.facts(scene).stream().map(fact -> fact.id() + "|" + fact.text()).toList();
    }

    /** Estimated tokens of the facts as the contract renders them. */
    private static int tokens(List<PublicFact> facts) {
        var entries = new ArrayList<Map<String, Object>>();
        for (PublicFact fact : facts) {
            var entry = new LinkedHashMap<String, Object>();
            entry.put("id", fact.id());
            entry.put("text", fact.text());
            entries.add(entry);
        }
        // Without the brackets of the array, which an empty card has too.
        return TokenEstimator.tokens(entries.stream().map(JSON::writeValueAsString).collect(Collectors.joining(",")));
    }

    private static Text en(String value) {
        return new Text(value, SupportedLocale.EN);
    }

    private static Text it(String value) {
        return new Text(value, SupportedLocale.IT);
    }
}
