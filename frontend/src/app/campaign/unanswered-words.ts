/**
 * Device-local record of the words to the story that were sent and never answered (P08.8-C, docs/13 "P08.8 exploration actions"):
 * for each the choice, the revision and the request identity it was first sent as, so saying the same words again repeats that
 * request instead of making another.
 *
 * Contract: the record lives as long as the draft it protects, in the same storage and under a key of the same playthrough, so it
 * survives a reload, a language change and a visit to another playthrough. A line this page has sent or found stays until this page
 * settles it: neither a device that stops answering nor another tab can take back a repeat that the page has promised. Storage
 * failures never throw: the lines of that playthrough are then kept in memory only, and {@link UnansweredWords.prepareReload} says so.
 * A malformed record is ignored until the next write replaces it. Nothing here sends anything.
 */
import { inject, Injectable, signal } from '@angular/core';
import { STORY_DRAFT_STORAGE } from '../preview/story-input-state';
import type { CampaignScope } from './campaign-session';

/** Identity of one submission: what was chosen, at which revision, and the request it was first sent as. */
export interface Attempt { readonly key: string; readonly revision: number; readonly requestId: string }

/** Lines remembered per playthrough; the oldest one goes first. */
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
  /** Per playthrough, the lines this page has sent or found and not settled, newest last. */
  private readonly held = new Map<string, readonly Attempt[]>();
  /** Requests this page has settled: a device that refuses to drop one cannot bring it back. */
  private readonly settled = new Set<string>();
  /** Playthroughs with a line that the device refused to store. */
  private readonly unsaved = new Set<string>();
  /** Bumps on every change so views recompute; carries no data. */
  private readonly changes = signal(0);

  /** Return the unanswered request with exactly this key, or null when these words were never sent or have been answered. */
  find(scope: CampaignScope, key: string): Attempt | null {
    this.changes();
    const place = this.key(scope);
    const found = this.read(place).find((attempt) => attempt.key === key) ?? null;
    if (found !== null) this.hold(place, found);
    return found;
  }

  /** Remember one request before it is sent. An earlier one with the same key was certainly never stored, so it is settled. */
  keep(scope: CampaignScope, attempt: Attempt): void {
    const place = this.key(scope);
    for (const earlier of this.read(place)) {
      if (earlier.key === attempt.key && earlier.requestId !== attempt.requestId) this.settled.add(earlier.requestId);
    }
    this.hold(place, attempt);
    this.write(place);
  }

  /** Forget one request, because it was answered or was certainly never stored. */
  forget(scope: CampaignScope, requestId: string): void {
    const place = this.key(scope);
    this.settled.add(requestId);
    this.held.set(place, (this.held.get(place) ?? []).filter((attempt) => attempt.requestId !== requestId));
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

  /** Put one line last among those this page answers for. */
  private hold(place: string, line: Attempt): void {
    this.held.set(place, [...(this.held.get(place) ?? []).filter((other) => other.key !== line.key), line].slice(-MAX_UNANSWERED));
  }

  /**
   * The unsettled lines of one playthrough: what the device stores, so another tab's record counts, and what this page holds. For the
   * same words the later revision wins, because a new identity replaces one only after that was found never to be stored.
   */
  private read(place: string): readonly Attempt[] {
    const stored = this.stored(place).filter((line) => !this.settled.has(line.requestId));
    const held = (this.held.get(place) ?? []).map((line) => stored.find((other) => other.key === line.key && other.revision > line.revision) ?? line);
    return [...stored.filter((line) => !held.some((other) => other.key === line.key)), ...held].slice(-MAX_UNANSWERED);
  }

  /** The record on the device; nothing when it is absent, malformed or cannot be read. */
  private stored(place: string): readonly Attempt[] {
    try {
      const raw = this.storage?.getItem(place) ?? null;
      if (raw === null || raw.length > MAX_RECORD) return [];
      const value = JSON.parse(raw) as { version?: unknown; lines?: unknown } | null;
      if (value?.version !== 1 || !Array.isArray(value.lines) || value.lines.length > MAX_UNANSWERED || !value.lines.every(attemptShape)) return [];
      return value.lines.map(({ key, revision, requestId }: Attempt) => ({ key, revision, requestId }));
    } catch { return []; }
  }

  /** Replace the device's lines of one playthrough with the present ones, and note whether it now lacks any. */
  private write(place: string): void {
    const lines = this.read(place);
    try {
      if (!this.storage) throw new Error('Storage unavailable');
      this.storage.setItem(place, JSON.stringify({ version: 1, lines }));
      this.unsaved.delete(place);
    } catch {
      const stored = this.stored(place);
      if (lines.every((line) => stored.some((other) => other.requestId === line.requestId))) this.unsaved.delete(place); else this.unsaved.add(place);
    }
    this.changes.update((count) => count + 1);
  }
}

/** True for a stored line this version wrote: a bounded key, a revision and a canonical request identity. */
function attemptShape(value: unknown): value is Attempt {
  if (typeof value !== 'object' || value === null) return false;
  const line = value as Record<string, unknown>;
  return typeof line['key'] === 'string' && line['key'].length <= MAX_KEY && Number.isSafeInteger(line['revision']) && (line['revision'] as number) >= 0 &&
    typeof line['requestId'] === 'string' && UUID.test(line['requestId']);
}
