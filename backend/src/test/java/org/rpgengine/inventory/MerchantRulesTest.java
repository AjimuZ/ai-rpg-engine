package org.rpgengine.inventory;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Prices are whole units rounded in the merchant's favour, so no round trip gains money and nothing is free. */
class MerchantRulesTest {
    private static MerchantRules terms(int currencyValue, int sell, int buy) {
        return new MerchantRules("coin", currencyValue, 999, sell, buy);
    }

    @Test
    void theAskedPriceIsRoundedUpAndThePaidPriceDown() {
        assertEquals(1, terms(1, 100, 50).asks(1));
        assertEquals(0, terms(1, 100, 50).pays(1), "half a coin is no offer");
        assertEquals(7, terms(1, 100, 50).asks(7));
        assertEquals(3, terms(1, 100, 50).pays(7));
        assertEquals(9, terms(1, 120, 50).asks(7), "8.4 rounds up");
        assertEquals(36, terms(1, 120, 50).asks(30));
        assertEquals(15, terms(1, 120, 50).pays(30));
        assertEquals(8, terms(5, 120, 50).asks(30), "7.2 coins of value 5");
        assertEquals(3, terms(5, 120, 50).pays(30));
        assertEquals(1, terms(1_000_000, 1, 0).asks(1), "never free");
        assertEquals(0, terms(1, 100, 0).pays(1_000_000), "a merchant that buys nothing");
    }

    @Test
    void buyingAndSellingBackNeverGains() {
        for (int currency : new int[] {1, 2, 5, 7, 100}) {
            for (int sell : new int[] {1, 33, 100, 120, 1000}) {
                for (int buy : new int[] {0, 1, 33, 50, 100, 120, 1000}) {
                    if (buy > sell) {
                        continue;
                    }
                    var terms = terms(currency, sell, buy);
                    for (int value = 1; value <= 400; value++) {
                        assertTrue(terms.pays(value) <= terms.asks(value), currency + " " + sell + " " + buy + " " + value);
                    }
                }
            }
        }
    }

    @Test
    void theLargestValuesDoNotOverflow() {
        assertEquals(Math.ceilDiv(Integer.MAX_VALUE * 1000L, 100L), terms(1, 1000, 1000).asks(Integer.MAX_VALUE));
        assertEquals(1, terms(Integer.MAX_VALUE, 100, 100).pays(Integer.MAX_VALUE));
    }

    @Test
    void impossibleTermsAndUnpricedItemsAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> terms(0, 100, 50));
        assertThrows(IllegalArgumentException.class, () -> new MerchantRules("coin", 1, 99, 100, 50));
        assertThrows(IllegalArgumentException.class, () -> terms(1, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> terms(1, 1001, 50));
        assertThrows(IllegalArgumentException.class, () -> terms(1, 100, -1));
        assertThrows(IllegalArgumentException.class, () -> terms(1, 100, 101));
        assertThrows(NullPointerException.class, () -> new MerchantRules(null, 1, 999, 100, 50));
        assertThrows(IllegalArgumentException.class, () -> terms(1, 100, 50).asks(0));
        assertThrows(IllegalArgumentException.class, () -> terms(1, 100, 50).pays(0));
    }
}
