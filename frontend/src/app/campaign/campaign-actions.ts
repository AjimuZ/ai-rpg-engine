/**
 * "What you can do here" (P08.8-C, docs/13 "P08.8 exploration actions"): the actions the server lists for the player outside a fight,
 * each chosen, reviewed and confirmed by the player. It needs no model, so a playthrough can be played when none is configured, and it
 * is how the player speaks first to somebody. When the server offers it, the player can also have the draft read as one of these
 * actions ({@link CampaignInterpretation}, P08.8-F), which opens the same card.
 *
 * A row only opens a review card, where a use or a gift also asks for whom and how many, a promise what keeps it and by when, and a
 * meeting when. The single `confirmed` output fires from the card's confirm button and from nothing else, and the page sends it; this component only
 * reads. The one exception is what the player allows in matters of love ({@link RomanceSettingsCard}, P22.7-D), which is no action of the
 * character and is stored by its own form. A card is discarded as soon as the playthrough moves to another revision, because the list it came from no longer describes
 * the world; the player is told, and a focus that was inside the card moves to the section title. A fight or a pause removes the whole
 * section, so the page is told whether a review was open and whether it has to take the focus.
 */
import {
  afterNextRender, ChangeDetectionStrategy, Component, computed, DestroyRef, effect, ElementRef, inject, Injector, input, LOCALE_ID, output, signal, untracked, viewChild,
} from '@angular/core';
import { ActionListing } from './campaign-actions-protocol';
import { CampaignInterpretation, UnderstoodAction } from './campaign-interpretation';
import { campaignErrorMessage } from './campaign-messages';
import { PanelAttribute, PanelResource } from './campaign-protocol';
import { CampaignScope, CampaignTransport } from './campaign-session';
import { TacticalCommand } from './combat-actions';
import { ActionChoice, aimed, MAX_GIFT, requestKey, resolveAction, rowKey, targetsOf } from './exploration-actions';
import {
  actionGroups, actionLabels, actionProblemMessage, ActionRow, ActionWording, choiceFacts, choiceMessage, meetingTimes, missingMessage, promiseConditions, PromiseTerm, promiseTimes,
  quantityMessage, targetLimitMessage,
} from './exploration-messages';
import { intentLabels } from './interpretation-messages';
import { PhraseText } from './phrase';
import { RomanceSettingsCard } from './romance-settings';

/** One confirmed action for the page to send. */
export interface ActionRequest {
  /** Identity of the complete choice; a lost request is repeated under it. */
  readonly key: string;
  readonly command: TacticalCommand;
  /** The revision the player reviewed the action at. */
  readonly revision: number;
  /** The player's words that are said or promised; null for a question of the pack and every other action. */
  readonly words: string | null;
  /** The draft these words or this action came from, so the page can empty it once the server holds the action; null for one that used no draft. */
  readonly draft: string | null;
}

/** The choice under review, the revision it was made at, and the draft it was read from when the player had that interpreted. */
interface PreparedAction { readonly choice: ActionChoice; readonly revision: number; readonly draft: string | null }

/**
 * The words the card repeats, with their language when it is known: a question is the pack's text and an open promise was stored with
 * its language, while the player's new words are in whatever language the player writes.
 */
function wordsOf(listing: ActionListing, choice: ActionChoice): { readonly words: string | null; readonly wordsLang: string | null } {
  switch (choice.kind) {
    case 'say':
    case 'promise': return { words: choice.text, wordsLang: null };
    case 'ask': {
      const topic = listing.topics.find((known) => known.actorId === choice.recipientActorId && known.topicId === choice.topicId);
      return { words: choice.text, wordsLang: topic?.ask.locale ?? null };
    }
    case 'keep':
    case 'release': {
      const open = listing.promises.find((promise) => promise.commitmentId === choice.commitmentId);
      return { words: open?.words ?? null, wordsLang: open?.locale ?? null };
    }
    default: return { words: null, wordsLang: null };
  }
}

/** List the actions of one revision and hand an explicitly confirmed one to the page. */
@Component({
  selector: 'app-campaign-actions', changeDetection: ChangeDetectionStrategy.OnPush, imports: [CampaignInterpretation, PhraseText, RomanceSettingsCard],
  styles: `
    :host { display: block; }
    .actions { margin-block: 1.5rem; }
    h4, h5 { font-size: 1rem; margin: .75rem 0 .25rem; }
    ul { list-style: none; margin: .25rem 0; padding-left: 0; }
    li { overflow-wrap: anywhere; margin-block: .25rem; }
    button { min-height: 2.5rem; max-width: 100%; margin: .15rem .5rem .15rem 0; overflow-wrap: anywhere; }
    li button[aria-pressed='true'] { font-weight: 700; outline: 2px solid var(--focus, Highlight); }
    button[aria-disabled='true'] { opacity: .6; cursor: default; }
    [role='status']:empty { margin: 0; }
    button:focus-visible, input:focus-visible, select:focus-visible { outline: 3px solid var(--focus, Highlight); outline-offset: 2px; }
    .review { border: 1px solid var(--line, currentColor); border-radius: .4rem; padding: .25rem .75rem; margin-block: .75rem; }
    blockquote { margin: .25rem 0; padding-left: .75rem; border-left: 3px solid var(--line, currentColor); white-space: pre-wrap; overflow-wrap: anywhere; }
    fieldset { margin: .5rem 0; }
    fieldset label { display: flex; align-items: center; gap: .5rem; min-height: 2.5rem; }
    fieldset input { flex: none; width: 1.25rem; height: 1.25rem; }
    .quantity label { margin-right: .5rem; }
    .quantity input { max-width: 8rem; }
    .due label { margin-right: .5rem; }
    .due select { min-height: 2.5rem; max-width: 100%; }
  `,
  template: `
    @if (!locked() && (listing() !== null || failed())) {
      <section class="actions" data-actions aria-labelledby="actions-title">
        <h4 id="actions-title" tabindex="-1" #title>{{ t.title }}</h4>
        @if (listing(); as here) {
          @if (here.reason !== null) { <p class="muted" data-actions-unavailable>{{ reasonText(here.reason) }}</p>
          } @else if (groups().length === 0) { <p class="muted" data-actions-nothing>{{ t.nothing }}</p>
          } @else { <p class="muted">{{ t.help }}</p> }
          @if (here.available) {
            <app-campaign-interpretation [scope]="scope()" [listing]="here" [draft]="draft()" [busy]="sending() || current() === null" (asked)="movedOn.set(false)" (understood)="understand($event)" />
          }
        } @else { <p class="muted" role="status" data-actions-failed>{{ t.listFailed }}</p> }
        <p class="muted" role="status" data-actions-moved>{{ movedOn() && problemText() === null ? t.movedOn : '' }}</p>
        @if (problemText(); as why) { <p class="notice" role="alert" data-action-problem>{{ why }}</p> }
        @if (review(); as card) {
          <section class="review" aria-labelledby="action-review-title" data-action-review>
            <h5 id="action-review-title" tabindex="-1" #cardTitle>{{ t.previewTitle }}</h5>
            @if (card.interpreted) { <p class="muted" data-action-understood>{{ understoodText }}</p> }
            <p data-action-sentence><strong><app-phrase [runs]="card.sentence" /></strong></p>
            @if (card.words !== null) { <blockquote data-action-words [attr.lang]="card.wordsLang">{{ card.words }}</blockquote> }
            @if (card.targets; as who) {
              <fieldset data-action-targets>
                <legend>{{ card.gift ? t.toWhom : t.onWhom }}</legend>
                @if (who.many) { <p class="muted">{{ card.targetLimit }}</p> }
                @for (person of who.candidates; track person.actorId) {
                  <label><input [type]="who.many ? 'checkbox' : 'radio'" name="action-target" [value]="person.actorId" [checked]="card.chosen.includes(person.actorId)"
                    [disabled]="sending() || (who.many && card.chosen.length >= who.maximum && !card.chosen.includes(person.actorId))"
                    (change)="aim(person.actorId, $event, who.many)" /> {{ person.actorId === selfId() ? t.you : person.name }}</label>
                }
              </fieldset>
            }
            @if (card.conditions.length > 1) {
              <fieldset data-promise-conditions>
                <legend>{{ t.keptBy }}</legend>
                @for (option of card.conditions; track $index) {
                  <label><input type="radio" name="promise-condition" [checked]="option.chosen" [disabled]="sending()" (change)="keepBy(option.term)" />
                    <span><app-phrase [runs]="option.label" /></span></label>
                }
              </fieldset>
            }
            @if (card.times.length > 1) {
              <p class="due"><label for="promise-due">{{ t.byWhen }}</label>
                <select id="promise-due" #due [disabled]="sending()" (change)="keepWithin(card.times[due.selectedIndex].seconds)" data-promise-due>
                  @for (option of card.times; track option.seconds) { <option [selected]="option.chosen">{{ option.label }}</option> }
                </select></p>
            }
            @if (card.slots.length > 0) {
              <p class="due"><label for="meeting-when">{{ t.meetWhen }}</label>
                <select id="meeting-when" #when [disabled]="sending()" (change)="meetAt(card.slots[when.selectedIndex])" data-meeting-when>
                  @for (option of card.slots; track $index) { <option [selected]="option.chosen">{{ option.label }}</option> }
                </select></p>
            }
            @if (card.units > 1) {
              <p class="quantity"><label for="action-quantity">{{ card.quantityLabel }}</label>
                <input id="action-quantity" type="number" inputmode="numeric" min="1" [max]="card.units" step="1" [value]="card.quantity" [disabled]="sending()"
                  [attr.aria-invalid]="card.badQuantity ? 'true' : null" [attr.aria-describedby]="card.badQuantity ? 'action-status' : null"
                  (input)="count($event)" data-action-quantity /></p>
            }
            @for (fact of card.facts; track $index) { <p data-action-fact><app-phrase [runs]="fact" /></p> }
            <p>{{ t.binds }}</p>
            <p id="action-status" role="status">@if (acting()) { <span data-action-sending>{{ t.sending }}</span>
              } @else if (card.missing !== null) { <span data-action-missing>{{ card.missing }}</span>
              } @else if (unready()) { <span data-action-waiting>{{ t.waiting }}</span> }</p>
            <p>
              <button type="button" data-action-confirm [attr.aria-disabled]="unready() ? 'true' : null" [attr.aria-describedby]="unready() ? 'action-status' : null"
                (click)="confirm()">{{ t.confirm }}</button>
              <button type="button" data-action-cancel [disabled]="sending()" (click)="cancel()">{{ t.cancel }}</button></p>
          </section>
        }
        @for (group of groups(); track group.id) {
          <section [attr.data-action-group]="group.id" [attr.aria-labelledby]="'actions-' + group.id">
            <h5 [id]="'actions-' + group.id"><app-phrase [runs]="group.title" /></h5>
            @for (line of group.intro ?? []; track $index) { <p data-action-intro><app-phrase [runs]="line" /></p> }
            @if (group.note !== '') { <p class="muted" [id]="'actions-note-' + group.id">{{ group.note }}</p> }
            <ul>
              @for (row of group.rows; track row.key) {
                <li>
                  @if (row.choice !== null) {
                    <button type="button" [attr.data-action]="row.key" [disabled]="sending() || group.note !== ''" [attr.aria-disabled]="current() === null ? 'true' : null"
                      [attr.aria-pressed]="openKey() === row.key" [attr.aria-describedby]="group.note === '' ? null : 'actions-note-' + group.id"
                      (click)="open(row)"><app-phrase [runs]="row.label" /></button>
                  } @else { <span [attr.data-blocked]="row.key"><app-phrase [runs]="row.label" /></span> }
                  @if (row.detail.length > 0) { <span class="muted"> · <app-phrase [runs]="row.detail" /></span> }
                </li>
              }
            </ul>
          </section>
        }
        @if (listing()?.romance; as romance) {
          <app-romance-settings [scope]="scope()" [romance]="romance" [busy]="sending() || current() === null" (stored)="allowed.emit()" />
        }
      </section>
    }
  `,
})
export class CampaignActions {
  /** The playthrough; a change forgets the previous one's list and card. */
  readonly scope = input.required<CampaignScope>();
  /** The revision the page shows, or null while it re-reads: the last list and an open card then stay visible but cannot be used. */
  readonly revision = input<number | null>(null);
  /** How many times the page has read its state; a new value re-reads the list, also when the revision is the same as before. */
  readonly reads = input(0);
  /** The composer's text; a talk row carries it exactly as written. */
  readonly draft = input('');
  /** Resources and attributes of the panels, only for their public names. */
  readonly resources = input<readonly PanelResource[]>([]);
  readonly attributes = input<readonly PanelAttribute[]>([]);
  /** True while the playthrough is paused or a fight is on: nothing is read or shown then. */
  readonly locked = input(false);
  /** True while the page sends any command; every control that could send another is disabled meanwhile. */
  readonly sending = input(false);
  /** True while the command on its way was confirmed here; only then does the card say that it is being sent. */
  readonly acting = input(false);
  /** Stable code of the last refused or lost action, or null; shown as a sentence, never as a code. */
  readonly problem = input<string | null>(null);
  /** How many confirmed actions the server has answered; a new value closes the card of the one just answered. */
  readonly answered = input(0);
  /** The player confirmed the reviewed action; the page checks its revision again and sends it. */
  readonly confirmed = output<ActionRequest>();
  /** The player opened, changed or left a card, so the page forgets the last problem. */
  readonly dismissed = output<void>();
  /** The player changed what they allow in matters of love; the page reads everything again, because the bonds show it too. */
  readonly allowed = output<void>();
  /** A fight or a pause removes the section while a review was open or the focus was inside. */
  readonly interrupted = output<{ readonly review: boolean; readonly focus: boolean }>();
  private readonly transport = inject(CampaignTransport);
  private readonly locale = inject(LOCALE_ID);
  private readonly injector = inject(Injector);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly title = viewChild<ElementRef<HTMLElement>>('title');
  private readonly cardTitle = viewChild<ElementRef<HTMLElement>>('cardTitle');
  readonly t = actionLabels();
  readonly understoodText = intentLabels().understood;
  readonly listing = signal<ActionListing | null>(null);
  /** True when the last read of the list failed; nothing is offered then. */
  readonly failed = signal(false);
  /** True after an open card was discarded because the playthrough moved on, until the next choice. */
  readonly movedOn = signal(false);
  readonly prepared = signal<PreparedAction | null>(null);
  /** The list while it describes the shown revision, else null: only this one can be acted on. */
  readonly current = computed(() => { const listing = this.listing(); return listing !== null && listing.stateRevision === this.revision() ? listing : null; });
  private readonly wording = computed((): ActionWording => ({ locale: this.locale, resources: this.resources(), attributes: this.attributes() }));
  readonly groups = computed(() => { const listing = this.listing(); return listing === null ? [] : actionGroups(listing, this.draft(), this.wording()); });
  readonly selfId = computed(() => this.listing()?.self?.actorId ?? null);
  /**
   * The card, or null when nothing is prepared, the revision moved on or the list no longer offers the choice. While the page re-reads
   * the revision is unknown and the card stays, so a refresh that changes nothing costs the player neither the choice nor the focus.
   */
  readonly review = computed(() => {
    const mark = this.prepared();
    const listing = this.listing();
    const shown = this.revision();
    if (mark === null || listing === null || mark.revision !== listing.stateRevision || (shown !== null && shown !== mark.revision)) return null;
    const choice = mark.choice;
    const resolved = resolveAction(listing, choice);
    if (!resolved.ok && resolved.refusal === 'NOT_LISTED') return null;
    const units = choice.kind === 'give' ? Math.min(listing.items.find((held) => held.itemId === choice.itemId)?.quantity ?? 1, MAX_GIFT) : 1;
    const targets = targetsOf(listing, choice);
    const chosen: readonly string[] = choice.kind === 'give' ? choice.recipientActorId === null ? [] : [choice.recipientActorId]
      : choice.kind === 'ability' || choice.kind === 'use' ? choice.targetActorIds : [];
    return {
      choice, targets, units, chosen, gift: choice.kind === 'give', interpreted: mark.draft !== null,
      sentence: choiceMessage(listing, choice, this.locale),
      ...wordsOf(listing, choice),
      conditions: promiseConditions(listing, choice), times: promiseTimes(listing, choice, this.locale), slots: meetingTimes(listing, choice, this.locale),
      targetLimit: targetLimitMessage(targets?.maximum ?? 1, this.locale),
      quantity: choice.kind === 'give' && !Number.isNaN(choice.quantity) ? String(choice.quantity) : '',
      quantityLabel: quantityMessage(units, this.locale),
      facts: choiceFacts(listing, choice, this.wording()),
      missing: resolved.ok ? null : missingMessage(resolved.refusal, units, this.locale),
      badQuantity: !resolved.ok && resolved.refusal === 'NEEDS_QUANTITY',
    };
  });
  /**
   * True while confirming would send nothing: a command is on its way, the page re-reads, or the choice is incomplete. The confirm
   * button then stays focusable and only says that it is unavailable, because a natively disabled button would drop the focus. The
   * status line of the card always names the reason.
   */
  readonly unready = computed(() => { const card = this.review(); return this.sending() || this.current() === null || card === null || card.missing !== null; });
  readonly openKey = computed(() => { const card = this.review(); return card === null ? null : rowKey(card.choice); });
  /** A lost or unfinished action is explained only beside the card that can repeat it; once the revision moved on, the result is on the page. */
  readonly problemText = computed(() => {
    const code = this.problem();
    return code === null || ((code === 'LOST' || code === 'UNDECIDED') && this.review() === null) ? null : actionProblemMessage(code);
  });
  private read: AbortController | undefined;
  private scopeKey = '';
  private seen = 0;

  /** Read the list after every read of the page; leaving, pausing, a fight or another playthrough aborts the read. */
  constructor() {
    inject(DestroyRef).onDestroy(/** Nothing outlives the screen. */ () => this.read?.abort());
    effect(/** A new revision may change every option. */ () => {
      const scope = this.scope();
      const revision = this.revision();
      const locked = this.locked();
      this.reads();
      untracked(/** Work starts without subscribing to its own signals. */ () => {
        const key = JSON.stringify([scope.adventureId, scope.campaignId]);
        if (key !== this.scopeKey || locked) {
          // The section is still on the page here: it goes with the render that follows.
          if (key === this.scopeKey) this.reportInterruption();
          this.scopeKey = key;
          this.listing.set(null);
          this.failed.set(false);
          this.prepared.set(null);
          this.movedOn.set(false);
        }
        this.read?.abort();
        this.read = undefined;
        if (revision !== null && !locked) void this.load(scope);
      });
    });
    effect(/** No card outlives its answered action or the revision it was made at. */ () => {
      const answered = this.answered();
      const shown = this.review() !== null;
      untracked(/** Closing reads the card without subscribing to it. */ () => {
        const done = answered !== this.seen;
        this.seen = answered;
        if (this.prepared() === null || (shown && !done)) return;
        // A list that could not be read has its own sentence; only a playthrough that moved on is explained here.
        this.movedOn.set(!done && !this.failed());
        this.close(null, done);
      });
    });
  }

  reasonText = campaignErrorMessage;

  /** Review one row: this only shows what the action means and sends nothing. */
  open(row: ActionRow): void {
    const listing = this.current();
    if (row.choice === null || listing === null || this.sending()) return;
    this.prepare({ choice: row.choice, revision: listing.stateRevision, draft: null }, true);
  }

  /** Review the action the draft was read as; like a pressed row, this sends nothing. */
  understand(found: UnderstoodAction): void {
    if (this.current()?.stateRevision !== found.revision || this.sending()) return;
    this.prepare({ choice: found.choice, revision: found.revision, draft: found.draft }, found.focus);
  }

  /** Show the card of one choice in place of any other; the focus moves to it unless the player is working somewhere else. */
  private prepare(mark: PreparedAction, focus: boolean): void {
    this.dismissed.emit();
    this.movedOn.set(false);
    this.prepared.set(mark);
    if (focus) afterNextRender(/** The card exists only after this render. */ () => this.cardTitle()?.nativeElement.focus(), { injector: this.injector });
  }

  /** Select or clear one person for the action under review. */
  aim(actorId: string, event: Event, many: boolean): void {
    this.change((choice) => aimed(choice, actorId, (event.target as HTMLInputElement).checked, many));
  }

  /** Change how many units a gift moves; an empty field, a fraction or a number out of range cannot be confirmed. */
  count(event: Event): void {
    const units = (event.target as HTMLInputElement).valueAsNumber;
    this.change((choice) => choice.kind === 'give' ? { ...choice, quantity: units } : choice);
  }

  /** Choose what keeps the promise under review. */
  keepBy(term: PromiseTerm): void { this.change((choice) => choice.kind === 'promise' ? { ...choice, ...term } : choice); }

  /** Choose the time the promise under review has to be kept in, or null for none. */
  keepWithin(seconds: number | null): void { this.change((choice) => choice.kind === 'promise' ? { ...choice, seconds } : choice); }

  /** Choose the time of the meeting under review. */
  meetAt(time: { readonly day: number; readonly partOfDay: string }): void {
    this.change((choice) => choice.kind === 'meet' ? { ...choice, day: time.day, partOfDay: time.partOfDay } : choice);
  }

  /** Back out of the review without sending anything; focus returns to the row it came from. */
  cancel(): void {
    this.dismissed.emit();
    this.close(this.openKey(), true);
  }

  /** Hand the reviewed action to the page; the only way this list ever causes a send, and only from the confirm button. */
  confirm(): void {
    const mark = this.prepared();
    if (this.unready() || mark === null) return;
    const resolved = resolveAction(this.current(), mark.choice);
    if (!resolved.ok) return;
    const choice = mark.choice;
    const words = choice.kind === 'say' || choice.kind === 'promise' ? choice.text : null;
    this.confirmed.emit({ key: requestKey(choice), command: resolved.command, revision: mark.revision, words, draft: mark.draft ?? words });
  }

  /** Replace the choice under review; a changed choice is another request, so the last problem no longer applies. */
  private change(next: (choice: ActionChoice) => ActionChoice): void {
    const mark = this.prepared();
    if (mark === null || this.sending()) return;
    this.dismissed.emit();
    this.prepared.set({ ...mark, choice: next(mark.choice) });
  }

  /**
   * Remove the card. Its focused control disappears with it, so focus goes to the named row or, when that row is gone or disabled, to
   * the section title; focus that already left the card stays where the player put it.
   *
   * @param acted the player caused this with a button of the card, so a focus that is nowhere (not every browser focuses a pressed
   *   button) belongs to the card too; a card discarded by the world never pulls the page to itself
   */
  private close(row: string | null, acted: boolean): void {
    if (this.prepared() === null) return;
    const host = this.host.nativeElement;
    const focused = host.ownerDocument.activeElement;
    const inside = host.querySelector('[data-action-review]')?.contains(focused) === true || (acted && (focused === null || focused === host.ownerDocument.body));
    this.prepared.set(null);
    if (!inside) return;
    afterNextRender(/** The card is gone after this render. */ () => {
      const origin = [...host.querySelectorAll<HTMLButtonElement>('[data-action]')].find((button) => button.getAttribute('data-action') === row && !button.disabled);
      (origin ?? this.title()?.nativeElement)?.focus();
    }, { injector: this.injector });
  }

  /** Tell the page what a fight or a pause takes away, when that is anything the player would miss. */
  private reportInterruption(): void {
    const host = this.host.nativeElement;
    const review = this.prepared() !== null;
    const focus = host.contains(host.ownerDocument.activeElement);
    if (review || focus) this.interrupted.emit({ review, focus });
  }

  /** Read the list once. A failure offers nothing and leaves the rest of the page alone; the page's own refresh tries again. */
  private async load(scope: CampaignScope): Promise<void> {
    const read = new AbortController();
    this.read = read;
    try {
      const next = await this.transport.actions(scope, read.signal);
      if (read.signal.aborted) return;
      this.listing.set(next);
      this.failed.set(false);
    } catch {
      if (read.signal.aborted) return;
      this.listing.set(null);
      this.failed.set(true);
    }
  }
}
