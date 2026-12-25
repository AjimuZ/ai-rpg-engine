/**
 * The merchants the player can deal with now (P17.1-D.5, ADR 0088): what each sells and what the player holds that it would buy, with
 * the price of one unit, the picture the item has everywhere else and its rarity in words.
 *
 * A button only opens a review under it, where the player chooses how many and reads the total; the single `confirmed` output fires
 * from the review's confirm button. A review is discarded as soon as the shops move to another revision or no longer list the stack.
 * The host validates and sends; this component sends nothing. Prices are the engine's: the page multiplies the listed unit price and
 * the engine counts the exchange again. No shop renders one sentence saying so, and no reply renders nothing.
 */
import { NgTemplateOutlet } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, inject, input, LOCALE_ID, output, signal } from '@angular/core';
import { ArtworkIndex, FrameToken, frameFor } from './campaign-artwork';
import { displayName } from './campaign-messages';
import { ItemArt } from './item-art';
import { Phrase, PhraseText } from './phrase';
import {
  afterPhrase, moneyPhrase, pricePhrase, pursePhrase, shopLabels, shownMessage, totalPhrase, tradeProblemMessage, tradeRefusalMessage,
  tradeVerb, walletPhrase,
} from './shop-messages';
import { Shop, ShopView, ShopWare } from './shop-protocol';
import { findWare, resolveTrade, TradeChoice, TradeSide, wareKey } from './shop-trade';

/** One stack as shown; `id` prefixes the element IDs. */
interface WareRow {
  readonly key: string;
  readonly id: string;
  readonly side: TradeSide;
  readonly merchantActorId: string;
  readonly ware: ShopWare;
  readonly name: string;
  readonly quantity: string;
  readonly price: Phrase;
  readonly image: string | null;
  readonly frame: FrameToken;
}
/** One side of a shop; `cut` says that the list is not complete. */
interface Shelf { readonly side: TradeSide; readonly title: string; readonly empty: string; readonly rows: readonly WareRow[]; readonly cut: string | null }
interface ShopSection { readonly id: string; readonly shop: Shop; readonly wallet: Phrase; readonly purse: Phrase; readonly shelves: readonly Shelf[] }

/** List the shops of one revision and hand an explicitly confirmed exchange to the host. */
@Component({
  selector: 'app-shop-offers', changeDetection: ChangeDetectionStrategy.OnPush, imports: [ItemArt, NgTemplateOutlet, PhraseText],
  styles: `
    :host { display: block; }
    .shops { margin-block: 1.5rem; }
    .shop { border: 1px solid var(--line, currentColor); border-radius: .4rem; padding: .25rem .75rem .5rem; margin-block: .75rem; }
    h4, h5 { font-size: 1rem; margin: .75rem 0 .25rem; overflow-wrap: anywhere; }
    p { margin: .25rem 0; overflow-wrap: anywhere; }
    .rows { list-style: none; padding-left: 0; margin: .25rem 0; }
    .rows > li { margin-block: .75rem; }
    .ware { display: flex; gap: .5rem; align-items: center; }
    .ware p { min-width: 0; }
    button, input { min-height: 2.5rem; max-width: 100%; }
    button { margin: .15rem .25rem .15rem 0; overflow-wrap: anywhere; }
    input { width: 7rem; }
    button[aria-pressed='true'] { font-weight: 700; outline: 2px solid var(--focus, Highlight); }
    button:focus-visible, input:focus-visible { outline: 3px solid var(--focus, Highlight); outline-offset: 2px; }
    .review { border: 1px solid var(--line, currentColor); border-radius: .4rem; padding: .25rem .75rem; margin-block: .5rem; }
  `,
  template: `
    <ng-template #act let-row>
      <button type="button" [id]="row.id + '-do'" [attr.data-trade]="row.key" [disabled]="sending()" [attr.aria-pressed]="reviewed()?.key === row.key"
        [attr.aria-labelledby]="row.id + '-do ' + row.id + '-name'" (click)="prepare(row.key)">{{ verb(row.side) }}</button>
      @if (reviewed()?.key === row.key) {
        <section class="review" aria-labelledby="trade-review-title" data-trade-review>
          <h5 id="trade-review-title">{{ t.previewTitle }}</h5>
          <p data-trade-review-action><strong>{{ verb(row.side) }}: <span [attr.lang]="row.ware.name?.locale ?? null">{{ row.name }}</span></strong></p>
          <p><label for="trade-quantity">{{ t.quantity }}</label>
            <input #field id="trade-quantity" type="number" inputmode="numeric" step="1" min="1" [attr.max]="row.ware.quantity" [value]="typed()" [disabled]="sending()"
              [attr.aria-invalid]="refusal() === null ? null : 'true'" aria-describedby="trade-outcome" (input)="typed.set(field.value)" /></p>
          <div id="trade-outcome" aria-live="polite">
            @if (outcome(); as result) { <p data-trade-total><app-phrase [runs]="result.total" /></p><p data-trade-after><app-phrase [runs]="result.after" /></p> }
            @if (refusal(); as why) { <p class="notice" data-trade-refusal>{{ why }}</p> }
          </div>
          <p>
            <button type="button" data-trade-confirm [disabled]="sending() || outcome() === null" (click)="confirm()">{{ t.confirm }}</button>
            <button type="button" data-trade-cancel [disabled]="sending()" (click)="cancel()">{{ t.cancel }}</button></p>
          @if (sending()) { <p role="status" data-trade-sending>{{ t.sending }}</p> }
          @if (problemText(); as why) { <p class="notice" role="alert" data-trade-problem>{{ why }}</p> }
        </section>
      }
    </ng-template>
    @if (view(); as open) {
      @if (open.shops.length === 0) { <p class="muted" role="status" data-shops-none>{{ t.none }}</p> }
      @else {
        <section class="shops" data-shops aria-labelledby="shops-title">
          <h3 id="shops-title">{{ t.title }}</h3>
          <p class="muted">{{ t.help }}</p>
          @for (section of sections(); track section.shop.merchantActorId) {
            <article class="shop" [attr.data-shop]="section.shop.merchantActorId" [attr.aria-labelledby]="section.id">
              <h4 [id]="section.id">{{ section.shop.name }}</h4>
              <p data-wallet><app-phrase [runs]="section.wallet" /></p>
              <p data-purse><app-phrase [runs]="section.purse" /></p>
              @for (shelf of section.shelves; track shelf.side) {
                <h5>{{ shelf.title }}</h5>
                @if (shelf.rows.length === 0) { <p class="muted" [attr.data-empty]="shelf.side">{{ shelf.empty }}</p> }
                @else {
                  <ul class="rows" [attr.data-shelf]="shelf.side">
                    @for (row of shelf.rows; track row.key) {
                      <li [attr.data-ware]="row.key">
                        <div class="ware"><app-item-art [src]="row.image" [frame]="row.frame" />
                          <p><strong [id]="row.id + '-name'" [attr.lang]="row.ware.name?.locale ?? null">{{ row.name }}</strong><span> × {{ row.quantity }}</span>
                            @if (row.ware.rarity; as tier) { <span> · </span><span data-rarity [attr.lang]="row.ware.rarityName?.locale ?? null">{{ label(row.ware.rarityName, tier) }}</span> }
                            <span> · </span><app-phrase data-price [runs]="row.price" /></p></div>
                        <ng-container [ngTemplateOutlet]="act" [ngTemplateOutletContext]="{ $implicit: row }" />
                      </li>
                    }
                  </ul>
                }
                @if (shelf.cut; as cut) { <p class="muted" [attr.data-cut]="shelf.side">{{ cut }}</p> }
              }
            </article>
          }
        </section>
      }
    }
    @if (reviewed() === null && problemText(); as why) { <p class="notice" role="alert" data-trade-problem>{{ why }}</p> }
  `,
})
export class ShopOffers {
  /** The shops of the shown revision; null renders nothing. */
  readonly view = input.required<ShopView | null>();
  /** Artwork in force, or null where the screen draws no image; an item without one shows the built-in icon. */
  readonly artwork = input<ArtworkIndex | null>(null);
  /** True while the host sends a confirmed command; every control that could send another is disabled meanwhile. */
  readonly sending = input(false);
  /** Stable code of the last refusal the host met, or null; shown as a sentence, never as a code. */
  readonly problem = input<string | null>(null);
  /** The player confirmed the reviewed exchange; the host validates it again against its newest shops and sends it. */
  readonly confirmed = output<TradeChoice>();
  /** The player started a new review or backed out, so the host forgets the last refusal. */
  readonly dismissed = output<void>();
  private readonly numbers = new Intl.NumberFormat(inject(LOCALE_ID), { maximumFractionDigits: 0 });
  readonly t = shopLabels();

  /** Every shop with its two sides, in the engine's order. */
  readonly sections = computed(() => (this.view()?.shops ?? []).map((shop, index): ShopSection => ({
    id: `shop-${index}`, shop,
    wallet: walletPhrase(moneyPhrase(this.numbers.format(shop.wallet), shop)), purse: pursePhrase(moneyPhrase(this.numbers.format(shop.purse), shop)),
    shelves: [this.shelf(shop, index, 'buy', shop.stock, shop.stockTotal), this.shelf(shop, index, 'sell', shop.purchases, shop.purchasesTotal)],
  })));

  /** The stack under review and the revision it was chosen at; a newer revision discards it so a stale review never lingers. */
  readonly prepared = signal<{ readonly key: string; readonly revision: number } | null>(null);
  /** The number as typed, so an unfinished one is never corrected under the player's hands. */
  readonly typed = signal('1');
  /** The reviewed stack, or null when none is prepared, the revision moved on or it is no longer listed. */
  readonly reviewed = computed((): WareRow | null => {
    const mark = this.prepared();
    return mark === null || mark.revision !== this.view()?.stateRevision ? null : this.find(mark.key) ?? null;
  });
  /** The exchange the review describes, or null without one. */
  private readonly choice = computed((): TradeChoice | null => {
    const row = this.reviewed();
    return row === null ? null : { side: row.side, merchantActorId: row.merchantActorId, itemId: row.ware.itemId, quantity: whole(this.typed()) };
  });
  private readonly resolved = computed(() => { const choice = this.choice(); return choice === null ? null : resolveTrade(this.view(), choice); });
  /** What confirming would cost or bring in, or null when it cannot be sent. */
  readonly outcome = computed(() => {
    const choice = this.choice();
    const result = this.resolved();
    const found = choice === null ? null : findWare(this.view(), choice);
    if (choice === null || found === null || result?.ok !== true) return null;
    const money = (amount: number) => moneyPhrase(this.numbers.format(amount), found.shop);
    return { total: totalPhrase(choice.side, money(result.total)), after: afterPhrase(money(result.walletAfter)) };
  });
  /** Why the review cannot be confirmed as it is, or null. */
  readonly refusal = computed(() => {
    const row = this.reviewed();
    const result = this.resolved();
    return row === null || result === null || result.ok ? null : tradeRefusalMessage(result.refusal, row.side, this.numbers.format(row.ware.quantity));
  });
  readonly problemText = computed(() => { const code = this.problem(); return code === null ? null : tradeProblemMessage(code); });

  verb = tradeVerb;
  label = displayName;

  /** Review one stack, starting with a single unit: this only shows what it means and sends nothing. */
  prepare(key: string): void {
    const view = this.view();
    if (view === null || this.sending() || this.find(key) === undefined) return;
    this.dismissed.emit();
    this.typed.set('1');
    this.prepared.set({ key, revision: view.stateRevision });
  }

  /** Back out of the review without sending anything. */
  cancel(): void {
    this.dismissed.emit();
    this.prepared.set(null);
  }

  /** Hand the reviewed exchange to the host; the only way this list ever causes a send, and only from the confirm button. */
  confirm(): void {
    const choice = this.choice();
    if (this.sending() || choice === null || this.resolved()?.ok !== true) return;
    this.confirmed.emit(choice);
  }

  /** The shown row with this key, or undefined. */
  private find(key: string): WareRow | undefined {
    return this.sections().flatMap((section) => section.shelves.flatMap((shelf) => shelf.rows)).find((row) => row.key === key);
  }

  private shelf(shop: Shop, index: number, side: TradeSide, wares: readonly ShopWare[], total: number): Shelf {
    return {
      side, title: side === 'buy' ? this.t.forSale : this.t.wouldBuy, empty: side === 'buy' ? this.t.nothingForSale : this.t.nothingToSell,
      cut: total > wares.length ? shownMessage(this.numbers.format(wares.length), this.numbers.format(total)) : null,
      rows: wares.map((ware, place): WareRow => ({
        key: wareKey({ side, merchantActorId: shop.merchantActorId, itemId: ware.itemId }), id: `ware-${index}-${side}-${place}`, side,
        merchantActorId: shop.merchantActorId, ware, name: displayName(ware.name, ware.definitionId), quantity: this.numbers.format(ware.quantity),
        price: pricePhrase(moneyPhrase(this.numbers.format(ware.unitPrice), shop)),
        image: this.artwork()?.imageUrl('item', ware.definitionId) ?? null, frame: frameFor(ware.rarity),
      })),
    };
  }
}

/** Read a typed number: only plain digits are one, everything else is zero, which no exchange accepts. */
function whole(typed: string): number {
  return /^\s*\d{1,9}\s*$/.test(typed) ? Number(typed) : 0;
}
