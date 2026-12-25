package org.rpgengine.narration;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.inference.contract.PublicFact;
import org.rpgengine.narration.LatelySaid.Exchange;
import org.rpgengine.narration.LatelySaid.Line;
import org.rpgengine.presentation.SupportedLocale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure proof of how the latest exchanges are worded for whoever did not tell them (P22.6-C, ADR 0082). Which publications are read is
 * proven on a real campaign by {@code CharacterReplyInPlayTest}.
 */
class LatelySaidTest {
    private static final Exchange ASKED = new Exchange(new UUID(0, 2), "Mara", "Where is the mill?",
            List.of(new Line(null, "Mara puts the glass down."), new Line("Mara", "Up the road.")), SupportedLocale.EN);
    private static final Exchange WALKED = new Exchange(new UUID(0, 1), null, null, List.of(new Line(null, "Rain begins to fall.")),
            SupportedLocale.EN);

    /** The oldest is told first, with who spoke; prose has no speaker, and a scene without words has no listener. */
    @Test
    void tellsTheLatestExchangesInOrder() {
        assertEquals(List.of("recent.1|Shortly before. As told then: \"Rain begins to fall.\".",
                "recent.2|Shortly before. Aria to Mara: \"Where is the mill?\". As told then: \"Mara puts the glass down. "
                        + "Mara: “Up the road.”\"."),
                told(LatelySaid.facts(List.of(ASKED, WALKED), "Aria", SupportedLocale.EN)));
        assertTrue(told(LatelySaid.facts(List.of(ASKED), "Aria", SupportedLocale.IT)).getFirst()
                .startsWith("recent.1|Poco prima. Aria a Mara: \"Where is the mill?\". Racconto di allora"));
    }

    /** An exchange with nothing left to quote is no fact and leaves no gap in the numbers. */
    @Test
    void nothingToQuoteIsNoFact() {
        var empty = new Exchange(new UUID(0, 3), null, null, List.of(), SupportedLocale.EN);
        assertEquals(List.of("recent.1|Shortly before. As told then: \"Rain begins to fall.\"."),
                told(LatelySaid.facts(List.of(WALKED, empty), "Aria", SupportedLocale.EN)));
        assertEquals(List.of(), LatelySaid.facts(List.of(), "Aria", SupportedLocale.EN));
    }

    private static List<String> told(List<PublicFact> facts) {
        return facts.stream().map(fact -> fact.id() + "|" + fact.text()).toList();
    }
}
