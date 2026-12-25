package org.rpgengine.narration;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.rpgengine.inference.contract.DisclosureGuard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure proof of what a person must not tell (P22.6-C, ADR 0082). Which texts the player has not learned is proven on a real campaign by
 * {@code CharacterReplyInPlayTest}.
 */
class WithheldTest {
    private static final Withheld.Labels LABELS = Withheld.Labels.of(Map.of("Aldous", "Old recluse", "Aldous Fenn", "Tall man"));

    /** A sentence is found inside a longer one, in any case, and never across two texts. */
    @Test
    void aPhraseIsFoundWithoutItsPunctuation() {
        var withheld = withheld("«The key is under the stone.»");
        assertTrue(withheld.in(List.of("Nothing.", "Knows that THE KEY is under the stone, and is ashamed.")));
        assertFalse(withheld.in(List.of("The key is", "under the stone.")));
        assertEquals(List.of("The key is under the stone"), guarded(withheld));
        assertFalse(new Withheld(List.of(), LABELS::in).in(List.of("The key is under the stone.")));
    }

    /** A phrase with a name the player does not know is withheld with the name and with the label the card has in its place. */
    @Test
    void aNameIsWithheldInBothForms() {
        var withheld = withheld("Aldous stole the bell.");
        assertEquals(List.of("Aldous stole the bell", "Old recluse stole the bell"), guarded(withheld));
        assertTrue(withheld.in(List.of("Is ashamed because Aldous stole the bell.")));
        assertTrue(withheld.in(LABELS.in(List.of("Is ashamed because Aldous stole the bell."))));
    }

    /** What the player has read is not guarded, in whichever form it was read; the other form still is. */
    @Test
    void whatThePlayerHasReadIsNotGuarded() {
        assertEquals(List.of("Aldous stole the bell"),
                withheld("Aldous stole the bell.").guard(List.of("Mara: \"Old recluse stole the bell!\"")).markers());
        assertEquals(List.of(), withheld("The bell is lost.").guard(List.of("They say that the bell is lost.")).markers());
    }

    /** An ordinary expression does not count, a long text counts by its first whole words, and the first ones are guarded. */
    @Test
    void staysInsideTheBoundsOfAGuard() {
        assertEquals(List.of(), guarded(withheld("Not today...")));
        String text = "The first word of many is here and then come others ".repeat(6);
        String phrase = guarded(withheld(text)).getFirst();
        assertTrue(phrase.length() <= DisclosureGuard.MAX_MARKER && phrase.length() > 180 && text.startsWith(phrase + " "), phrase);
        var many = IntStream.range(0, 400).mapToObj(number -> "The secret with the number " + number + ".").toList();
        var withheld = new Withheld(many, LABELS::in);
        assertEquals(DisclosureGuard.MAX_MARKERS, guarded(withheld).size());
        assertEquals("The secret with the number 0", guarded(withheld).getFirst());
        assertTrue(withheld.in(List.of("Keeps the secret with the number 399.")), "one that is not guarded is still compared");
    }

    /** Only whole names become labels, the longest first, and a label is taken as it is written. */
    @Test
    void namesBecomeLabels() {
        assertEquals("Tall man, Old recluse and Aldousson.", LABELS.in("Aldous Fenn, Aldous and Aldousson."));
        assertEquals("The $1 of the mill", Withheld.Labels.of(Map.of("Mara", "The $1")).in("Mara of the mill"));
        assertEquals("Mara", Withheld.Labels.of(Map.of()).in("Mara"));
    }

    private static Withheld withheld(String text) {
        return new Withheld(List.of(text), LABELS::in);
    }

    private static List<String> guarded(Withheld withheld) {
        return withheld.guard(List.of()).markers();
    }
}
