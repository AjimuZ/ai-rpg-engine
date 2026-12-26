/**
 * The fights the player may start here (P13.2-B, ADR 0042): renders the encounters the combat projection offers outside a fight,
 * each with only what entry reveals — the observable participants with their side and starting zone, the player's starting zone,
 * the escape zones, the stakes and the opening-action policy — and what losing it would bring (P22.12-D). It lets the player start one,
 * plainly or with an opening attack.
 *
 * A button only opens a review; the single `confirmed` output fires from the review's confirm button, never from choosing, from a
 * newer projection or from anything else. A review is discarded as soon as the projection moves to another revision or no longer
 * offers the entry. The host validates and sends; this component sends nothing itself. A projection outside a fight with no offer
 * renders one sentence saying so, and no projection or a fight renders nothing.
 * Template, participant and zone identifiers are shown literally: an offer carries no display text but the author's words on a defeat.
 *
 * Below the list, when the owner's setting allows it, the player may ask for one of these fights to be prepared to suit how they are
 * now (P13.2-C.7, ADR 0065). A ready one is shown like an offer and starts through the same review. The host asks and re-reads.
 */
import { NgTemplateOutlet } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, inject, input, LOCALE_ID, output, signal } from '@angular/core';
import { CombatView, DefeatStakes, EncounterOffer, EncounterStake } from './campaign-protocol';
import { EntryChoice, entryEntries, planEntry, resolveEntry } from './combat-entry';
import {
  defeatOweMessage, defeatPayMessage, defeatTimeMessage, entryLabels, entryMessage, objectiveMessage, openingPolicyMessage, planStartMessage, refusalMessage, sideMessage, startZoneMessage,
} from './combat-messages';
import { PlanProgress } from './encounter-plan';
import { EncounterPlan } from './encounter-plan-protocol';

/** List the offered fights of one revision and hand an explicitly confirmed start to the host. */
@Component({
  selector: 'app-encounter-offers', changeDetection: ChangeDetectionStrategy.OnPush, imports: [NgTemplateOutlet],
  styles: `
    :host { display: block; }
    .offers { margin-block: 1.5rem; }
    .offer { border: 1px solid var(--line, currentColor); border-radius: .4rem; padding: .25rem .75rem .5rem; margin-block: .75rem; }
    ul { margin: .25rem 0; padding-left: 1.25rem; }
    li { overflow-wrap: anywhere; margin-block: .25rem; }
    h4, h5 { font-size: 1rem; margin: .75rem 0 .25rem; }
    .starts { list-style: none; padding-left: 0; }
    .starts button { min-height: 2.5rem; max-width: 100%; margin: .15rem .25rem .15rem 0; overflow-wrap: anywhere; }
    .starts button[aria-pressed='true'] { font-weight: 700; outline: 2px solid var(--focus, Highlight); }
    button:focus-visible { outline: 3px solid var(--focus, Highlight); outline-offset: 2px; }
    .review { border: 1px solid var(--line, currentColor); border-radius: .4rem; padding: .25rem .75rem; margin-block: .75rem; }
  `,
  template: `
    <ng-template #card let-offer let-title="title" let-planned="planned">
      <article class="offer" [attr.data-offer]="planned ? null : offer.templateId" [attr.data-plan-offer]="planned ? offer.templateId : null" [attr.aria-labelledby]="title">
        <h4 [id]="title">{{ offer.templateId }}</h4>
        <p data-offer-start>{{ startZone(offer.playerZone) }}</p>
        <h5>{{ t.present }}</h5>
        <ul data-offer-participants>
          @for (who of offer.participants; track who.participantId) {
            <li [attr.data-participant]="who.participantId" [attr.data-side]="who.side">{{ who.participantId }} · {{ sideText(who.side) }} · {{ who.zone }}</li>
          }
        </ul>
        <h5>{{ t.escape }}</h5>
        @if (offer.escapeZones.length === 0) { <p class="muted">{{ t.noEscape }}</p> }
        <ul data-offer-escape>@for (zone of offer.escapeZones; track zone) { <li>{{ zone }}</li> }</ul>
        <h5>{{ t.stakes }}</h5>
        @if (offer.objectives.length === 0) { <p class="muted">{{ t.noStakes }}</p> }
        <ul data-offer-stakes>@for (stake of offer.objectives; track stake.objectiveId) { <li [attr.data-stake]="stake.objectiveId">{{ stakeText(stake) }}</li> }</ul>
        <h5>{{ t.defeat }}</h5>
        @if (defeatOf(offer, planned); as defeat) {
          <p data-offer-defeat [attr.lang]="defeat.text.locale">{{ defeat.text.text }}</p>
          @if (defeat.place !== null || defeat.seconds > 0 || defeat.risks.length > 0 || defeat.debt !== null) {
            <ul data-offer-defeat-facts>
              @if (defeat.place; as place) { <li>{{ t.defeatPlace }}&ngsp;<span [attr.lang]="place.locale">{{ place.text }}</span></li> }
              @if (defeat.seconds > 0) { <li>{{ timeText(defeat.seconds) }}</li> }
              @for (risk of defeat.risks; track $index) { <li>{{ t.defeatLose }} {{ count(risk.quantity) }} ×&ngsp;<span [attr.lang]="risk.name.locale">{{ risk.name.text }}</span></li> }
              @if (defeat.debt; as debt) {
                <li>{{ oweText(debt.person) }} {{ count(debt.quantity) }} ×&ngsp;<span [attr.lang]="debt.name.locale">{{ debt.name.text }}</span></li>
                <li>{{ payText(debt.seconds) }}</li>
              }
            </ul>
          }
        } @else { <p class="muted" data-offer-defeat>{{ t.noDefeat }}</p> }
        @if (!planned) { <p data-offer-opening>{{ policyText(offer.openingPolicy) }}</p> }
        <ul class="starts">
          @for (entry of entriesOf(offer, planned); track entry.key) {
            <li><button type="button" [attr.data-entry]="entry.key" [disabled]="sending()" [attr.aria-pressed]="review()?.key === entry.key"
              (click)="prepare(entry.key)">{{ label(entry.choice) }}</button></li>
          }
        </ul>
      </article>
    </ng-template>
    @if (view()?.encounter === null && offers().length === 0) { <p class="muted" role="status" data-offers-none>{{ t.none }}</p> }
    @if (offers().length > 0) {
      <section class="offers" data-offers aria-labelledby="offers-title">
        <h3 id="offers-title">{{ t.title }}</h3>
        <p class="muted">{{ t.help }}</p>
        @for (offer of offers(); track offer.templateId) {
          <ng-container [ngTemplateOutlet]="card" [ngTemplateOutletContext]="{ $implicit: offer, title: 'offer-' + $index, planned: false }" />
        }
        @if (shownPlan(); as fight) {
          <section class="prepared" data-plan [attr.data-plan-state]="fight.state" aria-labelledby="plan-title">
            <h4 id="plan-title">{{ t.planTitle }}</h4>
            <p id="plan-help" class="muted">{{ t.planHelp }}</p>
            <p><button type="button" data-plan-ask aria-describedby="plan-help" [attr.aria-disabled]="canAsk() ? null : 'true'" (click)="askPlan()">{{ t.planAsk }}</button></p>
            <p role="status" data-plan-status>{{ planText() }}</p>
            @if (fight.offer; as offer) {
              <ng-container [ngTemplateOutlet]="card" [ngTemplateOutletContext]="{ $implicit: offer, title: 'plan-offer', planned: true }" />
            }
          </section>
        }
        <div aria-live="polite" data-entry-review-region>
          @if (review(); as shown) {
            <section class="review" aria-labelledby="entry-review-title" data-entry-review>
              <h5 id="entry-review-title">{{ t.previewTitle }}</h5>
              <p data-entry-review-action><strong>{{ label(shown.choice) }}</strong></p>
              <p>{{ t.binds }}</p>
              <p>
                <button type="button" data-entry-confirm [disabled]="sending()" (click)="confirm(shown.choice)">{{ t.confirm }}</button>
                <button type="button" data-entry-cancel [disabled]="sending()" (click)="cancel()">{{ t.cancel }}</button></p>
              @if (sending()) { <p role="status" data-entry-sending>{{ t.sending }}</p> }
            </section>
          }
        </div>
        @if (problemText(); as why) { <p class="notice" role="alert" data-entry-problem>{{ why }}</p> }
      </section>
    }
  `,
})
export class EncounterOffers {
  /** The projection of the shown revision; a fight, no projection or no offer renders nothing. */
  readonly view = input.required<CombatView | null>();
  /** True while the host sends a confirmed command; every control that could send another is disabled meanwhile. */
  readonly sending = input(false);
  /** Stable code of the last refusal the host met, or null; shown as a sentence, never as a code. */
  readonly problem = input<string | null>(null);
  /** The preparation of a fight as last read, or null; shown only for the revision of {@link view} and when the setting allows it. */
  readonly plan = input<EncounterPlan | null>(null);
  /** What the host is doing about the preparation. */
  readonly planProgress = input<PlanProgress>('idle');
  /** The player asked for a preparation; the host sends the ask. It is never emitted by anything but the button. */
  readonly planRequested = output<void>();
  /** The player confirmed the reviewed start; the host validates it again against its newest projection and sends it. */
  readonly confirmed = output<EntryChoice>();
  /** The player started a new review or backed out, so the host forgets the last refusal. */
  readonly dismissed = output<void>();
  private readonly locale = inject(LOCALE_ID);
  private readonly numbers = new Intl.NumberFormat(this.locale, { maximumFractionDigits: 0 });
  readonly t = entryLabels();
  /** Offers of the shown revision; always empty during a fight. */
  readonly offers = computed(() => { const view = this.view(); return view === null || view.encounter !== null ? [] : view.offers; });
  /** The preparation that applies to the shown revision, or null, which shows no section at all. */
  readonly shownPlan = computed(() => {
    const plan = this.plan();
    return plan !== null && plan.enabled && this.offers().length > 0 && plan.stateRevision === this.view()?.stateRevision ? plan : null;
  });
  /** Every entry that can be reviewed: those of the offers, then the prepared fight when one is ready. */
  readonly entries = computed(() => {
    const prepared = planEntry(this.view(), this.shownPlan());
    return prepared === null ? entryEntries(this.view()) : [...entryEntries(this.view()), prepared];
  });
  /** Whether asking makes sense: nothing was prepared yet, or the last try gave no fight to enter and no answer about one. */
  readonly canAsk = computed(() => {
    const plan = this.shownPlan();
    const progress = this.planProgress();
    if (plan === null || progress === 'asking' || this.sending()) return false;
    return plan.state === 'none' || plan.state === 'failed' || progress === 'failed' || progress === 'slow';
  });
  /** One sentence on where the preparation stands; empty before the first ask. */
  readonly planText = computed(() => {
    switch (this.planProgress()) {
      case 'asking': return this.t.planPreparing;
      case 'slow': return this.t.planSlow;
      case 'failed': return this.t.planFailed;
      case 'idle': break;
    }
    switch (this.shownPlan()?.state) {
      case 'preparing': return this.t.planPreparing;
      case 'ready': return this.t.planReady;
      case 'no-encounter': return this.t.planNone;
      case 'failed': return this.t.planFailed;
      default: return '';
    }
  });
  /** The entry under review and the revision it was chosen at; a newer revision discards it so a stale review never lingers. */
  readonly prepared = signal<{ readonly key: string; readonly revision: number } | null>(null);
  /** The reviewed entry, or null when none is prepared, the revision moved on or the projection no longer offers it. */
  readonly review = computed(() => {
    const mark = this.prepared();
    const view = this.view();
    if (mark === null || view === null || mark.revision !== view.stateRevision) return null;
    const entry = this.entries().find((candidate) => candidate.key === mark.key);
    return entry !== undefined && resolveEntry(view, entry.choice, this.shownPlan()).ok ? entry : null;
  });
  readonly problemText = computed(() => { const code = this.problem(); return code === null ? null : refusalMessage(code); });

  sideText = sideMessage;
  startZone = startZoneMessage;
  policyText = openingPolicyMessage;

  /** The entries of one offer, in the order {@link entryEntries} lists them; a prepared fight has exactly its own. */
  entriesOf(offer: EncounterOffer, planned: boolean) {
    return this.entries().filter((entry) => entry.choice.templateId === offer.templateId && (entry.choice.planId !== undefined) === planned);
  }
  label(choice: EntryChoice): string {
    return choice.planId === undefined ? entryMessage(choice.templateId, choice.openingStrike) : planStartMessage(choice.templateId);
  }
  stakeText(stake: EncounterStake): string { return objectiveMessage(stake, this.numbers.format(stake.rounds ?? 0)); }
  count(value: number): string { return this.numbers.format(value); }
  timeText(seconds: number): string { return defeatTimeMessage(seconds, this.locale); }
  oweText = defeatOweMessage;
  payText(seconds: number): string { return defeatPayMessage(seconds, this.locale); }

  /** What losing a fight would bring; a prepared one is lost like the listed one it was built from. */
  defeatOf(offer: EncounterOffer, planned: boolean): DefeatStakes | null {
    return (planned ? this.offers().find((listed) => listed.templateId === offer.templateId) : offer)?.defeat ?? null;
  }

  /** Pass the player's ask on; the button stays focusable, so a press that makes no sense now is ignored here. */
  askPlan(): void { if (this.canAsk()) this.planRequested.emit(); }

  /** Review one entry: this only shows what starting it means and sends nothing. */
  prepare(key: string): void {
    const view = this.view();
    if (view === null || this.sending() || !this.entries().some((entry) => entry.key === key)) return;
    this.dismissed.emit();
    this.prepared.set({ key, revision: view.stateRevision });
  }

  /** Back out of the review without sending anything. */
  cancel(): void {
    this.dismissed.emit();
    this.prepared.set(null);
  }

  /** Hand the reviewed entry to the host; the only way this list ever causes a send, and only from the confirm button. */
  confirm(choice: EntryChoice): void {
    if (this.sending() || this.review() === null) return;
    this.confirmed.emit(choice);
  }
}
