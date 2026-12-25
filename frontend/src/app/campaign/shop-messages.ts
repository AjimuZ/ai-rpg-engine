/**
 * Localized wording of the shops (P17.1-D.5).
 *
 * Every sentence is a `$localize` message with a stable ID and named placeholders; numbers arrive already formatted for the compiled
 * locale. The name of the money comes from the pack and can be in another language than the page, so sentences with an amount are
 * phrases that keep the language of that name. Names of merchants and goods are rendered on their own by the component.
 */
import { campaignErrorMessage } from './campaign-messages';
import { Phrase, within } from './phrase';
import { Shop } from './shop-protocol';
import { TradeRefusal, TradeSide } from './shop-trade';

/** Fixed labels of the section and its review. */
export function shopLabels() {
  return {
    title: $localize`:@@shop.title:Trade`,
    help: $localize`:@@shop.help:Choosing an item only opens a review. Nothing is bought or sold until you confirm it.`,
    none: $localize`:@@shop.none:Nobody here buys or sells anything.`,
    forSale: $localize`:@@shop.forSale:For sale`,
    nothingForSale: $localize`:@@shop.nothingForSale:Nothing for sale.`,
    wouldBuy: $localize`:@@shop.wouldBuy:Your items they would buy`,
    nothingToSell: $localize`:@@shop.nothingToSell:You have nothing they would buy. Items you are wearing are not listed.`,
    quantity: $localize`:@@shop.quantity:How many`,
    previewTitle: $localize`:@@combat.previewTitle:Review before sending`,
    confirm: $localize`:@@combat.confirm:Confirm and send`,
    cancel: $localize`:@@combat.cancel:Do not send`,
    sending: $localize`:@@combat.sending:Sending…`,
  };
}

/** Return the word of the button that opens a review. */
export function tradeVerb(side: TradeSide): string {
  return side === 'buy' ? $localize`:@@shop.buy:Buy` : $localize`:@@shop.sell:Sell`;
}

/** Return an amount of the shop's money; the identifier stands in for a missing name. */
export function moneyPhrase(amount: string, shop: Pick<Shop, 'currencyId' | 'currencyName'>): Phrase {
  return within((currency) => $localize`:@@shop.amount:${amount}:amount: ${currency}:currency:`,
    [{ text: shop.currencyName?.text ?? shop.currencyId, lang: shop.currencyName?.locale ?? null }]);
}
/** Return what the player has. */
export function walletPhrase(money: Phrase): Phrase { return within((amount) => $localize`:@@shop.wallet:You have: ${amount}:money:`, money); }
/** Return what the merchant can spend. */
export function pursePhrase(money: Phrase): Phrase { return within((amount) => $localize`:@@shop.purse:They can pay: ${amount}:money:`, money); }
/** Return the price of one unit. */
export function pricePhrase(money: Phrase): Phrase { return within((amount) => $localize`:@@shop.price:${amount}:money: each`, money); }
/** Return what an exchange costs or brings in, and what the player has afterwards. */
export function totalPhrase(side: TradeSide, total: Phrase): Phrase {
  return within((amount) => side === 'buy' ? $localize`:@@shop.pay:You pay: ${amount}:money:` : $localize`:@@shop.receive:You receive: ${amount}:money:`, total);
}
export function afterPhrase(money: Phrase): Phrase { return within((amount) => $localize`:@@shop.after:Afterwards you have: ${amount}:money:`, money); }

/** Return that a list was cut. */
export function shownMessage(shown: string, total: string): string {
  return $localize`:@@shop.partial:Showing ${shown}:shown: of ${total}:total: entries.`;
}

/** Return why the reviewed exchange cannot be sent as it is. */
export function tradeRefusalMessage(refusal: TradeRefusal, side: TradeSide, maximum: string): string {
  switch (refusal) {
    case 'QUANTITY': return $localize`:@@shop.refusedQuantity:Choose a whole number between 1 and ${maximum}:maximum:.`;
    case 'NOT_ENOUGH': return side === 'buy' ? $localize`:@@shop.refusedWallet:You do not have enough money for that.`
      : $localize`:@@shop.refusedPurse:They do not have enough money for that.`;
    case 'NOT_LISTED': return $localize`:@@combat.refusedUnavailable:That action is not available now. Nothing changed.`;
  }
}

/** Return why the last confirmed exchange did not go through; an unknown code gets the generic sentence. */
export function tradeProblemMessage(code: string): string {
  switch (code) {
    case 'LOST': return $localize`:@@combat.sendLost:The reply was lost. If you repeat the action, it is played at most once.`;
    case 'NOT_LISTED': case 'QUANTITY': case 'NOT_ENOUGH': return $localize`:@@combat.refusedUnavailable:That action is not available now. Nothing changed.`;
    default: return campaignErrorMessage(code);
  }
}
