package org.rpgengine.narration;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentKind;
import org.rpgengine.knowledge.KnowledgeChange.CommitmentStatus;
import org.rpgengine.knowledge.KnowledgeChange.Stance;
import org.rpgengine.memory.TokenEstimator;
import org.rpgengine.narration.Recall.Candidate;
import org.rpgengine.narration.Recall.Fact;
import org.rpgengine.narration.Recall.Found;
import org.rpgengine.narration.Recall.Kind;
import org.rpgengine.narration.Recall.Memory;
import org.rpgengine.narration.Recall.Promise;
import org.rpgengine.narration.Recall.Scene;
import org.rpgengine.narration.Recall.Sentence;
import org.rpgengine.narration.Recall.Sighting;
import org.rpgengine.narration.Recall.Worth;
import org.rpgengine.narration.SceneCard.Text;
import org.rpgengine.presentation.SupportedLocale;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure proof of which memories are chosen, in what order, and how they are worded (P22.3, ADR 0074). What may be searched at all is
 * proven on a real campaign by {@code NarrationRecallTest}.
 */
class RecallTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String MARA = Recall.PERSON + new UUID(0, 1);

    /** A clue calls back when one scene in sixteen has it, and is worth nothing when more than one in two does. */
    @Test
    void aRareClueCallsBackAndACommonOneDoesNot() {
        var worth = worth(40, counted("two", 2, "three", 3, "half", 20));
        assertTrue(worth.rare(Set.of("two")));
        assertFalse(worth.rare(Set.of("three")));
        assertEquals(Math.log(2), worth.of(Set.of("half")), 1e-9);
        assertFalse(worth.rare(Set.of("half")));
        worth = worth(40, counted("common", 21));
        assertEquals(0, worth.of(Set.of("common")));
        assertFalse(worth.rare(Set.of("common")));
        assertFalse(worth.rare(Set.of()));
        // A word of a promise that no scene has is as rare as one that a single scene has.
        assertTrue(worth.rare(Set.of("never")));
        assertEquals(Math.log(40), worth.of(Set.of("never")), 1e-9);
    }

    /** The lines of one conversation are one occasion; the same number of separate moments, or somebody always there, is a habit. */
    @Test
    void aLongConversationIsNotAHabit() {
        assertTrue(at(48, 5, 6, 7, 8, 9, 10).rare(Set.of("bell")));
        assertTrue(at(48, 5, 8, 11, 14).rare(Set.of("bell")), "three commits apart is still one conversation");
        assertTrue(at(48, 5, 14, 40, 41, 42).rare(Set.of("bell")), "three occasions in forty-eight scenes");
        assertFalse(at(48, 5, 9, 13, 17).rare(Set.of("bell")), "four commits apart are four occasions");
        // Ten commits are one occasion and the eleventh starts another, so a companion never becomes rare.
        assertTrue(at(16, 1, 2, 3, 4, 5, 6, 7, 8).rare(Set.of("bell")));
        assertFalse(at(24, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11).rare(Set.of("bell")));
        assertFalse(at(100, IntStream.rangeClosed(1, 100).filter(turn -> turn % 5 < 2).toArray()).rare(Set.of("bell")));
    }

    /** Words that always come together are one habit; two rather rare words that seldom meet are a matter. */
    @Test
    void theWordsOfAHabitualPhraseCallNothingBack() {
        var worth = worth(32, List.of(Set.of("shall", "go"), Set.of("shall", "go"), Set.of("shall", "go"), Set.of("shall", "go"),
                Set.of("bridge", "toll"), Set.of("bridge"), Set.of("bridge"), Set.of("bridge"), Set.of("toll"), Set.of("toll"),
                Set.of("toll")));
        assertEquals(worth.of(Set.of("shall", "go")), worth.of(Set.of("bridge", "toll")), 1e-9);
        assertFalse(worth.rare(Set.of("shall", "go")));
        assertTrue(worth.rare(Set.of("bridge", "toll")));
        assertFalse(worth.rare(Set.of("bridge")));
    }

    /** A young campaign counts as sixteen scenes, so its one earlier scene can be recalled. */
    @Test
    void aShortCampaignRecallsToo() {
        assertTrue(worth(1, List.of(Set.of("mill"))).rare(Set.of("mill")));
        assertFalse(worth(2, List.of(Set.of("mill"), Set.of("mill"))).rare(Set.of("mill")));
        assertTrue(worth(0, List.of()).rare(Set.of(MARA)));
    }

    /** Of two scenes that match equally the first one is told first: asking again must not hide what was asked about. */
    @Test
    void theOldestOfEqualScenesComesFirst() {
        var worth = worth(100, List.of(Set.of("silver", "bell"), Set.of("silver", "bell")));
        assertEquals(List.of("planted", "asked"), keys(Recall.order(List.of(
                scene("asked", 50, "silver", "bell"), scene("planted", 5, "silver", "bell")), List.of(), worth)));
    }

    /** The four places: the best match, the best of the other sort, what the people call for, and the origin. Then the rest. */
    @Test
    void everySortOfMemoryHasAPlace() {
        var worth = worth(100, List.of(Set.of("eat", "honey", "winter"), Set.of(MARA)));
        var matches = List.of(scene("asked", 60, "eat", "honey", "winter"), scene("meeting", 5, MARA),
                new Candidate(Kind.PROMISE, "promise", 8, Set.of(MARA)), new Candidate(Kind.FACT, "fact", 9, Set.of("honey")));
        var called = List.of(new Candidate(Kind.SIGHTING, "seen", 99, Set.of()),
                new Candidate(Kind.PROMISE, "broken", 3, Set.of()));
        // The meeting is worth less than half of the best match, and is the origin because the person is what makes it telling.
        assertEquals(List.of("asked", "promise", "seen", "meeting", "broken", "fact"),
                keys(Recall.order(matches, called, worth)));
    }

    /** Without a telling person a weak scene is noise beside a strong one, however old it is. */
    @Test
    void aWeakSceneIsDroppedBesideAStrongOne() {
        var worth = worth(100, List.of(Set.of("eat", "honey", "winter"), Set.of("honey")));
        assertEquals(List.of("strong"), keys(Recall.order(List.of(scene("strong", 60, "eat", "honey", "winter"),
                scene("weak", 5, "honey")), List.of(), worth)));
    }

    /** Commits close to each other are one scene, and what is called for is told once even without any match. */
    @Test
    void nearbyMomentsAreOneScene() {
        var worth = worth(100, counted("mill", 3));
        assertEquals(List.of("first", "later"), keys(Recall.order(List.of(scene("first", 10, "mill"), scene("next", 13, "mill"),
                scene("later", 14, "mill")), List.of(), worth)));
        var meeting = scene("meeting", 7);
        assertEquals(List.of("meeting"), keys(Recall.order(List.of(), List.of(meeting, meeting), worth)));
    }

    /** People are found by their whole name, or by the part of it that is written as a name and belongs to nobody else. */
    @Test
    void findsThePeopleTheWordsName() {
        UUID mara = new UUID(0, 1);
        UUID orso = new UUID(0, 2);
        UUID iris = new UUID(0, 3);
        var known = new LinkedHashMap<UUID, String>();
        known.put(mara, "Captain Mara");
        known.put(orso, "Captain Orso");
        known.put(iris, "Iris");
        assertEquals(Set.of(mara), Recall.named("Is this Mara's coat?", known));
        assertEquals(Set.of(orso), Recall.named("where is captain orso", known));
        assertEquals(Set.of(), Recall.named("Yes, Captain!", known), "two people are called Captain");
        assertEquals(Set.of(), Recall.named("orso is a bear in Italian", known), "one part of a longer name needs its capital");
        assertEquals(Set.of(mara, iris), Recall.named("Iris and Mara", known));
        assertEquals(Set.of(), Recall.named("", known));
        UUID ferryman = new UUID(0, 4);
        known.put(ferryman, "The Ferryman");
        assertEquals(Set.of(), Recall.named("The road is long.", known), "an article names nobody");
        assertEquals(Set.of(ferryman), Recall.named("Ask the ferryman.", known));
        assertEquals(Set.of(ferryman), Recall.named("Any Ferryman will do.", known));
    }

    /** Words that only greet or ask are left out, whatever their capitals. */
    @Test
    void leavesOutWordsThatOnlyGreetOrAsk() {
        assertEquals("do you the old mill", Recall.topic("Hello, do you remember the old mill?", SupportedLocale.EN));
        assertEquals("", Recall.topic("Good morning!", SupportedLocale.EN));
        assertEquals("ti del vecchio mulino", Recall.topic("Buongiorno, ti ricordi del vecchio mulino?", SupportedLocale.IT));
    }

    /** A sentence keeps the quotation mark that closes it. */
    @Test
    void cutsSentences() {
        assertEquals(List.of("One.", "Two!", "“Three?”", "Four"), Recall.sentences("One. Two! “Three?” Four"));
        assertEquals(List.of(), Recall.sentences(null));
    }

    /** A quotation starts at the sentence that shares most and grows in whole sentences, after it first and then before it. */
    @Test
    void quotesAroundTheSentenceThatSharesMost() {
        var worth = worth(100, List.of(Set.of("silver")));
        var sentences = List.of(plain("The rain stops."), new Sentence(null, "A silver bell rings twice.", Set.of("silver")),
                plain("Nobody answers."));
        assertEquals("The rain stops. A silver bell rings twice. Nobody answers.", Recall.quote(sentences, worth, 58));
        assertEquals("A silver bell rings twice. Nobody answers.", Recall.quote(sentences, worth, 57));
        assertEquals("A silver bell rings twice.", Recall.quote(sentences, worth, 26));
        assertEquals("A silver bell rings…", Recall.quote(sentences, worth, 20));
        assertEquals("He waits. Mara: “Stay. I mean it.”", Recall.quote(List.of(plain("He waits."),
                new Sentence("Mara", "Stay.", Set.of()), new Sentence("Mara", "I mean it.", Set.of())), worth, 400));
    }

    /** Every kind of memory in English, dated and attributed. */
    @Test
    void wordsEveryKindInEnglish() {
        assertEquals(List.of("recall.1|Memory of day 3. Aria to Mara: \"Meet me at the mill.\". As told then: \"Mara nods. Mara: "
                + "“I will.”\".",
                "recall.2|Memory of day 2: promise of Mara to Aria: \"I will row you across.\". Outcome, day 5: broken.",
                "recall.3|Aria knows: \"The bridge is out.\".",
                "recall.4|Last place where Aria saw Mara: Ford Camp, day 2. On day 4 Mara was not there."),
                rendered(SupportedLocale.EN, false, List.of(
                        new Scene(3, "Mara", List.of(), List.of(plain("Meet me at the mill.")),
                                List.of(plain("Mara nods."), new Sentence("Mara", "I will.", Set.of())), SupportedLocale.EN),
                        new Promise(2, CommitmentKind.PROMISE, "Mara", "Aria", en("I will row you across."),
                                CommitmentStatus.BROKEN, 5L),
                        new Fact(Stance.KNOWS, en("The bridge is out.")),
                        new Sighting("Mara", en("Ford Camp"), 2, false, 4L))));
    }

    /** Every kind in Italian, with the language of what was told or written in English, and the remark that more was found. */
    @Test
    void wordsEveryKindInItalian() {
        assertEquals(List.of("recall.1|Ricordo del giorno 3. Aria a Mara: \"Ci vediamo al mulino.\". "
                        + "Racconto di allora (testo in inglese): \"Mara nods.\".",
                "recall.2|Ricordo del giorno 2: accordo tra Mara e Aria (testo in inglese): \"Half now.\". Esito: ancora in sospeso.",
                "recall.3|Risaputo: \"Il ponte è crollato.\".",
                "recall.4|Ultimo luogo riferito a Aria per Mara: Campo del guado, giorno 2.",
                "recall.more|Esistono altri ricordi collegati che non compaiono qui."),
                rendered(SupportedLocale.IT, true, List.of(
                        new Scene(3, "Mara", List.of(), List.of(plain("Ci vediamo al mulino.")), List.of(plain("Mara nods.")),
                                SupportedLocale.EN),
                        new Promise(2, CommitmentKind.AGREEMENT, "Mara", "Aria", en("Half now."), CommitmentStatus.OPEN, null),
                        new Fact(null, it("Il ponte è crollato.")), new Sighting("Mara", it("Campo del guado"), 2, true, null))));
    }

    /** Only what is known is told as known. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"KNOWS|Aria knows|Aria sa",
            "BELIEVES|Aria believes, and may be wrong|Aria crede, e può sbagliare",
            "RUMORED|Rumor that reached Aria|Voce giunta a Aria", "SUSPECTS|Aria suspects|Aria sospetta",
            "DOUBTS|Aria doubts|Aria dubita"})
    void namesHowTheStatementIsHeld(Stance stance, String english, String italian) {
        assertEquals(List.of("recall.1|" + english + ": \"The bridge is out.\"."),
                rendered(SupportedLocale.EN, false, List.of(new Fact(stance, en("The bridge is out.")))));
        assertEquals(List.of("recall.1|" + italian + ": \"Il ponte è crollato.\"."),
                rendered(SupportedLocale.IT, false, List.of(new Fact(stance, it("Il ponte è crollato.")))));
    }

    /** A scene without a narration has only the player's words, one without them only what was told. */
    @Test
    void tellsWhicheverHalfOfASceneExists() {
        assertEquals(List.of("recall.1|Memory of day 1. Aria to Mara: \"Wait for me.\".",
                "recall.2|Memory of day 1. As told then: \"The gate falls shut.\"."),
                rendered(SupportedLocale.EN, false, List.of(
                        new Scene(1, "Mara", List.of(), List.of(plain("Wait for me.")), List.of(), null),
                        new Scene(1, null, List.of(), List.of(), List.of(plain("The gate falls shut.")), SupportedLocale.EN))));
    }

    /** Who else was there is named between the words and the prose, at most three of them, and with neither when there is none. */
    @Test
    void namesWhoElseWasThere() {
        assertEquals(List.of("recall.1|Memory of day 1. Aria to Mara: \"Wait for me.\". Among those present then: Oswin, Edda. As told "
                + "then: \"The gate falls shut.\".", "recall.2|Memory of day 2. Among those present then: Ada, Bo, Cy. As told then: "
                + "\"The gate falls shut.\"."),
                rendered(SupportedLocale.EN, false, List.of(
                        new Scene(1, "Mara", List.of("Oswin", "Edda"), List.of(plain("Wait for me.")),
                                List.of(plain("The gate falls shut.")), SupportedLocale.EN),
                        new Scene(2, null, List.of("Ada", "Bo", "Cy", "Dan"), List.of(), List.of(plain("The gate falls shut.")),
                                SupportedLocale.EN))));
        assertEquals(List.of("recall.1|Ricordo del giorno 1. Aria a Mara: \"Aspettami.\". Tra i presenti di allora: Oswin."),
                rendered(SupportedLocale.IT, false, List.of(
                        new Scene(1, "Mara", List.of("Oswin"), List.of(plain("Aspettami.")), List.of(), null))));
    }

    /** The first scene with a narration is quoted at length and the others briefly. */
    @Test
    void quotesTheFirstSceneAtLength() {
        var talk = List.of(plain("word ".repeat(200).strip()));
        var facts = rendered(SupportedLocale.EN, false, List.of(
                new Scene(1, "Mara", List.of(), List.of(plain("Wait for me.")), List.of(), null),
                new Scene(2, "Mara", List.of(), talk, talk, SupportedLocale.EN),
                new Scene(3, "Mara", List.of(), talk, talk, SupportedLocale.EN)));
        assertEquals("recall.2|Memory of day 2. Aria to Mara: \"" + words(32) + "\". As told then: \"" + words(80) + "\".",
                facts.get(1));
        assertEquals("recall.3|Memory of day 3. Aria to Mara: \"" + words(16) + "\". As told then: \"" + words(28) + "\".",
                facts.get(2));
        assertEquals(3, facts.size());
    }

    /**
     * Texts at their longest never pass 800 estimated tokens; what does not fit is skipped, the next one is tried, and it is
     * said.
     */
    @Test
    void neverPassesTheBudget() {
        String wide = "è".repeat(5_000);
        var talk = List.of(plain(wide));
        var memories = List.<Recall.Memory>of(new Scene(1, wide, List.of(), talk, talk, SupportedLocale.EN),
                new Promise(1, CommitmentKind.PROMISE, wide, "Aria", en(wide), CommitmentStatus.OPEN, null),
                new Fact(Stance.KNOWS, en("The bridge is out.")));
        var facts = Recall.facts(SupportedLocale.EN, "Aria", memories, false, worth(0, List.of()));
        assertEquals(List.of("recall.1", "recall.2", "recall.more"), facts.stream().map(PublicFact::id).toList());
        assertEquals("Aria knows: \"The bridge is out.\".", facts.get(1).text());
        assertTrue(tokens(facts) <= 800, "estimated tokens " + tokens(facts));
        assertEquals(List.of(), Recall.facts(SupportedLocale.EN, "Aria", List.of(), true, worth(0, List.of())));
    }

    /** A quotation of so many words, cut and marked. */
    private static String words(int count) {
        return "word ".repeat(count).strip() + "…";
    }

    private static List<String> rendered(SupportedLocale locale, boolean more, List<Memory> memories) {
        return Recall.facts(locale, "Aria", memories, more, worth(0, List.of())).stream()
                .map(fact -> fact.id() + "|" + fact.text()).toList();
    }

    private static List<String> keys(List<Candidate> candidates) {
        return candidates.stream().map(Candidate::key).toList();
    }

    private static Candidate scene(String key, long revision, String... clues) {
        return new Candidate(Kind.SCENE, key, revision, Set.of(clues));
    }

    /** Scenes that each have one clue: a clue, then how many scenes have it. */
    private static List<Set<String>> counted(Object... clues) {
        var scenes = new ArrayList<Set<String>>();
        for (int index = 0; index < clues.length; index += 2) {
            scenes.addAll(Collections.nCopies((Integer) clues[index + 1], Set.of((String) clues[index])));
        }
        return scenes;
    }

    /** What clues are worth after so many scenes, of which only the given ones have any; each is an occasion of its own. */
    private static Worth worth(int scenes, List<Set<String>> having) {
        var searched = new ArrayList<Found>();
        for (int index = 0; index < scenes; index++) {
            searched.add(new Found(100L * index, index < having.size() ? having.get(index) : Set.of()));
        }
        return Worth.over(searched);
    }

    /** What the word "bell" is worth after so many scenes, one for each commit, when the scenes of these commits have it. */
    private static Worth at(int scenes, int... commits) {
        var having = IntStream.of(commits).boxed().collect(Collectors.toSet());
        // From the newest, because the order they are read in must not matter.
        return Worth.over(IntStream.rangeClosed(1, scenes).mapToObj(back -> scenes + 1 - back)
                .map(commit -> new Found(commit, having.contains(commit) ? Set.of("bell") : Set.of())).toList());
    }

    private static int tokens(List<PublicFact> facts) {
        return TokenEstimator.tokens(facts.stream().map(fact -> {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", fact.id());
            entry.put("text", fact.text());
            return JSON.writeValueAsString(entry);
        }).collect(Collectors.joining(",")));
    }

    /** A sentence of the narrator or of the player that shares nothing. */
    private static Sentence plain(String text) {
        return new Sentence(null, text, Set.of());
    }

    private static Text en(String value) {
        return new Text(value, SupportedLocale.EN);
    }

    private static Text it(String value) {
        return new Text(value, SupportedLocale.IT);
    }
}
