/**
 * Keys and call budgets of the hosted services in Settings → Models (P21.3-E.7, docs/34 section 12).
 *
 * It only reports. A key or an address is set with the launcher on the owner's computer, so this section shows those
 * commands as text and has no field, link or button. When the state cannot be read, one sentence says so and the slots
 * keep working.
 */
import { formatNumber } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, DestroyRef, inject, LOCALE_ID, signal } from '@angular/core';
import { BackendInfo, BackendsReport, HOSTED_BACKENDS, HostedBackend, ModelsClient } from './models-client';
import { gatewayText, keyLabel, probeCodeMessage } from './models-messages';

/** Launcher commands that set a service up; URL stands for an address the owner types. */
const COMMANDS: Readonly<Record<HostedBackend, readonly string[]>> = {
  'openai-compatible': ['./start.sh --models key set openai', './start.sh --models key set compatible --url URL'],
  'anthropic-api': ['./start.sh --models key set anthropic'],
  'openai-images': ['./start.sh --models key set openai', './start.sh --models key set images-compatible --url URL'],
  'a1111-http': ['./start.sh --models key set a1111 --url URL'],
};

/** Reasons that the gateway sentence or the key state already gives. */
const ALREADY_SAID: readonly string[] = ['gateway-unreachable', 'destination-not-configured', 'key-missing'];

/** What the section says about one service. */
interface ServiceRow {
  readonly backend: HostedBackend;
  readonly facts: readonly string[];
  readonly commands: readonly string[];
}

@Component({
  selector: 'app-model-keys', changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<section class="model-keys" aria-labelledby="models-keys-title" data-keys>
    <h3 id="models-keys-title" i18n="@@models.keys.title">Keys and budgets</h3>
    <p class="muted" i18n="@@models.keys.intro">Hosted models use your own key or server. Keys and addresses are set on your computer with ./start.sh, never on this page.</p>
    <p role="status" data-keys-state>
      @if (phase() === 'loading') { <ng-container i18n="@@models.keys.loading">Reading keys and budgets…</ng-container> }
      @else if (phase() === 'failed') { <ng-container i18n="@@models.keys.failed">The state of keys and budgets could not be read. The slots below still work.</ng-container> }
      @else { {{ gateway() }} }
    </p>
    @if (report() !== null) {
      <ul data-services>
        @for (row of rows(); track row.backend) {
          <li [attr.data-service]="row.backend">
            <strong><code>{{ row.backend }}</code></strong>
            <ul data-facts>@for (fact of row.facts; track $index) { <li>{{ fact }}</li> }</ul>
            <p class="muted" i18n="@@models.keys.command">To set it up or change it, run:</p>
            <ul data-commands>@for (command of row.commands; track command) { <li><code>{{ command }}</code></li> }</ul>
          </li>
        }
      </ul>
      <p i18n="@@models.keys.start">Hosted models are used only when you start with:</p>
      <ul><li><code>./start.sh --with-api</code></li></ul>
      <p i18n="@@models.budget.command">To change a call limit, run:</p>
      <ul><li><code>./start.sh --models budget BACKEND --daily N --monthly N</code></li></ul>
      <p class="muted" i18n="@@models.budget.note">Limits count calls, not money, and follow UTC days. Also set a spending limit with your provider.</p>
    }
  </section>`,
})
export class ModelKeysPanel {
  readonly report = signal<BackendsReport | null>(null);
  readonly phase = signal<'loading' | 'ready' | 'failed'>('loading');
  readonly gateway = computed(() => this.report() === null ? '' : gatewayText(this.report()!.gateway));
  /** The hosted services in fixed order; empty until the state was read. */
  readonly rows = computed(() => HOSTED_BACKENDS.flatMap((backend): ServiceRow[] => {
    const known = this.report()?.backends.find((entry) => entry.backend === backend);
    return known ? [{ backend, facts: this.facts(known), commands: COMMANDS[backend] }] : [];
  }));

  private readonly client = inject(ModelsClient);
  private readonly locale = inject(LOCALE_ID);
  private readonly abort = new AbortController();

  /** Read the state now and cancel the request if the screen is left first. */
  constructor() {
    inject(DestroyRef).onDestroy(/** Leaving Settings cancels the read. */ () => this.abort.abort());
    void this.load();
  }

  /** Read the state, or read it again after a call was used; counts that may be old are not kept after a failure. */
  async load(): Promise<void> {
    try {
      this.report.set(await this.client.backends(this.abort.signal));
      this.phase.set('ready');
    } catch {
      if (this.abort.signal.aborted) return;
      this.report.set(null);
      this.phase.set('failed');
    }
  }

  /** @returns the key state, a known problem and the calls of a service, one sentence each */
  private facts(known: BackendInfo): string[] {
    // Only the gateway knows keys and counts, so without its answer "Not set up" could be wrong.
    if (this.report()?.gateway !== 'ready') return [$localize`:@@models.keys.unknown:Not known without the gateway`];
    const facts = [keyLabel(known.key)];
    if (known.state === 'unavailable' && known.code !== null && !ALREADY_SAID.includes(known.code)) facts.push(probeCodeMessage(known.code));
    return known.key === null ? facts : [...facts, ...this.calls(known)];
  }

  /** @returns the calls used and allowed, or why no number can be shown */
  private calls(known: BackendInfo): string[] {
    if (known.budget === null) return [$localize`:@@models.budget.none:No call limit is set.`];
    const { daily, monthly } = known.budget;
    if (daily.used === null || monthly.used === null) {
      return [$localize`:@@models.budget.unknown:The number of calls used cannot be read, so calls to this service are refused.`];
    }
    const [today, todayCap, month, monthCap] = [daily.used, daily.cap, monthly.used, monthly.cap].map((value) => formatNumber(value, this.locale));
    return [
      $localize`:@@models.budget.daily:Today: ${today}:used: of ${todayCap}:cap: calls`,
      $localize`:@@models.budget.monthly:This month: ${month}:used: of ${monthCap}:cap: calls`,
    ];
  }
}
