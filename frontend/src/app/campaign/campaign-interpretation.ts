/**
 * "Interpret as an action" (P08.8-F, docs/13 "P08.8 interpretation of typed words"): the player asks to have the draft read as one of the
 * listed actions, answers a question when the words can mean several things, and gets a proposal to review.
 *
 * Only a press of the player's button asks. The result is never sent from here: a proposal is matched against the shown list like a
 * pressed row and handed to the review card, whose confirm button is the only way to act. A question and its answers are written by a
 * runtime, so they are bound as text in the language they were written in. While an interpretation runs, play goes on: another action
 * makes it stale, which the server reports by itself.
 */
import {
  afterNextRender, ChangeDetectionStrategy, Component, computed, DestroyRef, effect, ElementRef, inject, InjectionToken, Injector, input, output, signal, untracked, viewChild,
} from '@angular/core';
import { ActionListing } from './campaign-actions-protocol';
import { campaignErrorMessage } from './campaign-messages';
import { CampaignProtocolError } from './campaign-protocol';
import { CampaignScope, CampaignTransport } from './campaign-session';
import { ActionChoice, resolveAction } from './exploration-actions';
import { intentLabels, intentReasonMessage } from './interpretation-messages';
import { Interpretation, InterpretationRequest, IntentReading } from './interpretation-protocol';
import { pause } from './pause';

/** Delay between reads while the runtime works; tests shorten it. */
export const INTERPRETATION_POLL_MS = new InjectionToken<number>('Interpretation poll interval', {
  providedIn: 'root', factory: /** Often enough to feel prompt; each read is one small query. */ () => 1_000,
});
/** Most reads of one interpretation; the longest budget the server accepts, with its margin, ends before them. */
export const MAX_INTERPRETATION_READS = 240;
/** Replies in a row that may be lost before the page gives up. */
const MAX_LOSSES = 3;

/** A proposal that the shown list offers, for the review card. */
export interface UnderstoodAction {
  readonly choice: ActionChoice;
  readonly revision: number;
  /** The words it was read from, exactly as they are in the composer. */
  readonly draft: string;
  /** Whether the focus was inside this block, so the card takes it. */
  readonly focus: boolean;
}

/** A question with the words it is about. */
interface OpenQuestion { readonly request: InterpretationRequest; readonly question: string; readonly readings: readonly IntentReading[]; readonly locale: string }

/** The interpretation block of the actions list; the list decides when it is on the page. */
@Component({
  selector: 'app-campaign-interpretation', changeDetection: ChangeDetectionStrategy.OnPush,
  styles: `
    :host { display: block; margin-block: .75rem; }
    h5 { font-size: 1rem; margin: .75rem 0 .25rem; }
    button { min-height: 2.5rem; max-width: 100%; margin: .15rem .5rem .15rem 0; overflow-wrap: anywhere; }
    button[aria-disabled='true'] { opacity: .6; cursor: default; }
    button:focus-visible { outline: 3px solid var(--focus, Highlight); outline-offset: 2px; }
    [role='status']:empty { margin: 0; }
    .question { border: 1px solid var(--line, currentColor); border-radius: .4rem; padding: .25rem .75rem; margin-block: .75rem; overflow-wrap: anywhere; }
  `,
  template: `
    @if (listing().interpretation === 'enabled') {
      <p id="intent-help" class="muted">{{ t.help }}</p>
      <p><button type="button" #ask data-interpret [attr.aria-disabled]="ready() ? null : 'true'" aria-describedby="intent-help" (click)="interpret()">{{ t.ask }}</button>
        @if (pending()) { <button type="button" data-interpret-stop (click)="stop()">{{ t.stop }}</button> }</p>
    } @else { <p class="muted" data-interpret-off>{{ listing().interpretation === 'disabled' ? t.off : t.unavailable }}</p> }
    <p role="status" data-interpret-status>{{ status() }}</p>
    @if (question(); as asked) {
      <section class="question" aria-labelledby="intent-question-title" data-interpret-question>
        <h5 id="intent-question-title" tabindex="-1" #questionTitle>{{ t.questionTitle }}</h5>
        <p data-question-text [attr.lang]="asked.locale">{{ asked.question }}</p>
        @for (reading of asked.readings; track reading.readingId) {
          <button type="button" [attr.data-reading]="reading.readingId" [attr.lang]="asked.locale" [attr.aria-disabled]="busy() ? 'true' : null"
            (click)="answer(reading)">{{ reading.label }}</button>
        }
        <button type="button" data-reading-none (click)="dismiss()">{{ t.none }}</button>
      </section>
    }
  `,
})
export class CampaignInterpretation {
  readonly scope = input.required<CampaignScope>();
  /** The list as last read; a proposal has to be in it. */
  readonly listing = input.required<ActionListing>();
  /** The composer's text; it is sent exactly as written, and only when the player asks. */
  readonly draft = input('');
  /** True while the page sends a command or re-reads the playthrough; nothing is asked or handed over then. */
  readonly busy = input(false);
  /** The draft was read as an action the list offers. */
  readonly understood = output<UnderstoodAction>();
  /** The player asked something new, so an older remark that a review was closed no longer applies. */
  readonly asked = output<void>();
  private readonly transport = inject(CampaignTransport);
  private readonly pollMs = inject(INTERPRETATION_POLL_MS);
  private readonly injector = inject(Injector);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly askButton = viewChild<ElementRef<HTMLElement>>('ask');
  private readonly questionTitle = viewChild<ElementRef<HTMLElement>>('questionTitle');
  readonly t = intentLabels();
  readonly pending = signal(false);
  readonly question = signal<OpenQuestion | null>(null);
  /** How the last interpretation ended, in words; empty while there is nothing to say. */
  readonly ended = signal('');
  readonly status = computed(() => this.pending() ? this.t.pending : this.ended());
  /** Whether the draft can be interpreted now. The button stays focusable either way, so the focus is never lost to it. */
  readonly ready = computed(() => !this.pending() && !this.busy() && this.draft().trim() !== '');
  private readonly page = new AbortController();
  private work: { readonly request: InterpretationRequest; readonly stop: AbortController } | null = null;

  /** Leaving the page ends every read; the server gives the unfinished work up by itself. A question or a remark ends with its revision. */
  constructor() {
    inject(DestroyRef).onDestroy(/** Nothing outlives the block. */ () => { this.work?.stop.abort(); this.page.abort(); });
    effect(/** The list moved to another revision. */ () => {
      const revision = this.listing().stateRevision;
      untracked(/** Only the list starts this. */ () => {
        const open = this.question();
        if (open !== null && open.request.expectedRevision !== revision) this.finish(this.t.stale);
        else if (this.ended() === this.t.understood) this.ended.set('');
      });
    });
  }

  /** Interpret the draft as it is; runs only from the player's button. */
  interpret(): void {
    if (!this.ready()) return;
    void this.start({ requestId: globalThis.crypto.randomUUID(), expectedRevision: this.listing().stateRevision, text: this.draft(), reading: null });
  }

  /** Answer the open question. The answer belongs to the words it was asked about, so a draft changed meanwhile drops the question. */
  answer(reading: IntentReading): void {
    const open = this.question();
    if (open === null || this.busy()) return;
    if (open.request.text !== this.draft()) { this.finish(this.t.edited); return; }
    void this.start({ requestId: globalThis.crypto.randomUUID(), expectedRevision: open.request.expectedRevision, text: open.request.text,
      reading: { interpretationId: open.request.requestId, readingId: reading.readingId } });
  }

  /** Leave the question without an answer. */
  dismiss(): void { this.finish(''); }

  /** Give the running interpretation up. The page stops waiting at once; telling the server only saves its work. */
  stop(): void {
    const work = this.work;
    if (work === null) return;
    work.stop.abort();
    this.transport.stopInterpretation(this.scope(), work.request.requestId, this.page.signal).catch(/** Its budget ends it anyway. */ () => undefined);
    this.finish(this.t.stopped);
  }

  /** Ask for one interpretation and show what became of it, unless it was stopped or the page was left. */
  private async start(request: InterpretationRequest): Promise<void> {
    const work = { request, stop: new AbortController() };
    this.work = work;
    this.asked.emit();
    // The pressed answer disappears with its question, so the focus waits on the button that stays.
    if (this.question() !== null && this.focused()) this.focusLater(() => this.askButton());
    this.question.set(null);
    this.ended.set('');
    this.pending.set(true);
    let result: Interpretation | string;
    try { result = await this.follow(request, work.stop.signal); } catch (error) { result = this.problem(error); }
    // A re-read of the playthrough hides the revision for a moment. What was read is judged on the list that follows it.
    while (this.busy() && !work.stop.signal.aborted) await pause(this.pollMs, work.stop.signal);
    if (this.work !== work || work.stop.signal.aborted) return;
    if (typeof result === 'string') this.finish(result); else this.show(request, result);
  }

  /**
   * Send the request and read it until it has ended. A lost reply is repeated under the same identity, which can never start a second
   * interpretation. Returns the sentence to show when no end was seen.
   */
  private async follow(request: InterpretationRequest, signal: AbortSignal): Promise<Interpretation | string> {
    let accepted = false;
    for (let reads = 0, losses = 0; reads < MAX_INTERPRETATION_READS; reads++) {
      try {
        const next = accepted ? await this.transport.interpretation(this.scope(), request.requestId, signal) : await this.transport.interpret(this.scope(), request, signal);
        accepted = true;
        losses = 0;
        if (next.status !== 'pending') return next;
      } catch (error) {
        const lost = error instanceof CampaignProtocolError && (error.kind === 'unavailable' || error.status >= 500);
        if (signal.aborted || !lost) throw error;
        if (++losses >= MAX_LOSSES) return this.t.lost;
      }
      await pause(this.pollMs, signal);
      if (signal.aborted) return '';
    }
    return this.t.timedOut;
  }

  /** A refusal of the request in words. */
  private problem(error: unknown): string {
    const code = error instanceof CampaignProtocolError && error.kind === 'api' ? error.code : null;
    return code === 'COMMAND_STALE_REVISION' ? this.t.stale : code === null ? this.t.failed : campaignErrorMessage(code);
  }

  /** Show an interpretation that has ended. What was read from other words than the draft now holds is dropped. */
  private show(request: InterpretationRequest, result: Interpretation): void {
    switch (result.status) {
      case 'proposed': case 'clarification': {
        if (request.text !== this.draft()) { this.finish(this.t.edited); return; }
        if (result.baseRevision !== this.listing().stateRevision) { this.finish(this.t.stale); return; }
        if (result.status === 'clarification') {
          const focus = this.focused();
          this.finish(focus ? '' : this.t.questionTitle);
          this.question.set({ request, question: result.question, readings: result.readings, locale: result.locale });
          if (focus) this.focusLater(() => this.questionTitle());
          return;
        }
        if (result.choice === null) { this.finish(this.t.failed); return; }
        const resolved = resolveAction(this.listing(), result.choice);
        if (!resolved.ok && resolved.refusal === 'NOT_LISTED') { this.finish($localize`:@@combat.refusedUnavailable:That action is not available now. Nothing changed.`); return; }
        const focus = this.focused();
        this.finish(focus ? '' : this.t.understood, false);
        this.understood.emit({ choice: result.choice, revision: result.baseRevision, draft: request.text, focus });
        return;
      }
      case 'refused': this.finish(campaignErrorMessage(result.reason)); return;
      case 'declined': case 'failed': this.finish(intentReasonMessage(result.reason)); return;
      case 'cancelled': this.finish(this.t.stopped); return;
      default: this.finish(this.t.stale);
    }
  }

  /**
   * End the wait or the question with one sentence. A focus inside a control that disappears moves to the button that stays.
   *
   * @param keep false when the caller places the focus itself
   */
  private finish(sentence: string, keep = true): void {
    if (keep && this.focused()) this.focusLater(() => this.askButton());
    this.work = null;
    this.pending.set(false);
    this.question.set(null);
    this.ended.set(sentence);
  }

  /** Whether the focus is inside this block; an answer that comes later never pulls it from anywhere else. */
  private focused(): boolean {
    const host = this.host.nativeElement;
    return host.contains(host.ownerDocument.activeElement);
  }

  private focusLater(target: () => ElementRef<HTMLElement> | undefined): void {
    afterNextRender(/** The target exists, and the old control is gone, only after this render. */ () => target()?.nativeElement.focus(), { injector: this.injector });
  }
}
