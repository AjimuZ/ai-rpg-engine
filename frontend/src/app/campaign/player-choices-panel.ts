/**
 * Growth and items left behind (P13.6-G, docs/12): shows the level, the points waiting to be spent, every growth choice with its
 * price or the reason it cannot be bought, and what defeated opponents left at the player's location.
 *
 * A button only opens a review under it; the single `confirmed` output fires from the review's confirm button. A review is discarded
 * as soon as the panels move to another revision or no longer list the decision. The host validates and sends; this component sends
 * nothing and computes no price or eligibility. While the playthrough is locked (a fight or a pause) both lists stay readable
 * without buttons. Content that declares neither growth nor carried items renders nothing.
 */
import { NgTemplateOutlet } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, inject, input, LOCALE_ID, output, signal } from '@angular/core';
import { displayName } from './campaign-messages';
import { GROWTH_KINDS, GrowthKind, PanelGrowthChoice, PanelText, PlayPanels } from './campaign-protocol';
import {
  growthAvailableMessage, growthGroupMessage, growthLevelMessage, growthNeedMessage, growthPointsMessage, growthProgressMessage,
  growthRefusalMessage, growthStepMessage, playerChoiceLabels, playerChoiceProblemMessage,
} from './player-choice-messages';
import { PlayerChoice, playerChoiceKey, resolvePlayerChoice } from './player-choices';

/** One decision as shown: `id` prefixes the element IDs, `detail` follows the name with its own separator, `binds` says what confirming means. */
interface ChoiceRow {
  readonly key: string;
  readonly id: string;
  readonly choice: PlayerChoice;
  readonly name: string;
  readonly lang: 'en' | 'it' | null;
  readonly verb: string;
  readonly detail: string;
  readonly binds: string;
}
/** A growth choice with the engine's own row, which also carries the refusal and the prerequisites. */
interface GrowthRow extends ChoiceRow { readonly offer: PanelGrowthChoice }
/** A lot with the opponent it came from, when that name is public. */
interface LotRow extends ChoiceRow { readonly holder: PanelText | null }
/** The choices of one kind; `available` counts those that can be bought now. */
interface GrowthGroup { readonly kind: GrowthKind; readonly title: string; readonly rows: readonly GrowthRow[]; readonly available: number }

/** List the decisions of one revision and hand an explicitly confirmed one to the host. */
@Component({
  selector: 'app-player-choices', changeDetection: ChangeDetectionStrategy.OnPush, imports: [NgTemplateOutlet],
  styles: `
    :host { display: block; }
    .choices { margin-block: 1.5rem; }
    details { border: 1px solid var(--line, currentColor); border-radius: .4rem; padding: .25rem .75rem; margin-block: .5rem; }
    summary { min-height: 2.5rem; align-content: center; cursor: pointer; }
    p { margin: .25rem 0; overflow-wrap: anywhere; }
    .rows { list-style: none; padding-left: 0; margin: .25rem 0; }
    .rows > li { margin-block: .75rem; }
    .needs { margin: .25rem 0; padding-left: 1.25rem; }
    button { min-height: 2.5rem; max-width: 100%; margin: .15rem .25rem .15rem 0; overflow-wrap: anywhere; }
    button[aria-pressed='true'] { font-weight: 700; outline: 2px solid var(--focus, Highlight); }
    button:focus-visible, summary:focus-visible { outline: 3px solid var(--focus, Highlight); outline-offset: 2px; }
    .review { border: 1px solid var(--line, currentColor); border-radius: .4rem; padding: .25rem .75rem; margin-block: .5rem; }
  `,
  template: `
    <ng-template #act let-row>
      <button type="button" [id]="row.id + '-do'" [attr.data-choose]="row.key" [disabled]="sending()" [attr.aria-pressed]="review()?.key === row.key"
        [attr.aria-labelledby]="row.id + '-do ' + row.id + '-name'" (click)="prepare(row.key)">{{ row.verb }}</button>
      <div aria-live="polite">
        @if (review()?.key === row.key) {
          <section class="review" aria-labelledby="choice-review-title" data-choice-review>
            <h4 id="choice-review-title">{{ t.previewTitle }}</h4>
            <p data-choice-review-action><strong>{{ row.verb }}: <span [attr.lang]="row.lang">{{ row.name }}</span>{{ row.detail }}</strong></p>
            <p>{{ row.binds }}</p>
            <p>
              <button type="button" data-choice-confirm [disabled]="sending()" (click)="confirm()">{{ t.confirm }}</button>
              <button type="button" data-choice-cancel [disabled]="sending()" (click)="cancel()">{{ t.cancel }}</button></p>
            @if (sending()) { <p role="status" data-choice-sending>{{ t.sending }}</p> }
            @if (problemText(); as why) { <p class="notice" role="alert" data-choice-problem>{{ why }}</p> }
          </section>
        }
      </div>
    </ng-template>
    @if (panels()?.advancement; as growth) {
      <section class="choices" data-growth aria-labelledby="growth-title">
        <h3 id="growth-title">{{ t.title }}</h3>
        <p data-growth-level><strong>{{ levelText() }}</strong> · {{ progressText() }}</p>
        <p data-growth-points>{{ pointsText() }}</p>
        <p class="muted">{{ t.help }}</p>
        @if (locked()) { <p class="notice" role="note" data-growth-locked>{{ t.locked }}</p> }
        @if (growth.choices.length === 0) { <p class="muted" data-growth-none>{{ t.none }}</p> }
        @for (group of groups(); track group.kind) {
          <details [attr.data-growth-group]="group.kind" [open]="group.available > 0">
            <summary>{{ summaryText(group) }}</summary>
            <ul class="rows">
              @for (row of group.rows; track row.key) {
                <li [attr.data-decision]="row.key">
                  <p><strong [id]="row.id + '-name'" [attr.lang]="row.lang">{{ row.name }}</strong><span data-decision-detail>{{ row.detail }}</span></p>
                  @if (row.offer.needs.length > 0) {
                    <p [id]="row.id + '-needs'">{{ t.needs }}</p>
                    <ul class="needs" data-needs [attr.aria-labelledby]="row.id + '-needs'">
                      @for (need of row.offer.needs; track need.kind + ':' + need.id) {
                        <li [attr.data-need]="need.id"><span [attr.lang]="need.name?.locale ?? null">{{ name(need.name, need.id) }}</span> · {{ needText(need) }}</li>
                      }
                    </ul>
                  }
                  @if (row.offer.refusal; as why) { <p class="muted" data-refusal>{{ refusalText(why) }}</p> }
                  @else if (!locked()) { <ng-container [ngTemplateOutlet]="act" [ngTemplateOutletContext]="{ $implicit: row }" /> }
                </li>
              }
            </ul>
          </details>
        }
      </section>
    }
    @if (lots().length > 0) {
      <section class="choices" data-loot aria-labelledby="loot-title">
        <h3 id="loot-title">{{ t.lootTitle }}</h3>
        <p class="muted">{{ t.lootHelp }}</p>
        @if (locked()) { <p class="notice" role="note" data-loot-locked>{{ t.locked }}</p> }
        <ul class="rows">
          @for (row of lots(); track row.key) {
            <li [attr.data-decision]="row.key">
              <p><strong [id]="row.id + '-name'" [attr.lang]="row.lang">{{ row.name }}</strong><span data-decision-detail>{{ row.detail }}</span></p>
              @if (row.holder; as holder) { <p class="muted" data-holder>{{ t.lootFrom }}: <span [attr.lang]="holder.locale">{{ holder.text }}</span></p> }
              @if (!locked()) { <ng-container [ngTemplateOutlet]="act" [ngTemplateOutletContext]="{ $implicit: row }" /> }
            </li>
          }
        </ul>
      </section>
    }
    @if (review() === null && problemText(); as why) { <p class="notice" role="alert" data-choice-problem>{{ why }}</p> }
  `,
})
export class PlayerChoicesPanel {
  /** The panels of the shown revision; null, or content without growth and carried items, renders nothing. */
  readonly panels = input.required<PlayPanels | null>();
  /** True during a fight or a pause: the lists stay readable, and nothing can be reviewed or confirmed. */
  readonly locked = input(false);
  /** True while the host sends a confirmed command; every control that could send another is disabled meanwhile. */
  readonly sending = input(false);
  /** Stable code of the last refusal the host met, or null; shown as a sentence, never as a code. */
  readonly problem = input<string | null>(null);
  /** The player confirmed the reviewed decision; the host validates it again against its newest panels and sends it. */
  readonly confirmed = output<PlayerChoice>();
  /** The player started a new review or backed out, so the host forgets the last refusal. */
  readonly dismissed = output<void>();
  private readonly numbers = new Intl.NumberFormat(inject(LOCALE_ID), { maximumFractionDigits: 0 });
  private readonly format = (value: number): string => this.numbers.format(value);
  readonly t = playerChoiceLabels();
  private readonly growth = computed(() => this.panels()?.advancement ?? null);
  readonly levelText = computed(() => { const growth = this.growth(); return growth === null ? '' : growthLevelMessage(growth, this.format); });
  readonly progressText = computed(() => { const growth = this.growth(); return growth === null ? '' : growthProgressMessage(growth, this.format); });
  readonly pointsText = computed(() => { const growth = this.growth(); return growth === null ? '' : growthPointsMessage(growth, this.format); });

  /** The growth choices by kind, in the engine's order; a kind without a choice has no group. */
  readonly groups = computed((): GrowthGroup[] => {
    const choices = this.growth()?.choices ?? [];
    return GROWTH_KINDS.map((kind): GrowthGroup => {
      const rows = choices.filter((offer) => offer.kind === kind).map((offer, index): GrowthRow => {
        const choice: PlayerChoice = { kind: 'advance', part: kind, id: offer.id };
        return { key: playerChoiceKey(choice), id: `growth-${kind}-${index}`, choice, name: displayName(offer.name, offer.id),
          lang: offer.name?.locale ?? null, verb: kind === 'ability' ? this.t.learn : this.t.raise,
          detail: ` · ${growthStepMessage(offer, this.format)}`, binds: this.t.binds, offer };
      });
      return { kind, title: growthGroupMessage(kind), rows, available: rows.filter((row) => row.offer.refusal === null).length };
    }).filter((group) => group.rows.length > 0);
  });

  /** The lots at the player's location, in the engine's order. */
  readonly lots = computed(() => (this.panels()?.loot ?? []).map((lot, index): LotRow => {
    const choice: PlayerChoice = { kind: 'loot', encounterId: lot.encounterId, lotId: lot.lotId };
    return { key: playerChoiceKey(choice), id: `loot-${index}`, choice, name: displayName(lot.name, lot.definitionId),
      lang: lot.name?.locale ?? null, verb: this.t.take, detail: ` × ${this.format(lot.quantity)}`, binds: this.t.lootBinds, holder: lot.holder };
  }));

  /** The decision under review and the revision it was chosen at; a newer revision discards it so a stale review never lingers. */
  readonly prepared = signal<{ readonly key: string; readonly revision: number } | null>(null);
  /** The reviewed decision, or null when none is prepared, the revision moved on, play is locked or it is no longer listed. */
  readonly review = computed((): ChoiceRow | null => {
    const mark = this.prepared();
    const panels = this.panels();
    if (mark === null || panels === null || this.locked() || mark.revision !== panels.stateRevision) return null;
    const row = this.find(mark.key);
    return row !== undefined && resolvePlayerChoice(panels, row.choice).ok ? row : null;
  });
  readonly problemText = computed(() => { const code = this.problem(); return code === null ? null : playerChoiceProblemMessage(code); });

  name = displayName;
  refusalText = growthRefusalMessage;

  needText(need: PanelGrowthChoice['needs'][number]): string { return growthNeedMessage(need, this.format); }
  /** The heading of a group, with the number of choices that can be bought now unless play is locked. */
  summaryText(group: GrowthGroup): string {
    return this.locked() ? group.title : `${group.title} · ${growthAvailableMessage(this.format(group.available))}`;
  }

  /** Review one decision: this only shows what it means and sends nothing. */
  prepare(key: string): void {
    const panels = this.panels();
    const row = this.find(key);
    if (panels === null || this.sending() || this.locked() || row === undefined || !resolvePlayerChoice(panels, row.choice).ok) return;
    this.dismissed.emit();
    this.prepared.set({ key, revision: panels.stateRevision });
  }

  /** Back out of the review without sending anything. */
  cancel(): void {
    this.dismissed.emit();
    this.prepared.set(null);
  }

  /** Hand the reviewed decision to the host; the only way this panel ever causes a send, and only from the confirm button. */
  confirm(): void {
    const row = this.review();
    if (this.sending() || row === null) return;
    this.confirmed.emit(row.choice);
  }

  /** The shown row with this key, or undefined. */
  private find(key: string): ChoiceRow | undefined {
    return [...this.groups().flatMap((group): readonly ChoiceRow[] => group.rows), ...this.lots()].find((row) => row.key === key);
  }
}
