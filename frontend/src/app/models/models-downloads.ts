/**
 * Downloads of catalog models in Settings → Models (P21.3-F.11, docs/34 section 5, ADR 0063).
 *
 * The owner reads a license, accepts it for one model and starts the download; the engine passes the request on. One download
 * runs at a time and is followed until it ends. An acceptance is not stored, and a finished download assigns nothing. A start
 * without a local backend shows the commands that add one. When the list cannot be read, the slots keep working.
 */
import { formatNumber } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, DestroyRef, inject, InjectionToken, input, LOCALE_ID, output, signal } from '@angular/core';
import { CatalogDownload, DownloadJob, DownloadsReport, ModelAdvice, ModelsClient, ModelsError } from './models-client';
import { adviceNote, downloadFailure, fileStateLabel, fitLabel, licenseClassLabel, modelsErrorMessage, modelsFailureMessage } from './models-messages';

/** Time between two reads of a running download. The model server gets the same time to list a finished one. */
export const MODEL_DOWNLOAD_POLL_MS = new InjectionToken<number>('Model download poll interval', { providedIn: 'root', factory: () => 2_000 });

/** How much longer the page waits after a read that got no answer. */
const RETRY_FACTOR = 5;
const GIGABYTE = 1_000_000_000;

/** What the list says about one model. */
interface DownloadRow {
  readonly model: CatalogDownload;
  readonly recommended: boolean;
  readonly facts: readonly string[];
  readonly notes: readonly string[];
  /** Whether the service would accept a request for it when nothing else runs. */
  readonly offered: boolean;
}

/** Wait for `ms` or until aborted; never rejects, so callers check the signal again. */
function pause(ms: number, signal: AbortSignal): Promise<void> {
  return new Promise<void>((resolve) => {
    if (signal.aborted) return resolve();
    const timer = setTimeout(resolve, ms);
    signal.addEventListener('abort', () => { clearTimeout(timer); resolve(); }, { once: true });
  });
}

@Component({
  selector: 'app-model-downloads', changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<section class="model-downloads" aria-labelledby="models-downloads-title" data-downloads>
    <h3 id="models-downloads-title" i18n="@@models.downloads.title">Download local models</h3>
    <p class="muted" i18n="@@models.downloads.intro">Models come from their publishers and are stored in the model folder on this computer. Nothing is downloaded until you accept the license of a model and start it.</p>
    <p role="status" data-downloads-state>
      @if (phase() === 'loading') { <ng-container i18n="@@models.downloads.loading">Reading the list of models…</ng-container> }
      @else if (phase() === 'failed') { <ng-container i18n="@@models.downloads.failed">The list of models could not be read. The slots below still work.</ng-container> }
      @else { {{ serviceText() }} }
    </p>
    @if (report()?.service === 'not-configured') {
      <ul data-start-commands>@for (command of commands; track command) { <li><code>{{ command }}</code></li> }</ul>
    }
    @if (phase() === 'failed' || report()?.service === 'unreachable') {
      <button type="button" data-downloads-retry (click)="load()" i18n="@@models.downloads.retry">Read the list again</button>
    }
    <p role="status" data-download-notice [class.error]="problem()">{{ message() }}</p>
    @if (running(); as job) {
      <progress aria-labelledby="models-downloads-progress" [attr.value]="job.receivedBytes" [attr.max]="job.totalBytes"></progress>
      <p id="models-downloads-progress" data-download-progress>{{ progressText(job) }}</p>
      <button type="button" data-download-cancel [attr.aria-disabled]="stopping() === job.id ? 'true' : null" (click)="cancel()" i18n="@@models.downloads.cancel">Cancel the download</button>
    }
    @for (group of groups(); track group.kind) {
      <details [open]="report()?.service !== 'not-configured'" [attr.data-download-kind]="group.kind">
        <summary>{{ group.title }}</summary>
        <ul class="model-download-list">
          @for (row of group.rows; track row.model.id) {
            <li [attr.data-download]="row.model.id">
              <strong lang="en">{{ row.model.name }}</strong>
              @if (row.recommended) { <span class="badge" i18n="@@models.advice.recommended">Recommended</span> }
              <ul>
                @for (fact of row.facts; track $index) { <li>{{ fact }}</li> }
                <li data-license><ng-container i18n="@@models.downloads.license">License</ng-container>: <a [href]="row.model.license.url" target="_blank" rel="noopener noreferrer" referrerpolicy="no-referrer">{{ row.model.license.id }}</a></li>
                @for (note of row.notes; track $index) { <li class="muted">{{ note }}</li> }
                <li class="muted" lang="en" data-attribution>{{ row.model.attribution }}</li>
              </ul>
              @if (row.offered) {
                <p><input type="checkbox" [id]="'accept-' + row.model.id" [checked]="isAccepted(row.model)" (change)="accept(row.model, $event)" />
                  <label [attr.for]="'accept-' + row.model.id">{{ acceptText(row.model) }}</label></p>
                <button type="button" data-download-start [attr.aria-disabled]="busy() || running() !== null ? 'true' : null" (click)="start(row.model)">{{ startText(row.model) }}</button>
              }
            </li>
          }
        </ul>
      </details>
    }
  </section>`,
})
export class ModelDownloadsPanel {
  /** The advice for this computer, which says what fits and what is recommended; null while it is not known. */
  readonly advice = input<ModelAdvice | null>(null);
  /** Emits once for each finished download, after the model server had time to list the new files. */
  readonly installed = output<void>();

  readonly report = signal<DownloadsReport | null>(null);
  readonly phase = signal<'loading' | 'ready' | 'failed'>('loading');
  /** A request to start or to stop is on its way. */
  readonly busy = signal(false);
  /** The download that was asked to stop. */
  readonly stopping = signal<string | null>(null);
  readonly notice = signal<string | null>(null);
  readonly running = computed(() => this.report()?.job?.state === 'running' ? this.report()!.job : null);
  readonly message = computed(() => this.notice() ?? this.jobText());
  readonly problem = computed(() => this.notice() !== null || this.report()?.job?.state === 'failed');
  readonly serviceText = computed(() => this.describeService());
  /** Text models before image models, each in catalog order. */
  readonly groups = computed(() => (['text', 'image'] as const).map((kind) => ({
    kind, title: kind === 'text' ? $localize`:@@models.advice.text:Text models` : $localize`:@@models.advice.image:Image models`,
    rows: (this.report()?.models ?? []).filter((model) => model.kind === kind).map((model) => this.row(model)),
  })).filter((group) => group.rows.length > 0));
  readonly commands = ['./start.sh --with-models', './start.sh --with-images'] as const;

  private readonly accepted = signal<ReadonlySet<string>>(new Set());
  private readonly client = inject(ModelsClient);
  private readonly locale = inject(LOCALE_ID);
  private readonly pollMs = inject(MODEL_DOWNLOAD_POLL_MS);
  private readonly abort = new AbortController();
  private following = false;
  private announced: string | null = null;

  /** Read the list now. Leaving Settings stops the reads and never the download. */
  constructor() {
    inject(DestroyRef).onDestroy(/** The service goes on without this page. */ () => this.abort.abort());
    void this.load();
  }

  /** Read the list, and follow a download that already runs. */
  async load(): Promise<void> {
    if (this.running() === null) this.phase.set('loading');
    await this.read();
    void this.follow();
  }

  /** Remember or forget that the owner accepted the license shown for a model. */
  accept(model: CatalogDownload, event: Event): void {
    const next = new Set(this.accepted());
    if ((event.target as HTMLInputElement).checked) next.add(acceptanceKey(model));
    else next.delete(acceptanceKey(model));
    this.accepted.set(next);
    this.notice.set(null);
  }

  /** @returns whether the owner accepted exactly the license that is shown now */
  isAccepted(model: CatalogDownload): boolean {
    return this.accepted().has(acceptanceKey(model));
  }

  /** Start the download of a model whose license was accepted; ignored while another one runs. */
  async start(model: CatalogDownload): Promise<void> {
    if (this.busy() || this.running() !== null) return;
    if (!this.isAccepted(model)) {
      this.notice.set($localize`:@@models.downloads.acceptFirst:Read the license and tick its box before you start the download.`);
      return;
    }
    this.busy.set(true);
    this.notice.set(null);
    try {
      const outcome = await this.client.startDownload(model.id, model.license.id, this.abort.signal);
      if (outcome.kind === 'accepted') this.show(outcome.job);
      else await this.explain(modelsErrorMessage(outcome.code));
    } catch (failure) {
      await this.explain(modelsFailureMessage(failure instanceof ModelsError ? failure.kind : 'unavailable'));
    } finally {
      this.busy.set(false);
    }
    void this.follow();
  }

  /** Ask the running download to stop; the page shows the end when the service reports it. */
  async cancel(): Promise<void> {
    const job = this.running();
    if (job === null || this.stopping() === job.id) return;
    this.stopping.set(job.id);
    this.notice.set(null);
    try {
      const outcome = await this.client.cancelDownload(this.abort.signal);
      if (outcome.kind === 'accepted') return;
      this.stopping.set(null);
      // A download that ended first needs no explanation: the next read shows how.
      if (outcome.code === 'MODEL_DOWNLOAD_NOT_RUNNING') await this.read();
      else this.notice.set(modelsErrorMessage(outcome.code));
    } catch (failure) {
      if (this.abort.signal.aborted) return;
      this.stopping.set(null);
      this.notice.set(modelsFailureMessage(failure instanceof ModelsError ? failure.kind : 'unavailable'));
    }
  }

  /** @returns the label of the acceptance box */
  acceptText(model: CatalogDownload): string {
    const name = model.name;
    return $localize`:@@models.downloads.accept:I have read the license of ${name}:name: and accept it`;
  }

  /** @returns the label of the button that starts a download */
  startText(model: CatalogDownload): string {
    const name = model.name;
    return $localize`:@@models.downloads.start:Download ${name}:name:`;
  }

  /** @returns the received and the total size */
  progressText(job: DownloadJob): string {
    const received = this.gigabytes(job.receivedBytes);
    const total = this.gigabytes(job.totalBytes);
    const percent = formatNumber(job.totalBytes === 0 ? 0 : Math.floor(job.receivedBytes / job.totalBytes * 100), this.locale);
    return $localize`:@@models.downloads.progress:${received}:received: of ${total}:total: GB received (${percent}:percent:%)`;
  }

  /** Show what is true after a request that started nothing, or that got no answer and may have started something. */
  private async explain(text: string): Promise<void> {
    await this.read();
    if (this.running() === null && !this.abort.signal.aborted) this.notice.set(text);
  }

  /** @returns whether the service answered; an unanswered read keeps a running download on the page */
  private async read(): Promise<boolean> {
    try {
      const report = await this.client.downloads(this.abort.signal);
      const last = this.running();
      this.report.set(report.service === 'unreachable' && last !== null ? { ...report, job: last } : report);
      this.phase.set('ready');
      // A failed request to stop is no longer worth showing once the download ended.
      if (last !== null && this.running() === null) this.notice.set(null);
      this.announce(report.job);
      return report.service === 'ready';
    } catch {
      if (!this.abort.signal.aborted && this.running() === null) {
        this.report.set(null);
        this.phase.set('failed');
      }
      return false;
    }
  }

  /** Read again until no download runs; only one such loop exists. */
  private async follow(): Promise<void> {
    if (this.following) return;
    this.following = true;
    let wait = this.pollMs;
    while (this.running() !== null && !this.abort.signal.aborted) {
      await pause(wait, this.abort.signal);
      if (!this.abort.signal.aborted) wait = await this.read() ? this.pollMs : this.pollMs * RETRY_FACTOR;
    }
    this.following = false;
  }

  private show(job: DownloadJob): void {
    this.report.update((report) => report === null ? null : { ...report, job });
  }

  /** The engine tells the model server about new files when it first sees the finished download, which is this read. */
  private announce(job: DownloadJob | null): void {
    if (job === null || job.state !== 'completed' || job.id === this.announced) return;
    this.announced = job.id;
    void pause(this.pollMs, this.abort.signal).then(() => { if (!this.abort.signal.aborted) this.installed.emit(); });
  }

  private row(model: CatalogDownload): DownloadRow {
    const report = this.report()!;
    const advised = [...this.advice()?.text ?? [], ...this.advice()?.image ?? []].find((entry) => entry.id === model.id);
    const size = this.gigabytes(model.bytes);
    const facts = [$localize`:@@models.downloads.size:Size: ${size}:size: GB`];
    if (advised) facts.push(fitLabel(advised.fit));
    if (report.service === 'ready') facts.push(fileStateLabel(model.state));
    const offered = report.service === 'ready' && (model.state === 'missing' || model.state === 'incomplete');
    if (offered && report.freeBytes !== null && report.freeBytes < model.bytes) {
      facts.push($localize`:@@models.downloads.noRoom:There is not enough free disk space for it.`);
    }
    return { model, recommended: advised?.recommended ?? false, facts, offered,
      notes: [licenseClassLabel(model.license.class), ...model.notes.map(adviceNote)] };
  }

  /** @returns where the last download stands, or an empty text when there was none */
  private jobText(): string {
    const job = this.report()?.job ?? null;
    if (job === null) return '';
    const name = this.report()!.models.find((model) => model.id === job.model)?.name ?? job.model;
    switch (job.state) {
      case 'running': return this.stopping() === job.id ? $localize`:@@models.downloads.stopping:Stopping the download of ${name}:name:…`
        : $localize`:@@models.downloads.running:Downloading ${name}:name:. You can leave this page.`;
      case 'completed': return $localize`:@@models.downloads.completed:${name}:name: was downloaded. Assign it to a slot below to use it.`;
      case 'cancelled': return $localize`:@@models.downloads.cancelled:The download of ${name}:name: was cancelled. Nothing was installed.`;
      default: {
        const reason = downloadFailure(job.error);
        return $localize`:@@models.downloads.jobFailed:${name}:name: was not downloaded. ${reason}:reason:`;
      }
    }
  }

  private describeService(): string {
    const report = this.report();
    if (report === null) return '';
    if (report.service === 'unreachable') return $localize`:@@models.downloads.unreachable:The download service does not answer.`;
    if (report.service === 'not-configured') return $localize`:@@models.downloads.off:Downloads are not part of this start. To use local text or image models, start the game with one of these commands:`;
    if (report.freeBytes === null) return $localize`:@@models.downloads.ready:The download service is ready.`;
    const free = this.gigabytes(report.freeBytes);
    return $localize`:@@models.downloads.readyFree:The download service is ready. Free disk space: ${free}:free: GB.`;
  }

  /** Decimal gigabytes with one digit, as publishers and download pages state sizes. */
  private gigabytes(bytes: number): string {
    return formatNumber(bytes / GIGABYTE, this.locale, '1.1-1');
  }
}

/** An acceptance covers one model under one license, so a changed license needs a new one. */
function acceptanceKey(model: CatalogDownload): string {
  return `${model.id} ${model.license.id}`;
}
