/**
 * Sentences that keep the language of the names inside them (P08.8-C).
 *
 * A name from the pack can be in another language than the page, so a screen reader needs its `lang` even in the middle of a localized
 * sentence. A phrase is such a sentence cut into runs: the words of the page carry no language of their own, a name carries the pack's.
 */
import { ChangeDetectionStrategy, Component, input } from '@angular/core';

/** Consecutive text of one language; `lang` is null for the language of the page. */
export interface Run { readonly text: string; readonly lang: string | null }
/** Runs in reading order; their joined text is the whole sentence, and no run means there is nothing to say. */
export type Phrase = readonly Run[];

/** Holds the place of the inner phrase while the sentence is localized. */
const SLOT = '\uFFFC';

/** Text in the language of the page. */
export function plain(text: string): Phrase { return text === '' ? [] : [{ text, lang: null }]; }

/** Put a phrase into a localized sentence, wherever the translation places the value it receives. */
export function within(sentence: (slot: string) => string, inner: Phrase): Phrase {
  const text = sentence(SLOT);
  const at = text.indexOf(SLOT);
  return at < 0 ? plain(text) : [...plain(text.slice(0, at)), ...inner, ...plain(text.slice(at + SLOT.length))];
}

/** Show a phrase as literal text, with the language of each run. */
@Component({
  selector: 'app-phrase', changeDetection: ChangeDetectionStrategy.OnPush,
  template: `@for (run of runs(); track $index) { <span [attr.lang]="run.lang">{{ run.text }}</span> }`,
})
export class PhraseText { readonly runs = input.required<Phrase>(); }
