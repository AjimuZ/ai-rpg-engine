package org.rpgengine.commands;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;

import org.rpgengine.inventory.MerchantRules;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Read side of buying and selling (P17.1-D.4, ADR 0088): the merchants the player of one campaign could deal with now. It applies
 * the gates of {@code BUY_ITEMS} and {@code SELL_ITEMS} — the exploration mode, decision and player binding of
 * {@link CommandSemantics}, and the perception, freedom and pinned prices of {@link CommandRules} — rather than a copy of them. A
 * merchant elsewhere, concealed, held captive, during a fight or under a paused campaign is therefore never confirmed to exist.
 *
 * <p>What the player may see of a merchant's goods is the caller's decision, with {@link #forSale} as its simplest form. Nothing here
 * writes, locks or draws.
 */
public final class ShopOffers {
    /** Static read helper with no state. */
    private ShopOffers() { }

    /**
     * Who trades at the player's location.
     *
     * @param player the acting player, or null when nobody may act
     * @param merchants the merchants, ordered by identity
     * @param values declared value of every priced item of the pinned closure, by canonical definition ID; the rules of a
     *        merchant turn it into a price
     */
    public record Here(UUID player, List<Merchant> merchants, Map<String, Integer> values) {
        /** Nobody trades here, or nobody may act. */
        static final Here NOBODY = new Here(null, List.of(), Map.of());

        /** Freeze the parts. */
        public Here {
            merchants = List.copyOf(merchants);
            values = Map.copyOf(values);
        }
    }

    /**
     * One merchant.
     *
     * @param actorId the merchant's actor
     * @param rules its pinned prices
     */
    public record Merchant(UUID actorId, MerchantRules rules) { }

    /**
     * List the merchants the campaign's player may deal with now.
     *
     * @param jdbc JDBC access joined to the caller's transaction, which has already authorized the campaign's scope
     * @param campaign campaign identity
     * @param content the campaign's pinned catalog, loaded before the caller's transaction by {@link CommandRuleCatalogs#pinned}
     * @return the player, the merchants and the values that price their goods
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public static Here here(JdbcTemplate jdbc, UUID campaign, CommandRuleCatalogs.Content content) {
        Objects.requireNonNull(jdbc, "jdbc");
        Objects.requireNonNull(campaign, "campaign");
        Objects.requireNonNull(content, "content");
        UUID player = CommandSemantics.explorer(jdbc, campaign);
        return player == null ? Here.NOBODY : CommandRules.merchants(jdbc, campaign, player, content);
    }

    /**
     * Name what the merchants sell, without quantities or prices: every definition of which one of them holds an unworn unit that has a
     * price. The money of a merchant is not for sale by that merchant.
     *
     * @param jdbc JDBC access joined to the caller's transaction
     * @param campaign campaign identity
     * @param here the merchants, from {@link #here}
     * @param limit most definitions named, 1 or more
     * @return canonical definition IDs in ascending order, each once
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public static List<String> forSale(JdbcTemplate jdbc, UUID campaign, Here here, int limit) {
        var goods = new TreeSet<String>();
        for (Merchant merchant : here.merchants()) {
            goods.addAll(jdbc.queryForList("select distinct i.definition_id from item_instance i where i.campaign_id = ? and i.actor_id = ? "
                    + "and i.definition_id <> ? and i.definition_id = any(?) and not exists(select 1 from equipment_assignment e where "
                    + "e.campaign_id = i.campaign_id and e.item_instance_id = i.id) order by i.definition_id limit ?", String.class,
                    campaign, merchant.actorId(), merchant.rules().currency(), here.values().keySet().toArray(new String[0]), limit));
        }
        return goods.stream().limit(limit).toList();
    }
}
