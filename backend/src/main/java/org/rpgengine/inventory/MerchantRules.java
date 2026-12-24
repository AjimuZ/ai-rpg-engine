package org.rpgengine.inventory;

import java.util.Objects;

/**
 * A merchant's fixed terms as its pack declares them (P17.1-D.1): the item it takes as money and the share of an item's
 * {@code value} it asks and pays. Prices come from pinned numbers only, never from rarity, artwork, prose or a model, so a
 * price cannot change between reading and confirming it. Pure; it holds no stock.
 *
 * <p>Both prices are whole units of the currency item, rounded in the merchant's favour, and {@code buyPercent} is at most
 * {@code sellPercent}. So {@code pays(v) <= asks(v)} for every value, and buying an item and selling it back never gains money.
 *
 * <p>The bounds keep one trade inside {@link ItemPlan#MAX_CHANGES}: 8 lines of at most 3 changes each, plus a payment of at
 * most {@link #MAX_PAYMENT_STACKS} stacks with 2 changes each, are 88 changes.
 *
 * @param currency canonical definition ID of the item used as money
 * @param currencyValue that item's own value, 1 or more
 * @param currencyStack that item's largest stack, at least {@link #MIN_CURRENCY_STACK}
 * @param sellPercent share of an item's value the player pays, 1..{@link #MAX_PERCENT}
 * @param buyPercent share of an item's value the merchant pays, 0..{@code sellPercent}; 0 means it buys nothing
 */
public record MerchantRules(String currency, int currencyValue, int currencyStack, int sellPercent, int buyPercent) {
    /** Most merchants one pack declares. */
    public static final int MAX_MERCHANTS = 16;
    /** Most stock lines of one merchant. */
    public static final int MAX_STOCK = 32;
    /** Most units of one stock line. */
    public static final int MAX_UNITS = 9999;
    /** Most stacks one stock line opens. */
    public static final int MAX_LINE_STACKS = 8;
    /** Smallest stack limit of an item used as money, so that a payment needs few stacks. */
    public static final int MIN_CURRENCY_STACK = 100;
    /** Most stacks of money a payment moves, and so the most a purse starts with. */
    public static final int MAX_PAYMENT_STACKS = 32;
    /** Largest share of an item's value, in percent. */
    public static final int MAX_PERCENT = 1000;
    /** Share asked when a pack declares none. */
    public static final int DEFAULT_SELL_PERCENT = 100;
    /** Share paid when a pack declares none. */
    public static final int DEFAULT_BUY_PERCENT = 50;

    /** Require money that can be counted and a merchant that never pays more than it asks. */
    public MerchantRules {
        Objects.requireNonNull(currency, "currency");
        if (currencyValue < 1 || currencyStack < MIN_CURRENCY_STACK) {
            throw new IllegalArgumentException("a currency has a value and stacks at least " + MIN_CURRENCY_STACK + " units");
        }
        if (sellPercent < 1 || sellPercent > MAX_PERCENT || buyPercent < 0 || buyPercent > sellPercent) {
            throw new IllegalArgumentException("a merchant asks 1.." + MAX_PERCENT + " percent and pays no more than it asks");
        }
    }

    /**
     * @param value an item's declared value, 1 or more
     * @return currency units the player pays for one unit, rounded up, so at least 1
     */
    public long asks(int value) {
        return Math.ceilDiv(share(value, sellPercent), 100L * currencyValue);
    }

    /**
     * @param value an item's declared value, 1 or more
     * @return currency units the merchant pays for one unit, rounded down; 0 means it does not buy the item
     */
    public long pays(int value) {
        return Math.floorDiv(share(value, buyPercent), 100L * currencyValue);
    }

    /** An unpriced item has value 0 in the pinned rules and can never be traded. */
    private static long share(int value, int percent) {
        if (value < 1) {
            throw new IllegalArgumentException("an item without a value has no price");
        }
        return Math.multiplyExact((long) value, percent);
    }
}
