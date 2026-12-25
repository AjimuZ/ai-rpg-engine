/**
 * Settings → Runtime: which narration runtime serves this installation, who bills for it and whether it works (P20.3-D).
 *
 * The section only reads. The launcher changes the runtime, and the page neither handles an account nor offers a control
 * for it. It shows the state at the moment Settings opened; nothing is polled.
 */
import { formatDate, formatNumber } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, DestroyRef, inject, LOCALE_ID, signal } from '@angular/core';
import { ModelsClient, RuntimeReport } from './models-client';
import { runtimeBillingLabel, runtimeStateMessage } from './models-messages';

/** Product names; they are the same in every language. */
const NAMES = { codex: 'Codex', claude: 'Claude Code' } as const;

/** The state, the billing and the last change of the selected runtime, in words. */
@Component({
  selector: 'app-runtime-status', changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<h2 id="runtime-title" i18n="@@settings.runtime">Runtime</h2>
    <section aria-labelledby="runtime-title" data-runtime>
      <p role="status" data-runtime-phase>
        @if (phase() === 'loading') { <ng-container i18n="@@runtime.loading">Reading the state of the runtime…</ng-container> }
        @else if (phase() === 'failed') { <ng-container i18n="@@runtime.failed">The state of the runtime could not be read.</ng-container> }
      </p>
      @if (phase() === 'failed') { <button type="button" data-runtime-retry (click)="load()" i18n="@@models.retry">Try again</button> }
      @if (report(); as known) {
        @if (known.runtime === null) {
          <p data-runtime-none i18n="@@runtime.none">The engine runs without a narration runtime. Slots on other backends still work.</p>
        } @else {
          <dl class="model-facts">
            <dt i18n="@@runtime.field.name">Narration runtime</dt><dd data-runtime-name>{{ name() }}</dd>
            <dt i18n="@@runtime.field.state">State</dt><dd data-runtime-state>{{ state() }}</dd>
            <dt i18n="@@runtime.field.billing">Billing</dt><dd data-runtime-billing>{{ billing() }}</dd>
          </dl>
        }
        @if (notes().length > 0) { <ul data-runtime-notes>@for (note of notes(); track note) { <li>{{ note }}</li> }</ul> }
      }
      <p i18n="@@runtime.help">This page only reports the runtime and never handles your account. To change it, run ./start.sh --runtime codex or ./start.sh --runtime claude in the project folder.</p>
      <p i18n="@@runtime.slots">After a change, assign the text slots again above: a slot that names the other runtime stays unavailable.</p>
    </section>`,
})
export class RuntimeStatusPanel {
  readonly report = signal<RuntimeReport | null>(null);
  readonly phase = signal<'loading' | 'ready' | 'failed'>('loading');

  readonly name = computed(() => named(this.report()?.runtime ?? null, this.report()?.version ?? null));
  readonly state = computed(() => {
    const known = this.report();
    return known === null ? '' : runtimeStateMessage(known.state, known.reason);
  });
  readonly billing = computed(() => {
    const billing = this.report()?.billing ?? null;
    return billing === null ? '' : runtimeBillingLabel(billing);
  });
  /** What else the owner should know, one sentence each; empty in the ordinary case. */
  readonly notes = computed(() => {
    const known = this.report();
    return known === null ? [] : this.describe(known);
  });

  private readonly client = inject(ModelsClient);
  private readonly locale = inject(LOCALE_ID);
  private readonly abort = new AbortController();

  /** Read the state now and cancel the request if the screen is left first. */
  constructor() {
    inject(DestroyRef).onDestroy(/** Leaving Settings cancels the read. */ () => this.abort.abort());
    void this.load();
  }

  /** Read the state; after a failure nothing old stays on the page and a retry is offered. */
  async load(): Promise<void> {
    this.phase.set('loading');
    try {
      this.report.set(await this.client.runtime(this.abort.signal));
      this.phase.set('ready');
    } catch {
      if (this.abort.signal.aborted) return;
      this.report.set(null);
      this.phase.set('failed');
    }
  }

  private describe(known: RuntimeReport): string[] {
    const notes: string[] = [];
    if (known.experimental) notes.push($localize`:@@runtime.experimental:This runtime is an experiment, not a supported mode.`);
    if (known.unavailableUntil !== null) {
      const until = this.time(known.unavailableUntil);
      notes.push($localize`:@@runtime.until:The limit is expected to end on ${until}:time:.`);
    }
    if (known.pausedUntil !== null) {
      const until = this.time(known.pausedUntil);
      notes.push($localize`:@@runtime.paused:Background work is paused until ${until}:time:. Your own actions are not.`);
    }
    if (known.estimatedCostUsd !== null) {
      const amount = formatNumber(Number(known.estimatedCostUsd), this.locale, '1.2-6');
      notes.push($localize`:@@runtime.cost:Estimated cost since the engine started: ${amount}:amount: US dollars. This is an estimate, not a bill.`);
    }
    // The first recorded runtime has no earlier one, so nothing changed.
    if (known.lastChange !== null && known.lastChange.from !== null) {
      const { from: earlier, to: later } = known.lastChange;
      const from = named(earlier.runtime, earlier.version);
      const to = named(later.runtime, later.version);
      const at = this.time(known.lastChange.at);
      notes.push(from === to ? $localize`:@@runtime.billingChanged:The billing changed on ${at}:time:.`
        : $localize`:@@runtime.changed:Changed from ${from}:earlier: to ${to}:later: on ${at}:time:.`);
    }
    return notes;
  }

  private time(instant: string): string {
    return formatDate(instant, 'medium', this.locale);
  }
}

/** @returns the product name with its version, when known, or an empty text without a runtime */
function named(runtime: RuntimeReport['runtime'], version: string | null): string {
  if (runtime === null) return '';
  return version === null ? NAMES[runtime] : `${NAMES[runtime]} ${version}`;
}
