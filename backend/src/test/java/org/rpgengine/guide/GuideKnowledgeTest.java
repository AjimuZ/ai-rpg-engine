package org.rpgengine.guide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.panels.PlayPanels;
import org.rpgengine.presentation.SupportedLocale;

/** What the help knows is what the panels show, worded with the character's stance; matching is deterministic and never guesses. */
class GuideKnowledgeTest {
    private static final GuideHelp HELP = GuideHelp.load();
    private static final UUID CLAIM = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final UUID PROMISE = UUID.fromString("00000000-0000-0000-0000-0000000000d1");

    /** Construct a stateless fixture. */
    GuideKnowledgeTest() { }

    /** Each part of the panels becomes one entry, in reading order, and each entry can be cited by an inference task. */
    @Test
    void everythingThePanelsShowBecomesAnEntry() {
        var facts = GuideKnowledge.facts(HELP, panels(), SupportedLocale.EN);
        assertEquals(List.of("place:here", "clock:now", "growth:now", "quest:1", "quest:2", "discovery:" + CLAIM,
                "promise:" + PROMISE, "resource:1", "condition:1", "ability:1", "item:1", "item:2", "loot:1"),
                facts.stream().map(GuideKnowledge.Entry::id).toList());
        assertEquals("You are at this place: Trailhead.", facts.get(0).text());
        assertEquals("Day 2, 07:05.", facts.get(1).text());
        assertEquals("Level 2, 110 experience points. Points to spend: 1 training, 0 attribute.", facts.get(2).text());
        assertEquals("Find the Waystone", facts.get(3).title());
        assertEquals("A quest: in progress. Visit the grove. Objective, still to do: Reach the grove. "
                + "Objective, optional, done: Bring food.", facts.get(3).text());
        assertEquals("other:pack#gate", facts.get(4).title(), "without a public name the identifier stands in");
        assertEquals("A quest: completed. How it ended: The gate is open.", facts.get(4).text());
        assertEquals("A rumor your character heard", facts.get(5).title());
        assertEquals("The warden hides a key.", facts.get(5).text());
        assertEquals("Promise: you owe Warden", facts.get(6).title());
        assertEquals("Guard the gate. Overdue since day 1, 01:00.", facts.get(6).text());
        assertEquals("3 of 8.", facts.get(7).text());
        assertEquals("You carry 1, and it is worn.", facts.get(10).text());
        assertEquals("You carry 7.", facts.get(11).text());
        assertEquals("Left here by Dummy: 1.", facts.get(12).text());
        for (var fact : facts) {
            assertEquals(GuideKnowledge.Kind.KNOWLEDGE, fact.kind());
            assertEquals(fact.id(), new PublicFact(fact.id(), fact.statement()).id());
        }
    }

    /** The wording follows the interface, while names and statements stay as they were written. */
    @Test
    void theWordingFollowsTheInterfaceLanguage() {
        var facts = GuideKnowledge.facts(HELP, panels(), SupportedLocale.IT);
        assertEquals("Ti trovi in questo luogo: Trailhead.", facts.get(0).text());
        assertEquals("Una voce che il tuo personaggio ha sentito", facts.get(5).title());
        assertEquals("The warden hides a key.", facts.get(5).text());
        assertEquals("Promessa: devi qualcosa a Warden", facts.get(6).title());
    }

    /** A save without a player still tells the time, and content without growth or loot adds no entry for them. */
    @Test
    void anEmptySaveKnowsOnlyTheTime() {
        var bare = new PlayPanels.Panels(null, "en", false, new PlayPanels.Clock(0, 1, 0, 0, 0), null, List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), new PlayPanels.Knowledge(0, List.of(), 0, List.of()),
                List.of(), new PlayPanels.Journal(List.of(), null), null, null);
        assertEquals(List.of("clock:now"), GuideKnowledge.facts(HELP, bare, SupportedLocale.EN).stream()
                .map(GuideKnowledge.Entry::id).toList());
        // The adventure's own words follow the hour (P22.10).
        var named = new PlayPanels.Panels(null, "en", true, new PlayPanels.Clock(64_800, 1, 18, 0, 0), null, List.of(), List.of(),
                List.of(), List.of(), List.of(), List.of(), new PlayPanels.Knowledge(0, List.of(), 0, List.of()), List.of(),
                new PlayPanels.Journal(List.of(), null), null, null, new PlayPanels.Calendar(text("Dusk"), text("Market Day"),
                        new PlayPanels.Date(3, text("Frost"), 412)));
        assertEquals("Day 1, 18:00. Market Day, Dusk, 3 Frost 412.", GuideKnowledge.facts(HELP, named, SupportedLocale.EN).getFirst()
                .text());
    }

    /** What is announced beforehand follows the hour, numbered like the quests; a deadline is told with its promise (P22.10-B). */
    @Test
    void knowsWhatIsComing() {
        var dusk = new PlayPanels.Calendar(text("Dusk"), text("Market Day"), null);
        var feast = new PlayPanels.Clock(237_600, 3, 18, 0, 0);
        var coming = new PlayPanels.Coming(List.of(new PlayPanels.Ahead("feast", text("Lantern Feast"),
                new PlayPanels.Place("grove", text("Lantern Grove")), feast, dusk),
                new PlayPanels.Ahead("comet", text("The Comet"), null, feast, dusk)),
                List.of(new PlayPanels.Deadline(PROMISE, "Warden", "Guard the gate.", "en", null, feast, null)));
        var facts = GuideKnowledge.facts(HELP, new PlayPanels.Panels(null, "en", true, new PlayPanels.Clock(64_800, 1, 18, 0, 0), null,
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), new PlayPanels.Knowledge(0, List.of(), 0, List.of()),
                List.of(), new PlayPanels.Journal(List.of(), null), null, null, dusk, coming), SupportedLocale.EN);
        assertEquals(List.of("clock:now", "coming:1", "coming:2"), facts.stream().map(GuideKnowledge.Entry::id).toList());
        assertEquals("Lantern Feast", facts.get(1).title());
        assertEquals("This happens on day 3, 18:00. Market Day, Dusk. Where: Lantern Grove.", facts.get(1).text());
        assertEquals("This happens on day 3, 18:00. Market Day, Dusk.", facts.get(2).text());
    }

    /** A public name can be looked up in the pack's terminology; an identifier shown for want of one cannot. */
    @Test
    void onlyAPublicNameLeadsToItsDefinition() {
        var facts = GuideKnowledge.facts(HELP, panels(), SupportedLocale.EN);
        assertEquals("trailhead", facts.get(0).definition());
        assertEquals("survey", facts.get(3).definition());
        assertNull(facts.get(4).definition(), "the name of a secret quest is secret text");
        assertNull(facts.get(5).definition());
        assertEquals("sword", facts.get(10).definition());
        assertNull(HELP.topics(SupportedLocale.EN).getFirst().definition());
        // A source is named by its title, except a discovery, whose title says only how it is held.
        assertEquals("Find the Waystone", facts.get(3).label());
        assertEquals("A rumor your character heard: The warden hides a key.", facts.get(5).label());
    }

    /** An answer may rest on the matches, then on place, time, open quests, topics, discoveries and promises, each once. */
    @Test
    void aWrittenAnswerRestsOnTheMostRelevantEntries() {
        var topics = HELP.topics(SupportedLocale.EN);
        var facts = GuideKnowledge.facts(HELP, panels(), SupportedLocale.EN);
        var matches = List.of(facts.get(10), facts.get(1));
        var expected = new ArrayList<>(List.of("item:1", "clock:now", "place:here", "quest:1"));
        topics.forEach(topic -> expected.add(topic.id()));
        expected.addAll(List.of("discovery:" + CLAIM, "promise:" + PROMISE));
        assertEquals(expected, GuideKnowledge.select(matches, topics, facts, panels(), 32).stream()
                .map(GuideKnowledge.Entry::id).toList());
        assertEquals(expected.subList(0, 3), GuideKnowledge.select(matches, topics, facts, panels(), 3).stream()
                .map(GuideKnowledge.Entry::id).toList());
    }

    /** Accents, case and endings do not matter, common words do not count, and either language can be asked in. */
    @Test
    void questionsFindTheirEntries() {
        assertEquals("topic:quests", first("Come accetto le MISSIONI?", SupportedLocale.IT));
        assertEquals("topic:quests", first("dov'è l'obiettivo della missione", SupportedLocale.IT));
        assertEquals("topic:knowledge", first("è la verita?", SupportedLocale.IT));
        assertEquals("topic:results", first("Who rolls the dice?", SupportedLocale.EN));
        assertEquals("topic:starting-fights", first("How can I start fighting an enemy", SupportedLocale.EN));
        assertEquals("place:here", first("Where am I?", SupportedLocale.EN));
        assertEquals("place:here", first("Dove sono?", SupportedLocale.IT));
        assertEquals("discovery:" + CLAIM, first("Who has a key?", SupportedLocale.EN));
        assertEquals("growth:now", first("What is my level?", SupportedLocale.EN));
        assertEquals("loot:1", first("Is there loot?", SupportedLocale.EN));
    }

    /** Nothing in common means no answer: a question of common words, of symbols or about something unknown finds nothing. */
    @Test
    void nothingIsGuessed() {
        for (String question : List.of("", "?!", "what is it and why", "che cosa è", "zeppelin", "in")) {
            assertEquals(List.of(), match(question, SupportedLocale.EN), question);
        }
    }

    /** A title outweighs a text, equal entries keep topics first and their given order, and the limit holds. */
    @Test
    void theOrderIsStable() {
        var entries = List.of(entry("item:1", GuideKnowledge.Kind.KNOWLEDGE, "Lantern", "A lamp."),
                entry("item:2", GuideKnowledge.Kind.KNOWLEDGE, "Oil", "It feeds a lantern."),
                entry("topic:light", GuideKnowledge.Kind.TOPIC, "Lanterns", "They burn."),
                entry("item:3", GuideKnowledge.Kind.KNOWLEDGE, "Lantern", "Another lamp."));
        assertEquals(List.of("topic:light", "item:1", "item:3", "item:2"),
                GuideKnowledge.match(HELP, "lantern lantern", entries, 9).stream().map(GuideKnowledge.Entry::id).toList());
        assertEquals(List.of("item:2", "topic:light", "item:1", "item:3"),
                GuideKnowledge.match(HELP, "lantern oil", entries, 9).stream().map(GuideKnowledge.Entry::id).toList());
        assertEquals(2, GuideKnowledge.match(HELP, "lantern", entries, 2).size());
        // Words that only begin alike are different words.
        assertEquals(List.of(), GuideKnowledge.match(HELP, "internal", List.of(entry("topic:x", GuideKnowledge.Kind.TOPIC,
                "Interface", "x")), 9));
    }

    /** A long text ends after a whole word, one without spaces between two characters, and both fit an inference fact. */
    @Test
    void longTextsAreCut() {
        String words = "word ".repeat(400);
        String cut = GuideKnowledge.cut(words);
        assertTrue(cut.length() <= GuideKnowledge.MAX_TEXT && cut.endsWith("word…"), cut.substring(cut.length() - 10));
        String emoji = "a" + "\uD83D\uDE00".repeat(900);
        String whole = GuideKnowledge.cut(emoji);
        assertTrue(whole.length() <= GuideKnowledge.MAX_TEXT);
        assertFalse(Character.isHighSurrogate(whole.charAt(whole.length() - 2)));
        assertEquals("short", GuideKnowledge.cut(" short "));
        var entry = entry("quest:1", GuideKnowledge.Kind.KNOWLEDGE, "Name", GuideKnowledge.cut(words));
        new PublicFact(entry.id(), entry.statement());
    }

    private static String first(String question, SupportedLocale locale) {
        var found = match(question, locale);
        return found.isEmpty() ? null : found.getFirst().id();
    }

    /** Ask with the topics before the player's knowledge, as the help section does. */
    private static List<GuideKnowledge.Entry> match(String question, SupportedLocale locale) {
        var entries = new ArrayList<>(HELP.topics(locale));
        entries.addAll(GuideKnowledge.facts(HELP, panels(), locale));
        return GuideKnowledge.match(HELP, question, entries, GuideKnowledge.MAX_MATCHES);
    }

    private static GuideKnowledge.Entry entry(String id, GuideKnowledge.Kind kind, String title, String text) {
        return new GuideKnowledge.Entry(id, kind, title, text, List.of(), null);
    }

    private static PlayPanels.Text text(String value) {
        return new PlayPanels.Text(value, "en", false);
    }

    /** Panels with one of everything. */
    private static PlayPanels.Panels panels() {
        var place = new PlayPanels.Place("trailhead", text("Trailhead"));
        var player = new PlayPanels.Character(UUID.randomUUID(), "Player", null, place, List.of(), List.of(), List.of());
        var survey = new PlayPanels.Quest("survey", text("Find the Waystone"), text("Visit the grove."), "active", 1,
                List.of(new PlayPanels.Objective("reach", text("Reach the grove."), false, false, null),
                        new PlayPanels.Objective("provisions", text("Bring food."), true, true, null)), null);
        var gate = new PlayPanels.Quest("other:pack#gate", null, null, "completed", 2, List.of(),
                new PlayPanels.Outcome("opened", "success", text("The gate is open."), List.of()));
        var knowledge = new PlayPanels.Knowledge(1, List.of(new PlayPanels.Discovery(CLAIM, "RUMORED", "TOLD",
                "Warden", "The warden hides a key.", "en", 1, 60)), 1, List.of(new PlayPanels.Promise(PROMISE, "PROMISE", "YOU_OWE",
                        "Player", "Warden", "Guard the gate.", "en", null, 3_600L, true, 1, null, null)));
        return new PlayPanels.Panels(new PlayPanels.Scope(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 3), "en",
                true, new PlayPanels.Clock(111_900, 2, 7, 5, 0), player,
                List.of(new PlayPanels.Resource("vigor", text("Vigor"), 0, 3, 8)),
                List.of(new PlayPanels.Condition("dazed", text("Dazed"), 1, 3)),
                List.of(new PlayPanels.Ability("steady", text("Catch Breath"), 1)),
                List.of(new PlayPanels.Item(UUID.randomUUID(), "sword", text("Sword"), 1, "ordinary", text("Ordinary"), "main-hand"),
                        new PlayPanels.Item(UUID.randomUUID(), "coin", text("Coin"), 7, "ordinary", text("Ordinary"), null)),
                List.of(), List.of(survey, gate), knowledge, List.of(), new PlayPanels.Journal(List.of(), null),
                new PlayPanels.Growth(2, null, 110, 100, 300L, 1, 0, List.of()),
                List.of(new PlayPanels.Lot(UUID.randomUUID(), "blade", text("Dummy"), "greatsword", text("Greatsword"), 1)));
    }
}
