package org.rpgengine.panels;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.IntToLongFunction;

import org.rpgengine.commands.CommandRuleCatalogs;
import org.rpgengine.commands.ShopOffers;
import org.rpgengine.knowledge.KnownNames;
import org.rpgengine.presentation.SupportedLocale;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The player-safe shop projection (P17.1-D.4, ADR 0088): the merchants the player can deal with now, what each sells and would buy,
 * and the price of one unit as {@code BUY_ITEMS} and {@code SELL_ITEMS} would count it. {@link ShopOffers} chooses the merchants
 * with the gates of those commands.
 *
 * <p><b>What it never holds.</b> A merchant elsewhere or one the player does not perceive, anything a person owns who trades
 * nothing, goods without a price, and what the pack says about the merchant besides its goods: percentages, goals, facts, routine or
 * bond. A merchant whose name the player has not learned is called by its label. The merchant's money is shown, because it decides
 * whether a sale can happen.
 *
 * <p>The scope is authorized and every row is read in one read-only repeatable-read snapshot, so the whole projection describes the
 * revision it names. Reading it never advances time, writes a row or starts work.
 */
@Service
public class ShopPanels {
    /** Most wares listed on each side of one shop; the full count is reported beside them. */
    static final int MAX_WARES = 200;
    /** Most stacks read for one side of one shop, so the counts stop there. */
    private static final int MAX_ROWS = 1000;

    private final JdbcTemplate jdbc;
    private final CommandRuleCatalogs catalogs;
    private final PanelContents contents;
    private final TransactionTemplate snapshot;

    /**
     * @param jdbc storage
     * @param manager transaction manager
     * @param catalogs pinned rule catalogs, read before the snapshot
     * @param contents pinned names, read before the snapshot
     */
    ShopPanels(JdbcTemplate jdbc, PlatformTransactionManager manager, CommandRuleCatalogs catalogs, PanelContents contents) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.catalogs = Objects.requireNonNull(catalogs, "catalogs");
        this.contents = Objects.requireNonNull(contents, "contents");
        snapshot = new TransactionTemplate(Objects.requireNonNull(manager, "manager"));
        snapshot.setReadOnly(true);
        snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        snapshot.setTimeout(15);
    }

    /**
     * Read the shops the player can use now.
     *
     * @param owner locally admitted owner
     * @param adventure adventure that must own the campaign
     * @param campaign campaign identity
     * @return the shops at one committed revision; none when nobody trades here, during a fight or while the campaign is paused
     * @throws PlayPanels.ScopeUnavailable for a missing, foreign or mismatched scope
     * @throws IllegalStateException inside an ambient transaction
     * @throws org.springframework.dao.DataAccessException for storage failures
     */
    public ShopPanel read(UUID owner, UUID adventure, UUID campaign) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(adventure, "adventure");
        Objects.requireNonNull(campaign, "campaign");
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("the shop panel requires an independent snapshot");
        }
        var pinned = jdbc.query("select c.content_revision_id from campaign c join adventure_workspace w on w.id = "
                + "c.adventure_id where c.id = ? and c.adventure_id = ? and w.owner_id = ?",
                (row, index) -> row.getObject(1, UUID.class), campaign, adventure, owner);
        if (pinned.isEmpty()) {
            throw new PlayPanels.ScopeUnavailable();
        }
        // Loaded outside the snapshot, as admission does: the pinned revision is frozen, so it is the snapshot's revision.
        var rules = catalogs.pinned(owner, adventure, campaign);
        PanelContent names = contents.load(adventure, pinned.getFirst()).orElse(null);
        return Objects.requireNonNull(snapshot.execute(status -> project(owner, adventure, campaign, rules, names)));
    }

    /** Authorize the scope again inside the snapshot and read every shop. */
    private ShopPanel project(UUID owner, UUID adventure, UUID campaign, CommandRuleCatalogs.Content rules, PanelContent names) {
        jdbc.execute("set local statement_timeout = '5s'");
        var heads = jdbc.query("select c.content_revision_id, c.state_revision, coalesce(p.narrative_locale, w.source_locale) "
                + "from campaign c join adventure_workspace w on w.id = c.adventure_id "
                + "left join presentation_campaign_settings p on p.campaign_id = c.id where c.id = ? and c.adventure_id = ? "
                + "and w.owner_id = ?", (row, index) -> new Head(new PlayPanels.Scope(adventure, campaign,
                        row.getObject(1, UUID.class), row.getLong(2)), SupportedLocale.fromTag(row.getString(3))),
                campaign, adventure, owner);
        if (heads.isEmpty()) {
            throw new PlayPanels.ScopeUnavailable();
        }
        var head = heads.getFirst();
        var here = ShopOffers.here(jdbc, campaign, rules);
        var called = KnownNames.of(jdbc, campaign, here.player(), here.merchants().stream().map(ShopOffers.Merchant::actorId).toList());
        var shops = new ArrayList<Shop>();
        for (var merchant : here.merchants()) {
            var prices = merchant.rules();
            var shelf = new Shelf(campaign, prices.currency(), here.values(), names, head.locale());
            var stock = shelf.wares(merchant.actorId(), prices::asks);
            var purchases = shelf.wares(here.player(), prices::pays);
            shops.add(new Shop(merchant.actorId(), called.get(merchant.actorId()), prices.currency(),
                    definitionName(names, head.locale(), prices.currency()), money(campaign, merchant.actorId(), prices.currency()),
                    money(campaign, here.player(), prices.currency()), stock.stream().limit(MAX_WARES).toList(), stock.size(),
                    purchases.stream().limit(MAX_WARES).toList(), purchases.size()));
        }
        return new ShopPanel(head.scope(), head.locale().tag(), List.copyOf(shops));
    }

    /** Units of the money an actor holds. */
    private long money(UUID campaign, UUID holder, String currency) {
        return Objects.requireNonNull(jdbc.queryForObject("select coalesce(sum(quantity), 0) from item_instance where campaign_id = ? "
                + "and actor_id = ? and definition_id = ?", Long.class, campaign, holder, currency));
    }

    /** What one side of a shop is read with. */
    private final class Shelf {
        private final UUID campaign;
        private final String currency;
        private final Map<String, Integer> values;
        private final PanelContent names;
        private final SupportedLocale locale;

        Shelf(UUID campaign, String currency, Map<String, Integer> values, PanelContent names, SupportedLocale locale) {
            this.campaign = campaign;
            this.currency = currency;
            this.values = values;
            this.names = names;
            this.locale = locale;
        }

        /**
         * Unworn goods of one holder with the price of one unit. The money itself, an item without a value and one whose price is
         * less than one coin are left out, because the commands refuse them.
         */
        List<Ware> wares(UUID holder, IntToLongFunction price) {
            var wares = new ArrayList<Ware>();
            jdbc.query("select i.id, i.definition_id, i.quantity from item_instance i where i.campaign_id = ? and i.actor_id = ? "
                    + "and i.definition_id <> ? and not exists(select 1 from equipment_assignment e where "
                    + "e.campaign_id = i.campaign_id and e.item_instance_id = i.id) order by i.definition_id collate \"C\", i.id limit ?",
                    row -> {
                        String definition = row.getString(2);
                        Integer value = values.get(definition);
                        long unit = value == null ? 0 : price.applyAsLong(value);
                        if (unit < 1) {
                            return;
                        }
                        var item = names == null ? null : names.characters().items().get(definition);
                        String rarity = item == null ? null : item.rarity();
                        wares.add(new Ware(row.getObject(1, UUID.class), definition, definitionName(names, locale, definition), rarity,
                                rarity == null ? null : names.nested(locale, "tiers", rarity).orElse(null), row.getInt(3), unit));
                    }, campaign, holder, currency, MAX_ROWS);
            return wares;
        }
    }

    /** @return the public name of a definition, or null without content or text */
    private static PlayPanels.Text definitionName(PanelContent content, SupportedLocale locale, String definition) {
        return content == null ? null : content.name(locale, definition).orElse(null);
    }

    /** The campaign at the snapshot's revision. */
    private record Head(PlayPanels.Scope scope, SupportedLocale locale) { }

    /**
     * The projection.
     *
     * @param scope identities and the revision it describes
     * @param locale narrative language of the names
     * @param shops the merchants here, ordered by identity
     */
    public record ShopPanel(PlayPanels.Scope scope, String locale, List<Shop> shops) { }

    /**
     * One merchant.
     *
     * @param merchantActorId the actor the commands name
     * @param name what the player calls the merchant
     * @param currencyId canonical item ID of the money
     * @param currencyName public name of the money, or null
     * @param purse units of the money the merchant holds
     * @param wallet units of the money the player holds
     * @param stock what the merchant sells, at most {@value #MAX_WARES} stacks
     * @param stockTotal how many stacks it sells
     * @param purchases the player's stacks the merchant would buy, at most {@value #MAX_WARES}
     * @param purchasesTotal how many stacks it would buy
     */
    public record Shop(UUID merchantActorId, String name, String currencyId, PlayPanels.Text currencyName, long purse, long wallet,
            List<Ware> stock, int stockTotal, List<Ware> purchases, int purchasesTotal) { }

    /**
     * One stack with its price.
     *
     * @param itemId the instance the commands name
     * @param definitionId canonical item ID
     * @param name public name, or null
     * @param rarity declared tier ID, or null
     * @param rarityName public name of the tier, or null
     * @param quantity units of the stack
     * @param unitPrice units of the money one unit costs or brings, 1 or more
     */
    public record Ware(UUID itemId, String definitionId, PlayPanels.Text name, String rarity, PlayPanels.Text rarityName,
            int quantity, long unitPrice) { }
}
