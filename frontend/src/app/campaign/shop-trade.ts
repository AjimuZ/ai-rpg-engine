/**
 * Purchases and sales the player may confirm (P17.1-D.5): validates one against the listed shops and builds the closed `BUY_ITEMS` or
 * `SELL_ITEMS` command.
 *
 * Everything here is pure and total. The total is the listed unit price times the quantity, shown before the player confirms; the
 * command states no price, because the engine counts it again and refuses what no longer holds.
 */
import { TacticalCommand } from './combat-actions';
import { Shop, ShopView, ShopWare } from './shop-protocol';

/** The player buys from the merchant or sells to it. */
export type TradeSide = 'buy' | 'sell';
/** Some units of one stack, exchanged with one merchant. */
export interface TradeChoice { readonly side: TradeSide; readonly merchantActorId: string; readonly itemId: string; readonly quantity: number }

/** Why a choice cannot be sent: it is not listed, the number is not possible, or the side that pays has too little money. */
export type TradeRefusal = 'NOT_LISTED' | 'QUANTITY' | 'NOT_ENOUGH';
export type TradeResolution =
  | { readonly ok: true; readonly command: TacticalCommand; readonly total: number; readonly walletAfter: number }
  | { readonly ok: false; readonly refusal: TradeRefusal };

/** Stable identity of a listed stack, on either side of a shop. */
export function wareKey(choice: Pick<TradeChoice, 'side' | 'merchantActorId' | 'itemId'>): string {
  return `${choice.side}:${choice.merchantActorId}:${choice.itemId}`;
}

/** Stable identity of a choice. Another quantity is another choice, so a lost reply never lends its request identity to it. */
export function tradeKey(choice: TradeChoice): string { return `${wareKey(choice)}:${choice.quantity}`; }

/** Find the listed shop and stack of a choice, or null. */
export function findWare(view: ShopView | null, choice: Pick<TradeChoice, 'side' | 'merchantActorId' | 'itemId'>): { shop: Shop; ware: ShopWare } | null {
  const shop = view?.shops.find((candidate) => candidate.merchantActorId === choice.merchantActorId);
  const ware = (choice.side === 'buy' ? shop?.stock : shop?.purchases)?.find((candidate) => candidate.itemId === choice.itemId);
  return shop === undefined || ware === undefined ? null : { shop, ware };
}

/**
 * Validate one choice against the listed shops and build its command.
 *
 * Contract: returns a command only for a listed stack, a whole quantity from one to what the stack holds, and a total that the paying
 * side has. Everything else is a refusal and nothing to send.
 */
export function resolveTrade(view: ShopView | null, choice: TradeChoice): TradeResolution {
  const found = findWare(view, choice);
  if (found === null) return { ok: false, refusal: 'NOT_LISTED' };
  const { shop, ware } = found;
  if (!Number.isSafeInteger(choice.quantity) || choice.quantity < 1 || choice.quantity > ware.quantity) return { ok: false, refusal: 'QUANTITY' };
  const total = ware.unitPrice * choice.quantity;
  if (total > (choice.side === 'buy' ? shop.wallet : shop.purse)) return { ok: false, refusal: 'NOT_ENOUGH' };
  return { ok: true, total, walletAfter: choice.side === 'buy' ? shop.wallet - total : shop.wallet + total, command: {
    commandType: choice.side === 'buy' ? 'BUY_ITEMS' : 'SELL_ITEMS',
    payload: { merchantActorId: choice.merchantActorId, lines: [{ itemInstanceId: choice.itemId, quantity: choice.quantity }] } } };
}
