/**
 * What the player's character knows of a bond (P22.7-C): whether the person travels along, whether something stands between the two, where a
 * romance stands (P22.7-D), what changed it lately, and how the person takes gifts. The panels and the book (P22.9-B) show the same facts, so both use this part; each
 * names the person and the stage in its own way.
 */
import { ChangeDetectionStrategy, Component, computed, inject, input, LOCALE_ID } from '@angular/core';
import { bondReasonMessage, clockMessage, displayName, romanceMessage, tasteMessage } from './campaign-messages';
import { PanelBond, PanelBondReason, PanelText, TASTES } from './campaign-protocol';
import { PhraseText } from './phrase';

/** Every text of a bond that can fall back to the source language. */
export function bondTexts(bond: PanelBond): readonly (PanelText | null)[] {
  return [bond.stage, ...bond.reasons.map((reason) => reason.questName), ...bond.tastes.map((taste) => taste.name)];
}

/** Show the facts of a bond beside its name and stage; a bond nothing is known of shows nothing. */
@Component({
  selector: 'app-bond-facts', imports: [PhraseText], changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (bond().companion) { <p data-companion i18n="@@campaign.panels.bondCompanion">Travels with you</p> }
    @if (bond().strained) { <p data-strained i18n="@@campaign.panels.bondStrained">Something stands between you now.</p> }
    @if (bond().romance; as standing) { <p [attr.data-romance]="standing">{{ romanceText(standing) }}</p> }
    @if (bond().reasons.length > 0) {
      <ul class="objectives">
        @for (reason of bond().reasons; track $index) {
          <li [attr.data-cause]="reason.cause" [attr.data-effect]="reason.effect"><app-phrase [runs]="reasonText(reason)" />&ngsp;<span class="muted">({{ clock(reason) }})</span></li>
        }
      </ul>
    }
    @for (group of tastes(); track group.taste) {
      <p [attr.data-taste]="group.taste">{{ tasteText(group.taste) }}: @for (item of group.items; track item.itemId) {<span [attr.lang]="item.name?.locale ?? null">{{ name(item.name, item.itemId) }}</span>@if (!$last) {, }}</p>
    }
  `,
})
export class BondFacts {
  readonly bond = input.required<PanelBond>();
  /** The items by how the person takes them, the best first; a way nothing is taken in is left out. */
  readonly tastes = computed(() => TASTES.map((taste) => ({ taste, items: this.bond().tastes.filter((item) => item.taste === taste) }))
    .filter((group) => group.items.length > 0));
  private readonly locale = inject(LOCALE_ID);
  readonly name = displayName;
  readonly reasonText = bondReasonMessage;
  readonly romanceText = romanceMessage;
  readonly tasteText = tasteMessage;

  clock(reason: PanelBondReason): string { return clockMessage(reason.clock, this.locale); }
}
