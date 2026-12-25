/**
 * Device-local record of the words to the story that were sent and never answered (P08.8-C, docs/13 "P08.8 exploration actions"):
 * for each the choice, the revision and the request identity it was first sent as, so saying the same words again repeats that
 * request instead of making another.
 *
 * Contract: the record lives as long as the draft it protects, in the same storage and under a key of the same playthrough, so it
 * survives a reload, a language change and a visit to another playthrough. A line this page has sent or found stays until this page
 * settles it: neither a device that stops answering nor another tab can take back a repeat that the page has promised. A settled line
 * stays on the device with a mark until newer lines need its place: a new page ignores it, while a tab that still promises to repeat
 * the same words finds the identity they were last sent as, so it never says them a second time. Storage failures never throw: the
 * lines of that playthrough are then kept in memory only, and {@link UnansweredWords.prepareReload} says so. A malformed record is
 * ignored until the next write replaces it. Nothing here sends anything.
 */
import { inject, Injectable, signal } from '@angular/core';
import { STORY_DRAFT_STORAGE } from '../preview/story-input-state';
import type { CampaignScope } from './campaign-session';

/** Identity of one submission: what was chosen, at which revision, and the request it was first sent as. */
export interface Attempt { readonly key: string; readonly revision: number; readonly requestId: string }

/**
 * One remembered line. `order` grows with every sending, over all tabs of the device, so the later of two identities of the same words
 * is known; `settled` marks a line that was answered or certainly never stored.
 */
interface Line extends Attempt { readonly settled: boolean; readonly order: number }

/** Lines remembered per playthrough; settled ones go first, then the one sent longest ago. */
export const MAX_UNANSWERED = 8;
/** Longest accepted key: a recipient and a text of the composer's 4,000 characters. */
const MAX_KEY = 4_100;
/** Bytes beyond which a stored record is refused unread; one escaped character takes at most six. */
const MAX_RECORD = 250_000;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

/** Keep the unanswered words of every playthrough; see the module comment. */
@Injectable({ providedIn: 'root' })
export class UnansweredWords {
  private readonly storage = inject(STORY_DRAFT_STORAGE);
  /** Per playthrough, the lines this page has sent or found, also those it has settled. */
  private readonly held = new Map<string, readonly Line[]>();
  /** Requests this page has settled: a device that refuses to mark one cannot bring it back. */
  private readonly settled = new Set<string>();
  /** Playthroughs with a line that the device refused to store. */
  private readonly unsaved = new Set<string>();
  /** Bumps on every change so views recompute; carries no data. */
  private readonly changes = signal(0);

  /**
   * Return the request that repeats exactly this key, or null when these words were never sent or have been answered. When another tab
   * has sent the same words later, this page repeats that request from now on, even when the other tab got its answer: the stored
   * operation then says that the words had already arrived.
   */
  find(scope: CampaignScope, key: string): Attempt | null {
    this.changes();
    const place = this.key(scope);
    const open = (line: Line): boolean => line.key === key && !this.settled.has(line.requestId);
    const mine = this.held.get(place)?.find(open);
    const stored = this.stored(place).find(open);
    const found = mine === undefined ? (stored?.settled ? undefined : stored) : stored !== undefined && stored.order > mine.order ? stored : mine;
    if (found === undefined) return null;
    this.hold(place, found);
    return { key: found.key, revision: found.revision, requestId: found.requestId };
  }

  /** Remember one request before it is sent. An earlier one with the same key was certainly never stored, so it is settled. */
  keep(scope: CampaignScope, attempt: Attempt): void {
    const place = this.key(scope);
    let order = 0;
    for (const line of [...this.stored(place), ...(this.held.get(place) ?? [])]) {
      order = Math.max(order, line.order);
      if (line.key === attempt.key && line.requestId !== attempt.requestId) this.settled.add(line.requestId);
    }
    this.hold(place, { ...attempt, settled: false, order: order + 1 });
    this.write(place);
  }

  /** Settle one request, because it was answered or was certainly never stored. */
  forget(scope: CampaignScope, requestId: string): void {
    const place = this.key(scope);
    this.settled.add(requestId);
    this.held.set(place, (this.held.get(place) ?? []).map((line) => line.requestId === requestId ? { ...line, settled: true } : line));
    this.write(place);
  }

  /** Store again what the device refused; false while it still lacks a line of any playthrough, which leaving the page would lose. */
  prepareReload(): boolean {
    for (const place of [...this.unsaved]) this.write(place);
    return this.unsaved.size === 0;
  }

  /** Build the origin-local key of a playthrough; punctuation in identifiers cannot merge two playthroughs. */
  private key(scope: CampaignScope): string {
    return 'engine.unanswered-words.v1:' + JSON.stringify([scope.adventureId, scope.campaignId]);
  }

  /** Put one line among those this page answers for, in place of an earlier one with the same key. */
  private hold(place: string, line: Line): void {
    this.held.set(place, bounded([...(this.held.get(place) ?? []).filter((other) => other.key !== line.key), line]));
  }

  /**
   * What the device should store: its own lines, so another tab's record counts, and those of this page. The identity sent later wins
   * for the same words, and a line that any tab has settled stays settled.
   */
  private lines(place: string): readonly Line[] {
    const merged = new Map<string, Line>();
    for (const line of [...this.stored(place), ...(this.held.get(place) ?? [])]) {
      const other = merged.get(line.key);
      const same = other?.requestId === line.requestId;
      if (other !== undefined && !same && other.order > line.order) continue;
      const settled = line.settled || this.settled.has(line.requestId) || (same && other!.settled);
      merged.set(line.key, { ...line, settled, order: same ? Math.max(line.order, other!.order) : line.order });
    }
    return bounded([...merged.values()]);
  }

  /** The record on the device; nothing when it is absent, malformed or cannot be read. */
  private stored(place: string): readonly Line[] {
    try {
      const raw = this.storage?.getItem(place) ?? null;
      if (raw === null || raw.length > MAX_RECORD) return [];
      const value = JSON.parse(raw) as { version?: unknown; lines?: unknown } | null;
      if (value?.version !== 1 || !Array.isArray(value.lines) || value.lines.length > MAX_UNANSWERED || !value.lines.every(lineShape)) return [];
      return value.lines.map(({ key, revision, requestId, settled, order }: Line) => ({ key, revision, requestId, settled, order }));
    } catch { return []; }
  }

  /** Replace the device's lines of one playthrough with the present ones, and note whether it now lacks any that is not settled. */
  private write(place: string): void {
    const lines = this.lines(place);
    try {
      if (!this.storage) throw new Error('Storage unavailable');
      this.storage.setItem(place, JSON.stringify({ version: 1, lines }));
      this.unsaved.delete(place);
    } catch {
      const stored = this.stored(place);
      if (lines.every((line) => line.settled || stored.some((other) => other.requestId === line.requestId))) this.unsaved.delete(place); else this.unsaved.add(place);
    }
    this.changes.update((count) => count + 1);
  }
}

/** The lines to remember, in the order in which they lose their place when there are too many. */
function bounded(lines: readonly Line[]): readonly Line[] {
  return [...lines].sort((one, other) => Number(other.settled) - Number(one.settled) || one.order - other.order).slice(-MAX_UNANSWERED);
}

/** True for a stored line this version wrote: a bounded key, a revision, a canonical request identity, its mark and its order. */
function lineShape(value: unknown): value is Line {
  if (typeof value !== 'object' || value === null) return false;
  const line = value as Record<string, unknown>;
  return typeof line['key'] === 'string' && line['key'].length <= MAX_KEY && Number.isSafeInteger(line['revision']) && (line['revision'] as number) >= 0 &&
    typeof line['requestId'] === 'string' && UUID.test(line['requestId']) && typeof line['settled'] === 'boolean' &&
    Number.isSafeInteger(line['order']) && (line['order'] as number) > 0;
}
