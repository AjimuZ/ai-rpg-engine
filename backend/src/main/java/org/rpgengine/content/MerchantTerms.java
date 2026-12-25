package org.rpgengine.content;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.rpgengine.inventory.MerchantRules;

/**
 * One merchant of a pinned closure with every item resolved (P17.1-D.2): its fixed prices and the stacks it starts with, its
 * stock and its money. Campaign creation stores the stacks, and the trade rules read the prices, so both see one reading of the
 * {@code merchant} block.
 *
 * <p>The compiler sees only the kind of an item that belongs to a dependency. Its value and stack limit are checked here,
 * where the whole closure is known.
 *
 * @param rules what it takes as money and the shares it asks and pays
 * @param goods stacks it starts with, the stock in authored order and then the money; every one fits its item's limit
 */
public record MerchantTerms(MerchantRules rules, List<Goods> goods) {
    /** Longest canonical ID an item stores; an ID qualified by the longest legal pack ID can exceed it by one character. */
    private static final int MAX_ID = 256;

    /** Require the prices and freeze the stacks. */
    public MerchantTerms {
        Objects.requireNonNull(rules, "rules");
        goods = List.copyOf(goods);
    }

    /**
     * One stack.
     *
     * @param definitionId canonical item ID
     * @param quantity units, 1..{@code maximumStack}
     * @param maximumStack the item's own stack limit
     */
    public record Goods(String definitionId, int quantity, int maximumStack) { }

    /**
     * Read the {@code merchant} block of a compiled NPC.
     *
     * @param snapshot closure the pack belongs to
     * @param pack pack that declares the NPC; its references are resolved from there
     * @param npc compiled NPC definition
     * @return its terms, or empty when it trades nothing
     * @throws IllegalArgumentException when an item of a dependency has no value, is used as money with too small a stack, or
     *         would need more stacks than one line or a purse may open
     */
    public static Optional<MerchantTerms> of(CampaignPackSnapshot snapshot, CompiledPack pack, Definition npc) {
        if (!(npc.data().get("merchant") instanceof Map<?, ?> shop)) {
            return Optional.empty();
        }
        var goods = new ArrayList<Goods>();
        for (Object entry : (List<?>) shop.get("stock")) {
            var line = (Map<?, ?>) entry;
            var item = item(snapshot, pack, line.get("item"));
            stacks(goods, item, number(line.get("quantity"), 1), MerchantRules.MAX_LINE_STACKS);
        }
        var money = item(snapshot, pack, shop.get("currency"));
        stacks(goods, money, number(shop.get("purse"), 0), MerchantRules.MAX_PAYMENT_STACKS);
        return Optional.of(new MerchantTerms(new MerchantRules(money.id(), money.value(), money.stack(),
                number(shop.get("sellPercent"), MerchantRules.DEFAULT_SELL_PERCENT),
                number(shop.get("buyPercent"), MerchantRules.DEFAULT_BUY_PERCENT)), goods));
    }

    /** An item as a merchant sees it. */
    private record Item(String id, int value, int stack) { }

    /** Resolve one item reference and require a price. */
    private static Item item(CampaignPackSnapshot snapshot, CompiledPack pack, Object reference) {
        var resolved = snapshot.resolve(pack, (String) reference, "item");
        int value = number(resolved.definition().data().get("value"), 0);
        if (value < 1 || resolved.id().length() > MAX_ID) {
            throw new IllegalArgumentException("a merchant trades only items with a value: " + reference);
        }
        return new Item(resolved.id(), value, number(resolved.definition().data().get("maxStack"), 1));
    }

    /** Split a quantity into stacks the item allows; zero units open none. */
    private static void stacks(List<Goods> goods, Item item, int quantity, int most) {
        if (quantity > (long) item.stack() * most) {
            throw new IllegalArgumentException("a merchant's goods need more than " + most + " stacks: " + item.id());
        }
        for (int left = quantity; left > 0; left -= item.stack()) {
            goods.add(new Goods(item.id(), Math.min(left, item.stack()), item.stack()));
        }
    }

    /** Read a compiled whole number, or the default of an omitted one. */
    private static int number(Object value, int fallback) {
        return value instanceof Number number ? number.intValue() : fallback;
    }
}
