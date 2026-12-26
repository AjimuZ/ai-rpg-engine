/**
 * Import an adventure from a file (P16.2-E, docs/09 section 14): choose a ZIP, read what the engine found in it, then
 * confirm or discard.
 *
 * Checking adds nothing. The report shows who wrote the content, its license and every problem before anything is saved,
 * and a file with a blocking problem offers no confirmation. The engine holds one checked file for a few minutes, so a
 * reload during the decision shows it again. Titles, licenses and names inside the report are the author's own words in the
 * pack's language; notes of the content check are English and marked as such.
 */
import { formatDate } from '@angular/common';
import { afterNextRender, ChangeDetectionStrategy, Component, computed, DestroyRef, ElementRef, inject, Injector, input, LOCALE_ID, output, signal, viewChild } from '@angular/core';
import { RouterLink } from '@angular/router';
import { ImportedAdventure, ImportReport, PackDiagnostic, PackFileError, PackImportClient } from './pack-import-client';
import { languagesText, packFileMessage, placeText, sizeText, standingText } from './pack-import-messages';
import { SavedAdventure } from './saved-library-client';

/** `closed` means that the engine did not say whether it can import; every other step has its own part of the page. */
type Step = 'opening' | 'closed' | 'choose' | 'checking' | 'review' | 'importing' | 'done';

const MEBIBYTE = 1_048_576;
// After these refusals the held file is gone or can no longer be used, so the player starts from the choice again.
const START_AGAIN = new Set(['IMPORT_EXPIRED', 'IMPORT_CHANGED', 'IMPORT_DESTINATION_UNAVAILABLE']);

/** The import section of the library page. */
@Component({
  selector: 'app-pack-import', imports: [RouterLink], changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section aria-labelledby="pack-import-title" data-pack-import [attr.data-step]="step()">
      <h3 id="pack-import-title" i18n="@@library.importTitle">Import an adventure</h3>
      <p role="status" data-import-status>{{ statusText() }}</p>
      @if (problem(); as text) {
        <div class="notice" role="alert" data-import-problem><p>{{ text }}</p>
          @if (diagnostic(); as found) { <p>{{ place(found) }} <span lang="en">{{ found.message }}</span>&ngsp;<code>{{ found.code }}</code></p> }
        </div>
      }
      @switch (view()) {
        @case ('closed') { <button type="button" (click)="open()" data-import-retry i18n="@@library.importRetry">Try again</button> }
        @case ('form') {
          <form (submit)="check($event)">
            <p id="pack-import-help" i18n="@@library.importHelp">Choose an adventure file (.zip). It is checked first; nothing is added until you confirm.</p>
            <label for="pack-import-file" i18n="@@library.importFile">Adventure file</label>
            <input #picker id="pack-import-file" type="file" accept=".zip,application/zip" aria-describedby="pack-import-help" [disabled]="busy()" (change)="choose($event)" />
            @if (adventures().length > 0) {
              <label for="pack-import-destination" i18n="@@library.importWhere">Add it to</label>
              <select id="pack-import-destination" [disabled]="busy()" (change)="destination.set(value($event))">
                <option value="" [selected]="destination() === ''" i18n="@@library.importNew">A new adventure</option>
                @for (adventure of adventures(); track adventure.adventureId) {
                  <option [value]="adventure.adventureId" [attr.lang]="adventure.sourceLocale" [selected]="destination() === adventure.adventureId">{{ optionText(adventure) }}</option>
                }
              </select>
            }
            <button type="submit" [disabled]="busy() || !file()" data-import-check i18n="@@library.importCheck">Check the file</button>
          </form>
        }
        @case ('report') {
          @if (report(); as found) {
            <h4 #reviewTitle tabindex="-1" data-import-review i18n="@@library.importReview">Check before importing</h4>
            @if (found.blocking; as blocking) {
              <div class="notice" data-import-blocked><p i18n="@@library.importBlocked">This file cannot be imported.</p>
                <p>{{ place(blocking) }} <span lang="en">{{ blocking.message }}</span>&ngsp;<code>{{ blocking.code }}</code></p></div>
            }
            <ul class="saved-list">
              @for (pack of found.packs; track $index) {
                <li class="saved-card" [attr.data-import-pack]="pack.id">
                  <h5 [attr.lang]="pack.sourceLocale">{{ pack.title }}</h5>
                  <p [attr.lang]="pack.sourceLocale">{{ pack.summary }}</p>
                  <dl class="model-facts">
                    <dt i18n="@@library.importIdentity">Pack and version</dt><dd><code>{{ pack.id }} {{ pack.version }}</code></dd>
                    <dt i18n="@@library.importLanguages">Languages</dt><dd>{{ languages(pack.sourceLocale, pack.overlays) }}</dd>
                    <dt i18n="@@library.importLicense">License</dt><dd [attr.lang]="pack.sourceLocale" data-import-license>{{ pack.license }}</dd>
                    <dt i18n="@@library.importAuthors">Authors</dt><dd [attr.lang]="pack.sourceLocale">{{ pack.authors.join(', ') }}</dd>
                    @if (pack.source) { <dt i18n="@@library.importOrigin">Origin</dt><dd [attr.lang]="pack.sourceLocale">{{ pack.source }}</dd> }
                    @if (pack.notice) { <dt i18n="@@library.importNotice">Notice</dt><dd [attr.lang]="pack.sourceLocale">{{ pack.notice }}</dd> }
                    @if (pack.dependencies.length > 0) {
                      <dt i18n="@@library.importNeeds">Needs</dt>
                      <dd>@for (pin of pack.dependencies; track $index) { <code>{{ pin.id }} {{ pin.version }}</code>&ngsp; }</dd>
                    }
                    <dt i18n="@@library.importFiles">Files</dt><dd>{{ pack.fileCount }} · {{ size(pack.bytes) }}</dd>
                    <dt i18n="@@library.importStanding">What happens</dt><dd data-import-standing>{{ standing(pack.standing) }}</dd>
                  </dl>
                  @if (!pack.rulesetMatches) { <p class="muted" i18n="@@library.importRuleset">Made with another version of the rules. The engine checks it again while importing.</p> }
                </li>
              }
            </ul>
            <p data-import-target><span i18n="@@library.importTarget">It will be added to:</span>&ngsp;
              @if (targetAdventure(); as target) { <span [attr.lang]="target.sourceLocale">{{ target.title }}</span>&ngsp; }
              <span>{{ targetText() }}</span></p>
            @if (found.warnings.length > 0) {
              <details data-import-notes><summary i18n="@@library.importWarnings">Notes for the author</summary>
                @if (found.warningsTotal > found.warnings.length) { <p>{{ notesCount(found) }}</p> }
                <ul>@for (note of found.warnings; track $index) { <li>{{ place(note) }} <span lang="en">{{ note.message }}</span></li> }</ul>
              </details>
            }
            <p class="muted" data-import-digest><span i18n="@@library.importDigest">Check value of the file (SHA-256):</span>&ngsp;<code>{{ found.sha256 }}</code></p>
            <p class="muted">{{ expiry(found) }}</p>
            <p>
              @if (!found.blocking) { <button type="button" [disabled]="busy()" (click)="confirm(found)" data-import-confirm i18n="@@library.importConfirm">Import this adventure</button> }
              <button type="button" [disabled]="busy()" (click)="discard(found)" data-import-discard i18n="@@library.importDiscard">Discard</button>
            </p>
          }
        }
        @case ('done') {
          @if (imported(); as result) {
            <p>
              <a #doneLink [routerLink]="['/saved', result.adventureId]" data-import-open i18n="@@library.importOpen">Open the adventure</a>&ngsp;
              <a [routerLink]="['/adventures', result.adventureId, 'create']" i18n="@@saved.newPlaythrough">Create a new playthrough</a>
            </p>
            <button type="button" (click)="again()" data-import-again i18n="@@library.importAnother">Import another file</button>
          }
        }
      }
    </section>
  `,
})
export class PackImport {
  private readonly client = inject(PackImportClient);
  private readonly locale = inject(LOCALE_ID);
  private readonly injector = inject(Injector);
  private readonly picker = viewChild<ElementRef<HTMLInputElement>>('picker');
  private readonly reviewTitle = viewChild<ElementRef<HTMLElement>>('reviewTitle');
  private readonly doneLink = viewChild<ElementRef<HTMLElement>>('doneLink');
  // Aborted when the library is left, so a late reply can neither update nor notify a detached page.
  private readonly lifetime = new AbortController();
  private maximumBytes = 0;

  /** Saved adventures that can receive a file; the page offers those the library list has loaded. */
  readonly adventures = input<readonly SavedAdventure[]>([]);
  /** An import finished, so lists of adventures and packs are out of date. */
  readonly completed = output<void>();

  readonly step = signal<Step>('opening');
  readonly file = signal<File | null>(null);
  /** Chosen adventure, or the empty string for a new one. */
  readonly destination = signal('');
  readonly report = signal<ImportReport | null>(null);
  readonly imported = signal<ImportedAdventure | null>(null);
  readonly problem = signal('');
  readonly diagnostic = signal<PackDiagnostic | null>(null);

  readonly busy = computed(() => this.step() === 'checking' || this.step() === 'importing');
  /** Part of the page to render: the form and the report stay in place while their request runs. */
  readonly view = computed((): 'none' | 'closed' | 'form' | 'report' | 'done' => {
    switch (this.step()) {
      case 'closed': return 'closed';
      case 'choose': case 'checking': return 'form';
      case 'review': case 'importing': return 'report';
      case 'done': return 'done';
      default: return 'none';
    }
  });
  readonly statusText = computed(() => {
    switch (this.step()) {
      case 'checking': return $localize`:@@library.importChecking:Checking the file…`;
      case 'importing': return $localize`:@@library.importWorking:Importing…`;
      case 'done': return $localize`:@@library.importDone:Imported. Your existing playthroughs were not changed.`;
      default: return '';
    }
  });
  /** The adventure named by the report, when the library list has loaded it. */
  readonly targetAdventure = computed(() => {
    const id = this.report()?.destination;
    return id ? this.adventures().find((adventure) => adventure.adventureId === id) : undefined;
  });
  readonly targetText = computed(() => {
    const id = this.report()?.destination;
    return id ? this.referenceText(id) : $localize`:@@library.importNew:A new adventure`;
  });

  readonly languages = languagesText;
  readonly standing = standingText;
  readonly place = placeText;

  /** Ask once whether a checked file is still waiting; nothing else is requested before the player acts. */
  constructor() {
    inject(DestroyRef).onDestroy(() => this.lifetime.abort());
    this.open();
  }

  /** Read the upload limit and a pending report. */
  open(): void {
    this.step.set('opening');
    this.explain(null);
    this.client.capability(this.lifetime.signal).then((capability) => {
      this.maximumBytes = capability.maximumBytes;
      this.report.set(capability.pending);
      this.step.set(capability.pending ? 'review' : 'choose');
    }, (error: unknown) => this.fail(error, 'open', 'closed'));
  }

  /** Remember the chosen file, or refuse one the engine would refuse for its size. */
  choose(event: Event): void {
    const file = (event.target as HTMLInputElement).files?.[0] ?? null;
    this.explain(null);
    this.file.set(file);
    if (file && file.size > this.maximumBytes) {
      this.file.set(null);
      const limit = Math.floor(this.maximumBytes / MEBIBYTE);
      this.problem.set($localize`:@@library.importTooLarge:The file is larger than ${limit}:limit: MB.`);
    }
  }

  /** Send the chosen file for checking and show its report. */
  check(event: Event): void {
    event.preventDefault();
    const file = this.file();
    if (!file || this.busy()) return;
    this.explain(null);
    this.step.set('checking');
    this.client.stage(file, this.destination() || null, this.lifetime.signal).then((report) => {
      this.file.set(null);
      this.report.set(report);
      this.step.set('review');
      this.focusAfterRender(() => this.reviewTitle());
    }, (error: unknown) => this.fail(error, 'check', 'choose'));
  }

  /** Import exactly the file of this report. After a lost reply the same button can be used again. */
  confirm(report: ImportReport): void {
    if (this.busy()) return;
    this.explain(null);
    this.step.set('importing');
    this.client.confirm(report, this.lifetime.signal).then((imported) => {
      if (this.lifetime.signal.aborted) return;
      this.report.set(null);
      this.imported.set(imported);
      this.step.set('done');
      this.completed.emit();
      this.focusAfterRender(() => this.doneLink());
    }, (error: unknown) => {
      const gone = error instanceof PackFileError && error.code !== null && START_AGAIN.has(error.code);
      if (gone) this.report.set(null);
      this.fail(error, 'confirm', gone ? 'choose' : 'review');
    });
  }

  /** Forget the file. The choice returns at once: a preview that the engine still holds expires on its own. */
  discard(report: ImportReport): void {
    if (this.busy()) return;
    this.again();
    this.client.discard(report.importId, this.lifetime.signal).catch((error: unknown) => {
      // An expired preview is what the player asked for, and a later choice makes this answer irrelevant.
      const expired = error instanceof PackFileError && error.code === 'IMPORT_EXPIRED';
      if (!expired && this.step() === 'choose' && !this.file()) this.fail(error, 'discard', 'choose');
    });
  }

  /** Return to an empty choice and move the focus there, because the pressed button disappears. */
  again(): void {
    this.explain(null);
    this.report.set(null);
    this.imported.set(null);
    this.file.set(null);
    this.step.set('choose');
    this.focusAfterRender(() => this.picker());
  }

  /** Current value of the destination list. */
  value(event: Event): string {
    return (event.target as HTMLSelectElement).value;
  }

  /** Title with its short reference, because two adventures may share a title. */
  optionText(adventure: SavedAdventure): string {
    return `${adventure.title} · ${adventure.adventureId.slice(0, 8)}`;
  }

  size(bytes: number): string {
    return sizeText(bytes, this.locale);
  }

  /** Until when the engine keeps the checked file. */
  expiry(report: ImportReport): string {
    return $localize`:@@library.importUntil:The engine keeps this check until ${formatDate(report.expiresAt, 'shortTime', this.locale)}:time:.`;
  }

  notesCount(report: ImportReport): string {
    return $localize`:@@library.importNotesCount:The first ${report.warnings.length}:shown: of ${report.warningsTotal}:total: notes are listed.`;
  }

  private referenceText(id: string): string {
    return $localize`:@@library.importReference:Reference ${id.slice(0, 8)}:reference:`;
  }

  /** Show or clear the problem of the last request. */
  private explain(problem: { readonly text: string; readonly diagnostic: PackDiagnostic | null } | null): void {
    this.problem.set(problem?.text ?? '');
    this.diagnostic.set(problem?.diagnostic ?? null);
  }

  /** Report a failure and continue at `next`; a page that is gone reports nothing. */
  private fail(error: unknown, action: Parameters<typeof packFileMessage>[1], next: Step): void {
    if (this.lifetime.signal.aborted) return;
    this.explain({ text: packFileMessage(error, action), diagnostic: error instanceof PackFileError ? error.diagnostic : null });
    this.step.set(next);
  }

  /** Focus an element that the next render creates; the element that had the focus is removed by the same render. */
  private focusAfterRender(target: () => ElementRef<HTMLElement> | undefined): void {
    afterNextRender(() => target()?.nativeElement.focus(), { injector: this.injector });
  }
}
