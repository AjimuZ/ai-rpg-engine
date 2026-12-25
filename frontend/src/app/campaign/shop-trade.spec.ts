/** Shops (P17.1-D.5): strict parsing of the listing, and commands built only for an exchange the listing allows. */
import { describe, expect, it } from 'vitest';
import { CampaignProtocolError } from './campaign-protocol';
import { choiceKey } from './combat-actions';
import { entryKey } from './combat-entry';
import { ADVENTURE, CAMPAIGN, MERCHANT, OTHER_CAMPAIGN, SHOP_CLOAK, SHOP_POTIONS, SHOP_SHIELD, shopsBody } from './fixtures';
import { playerChoiceKey } from './player-choices';
import { parseShops, ShopView } from './shop-protocol';
import { resolveTrade, TradeChoice, tradeKey } from './shop-trade';

/** The fixture body, optionally changed first, parsed as the page parses it. */
function shopsWith(change: (body: Record<string, any>) => void = () => undefined): ShopView {
  const body = JSON.parse(JSON.stringify(shopsBody())) as Record<string, any>;
  change(body);
  return parseShops(body, ADVENTURE, CAMPAIGN);
}
const BUY: TradeChoice = { side: 'buy', merchantActorId: MERCHANT, itemId: SHOP_POTIONS, quantity: 2 };
const SELL: TradeChoice = { side: 'sell', merchantActorId: MERCHANT, itemId: SHOP_CLOAK, quantity: 1 };

describe('Shop listing', /** One broken field rejects the whole reply. */ () => {
  it('reads the shops exactly as sent, and none as nobody trading here', /** An empty list is an answer. */ () => {
    const view = shopsWith();
    expect([view.stateRevision, view.locale, view.shops.length]).toEqual([2, 'en', 1]);
    expect(view.shops[0]).toMatchObject({ merchantActorId: MERCHANT, name: 'Peddler', currencyId: 'coin', purse: 60, wallet: 1040, stockTotal: 2, purchasesTotal: 1 });
    expect(view.shops[0].stock.map((ware) => [ware.itemId, ware.name?.text ?? null, ware.rarity, ware.quantity, ware.unitPrice]))
      .toEqual([[SHOP_POTIONS, 'Potion', null, 3, 12], [SHOP_SHIELD, null, 'rare', 1, 2400]]);
    expect(parseShops(shopsBody({ none: true }), ADVENTURE, CAMPAIGN).shops).toEqual([]);
  });

  it.each<[string, (body: Record<string, any>) => void]>([
    ['a price below one', (body) => { body['shops'][0]['stock'][0]['unitPrice'] = 0; }],
    ['an empty stack', (body) => { body['shops'][0]['stock'][0]['quantity'] = 0; }],
    ['the same stack twice', (body) => { body['shops'][0]['stock'][1]['itemId'] = SHOP_POTIONS; }],
    ['the same merchant twice', (body) => { body['shops'].push(body['shops'][0]); }],
    ['a total below the list', (body) => { body['shops'][0]['stockTotal'] = 1; }],
    ['more wares than one side can list', (body) => { body['shops'][0]['purchases'] = Array(201).fill(body['shops'][0]['purchases'][0]); }],
    ['negative money', (body) => { body['shops'][0]['wallet'] = -1; }],
    ['a field nobody promised', (body) => { body['shops'][0]['sellPercent'] = 120; }],
    ['a missing field', (body) => { delete body['shops'][0]['currencyName']; }],
    ['another language', (body) => { body['locale'] = 'fr'; }],
    ['another campaign', (body) => { body['scope']['campaignId'] = OTHER_CAMPAIGN; }],
  ])('refuses %s', /** Nothing of a doubtful reply is shown. */ (_name, change) => {
    expect(() => shopsWith(change)).toThrow(CampaignProtocolError);
  });
});

describe('Purchases and sales', /** The page counts for the player; the engine counts again. */ () => {
  it('builds the closed payload without a price and tells the total and the money left', /** The command cannot carry a price. */ () => {
    expect(resolveTrade(shopsWith(), BUY)).toEqual({ ok: true, total: 24, walletAfter: 1016,
      command: { commandType: 'BUY_ITEMS', payload: { merchantActorId: MERCHANT, lines: [{ itemInstanceId: SHOP_POTIONS, quantity: 2 }] } } });
    expect(resolveTrade(shopsWith(), SELL)).toEqual({ ok: true, total: 40, walletAfter: 1080,
      command: { commandType: 'SELL_ITEMS', payload: { merchantActorId: MERCHANT, lines: [{ itemInstanceId: SHOP_CLOAK, quantity: 1 }] } } });
  });

  it.each<[string, TradeChoice, string]>([
    ['no unit', { ...BUY, quantity: 0 }, 'QUANTITY'],
    ['a part of a unit', { ...BUY, quantity: 1.5 }, 'QUANTITY'],
    ['no number at all', { ...BUY, quantity: Number.NaN }, 'QUANTITY'],
    ['more than the stack holds', { ...BUY, quantity: 4 }, 'QUANTITY'],
    ['more than the player has', { ...BUY, itemId: SHOP_SHIELD, quantity: 1 }, 'NOT_ENOUGH'],
    ['more than the merchant can pay', { ...SELL, quantity: 2 }, 'NOT_ENOUGH'],
    ['a stack of the other side', { ...BUY, itemId: SHOP_CLOAK }, 'NOT_LISTED'],
    ['a merchant who is not here', { ...BUY, merchantActorId: ADVENTURE }, 'NOT_LISTED'],
  ])('refuses %s', /** A refusal carries nothing to send. */ (_name, choice, refusal) => {
    expect(resolveTrade(shopsWith(), choice)).toEqual({ ok: false, refusal });
  });

  it('refuses everything without a list and spends the last coin', /** The limit itself is allowed. */ () => {
    expect(resolveTrade(null, BUY)).toEqual({ ok: false, refusal: 'NOT_LISTED' });
    expect(resolveTrade(shopsWith((body) => { body['shops'][0]['wallet'] = 24; }), BUY)).toMatchObject({ ok: true, walletAfter: 0 });
  });

  it('gives every quantity its own key, which no other kind of command can have', /** A lost reply never lends its identity. */ () => {
    expect(tradeKey(BUY)).not.toBe(tradeKey({ ...BUY, quantity: 3 }));
    const others = [choiceKey({ kind: 'end' }), entryKey({ templateId: 'x', openingStrike: null }), playerChoiceKey({ kind: 'advance', part: 'skill', id: 'x' }),
      playerChoiceKey({ kind: 'loot', encounterId: ADVENTURE, lotId: 'x' })];
    for (const key of [tradeKey(BUY), tradeKey(SELL)]) for (const other of others) expect(key.split(':')[0]).not.toBe(other.split(':')[0]);
  });
});
