/**
 * Device-local record of the words to the story that were sent and never answered (P08.8-C, docs/13 "P08.8 exploration actions"):
 * for each the choice, the revision and the request identity it was first sent as, so saying the same words again repeats that
 * request instead of making another.
 *
 * Contract: the record lives as long as the draft it protects, in the same storage and under a key of the same playthrough, so it
 * survives a reload, a language change and a visit to another playthrough. Storage failures never throw: the lines of that
 * playthrough are then kept in memory only, exactly as an unsaved draft is. A malformed record is ignored until the next write
 * replaces it. Nothing here sends anything.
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
  /** Playthroughs whose last write failed; their lines are only here. */
  private readonly unsaved = new Map<string, readonly Attempt[]>();
  /** Bumps on every change so views recompute; carries no data. */
  private readonly changes = signal(0);

  /** Return the unanswered request with exactly this key, or null when these words were never sent or have been answered. */
  find(scope: CampaignScope, key: string): Attempt | null {
    this.changes();
    return this.read(this.key(scope)).find((attempt) => attempt.key === key) ?? null;
  }

  /** Remember one request before it is sent, in place of an earlier one with the same key. */
  keep(scope: CampaignScope, attempt: Attempt): void {
    const key = this.key(scope);
    this.write(key, [...this.read(key).filter((other) => other.key !== attempt.key), attempt].slice(-MAX_UNANSWERED));
  }

  /** Forget the request with this key, because it was answered or was certainly never stored. */
  forget(scope: CampaignScope, key: string): void {
    const place = this.key(scope);
    const lines = this.read(place);
    if (lines.some((attempt) => attempt.key === key)) this.write(place, lines.filter((attempt) => attempt.key !== key));
  }

  /** Build the origin-local key of a playthrough; punctuation in identifiers cannot merge two playthroughs. */
  private key(scope: CampaignScope): string {
    return 'engine.unanswered-words.v1:' + JSON.stringify([scope.adventureId, scope.campaignId]);
  }

  /** Read the lines of one playthrough: device storage first, so another tab's record counts, unless its last write failed. */
  private read(key: string): readonly Attempt[] {
    const unsaved = this.unsaved.get(key);
    if (unsaved) return unsaved;
    try {
      const raw = this.storage?.getItem(key) ?? null;
      if (raw === null || raw.length > MAX_RECORD) return [];
      const value = JSON.parse(raw) as { version?: unknown; lines?: unknown } | null;
      if (value?.version !== 1 || !Array.isArray(value.lines) || value.lines.length > MAX_UNANSWERED || !value.lines.every(attemptShape)) return [];
      return value.lines.map(({ key, revision, requestId }: Attempt) => ({ key, revision, requestId }));
    } catch { return []; }
  }

  /** Replace the lines of one playthrough; a refused write keeps them in memory instead of an older stored record. */
  private write(key: string, lines: readonly Attempt[]): void {
    try {
      if (!this.storage) throw new Error('Storage unavailable');
      this.storage.setItem(key, JSON.stringify({ version: 1, lines }));
      this.unsaved.delete(key);
    } catch { this.unsaved.set(key, lines); }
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
