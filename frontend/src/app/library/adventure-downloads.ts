/**
 * Downloads of one saved adventure (P16.2-E, docs/09 section 14): the installed content as a file another person can
 * import, and the selected playthrough with or without its secrets.
 *
 * The installed packs are read only after the player opens the section. A download changes nothing on the engine, and the
 * page says before each button whether the file holds hidden facts.
 */
import { ChangeDetectionStrategy, Component, DestroyRef, inject, input, resource, signal } from '@angular/core';
import { PackDiagnostic, PackFile, PackFileError, PackImportClient } from './pack-import-client';
import { packFileMessage, placeText } from './pack-import-messages';
import { InstalledPack, SavedLibraryClient } from './saved-library-client';

/** Save a file built from a finished download; the browser asks or decides where, and nothing is uploaded. */
export function saveFile(file: PackFile): void {
  const url = URL.createObjectURL(file.blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = file.name;
  link.click();
  URL.revokeObjectURL(url);
}

/** "Download and share" section of the saved-adventure page. */
@Component({
  selector: 'app-adventure-downloads', changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <details data-share (toggle)="toggled($event)">
      <summary i18n="@@saved.share">Download and share</summary>
      <p i18n="@@saved.shareBundleHelp">The file holds the whole adventure, including its secrets, but no playthrough.</p>
      @if (packs.isLoading()) { <p role="status" i18n="@@saved.shareLoading">Reading the installed content…</p> }
      @if (packs.error()) {
        <p class="notice" role="alert" i18n="@@saved.shareFailed">The installed content could not be read.</p>
        <button type="button" (click)="packs.reload()" data-share-retry i18n="@@library.importRetry">Try again</button>
      }
      @if (packs.hasValue()) {
        <ul class="saved-list">
          @for (pack of packs.value(); track pack.contentRevisionId) {
            <li><button type="button" [disabled]="busy()" (click)="bundle(pack)" [attr.data-share-bundle]="pack.contentRevisionId">{{ bundleText(pack) }}</button></li>
          } @empty { <li i18n="@@saved.shareNone">This adventure has no installed content.</li> }
        </ul>
      }
      @if (campaignId(); as campaign) {
        <p><button type="button" [disabled]="busy()" (click)="playthrough(campaign, 'player')" data-share-player i18n="@@saved.sharePlayer">Download this playthrough without secrets</button></p>
        <p id="share-owner-help" i18n="@@saved.shareOwnerHelp">A full copy contains hidden facts of the story. Do not open it if you are still playing.</p>
        <p><button type="button" [disabled]="busy()" (click)="playthrough(campaign, 'full-owner')" aria-describedby="share-owner-help" data-share-owner i18n="@@saved.shareOwner">Download a full copy, secrets included</button></p>
      } @else { <p class="muted" i18n="@@saved.shareSelect">Select a playthrough above to download it.</p> }
      <p role="status" data-share-status>{{ status() }}</p>
      @if (problem(); as text) {
        <div class="notice" role="alert" data-share-problem><p>{{ text }}</p>
          @if (diagnostic(); as found) { <p>{{ place(found) }} <span lang="en">{{ found.message }}</span>&ngsp;<code>{{ found.code }}</code></p> }
        </div>
      }
    </details>
  `,
})
export class AdventureDownloads {
  private readonly library = inject(SavedLibraryClient);
  private readonly client = inject(PackImportClient);
  // Aborted when the adventure is left, so a late file is not saved for a page the player has closed.
  private readonly lifetime = new AbortController();

  readonly adventureId = input.required<string>();
  /** Selected playthrough of this adventure, or null. */
  readonly campaignId = input<string | null>(null);

  private readonly opened = signal(false);
  readonly busy = signal(false);
  readonly status = signal('');
  readonly problem = signal('');
  readonly diagnostic = signal<PackDiagnostic | null>(null);
  readonly place = placeText;

  /** Sealed revisions of the adventure; nothing is requested while the section was never opened. */
  readonly packs = resource({
    params: () => this.opened() ? this.adventureId() : undefined,
    loader: ({ params: adventureId, abortSignal }): Promise<InstalledPack[]> => this.library.packs(adventureId, abortSignal),
  });

  constructor() {
    inject(DestroyRef).onDestroy(() => this.lifetime.abort());
  }

  /** Remember that the section was opened; closing it keeps what was read. */
  toggled(event: Event): void {
    if ((event.target as HTMLDetailsElement).open) this.opened.set(true);
  }

  bundleText(pack: InstalledPack): string {
    return $localize`:@@saved.shareBundle:Download ${pack.title}:title: ${pack.packVersion}:version:`;
  }

  /** Download one installed revision with everything it needs. */
  bundle(pack: InstalledPack): void {
    this.fetch(this.client.bundle(this.adventureId(), pack.contentRevisionId, this.lifetime.signal));
  }

  /** Download the selected playthrough for one audience. */
  playthrough(campaignId: string, audience: 'player' | 'full-owner'): void {
    this.fetch(this.client.playthrough(this.adventureId(), campaignId, audience, this.lifetime.signal));
  }

  /** Save one file when it has arrived completely, and show the value that proves it later. */
  private fetch(download: Promise<PackFile>): void {
    this.busy.set(true);
    this.problem.set('');
    this.diagnostic.set(null);
    this.status.set($localize`:@@saved.shareWorking:Preparing the file…`);
    download.then((file) => {
      if (this.lifetime.signal.aborted) return;
      saveFile(file);
      this.status.set($localize`:@@saved.shareDigest:Downloaded ${file.name}:name:. Keep this check value with the file: ${file.sha256}:sha256:`);
    }).catch((error: unknown) => {
      this.status.set('');
      this.problem.set(packFileMessage(error, 'download'));
      this.diagnostic.set(error instanceof PackFileError ? error.diagnostic : null);
    }).finally(() => this.busy.set(false));
  }
}
