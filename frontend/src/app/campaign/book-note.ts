/**
 * What the player keeps beside one page of the in-game book (P22.9-C, docs/13 "P22.9 in-game book"): a bookmark and a note, which stays
 * private unless the player chooses to tell it to the narrator.
 *
 * The component holds what is being written and says what the player wants; the book sends it. Words not saved yet survive a page that is
 * read again and a page that is left, because the book keeps them for the time it is open. Nothing is sent before the player saves.
 */
import { ChangeDetectionStrategy, Component, computed, input, linkedSignal, output } from '@angular/core';
import { shareTooLongMessage } from './campaign-book-messages';
import { BookMark, MAX_NOTE, MAX_SHARED_NOTE } from './campaign-book-protocol';

/** Bookmark button, note and choice to share it, for the page named by `spot`. */
@Component({
  selector: 'app-book-note', changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <section aria-labelledby="book-note-title" data-book-mark>
      <h5 id="book-note-title" i18n="@@campaign.book.yours">Your bookmark and note</h5>
      <p><button type="button" data-book-pin [attr.aria-pressed]="mark().pinned" [attr.aria-disabled]="saving() ? 'true' : null" (click)="pin()" i18n="@@campaign.book.pin">Bookmark this page</button></p>
      <form (submit)="save($event)" novalidate>
        <label for="book-note" i18n="@@campaign.book.note">Your note</label>
        <textarea id="book-note" rows="3" autocomplete="off" [attr.maxlength]="longest" [value]="draft()" (input)="write($event)" aria-describedby="book-note-help"></textarea>
        <p id="book-note-help" class="muted" i18n="@@campaign.book.noteHelp">A note changes nothing in the story, and only you read it unless you share it.</p>
        <p><input id="book-share" type="checkbox" data-book-share [checked]="share()" (change)="choose($event)" aria-describedby="book-share-help" />
          <label for="book-share" i18n="@@campaign.book.share">Tell it to the narrator</label></p>
        <p id="book-share-help" class="muted" i18n="@@campaign.book.shareHelp">The narrator then gets it as your opinion, never as a fact, and it is sent to the configured AI service. Five short notes can be shared.</p>
        @if (tooLong()) { <p class="notice" role="note" data-book-share-long>{{ tooLongText(draft().trim().length) }}</p> }
        <p><button type="submit" data-book-note-save [attr.aria-disabled]="ready() ? null : 'true'" i18n="@@campaign.book.saveNote">Save the note</button></p>
      </form>
      <div aria-live="polite" data-book-mark-status>
        @if (saving()) { <p class="muted" i18n="@@campaign.book.saving">Saving…</p> }
        @if (failure()) { <p class="notice" data-book-mark-error>{{ failure() }}</p> }
        @if (failure() && changed() && mark().note; as stored) { <p data-book-note-stored><span class="muted" i18n="@@campaign.book.noteStored">Saved now:</span>&ngsp;<span class="passage">{{ stored }}</span></p> }
        @if (saved() && !changed()) { <p class="muted" data-book-saved i18n="@@campaign.book.saved">Saved.</p> }
      </div>
    </section>
  `,
})
export class BookNote {
  /** Names the page; another one brings its own words. */
  readonly spot = input.required<string>();
  /** What the server has for the page. */
  readonly mark = input.required<BookMark>();
  /** Words of pages that were not saved, by page; the book owns it. */
  readonly drafts = input.required<Map<string, string>>();
  readonly saving = input(false);
  /** True once the last change of this page was stored. */
  readonly saved = input(false);
  /** Why the last change was not stored, or empty. */
  readonly failure = input('');
  /** What the page shall have, with the version it was based on. */
  readonly wanted = output<BookMark>();
  readonly longest = MAX_NOTE;
  /** The note as written. A stored note that arrives later replaces it only where the player has written nothing. */
  readonly draft = linkedSignal<{ spot: string; stored: string }, string>({
    source: () => ({ spot: this.spot(), stored: this.mark().note ?? '' }),
    computation: /** The same page keeps words that differ from what was stored. */ (now, before) => before !== undefined && before.source.spot === now.spot
      && before.value !== before.source.stored ? before.value : this.drafts().get(now.spot) ?? now.stored,
  });
  /** Whether to share it, as chosen; it follows the stored choice like the note does. */
  readonly share = linkedSignal<{ spot: string; stored: boolean }, boolean>({
    source: () => ({ spot: this.spot(), stored: this.mark().shared }),
    computation: /** An unsaved choice stays on its page. */ (now, before) => before !== undefined && before.source.spot === now.spot
      && before.value !== before.source.stored ? before.value : now.stored,
  });
  /** Whether something differs from what is stored; an empty note cannot be shared. */
  readonly changed = computed(() => {
    const note = this.draft().trim();
    return note !== (this.mark().note ?? '') || (note !== '' && this.share() !== this.mark().shared);
  });
  readonly tooLong = computed(() => this.share() && this.draft().trim().length > MAX_SHARED_NOTE);
  /** The button stays focusable either way, so the focus is never lost to it. */
  readonly ready = computed(() => this.changed() && !this.tooLong() && !this.saving());
  readonly tooLongText = shareTooLongMessage;

  write(event: Event): void {
    const words = (event.target as HTMLTextAreaElement).value;
    this.draft.set(words);
    if (words.trim() === (this.mark().note ?? '')) this.drafts().delete(this.spot());
    else this.drafts().set(this.spot(), words);
  }

  choose(event: Event): void { this.share.set((event.target as HTMLInputElement).checked); }

  /** Put or remove the bookmark; words not saved yet stay as they are. */
  pin(): void {
    if (!this.saving()) this.wanted.emit({ ...this.mark(), pinned: !this.mark().pinned });
  }

  save(event: Event): void {
    event.preventDefault();
    if (!this.ready()) return;
    const note = this.draft().trim();
    this.wanted.emit({ ...this.mark(), note: note === '' ? null : note, shared: note !== '' && this.share() });
  }
}
