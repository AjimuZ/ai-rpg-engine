package org.rpgengine.guide;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.rpgengine.presentation.SupportedLocale;

/**
 * The bundled help is complete in both languages and refuses an incomplete document. That the screen texts it quotes exist is a
 * repository check, because the backend is also tested without the interface sources beside it.
 */
class GuideHelpTest {
    /** Construct a stateless fixture. */
    GuideHelpTest() { }

    /** Every topic exists in both languages under one identity, in one order, and says something different in each. */
    @Test
    void topicsAreCompleteInBothLanguages() {
        var help = GuideHelp.load();
        var english = help.topics(SupportedLocale.EN);
        var italian = help.topics(SupportedLocale.IT);
        assertEquals(List.of("topic:time", "topic:talking", "topic:results", "topic:starting-fights", "topic:fighting",
                "topic:quests", "topic:knowledge", "topic:promises", "topic:images", "topic:paused"),
                english.stream().map(GuideKnowledge.Entry::id).toList());
        assertEquals(english.stream().map(GuideKnowledge.Entry::id).toList(),
                italian.stream().map(GuideKnowledge.Entry::id).toList());
        for (int index = 0; index < english.size(); index++) {
            assertEquals(GuideKnowledge.Kind.TOPIC, english.get(index).kind());
            assertFalse(english.get(index).text().equals(italian.get(index).text()), english.get(index).id());
            assertFalse(english.get(index).title().equals(italian.get(index).title()), english.get(index).id());
        }
    }

    /** Values are inserted as they are, also when they look like a placeholder or a replacement group. */
    @Test
    void labelsInsertValuesOnce() {
        var help = GuideHelp.load();
        assertEquals("Obligation: {creditor} $1 owes you", help.label(SupportedLocale.EN, "promise.OWED_TO_YOU", "kind",
                "Obligation", "debtor", "{creditor} $1", "creditor", "you"));
        assertThrows(IllegalArgumentException.class, () -> help.label(SupportedLocale.EN, "promise.OWED_TO_YOU", "kind", "x"));
        assertThrows(IllegalArgumentException.class, () -> help.label(SupportedLocale.EN, "unknown"));
    }

    /** A document that lacks a language, a label, a bound or an identity is refused whole. */
    @Test
    void anIncompleteDocumentIsRefused() throws Exception {
        String bundled;
        try (var in = GuideHelp.class.getResourceAsStream(GuideHelp.RESOURCE)) {
            bundled = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        GuideHelp.parse(bundled.getBytes(StandardCharsets.UTF_8));
        for (var change : List.of(Map.entry("\"schemaVersion\": 1", "\"schemaVersion\": 2"),
                Map.entry("\"id\": \"talking\"", "\"id\": \"time\""),
                Map.entry("\"id\": \"talking\"", "\"id\": \"Talking to\""),
                Map.entry("\"it\": {\"title\": \"Parlare con qualcuno\"", "\"fr\": {\"title\": \"Parlare con qualcuno\""),
                Map.entry("\"title\": \"Parlare con qualcuno\"", "\"title\": \" \""),
                Map.entry("\"title\": \"Parlare con qualcuno\"", "\"title\": \"" + "a".repeat(GuideHelp.MAX_TITLE + 1) + "\""),
                Map.entry("\"text\": \"Scrivi ciò", "\"text\": \"" + "a".repeat(GuideHelp.MAX_TEXT) + " ciò"),
                Map.entry("\"place.title\": \"Dove ti trovi\",", ""),
                Map.entry("\"place.title\": \"Dove ti trovi\"", "\"place.other\": \"Dove ti trovi\""),
                Map.entry("Ti trovi in questo luogo: {name}.", "Ti trovi in questo luogo: {place}."),
                Map.entry("\"stopWords\"", "\"stops\""), Map.entry("{\n", "{{\n"))) {
            assertTrue(bundled.contains(change.getKey()), change.getKey());
            int at = bundled.indexOf(change.getKey());
            String broken = bundled.substring(0, at) + change.getValue() + bundled.substring(at + change.getKey().length());
            assertThrows(IllegalArgumentException.class, () -> GuideHelp.parse(broken.getBytes(StandardCharsets.UTF_8)),
                    change.toString());
        }
    }
}
