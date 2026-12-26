package org.rpgengine.panels;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.narration.EventStatements;
import org.rpgengine.panels.Milestones.Kind;
import org.rpgengine.presentation.SupportedLocale;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What needs no database: how a long statement is cut, and that every kind has a weight a reader can order by (P22.13-A). */
class MilestonesTest {
    /** A line that fits stays, whatever stood between its words; a longer one ends after a word and says that something is missing. */
    @Test
    void aLongStatementIsCutAfterAWord() {
        assertEquals("One two.", Milestones.brief("One two.", 8));
        assertEquals("One two.", Milestones.brief("  One\n\ttwo. ", 8));
        assertEquals("One…", Milestones.brief("One two.", 7));
        assertEquals("One two…", Milestones.brief("One two three", 8));
        assertEquals("", Milestones.brief(" \n ", 8));
    }

    /** One endless word is cut where the room ends, and never in the middle of a character. */
    @Test
    void aWordWithoutAnEndIsCutBetweenCharacters() {
        assertEquals("aaaaaaa…", Milestones.brief("a".repeat(20), 8));
        String lamps = "\uD83C\uDFEE".repeat(20);
        assertEquals("\uD83C\uDFEE".repeat(7) + "…", Milestones.brief(lamps, 8));
        for (int most = 2; most < 30; most++) {
            String brief = Milestones.brief("Il guardiano " + lamps + " dorme.", most);
            assertTrue(brief.codePointCount(0, brief.length()) <= most, brief);
        }
    }

    /** What a contest came to stands at the end of its sentence, and is still there when the quotations are cut. */
    @Test
    void aLongContestKeepsItsEnd() {
        var ada = new UUID(1, 1);
        var ines = new UUID(1, 2);
        var stored = JsonMapper.shared().valueToTree(Map.of("actorId", ada.toString(), "counterpartyActorId", ines.toString(),
                "name", "The key of the tower and everything that is locked behind it", "statement", "You remind Ines of the winter. "
                        .repeat(5).strip(), "gained", 2, "offence", "Ines was threatened before.", "result", "lost", "outcome",
                "Ines keeps the key. ".repeat(8).strip()));
        String before = stored.toString();
        String told = EventStatements.state(SupportedLocale.EN, "CONTEST_STEP", 1, Milestones.shortened(stored, 40),
                Map.of(ada, "Ada", ines, "Ines")).orElseThrow();
        assertTrue(told.length() <= Milestones.MAX_WORDS, told);
        assertTrue(told.contains("In the end it is lost: \"Ines keeps the key."), told);
        assertTrue(told.contains("It helps a lot."), told);
        assertEquals(before, stored.toString(), "the event itself does not change");
    }

    /** The weights are the three the reader promises, and what cannot be undone has the highest. */
    @Test
    void everyKindHasAWeight() {
        for (Kind kind : Kind.values()) {
            assertTrue(kind.weight() >= 1 && kind.weight() <= 3, kind.name());
        }
        for (Kind kind : new Kind[] {Kind.ENDING, Kind.DEATH, Kind.QUEST_ENDED, Kind.PROMISE_BROKEN, Kind.TOGETHER, Kind.PARTED}) {
            assertEquals(3, kind.weight(), kind.name());
        }
    }
}
