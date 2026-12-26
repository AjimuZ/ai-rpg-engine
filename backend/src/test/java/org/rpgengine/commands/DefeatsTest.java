package org.rpgengine.commands;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.rpgengine.inventory.InventoryModel;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** What a lost fight may leave somebody owing, whatever a pack calls it and however it stacks (P22.12-D2, ADR 0103). No database. */
class DefeatsTest {
    /** Construct a stateless fixture. */
    DefeatsTest() { }

    private static Defeats.Owed owed(String name) {
        return new Defeats.Owed("porter", "coin", Map.of("en", new TopicRules.Wording(name, "en"), "it",
                new TopicRules.Wording(name, "en")), 20, 60);
    }

    /** The terms stay one short line, or settling the lost fight would be refused for ever. */
    @Test
    void statesTheTermsInOneShortLine() {
        assertEquals(List.of("Hand over 20 × Old Coin.", "Consegnare 20 × Old Coin."), List.of(owed(" Old\n Coin ").terms("en"),
                owed(" Old\n Coin ").terms("it")));
        assertEquals("Hand over 20 × " + "n".repeat(200) + ".", owed("n".repeat(4_000)).terms("en"));
    }

    /** No more is owed than one payment can take, also for an item whose stacks the compiler does not see. */
    @Test
    void owesNoMoreThanOnePaymentHolds() {
        assertEquals(List.of(16, 15, 999), List.of(Defeats.payable(20, 1), Defeats.payable(15, 1), Defeats.payable(999, 100)));
        assertEquals(16, InventoryModel.MAX_SPENT_STACKS);
    }
}
