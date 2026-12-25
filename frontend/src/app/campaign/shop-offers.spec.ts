/** The shops on the page (P17.1-D.5): what the section shows, what a press does, and one command per confirmation in the playthrough view. */
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { routes } from '../app.routes';
import { LIBRARY_FETCH } from '../library/saved-library-client';
import { STORY_DRAFT_STORAGE } from '../preview/story-input-state';
import { ArtworkIndex } from './campaign-artwork';
import { ArtworkEntry } from './campaign-protocol';
import {
  ADVENTURE, CAMPAIGN, CampaignServer, encounterBody, json, MemoryStore, MERCHANT, panelsBody, resumeCard, SCOPE, SHOP_CLOAK, SHOP_POTIONS, SHOP_SHIELD, shopsBody,
  state, syncProvider,
} from './fixtures';
import { ShopOffers } from './shop-offers';
import { parseShops, ShopView } from './shop-protocol';
import { TradeChoice } from './shop-trade';

const shopsAt = (change: Parameters<typeof shopsBody>[0] = {}): ShopView => parseShops(shopsBody(change), ADVENTURE, CAMPAIGN);
const POTION = `buy:${MERCHANT}:${SHOP_POTIONS}`;
const BUCKLER = `buy:${MERCHANT}:${SHOP_SHIELD}`;
const MANTLE = `sell:${MERCHANT}:${SHOP_CLOAK}`;
const squash = (text: string | null | undefined) => (text ?? '').replace(/\s+/g, ' ').trim();

/** Render the section with its inputs and record what it emits. */
function render(view: ShopView | null = shopsAt()) {
  const fixture: ComponentFixture<ShopOffers> = TestBed.createComponent(ShopOffers);
  const confirmed: TradeChoice[] = [];
  fixture.componentInstance.confirmed.subscribe((choice) => confirmed.push(choice));
  const set = (inputs: Partial<{ view: ShopView | null; artwork: ArtworkIndex | null; sending: boolean; problem: string | null }>) => {
    for (const [name, value] of Object.entries(inputs)) fixture.componentRef.setInput(name, value);
    fixture.detectChanges();
  };
  set({ view });
  const root = fixture.nativeElement as HTMLElement;
  const text = (selector: string) => squash(root.querySelector(selector)?.textContent);
  const press = (selector: string) => { (root.querySelector(selector) as HTMLButtonElement).click(); fixture.detectChanges(); };
  const type = (value: string) => {
    const field = root.querySelector('#trade-quantity') as HTMLInputElement;
    // A number field gives an empty value for text that is no number, so the raw text is set on a plain field.
    field.type = 'text';
    field.value = value;
    field.dispatchEvent(new Event('input'));
    fixture.detectChanges();
  };
  return { root, set, text, press, type, confirmed };
}

describe('Shop section', /** Every price is the engine's. */ () => {
  afterEach(/** Each test renders its own section. */ () => TestBed.resetTestingModule());

  it('shows both sides with money, quantity, rarity and the price of one unit', /** Words, never codes or colour alone. */ () => {
    const { root, text } = render();
    expect(text('h4')).toBe('Peddler');
    expect([text('[data-wallet]'), text('[data-purse]')]).toEqual(['You have: 1,040 Moneta', 'They can pay: 60 Moneta']);
    expect([...root.querySelectorAll('h5')].map((title) => squash(title.textContent))).toEqual(['For sale', 'Your items they would buy']);
    expect(text(`[data-ware="${POTION}"] p`)).toBe('Potion × 3 · 12 Moneta each');
    // Without a public name the identifier is shown, and the tier is written beside its frame.
    expect(text(`[data-ware="${BUCKLER}"] p`)).toBe('shield × 1 · Rare · 2,400 Moneta each');
    expect(text(`[data-ware="${MANTLE}"] p`)).toBe('Mantello × 2 · Rare · 40 Moneta each');
    expect(root.querySelector(`[data-ware="${BUCKLER}"] [data-frame]`)!.getAttribute('data-frame')).toBe('rank-3');
  });

  it('tags the language of every name and names each button with its item', /** Two buttons say "Buy" on screen. */ () => {
    const { root } = render();
    expect(root.querySelector('#ware-0-sell-0-name')!.getAttribute('lang')).toBe('it');
    expect(root.querySelector('#ware-0-buy-1-name')!.hasAttribute('lang')).toBe(false);
    expect([...root.querySelectorAll('[data-wallet] [lang]')].map((run) => run.textContent)).toEqual(['Moneta']);
    const named = root.querySelector(`[data-trade="${POTION}"]`)!.getAttribute('aria-labelledby')!.split(' ').map((id) => squash(root.querySelector(`#${id}`)!.textContent));
    expect(named).toEqual(['Buy', 'Potion']);
  });

  it('draws the picture the item has everywhere, and the built-in icon without one', /** The picture belongs to the item, not to the shop. */ () => {
    const { root, set } = render();
    expect(root.querySelector('img')).toBeNull();
    const entry: ArtworkEntry = { category: 'item', subject: 'potion', appearanceRevision: 1, sha256: 'a'.repeat(64), mediaType: 'image/png', width: 64, height: 64, credit: 'x' };
    set({ artwork: new ArtworkIndex([entry], SCOPE) });
    expect([...root.querySelectorAll('img')].map((image) => [image.closest('[data-ware]')!.getAttribute('data-ware'), image.getAttribute('src'), image.getAttribute('alt')]))
      .toEqual([[POTION, `/api/v1/campaigns/${CAMPAIGN}/assets/${'a'.repeat(64)}?adventureId=${ADVENTURE}`, '']]);
  });

  it('says so when a side is empty, when a list is cut and when nobody trades', /** No state looks like a missing list. */ () => {
    const { root, set, text } = render(shopsAt({ shop: { stock: [], stockTotal: 0, purchasesTotal: 201 } }));
    expect(text('[data-empty="buy"]')).toBe('Nothing for sale.');
    expect(text('[data-cut="sell"]')).toBe('Showing 1 of 201 entries.');
    set({ view: shopsAt({ shop: { purchases: [], purchasesTotal: 0 } }) });
    expect(text('[data-empty="sell"]')).toBe('You have nothing they would buy. Items you are wearing are not listed.');
    set({ view: shopsAt({ none: true }) });
    expect(text('[data-shops-none]')).toBe('Nobody here buys or sells anything.');
    set({ view: null });
    expect(root.textContent!.trim()).toBe('');
  });

  it('counts the total for the chosen number and confirms only that', /** Choosing sends nothing. */ () => {
    const { root, text, press, type, confirmed } = render();
    press(`[data-trade="${POTION}"]`);
    expect(text('[data-trade-review-action]')).toBe('Buy: Potion');
    expect((root.querySelector('#trade-quantity') as HTMLInputElement).value).toBe('1');
    expect([text('[data-trade-total]'), text('[data-trade-after]')]).toEqual(['You pay: 12 Moneta', 'Afterwards you have: 1,028 Moneta']);
    type('3');
    expect([text('[data-trade-total]'), text('[data-trade-after]')]).toEqual(['You pay: 36 Moneta', 'Afterwards you have: 1,004 Moneta']);
    expect(confirmed).toEqual([]);
    press('[data-trade-confirm]');
    expect(confirmed).toEqual([{ side: 'buy', merchantActorId: MERCHANT, itemId: SHOP_POTIONS, quantity: 3 }]);
    // Another item replaces the review and starts again with one unit.
    press(`[data-trade="${MANTLE}"]`);
    expect(root.querySelectorAll('[data-trade-review]')).toHaveLength(1);
    expect([text('[data-trade-total]'), text('[data-trade-after]')]).toEqual(['You receive: 40 Moneta', 'Afterwards you have: 1,080 Moneta']);
    press('[data-trade-cancel]');
    expect(root.querySelector('[data-trade-review]')).toBeNull();
    expect(confirmed).toHaveLength(1);
  });

  it.each(['', '0', '-1', '1.5', '4', 'two', '1e0'])('explains the number "%s" and offers no confirmation', /** The typed text stays as it is. */ (typed) => {
    const { root, text, press, type, confirmed } = render();
    press(`[data-trade="${POTION}"]`);
    type(typed);
    expect(text('[data-trade-refusal]')).toBe('Choose a whole number between 1 and 3.');
    expect((root.querySelector('#trade-quantity') as HTMLInputElement).value).toBe(typed);
    expect(root.querySelector('#trade-quantity')!.getAttribute('aria-invalid')).toBe('true');
    expect((root.querySelector('[data-trade-confirm]') as HTMLButtonElement).disabled).toBe(true);
    press('[data-trade-confirm]');
    expect(confirmed).toEqual([]);
  });

  it('says who has too little money', /** Neither side can go below nothing. */ () => {
    const { text, press, type } = render();
    press(`[data-trade="${BUCKLER}"]`);
    expect(text('[data-trade-refusal]')).toBe('You do not have enough money for that.');
    press(`[data-trade="${MANTLE}"]`);
    type('2');
    expect(text('[data-trade-refusal]')).toBe('They do not have enough money for that.');
  });

  it('drops a review at a newer revision and shows a refusal once', /** A stale review never lingers, and no code is shown. */ () => {
    const { root, set, text, press } = render();
    press(`[data-trade="${POTION}"]`);
    set({ sending: true });
    expect([...root.querySelectorAll('button, input')].every((control) => (control as HTMLButtonElement).disabled)).toBe(true);
    expect(text('[data-trade-sending]')).toBe('Sending…');
    set({ sending: false, problem: 'COMMAND_TRADE_REFUSED' });
    expect(text('[data-trade-review] [data-trade-problem]')).toBe('The other party does not accept this exchange. Nothing was changed.');
    set({ view: shopsAt({ revision: 3 }) });
    expect(root.querySelector('[data-trade-review]')).toBeNull();
    expect(root.querySelectorAll('[data-trade-problem]')).toHaveLength(1);
  });
});

describe('Shops in the playthrough view', /** Read on request, review first, send only on confirmation. */ () => {
  let server: CampaignServer;
  beforeEach(/** Fresh server and router per test, beside a merchant. */ () => {
    server = new CampaignServer();
    server.shopsBody = () => shopsBody();
    TestBed.configureTestingModule({ providers: [provideRouter(routes), { provide: LIBRARY_FETCH, useValue: server.fetch },
      { provide: STORY_DRAFT_STORAGE, useValue: new MemoryStore() }, syncProvider(new MemoryStore())] });
  });
  afterEach(/** Destroying the fixture aborts the long-poll follower. */ () => TestBed.resetTestingModule());

  async function settle(harness: RouterTestingHarness, ready: () => boolean): Promise<void> {
    for (let attempt = 0; attempt < 80 && !ready(); attempt++) {
      await new Promise((accept) => setTimeout(accept, 0));
      await harness.fixture.whenStable();
    }
    expect(ready()).toBe(true);
  }
  async function open(ready = '[data-look-for-shops]'): Promise<{ harness: RouterTestingHarness; root: HTMLElement }> {
    const harness = await RouterTestingHarness.create();
    await harness.navigateByUrl(`/saved/${ADVENTURE}?playthrough=${CAMPAIGN}`);
    const root = harness.routeNativeElement as HTMLElement;
    await settle(harness, () => root.querySelector(ready) !== null && root.querySelector('[data-panels]') !== null);
    return { harness, root };
  }
  async function press(harness: RouterTestingHarness, root: HTMLElement, selector: string): Promise<void> {
    (root.querySelector(selector) as HTMLButtonElement).click();
    await new Promise((accept) => setTimeout(accept, 0));
    harness.fixture.detectChanges();
    await harness.fixture.whenStable();
  }
  async function look(): Promise<{ harness: RouterTestingHarness; root: HTMLElement }> {
    const page = await open();
    await press(page.harness, page.root, '[data-look-for-shops]');
    await settle(page.harness, () => page.root.querySelector('[data-shops], [data-shops-none]') !== null);
    return page;
  }
  const reads = () => server.calls.filter((url) => url.includes('/shops?')).length;

  it('reads the shops only when asked and says when nobody trades here', /** A page without the request never asks. */ async () => {
    server.shopsBody = () => shopsBody({ none: true });
    const { harness, root } = await open();
    expect([reads(), root.querySelector('[data-shops], [data-shops-none]')]).toEqual([0, null]);
    await press(harness, root, '[data-look-for-shops]');
    await settle(harness, () => root.querySelector('[data-shops-none]') !== null);
    expect([reads(), server.commands.length]).toEqual([1, 0]);
  });

  it('buys once after confirmation, retries a lost reply with the same identity and reads the shops again', /** Nothing is paid twice. */ async () => {
    let lost = true;
    const committed = server.commandReply;
    server.commandReply = () => {
      if (lost) throw new TypeError('network');
      // The same exchange at the next revision: two potions left the shelf and their price left the purse of the player.
      const later = (body: unknown): unknown => JSON.parse(JSON.stringify(body).replaceAll('"stateRevision":2', '"stateRevision":3'));
      [server.stateBody, server.resumeBody, server.panelsBody] = [later(state()), later(resumeCard()), later(panelsBody())];
      server.shopsBody = () => shopsBody({ revision: 3, shop: { wallet: 1_016, purse: 84 } });
      return committed();
    };
    const { harness, root } = await look();
    await press(harness, root, `[data-trade="${POTION}"]`);
    const field = root.querySelector('#trade-quantity') as HTMLInputElement;
    field.value = '2';
    field.dispatchEvent(new Event('input'));
    expect(server.commands).toEqual([]);
    await press(harness, root, '[data-trade-confirm]');
    await settle(harness, () => root.querySelector('[data-trade-problem]') !== null);
    expect(squash(root.querySelector('[data-trade-problem]')!.textContent)).toBe('The reply was lost. If you repeat the action, it is played at most once.');
    const first = server.commands[0].body;
    expect(Object.keys(first).sort()).toEqual(['commandType', 'expectedRevision', 'payload', 'requestId']);
    expect([first['commandType'], first['expectedRevision'], first['payload']])
      .toEqual(['BUY_ITEMS', 2, { merchantActorId: MERCHANT, lines: [{ itemInstanceId: SHOP_POTIONS, quantity: 2 }] }]);
    lost = false;
    await press(harness, root, '[data-trade-confirm]');
    await settle(harness, () => squash(root.querySelector('[data-wallet]')?.textContent) === 'You have: 1,016 Moneta');
    expect(server.commands).toHaveLength(2);
    expect(server.commands[1].body).toEqual(first);
    expect(root.querySelector('[data-trade-review], [data-trade-problem]')).toBeNull();
  });

  it('tells a refusal in its own section and uses a new identity for the next try', /** A refusal is final for its request. */ async () => {
    server.commandReply = () => json({ code: 'COMMAND_TRADE_REFUSED' }, 422);
    const { harness, root } = await look();
    await press(harness, root, `[data-trade="${MANTLE}"]`);
    await press(harness, root, '[data-trade-confirm]');
    await settle(harness, () => root.querySelector('[data-trade-problem]') !== null);
    expect(root.querySelectorAll('[role="alert"]')).toHaveLength(1);
    await press(harness, root, '[data-trade-confirm]');
    await settle(harness, () => server.commands.length === 2 && root.querySelector('[data-trade-problem]') !== null);
    expect(server.commands.map((sent) => sent.body['commandType'])).toEqual(['SELL_ITEMS', 'SELL_ITEMS']);
    expect(server.commands[1].body['requestId']).not.toBe(server.commands[0].body['requestId']);
  });

  it.each<[string, string, () => void]>([
    ['a fight', '[data-combat]', () => { server.resumeBody = resumeCard({ fight: true }); server.encounterBody = encounterBody(); }],
    ['a pause', '[data-paused]', () => { server.resumeBody = resumeCard({ paused: true }); }],
  ])('offers no trade during %s', /** The engine would refuse it. */ async (_name, ready, prepare) => {
    prepare();
    const { root } = await open(ready);
    expect(root.querySelector('[data-look-for-shops], [data-shops]')).toBeNull();
    expect(reads()).toBe(0);
  });
});
