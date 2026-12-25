/**
 * Wire contract of the shops the player can use now (P17.1-D.5, docs/13 "P17.1-D.4 shops"): strict parsing of
 * `GET /api/v1/campaigns/{id}/shops`. A reply of another scope, a missing or extra field, a price below one or the same stack twice is
 * refused whole, so the page never shows a deal the server did not describe.
 */
import { isUuid } from '../library/saved-library-client';
import { CampaignProtocolError, PanelText, panelText } from './campaign-protocol';

/** Most shops of one reply, as many merchants as a pack may declare, and most wares of one side, as the server cuts them. */
const MAX_SHOPS = 16;
export const MAX_WARES = 200;

/** One stack with the price of one unit, in units of the shop's money. */
export interface ShopWare {
  /** The stack the commands name. */
  readonly itemId: string;
  readonly definitionId: string;
  readonly name: PanelText | null;
  readonly rarity: string | null;
  readonly rarityName: PanelText | null;
  readonly quantity: number;
  readonly unitPrice: number;
}
/** One merchant, what it sells and what the player holds that it would buy. */
export interface Shop {
  readonly merchantActorId: string;
  /** What the player calls the merchant. */
  readonly name: string;
  readonly currencyId: string;
  readonly currencyName: PanelText | null;
  /** The merchant's money. */
  readonly purse: number;
  /** The player's money. */
  readonly wallet: number;
  readonly stock: readonly ShopWare[];
  /** Stacks it sells, listed or not. */
  readonly stockTotal: number;
  readonly purchases: readonly ShopWare[];
  readonly purchasesTotal: number;
}
/** The shops of one revision; none when nobody trades here. */
export interface ShopView { readonly stateRevision: number; readonly locale: 'en' | 'it'; readonly shops: readonly Shop[] }

/** Throw an `invalid` protocol failure for one field. */
function invalid(field: string): never { throw new CampaignProtocolError('invalid', `Invalid shop field: ${field}`); }

/** Read an object that has exactly these fields. */
function exact(value: unknown, keys: readonly string[], field: string): Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) invalid(field);
  const source = value as Record<string, unknown>;
  if (Object.keys(source).length !== keys.length || keys.some((key) => !Object.hasOwn(source, key))) invalid(field);
  return source;
}
function count(value: unknown, minimum: number, field: string): number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= minimum ? value : invalid(field);
}
function identifier(value: unknown, field: string, maximum = 260): string {
  return typeof value === 'string' && value.trim().length > 0 && value.length <= maximum ? value : invalid(field);
}
function identity(value: unknown, field: string): string { return isUuid(value) ? value : invalid(field); }

/** Read one side of a shop; a stack is listed once, and the total is never below what is listed. */
function wares(value: unknown, total: unknown, field: string): readonly ShopWare[] {
  if (!Array.isArray(value) || value.length > MAX_WARES) invalid(field);
  const rows = (value as unknown[]).map((entry): ShopWare => {
    const row = exact(entry, ['itemId', 'definitionId', 'name', 'rarity', 'rarityName', 'quantity', 'unitPrice'], field);
    return { itemId: identity(row['itemId'], 'itemId'), definitionId: identifier(row['definitionId'], 'definitionId'), name: panelText(row, 'name'),
      rarity: row['rarity'] === null ? null : identifier(row['rarity'], 'rarity', 200), rarityName: panelText(row, 'rarityName'),
      quantity: count(row['quantity'], 1, 'quantity'), unitPrice: count(row['unitPrice'], 1, 'unitPrice') };
  });
  if (new Set(rows.map((row) => row.itemId)).size !== rows.length) invalid('itemId');
  if (count(total, 0, field) < rows.length) invalid(field);
  return rows;
}

/**
 * Validate the shops of one campaign.
 *
 * @param value decoded JSON body
 * @param adventureId adventure requested by the route
 * @param campaignId campaign requested by the route
 * @throws CampaignProtocolError `invalid` for a foreign scope or any field that does not have the promised form
 */
export function parseShops(value: unknown, adventureId: string, campaignId: string): ShopView {
  const source = exact(value, ['scope', 'locale', 'shops'], 'shops');
  const scope = exact(source['scope'], ['adventureId', 'campaignId', 'contentRevisionId', 'stateRevision'], 'scope');
  if (identity(scope['adventureId'], 'scope') !== adventureId || identity(scope['campaignId'], 'scope') !== campaignId) invalid('scope');
  const locale = source['locale'];
  if (locale !== 'en' && locale !== 'it') invalid('locale');
  const list = source['shops'];
  if (!Array.isArray(list) || list.length > MAX_SHOPS) invalid('shops');
  const shops = (list as unknown[]).map((entry): Shop => {
    const row = exact(entry, ['merchantActorId', 'name', 'currencyId', 'currencyName', 'purse', 'wallet', 'stock', 'stockTotal', 'purchases',
      'purchasesTotal'], 'shops');
    return { merchantActorId: identity(row['merchantActorId'], 'merchantActorId'), name: identifier(row['name'], 'name', 200),
      currencyId: identifier(row['currencyId'], 'currencyId'), currencyName: panelText(row, 'currencyName'), purse: count(row['purse'], 0, 'purse'),
      wallet: count(row['wallet'], 0, 'wallet'), stock: wares(row['stock'], row['stockTotal'], 'stock'), stockTotal: row['stockTotal'] as number,
      purchases: wares(row['purchases'], row['purchasesTotal'], 'purchases'), purchasesTotal: row['purchasesTotal'] as number };
  });
  if (new Set(shops.map((shop) => shop.merchantActorId)).size !== shops.length) invalid('merchantActorId');
  return { stateRevision: count(scope['stateRevision'], 0, 'stateRevision'), locale: locale as 'en' | 'it', shops };
}
