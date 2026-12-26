package org.rpgengine.narration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.rpgengine.content.PackCompiler;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentKind;
import org.rpgengine.memory.TokenEstimator;
import org.rpgengine.narration.SceneCard.Authored;
import org.rpgengine.narration.SceneCard.Bond;
import org.rpgengine.narration.SceneCard.Person;
import org.rpgengine.narration.SceneCard.Promise;
import org.rpgengine.narration.SceneCard.Scene;
import org.rpgengine.narration.SceneCard.Standing;
import org.rpgengine.narration.SceneCard.Text;
import org.rpgengine.narration.SceneCard.Voice;
import org.rpgengine.presentation.SupportedLocale;
import org.rpgengine.rules.WorldCalendar;
import org.rpgengine.rules.WorldClock;
import org.rpgengine.world.RomanceRules;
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
                List.of(new Person(MARA, "Mara", en("Ferry keeper"), en("She wears an oilskin coat."), null)),
                List.of(new Promise(CommitmentKind.PROMISE, MARA, "Mara", ARIA, "Aria", en("I will row you across."), null)),
                List.of(en("Cross the Ford")), List.of(en("Chilled"), en("Dazed")));
        assertEquals(List.of("scene.place|Place: Ford Camp.", "scene.place.about|About the place: A ring of stones.",
                "scene.time|World time: day 2, afternoon.", "scene.person.1|Present: Mara, Ferry keeper.",
                "scene.person.1.about|About Mara: She wears an oilskin coat.",
                "scene.promise.1|Open promise of Mara to Aria: \"I will row you across.\".",
                "scene.quest.1|Quest under way: Cross the Ford.", "scene.conditions|Conditions of Aria: Chilled, Dazed."),
                rendered(scene));
    }

    /** The adventure's own words for the hour, the day and the date; a deadline names its day too (P22.10). */
    @Test
    void tellsTheTimeInTheWordsOfTheCalendar() {
        var day = new WorldCalendar.Name(new WorldCalendar.Word("Market Day", "en"), new WorldCalendar.Word("Giorno di mercato", "it"));
        var untranslated = new WorldCalendar.Name(new WorldCalendar.Word("Frost", "en"), new WorldCalendar.Word("Frost", "en"));
        var calendar = new WorldCalendar(0, WorldCalendar.STANDARD.parts(), List.of(new WorldCalendar.Weekday("market", day),
                new WorldCalendar.Weekday("rest", day)), 1, List.of(new WorldCalendar.Month("frost", untranslated, 30)), 0, 3, 412);
        var promises = List.of(new Promise(CommitmentKind.PROMISE, MARA, "Mara", ARIA, "Aria", en("I will row you across."), NOON + 1));
        assertEquals(List.of("scene.time|World time: day 2, Market Day, afternoon, 4 Frost 412.", "scene.promise.1|Open promise of Mara to "
                + "Aria: \"I will row you across.\". It is due by day 2, Market Day."), rendered(new Scene(SupportedLocale.EN, "Aria", NOON,
                        null, null, List.of(), promises, List.of(), List.of(), List.of(), calendar)));
        assertEquals("Tempo del mondo: giorno 2, Giorno di mercato, pomeriggio, 4 Frost (testo in inglese) 412.",
                only(new Scene(SupportedLocale.IT, "Aria", NOON, null, null, List.of(), List.of(), List.of(), List.of(), List.of(), calendar)));
    }

    /**
     * A moment that waits is told with what the player can decide, and one that is told or decided only when its author says how; the brief
     * follows its fact and is not for somebody in the scene (P22.11-B).
     */
    @Test
    void tellsTheAuthoredMoment() {
        var choices = List.of(en("Light it"), it("Scuoti la testa"));
        var waiting = new Authored(en("At the Gate"), Standing.WAITS, choices, en("The wind is loud"));
        String waits = "scene.moment|The scene \"At the Gate\" waits for Aria to decide. The choices: \"Light it\"; \"Scuoti la testa\" "
                + "(text in Italian).";
        assertEquals(List.of(waits, "scene.moment.brief|How the author wants it told: The wind is loud."),
                moment(SupportedLocale.EN, waiting));
        assertEquals(List.of(waits), moment(SupportedLocale.EN, waiting.withoutBrief()));
        assertEquals(List.of("scene.moment|La scena \"At the Gate\" (testo in inglese) aspetta una decisione di Aria. Le scelte: \"Light "
                + "it\" (testo in inglese); \"Scuoti la testa\".", "scene.moment.brief|Come l'autore vuole che sia raccontata (testo in "
                + "inglese): The wind is loud."), moment(SupportedLocale.IT, waiting));
        assertEquals(List.of("scene.moment|The scene \"At the Gate\" waits for Aria to decide."), moment(SupportedLocale.EN,
                new Authored(en("At the Gate"), Standing.WAITS, List.of(), null)));

        var told = Map.of(Standing.TOLD, List.of("The scene \"At the Gate\" leaves Aria nothing to decide.",
                "Nella scena \"At the Gate\" (testo in inglese) Aria non ha niente da decidere."), Standing.DECIDED, List.of(
                "The scene \"At the Gate\" is over with the decision of Aria.",
                "La scena \"At the Gate\" (testo in inglese) è finita con la decisione di Aria."));
        told.forEach((standing, texts) -> {
            var authored = new Authored(en("At the Gate"), standing, List.of(), en("Slowly."));
            assertEquals(List.of("scene.moment|" + texts.getFirst(), "scene.moment.brief|How the author wants it told: Slowly."),
                    moment(SupportedLocale.EN, authored));
            assertEquals("scene.moment|" + texts.getLast(), moment(SupportedLocale.IT, authored).getFirst());
            assertEquals(List.of(), moment(SupportedLocale.EN, authored.withoutBrief()), "the events already say so");
        });
    }

    /** What the author asks for is placed before how anybody speaks and looks, even at its longest (P22.11-B). */
    @Test
    void givesUpVoicesBeforeTheBrief() {
        var people = IntStream.range(1, 5).mapToObj(n -> new Person(new UUID(1, n), "Person " + n, null, en("d".repeat(400)),
                new Voice(en("v".repeat(SceneCard.MAX_MANNER)), null, null, List.of(en("s".repeat(140)))))).toList();
        var facts = SceneCard.facts(new Scene(SupportedLocale.EN, "Aria", 0, en("Ford Camp"), en("Stones."), people, List.of(), List.of(),
                List.of(), List.of(), WorldCalendar.STANDARD, new Authored(en("At the Gate"), Standing.WAITS, List.of(en("Light it")),
                        en("b".repeat(PackCompiler.MOMENT_BRIEF_MAX)))));
        var ids = facts.stream().map(PublicFact::id).toList();
        assertTrue(ids.containsAll(List.of("scene.moment", "scene.moment.brief", "scene.person.4")), ids.toString());
        assertFalse(ids.contains("scene.person.4.voice"), ids.toString());
        assertTrue(tokens(facts) <= 1_200, "estimated tokens " + tokens(facts));
    }

    /**
     * The next thing everybody knows to be coming is told last, a week ahead at most; what is told only when it happens is not (P22.10-B).
     */
    @Test
    void tellsWhatEverybodyKnowsToBeComing() {
        var feast = new WorldCalendar.Name(new WorldCalendar.Word("Lantern Feast", "en"),
                new WorldCalendar.Word("Festa delle lanterne", "it"));
        var calendar = new WorldCalendar(0, WorldCalendar.STANDARD.parts(), List.of(), 0, List.of(), 0, 1, null, List.of(
                new WorldCalendar.Event("comet", NOON + 60, WorldCalendar.Announce.THEN, feast, null, null),
                new WorldCalendar.Event("feast", NOON + SceneCard.HORIZON, WorldCalendar.Announce.BEFORE, feast, feast, "grove"),
                new WorldCalendar.Event("fair", NOON + SceneCard.HORIZON, WorldCalendar.Announce.BEFORE, feast, null, null)));
        assertEquals(List.of("scene.time|World time: day 2, afternoon.", "scene.conditions|Conditions of Aria: Chilled.",
                "scene.coming|Everybody knows what comes on day 9: Lantern Feast."), rendered(new Scene(SupportedLocale.EN, "Aria", NOON,
                        null, null, List.of(), List.of(), List.of(), List.of(), List.of(en("Chilled")), calendar)));
        assertEquals("scene.coming|Tutti sanno che cosa arriva il giorno 9: Festa delle lanterne.", rendered(new Scene(SupportedLocale.IT,
                "Aria", NOON, null, null, List.of(), List.of(), List.of(), List.of(), List.of(), calendar)).getLast());
        assertEquals("World time: day 2, morning.", only(new Scene(SupportedLocale.EN, "Aria", NOON - 1, null, null, List.of(), List.of(),
                List.of(), List.of(), List.of(), calendar)));
    }

    /**
     * What is between the player and somebody present follows the promises: what the bond has become, what stands in its way, and that the
     * two travel together. No number is told (P22.7-C).
     */
    @Test
    void tellsWhatIsBetweenThePlayerAndSomebodyPresent() {
        var promise = List.of(new Promise(CommitmentKind.PROMISE, MARA, "Mara", ARIA, "Aria", en("I will row you across."), null));
        var bonds = List.of(new Bond(MARA, "Mara", true, en("Trail friends"), true), new Bond(new UUID(0, 3), "Oswin", true, null, false),
                new Bond(new UUID(0, 4), "Edda", false, it("Volti noti"), false));
        assertEquals(List.of("scene.bond.1|Between Aria and Mara: Trail friends. Now something stands between them. Mara travels with Aria.",
                "scene.bond.2|Oswin travels with Aria.", "scene.bond.3|Between Aria and Edda (text in Italian): Volti noti.",
                "scene.quest.1|Quest under way: Cross the Ford."), rendered(new Scene(SupportedLocale.EN, "Aria", 0, null, null, List.of(),
                        promise, bonds, List.of(en("Cross the Ford")), List.of())).subList(2, 6));
        assertEquals(List.of("scene.bond.1|Tra Aria e Mara (testo in inglese): Trail friends. Ora qualcosa si è messo di mezzo. "
                + "Mara è in viaggio con Aria.", "scene.bond.2|Oswin è in viaggio con Aria.", "scene.bond.3|Tra Aria e Edda: Volti noti."),
                rendered(new Scene(SupportedLocale.IT, "Aria", 0, null, null, List.of(), List.of(), bonds, List.of(), List.of()))
                        .subList(1, 4));
    }

    /** A romance is told after what the bond has become, with the tone the player chose; every standing has words (P22.7-D). */
    @Test
    void tellsARomanceInTheToneThePlayerChose() {
        var bond = List.of(new Bond(MARA, "Mara", true, en("Trail friends"), false, "together", true));
        assertEquals("scene.bond.1|Between Aria and Mara: Trail friends. Aria and Mara are a couple. Tone: words and small gestures only. "
                + "Mara travels with Aria.", bond(SupportedLocale.EN, bond));
        assertEquals("scene.bond.1|La storia d'amore tra Aria e Mara è finita per scelta di Mara.",
                bond(SupportedLocale.IT, List.of(new Bond(MARA, "Mara", false, null, false, "left", false))));
        for (var step : RomanceRules.Step.values()) {
            for (var locale : SupportedLocale.values()) {
                assertTrue(bond(locale, List.of(new Bond(MARA, "Mara", false, null, false, step.token(), false))).contains("Mara"));
            }
        }
    }

    /** The one bond of a scene with nothing else to tell. */
    private static String bond(SupportedLocale locale, List<Bond> bonds) {
        return rendered(new Scene(locale, "Aria", 0, null, null, List.of(), List.of(), bonds, List.of(), List.of())).get(1);
    }

    /** A captive is introduced as one, because anybody who is there can see it. */
    @Test
    void saysWhoIsHeldCaptive() {
        var held = new Person(MARA, "Mara", en("Ferry keeper"), null, null, true);
        assertTrue(rendered(new Scene(SupportedLocale.EN, "Aria", NOON, null, null, List.of(held), List.of(), List.of(), List.of()))
                .contains("scene.person.1|Present: Mara, Ferry keeper, held captive here."));
        assertTrue(rendered(new Scene(SupportedLocale.IT, "Aria", NOON, null, null,
                List.of(new Person(MARA, "Mara", it("Traghettatrice"), null, null, true)), List.of(), List.of(), List.of()))
                .contains("scene.person.1|Presente: Mara, Traghettatrice, in prigionia."));
    }

    /** An Italian card is worded in Italian and says which texts exist only in English. */
    @Test
    void wordsItalianAndNamesTheLanguageOfUntranslatedText() {
        var scene = new Scene(SupportedLocale.IT, "Aria", 0, it("Campo del guado"), en("A ring of stones."),
                List.of(new Person(MARA, "Mara", en("Ferry keeper"), it("Indossa una cerata."), null)),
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

    /** Somebody known by what they do is not introduced with the same words twice (P22.4-B). */
    @Test
    void leavesOutARoleThatIsTheLabel() {
        var people = List.of(new Person(MARA, "Ferry keeper", en("ferry keeper"), en("She wears an oilskin coat."), null),
                new Person(new UUID(0, 3), "Man with the reed knife", en("Reed cutter"), null, null));
        assertEquals(List.of("scene.time|World time: day 1, night.", "scene.person.1|Present: Ferry keeper.",
                "scene.person.1.about|About Ferry keeper: She wears an oilskin coat.",
                "scene.person.2|Present: Man with the reed knife, Reed cutter."),
                rendered(new Scene(SupportedLocale.EN, "Aria", 0, null, null, people, List.of(), List.of(), List.of())));
    }

    /**
     * How a person speaks follows the person. Words to avoid and sample lines are told only in the language of the narration, and
     * the form of address only in Italian, which has one.
     */
    @Test
    void tellsHowAPersonSpeaks() {
        var river = List.of(en("River's high."), it("Il fiume è alto."), en("x".repeat(141)), it("x".repeat(141)));
        assertEquals(List.of("scene.time|World time: day 1, night.", "scene.person.1|Present: Mara.",
                "scene.person.1.voice|Voice of Mara: Short, dry sentences. Never says: okay, sir. Talks like this: “River's high.”",
                "scene.person.1.about|About Mara: Tall."),
                spoken(SupportedLocale.EN, en("Tall."), new Voice(en("Short, dry sentences"), en("okay, sir"), "voi", river)));
        assertEquals("scene.person.1.voice|Voce di Mara (testo in inglese): Short, dry sentences. Dà del Lei. "
                + "Parla così: “Il fiume è alto.”",
                spoken(SupportedLocale.IT, null, new Voice(en("Short, dry sentences"), en("okay, sir"), "lei", river)).getLast());
        assertEquals("scene.person.1.voice|Voce di Mara: Asciutta. Non dice mai: fretta. Dà del voi.",
                spoken(SupportedLocale.IT, null, new Voice(it("Asciutta."), it("fretta"), "voi", List.of())).getLast());
        assertEquals("scene.person.1.voice|Voice of Mara: Dry.",
                spoken(SupportedLocale.EN, null, new Voice(en("Dry"), null, null, List.of())).getLast());
    }

    /** With more than fits, every voice is placed before any description. */
    @Test
    void givesUpDescriptionsBeforeAnyVoice() {
        String long200 = "Word ".repeat(39) + "ends.";
        assertEquals(SceneCard.MAX_MANNER, long200.length());
        var people = IntStream.range(1, 5).mapToObj(n -> new Person(new UUID(1, n), "Person " + n, null, en("d".repeat(400)),
                new Voice(en(long200), null, null, List.of(en("s".repeat(140)))))).toList();
        var facts = SceneCard.facts(new Scene(SupportedLocale.EN, "Aria", 0, en("Ford Camp"), en("Stones."), people, List.of(),
                List.of(), List.of()));
        assertEquals(List.of("scene.place", "scene.place.about", "scene.time", "scene.person.1", "scene.person.1.voice",
                "scene.person.2", "scene.person.2.voice", "scene.person.3", "scene.person.3.voice", "scene.person.4",
                "scene.person.4.voice"), facts.stream().map(PublicFact::id).toList());
        assertTrue(tokens(facts) <= 1_200, "estimated tokens " + tokens(facts));
    }

    /** Even a voice at its longest is a fact the narration contract accepts. */
    @Test
    void theLongestVoiceIsStillAFact() {
        var line = it("è".repeat(140));
        var voice = new Voice(en("x".repeat(5_000)), it("y".repeat(5_000)), "lei", List.of(line, line, line, line));
        var told = SceneCard.facts(new Scene(SupportedLocale.IT, "Aria", 0, null, null,
                List.of(new Person(MARA, "M".repeat(500), null, null, voice)), List.of(), List.of(), List.of())).getLast();
        assertEquals("scene.person.1.voice", told.id());
        assertEquals(3, told.text().chars().filter(letter -> letter == '“').count());
        assertTrue(told.text().length() <= PublicFact.MAX_TEXT, "characters " + told.text().length());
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
                IntStream.range(0, 9).mapToObj(n -> new Person(new UUID(1, n), "Person " + n, null, null, null)).toList(),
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
                en(long400), null)).toList();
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

    /**
     * Even names, roles and promises at their longest never pass the budget: a fact that does not fit is left out and the next one
     * is tried.
     */
    @Test
    void neverPassesTheBudget() {
        String wide = "è".repeat(5_000);
        // Not the words of the name, because such a role is left out (P22.4-B).
        var role = en("ò".repeat(5_000));
        var people = IntStream.range(0, 4).mapToObj(n -> new Person(new UUID(1, n), wide, role, en(wide),
                new Voice(en(wide), en(wide), null, List.of(en(wide))))).toList();
        var promises = IntStream.range(0, 4).mapToObj(n -> new Promise(CommitmentKind.PROMISE, ARIA, wide, MARA, wide,
                en(wide), 0L)).toList();
        var full = List.of(en(wide), en(wide), en(wide), en(wide), en(wide), en(wide));
        var facts = SceneCard.facts(new Scene(SupportedLocale.IT, wide, 1, en(wide), en(wide), people, promises, full, full));
        var ids = facts.stream().map(PublicFact::id).toList();
        assertTrue(tokens(facts) <= 1_200, "estimated tokens " + tokens(facts));
        assertEquals(List.of("scene.place", "scene.time", "scene.person.1", "scene.person.2", "scene.person.3",
                "scene.quest.1"), ids);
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

    /** The facts of a scene with nobody but one described and voiced person. */
    private static List<String> spoken(SupportedLocale locale, Text description, Voice voice) {
        return rendered(new Scene(locale, "Aria", 0, null, null, List.of(new Person(MARA, "Mara", null, description, voice)),
                List.of(), List.of(), List.of()));
    }

    /** The facts about the authored moment in a scene with nothing else but its time. */
    private static List<String> moment(SupportedLocale locale, Authored authored) {
        var facts = rendered(new Scene(locale, "Aria", 0, null, null, List.of(), List.of(), List.of(), List.of(), List.of(),
                WorldCalendar.STANDARD, authored));
        assertTrue(facts.getFirst().startsWith("scene.time|"), "the moment comes after the time");
        return facts.subList(1, facts.size());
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
