/**
 * Read-only browser client for the owner's persisted adventure library (docs/13, docs/25 section 3).
 *
 * The client only issues same-origin GET requests: it bootstraps the local session cookie, lists
 * saved adventures, reads one adventure and lists the playthroughs pinned to it. Every response is
 * validated field by field before it reaches a screen, so a malformed, oversized or foreign payload
 * becomes a typed {@link SavedLibraryError} instead of partially rendered state. The client never
 * writes a server-side "active adventure"; selection stays in the browser route.
 */
import { inject, Injectable, InjectionToken } from '@angular/core';

/** Fetch implementation used by the client; tests replace it to simulate the local server. */
export const LIBRARY_FETCH = new InjectionToken<typeof fetch>('LIBRARY_FETCH', {
  providedIn: 'root',
  // Bind to the global object so the browser does not reject a detached `fetch` call.
  factory: () => globalThis.fetch.bind(globalThis),
});

/** Persisted adventure metadata exactly as the library API publishes it. */
export interface SavedAdventure {
  readonly adventureId: string;
  readonly title: string;
  readonly genre: string;
  readonly sourceLocale: 'en' | 'it';
  readonly metadataRevision: number;
  readonly createdAt: string;
  readonly updatedAt: string;
}

/** One bounded page of saved adventures; `nextAfter` is the opaque cursor for the next page. */
export interface SavedAdventurePage {
  readonly adventures: readonly SavedAdventure[];
  readonly nextAfter: string | null;
}

/** Playthrough metadata pinned to one adventure and one immutable content revision. */
export interface SavedPlaythrough {
  readonly campaignId: string;
  readonly adventureId: string;
  readonly contentRevisionId: string;
  readonly title: string;
  readonly mode: 'EXPLORATION' | 'ENCOUNTER';
  readonly stateRevision: number;
  readonly gameTurn: number;
  readonly updatedAt: string;
  readonly pendingDecisionAvailable: boolean;
}

/**
 * One sealed content revision of an owned adventure (`GET /api/v1/packs`, P14.1-C): the identity a new
 * playthrough pins plus the pack's public author metadata in its source language.
 */
export interface InstalledPack {
  readonly contentRevisionId: string;
  readonly adventureId: string;
  readonly packId: string;
  readonly packVersion: string;
  readonly sourceLocale: 'en' | 'it';
  readonly admittedAt: string;
  readonly title: string;
  readonly summary: string;
  readonly authors: readonly string[];
  readonly license: string;
}

/** A pack name with the language it is really in; it differs from the page's when the pack has no translation. */
export interface PackName {
  readonly text: string;
  readonly locale: 'en' | 'it';
}

/** One attribute or skill of a ready-made character with its starting value. */
export interface StartingValue {
  readonly id: string;
  readonly name: PackName;
  readonly value: number;
}

/** One ready-made character of a revision (`GET /api/v1/packs/{id}/characters`, P22.1-B, ADR 0072). */
export interface ReadyCharacter {
  /** The value creation accepts as `choices.archetypeId`. */
  readonly archetypeId: string;
  readonly name: PackName;
  readonly attributes: readonly StartingValue[];
  readonly skills: readonly StartingValue[];
}

/**
 * Failure categories a screen can explain without exposing server detail.
 * `aborted` means the caller cancelled the request (for example after switching adventure).
 */
export type SavedLibraryFailure = 'aborted' | 'denied' | 'invalid' | 'missing' | 'unavailable' | 'unconfigured';

/** Typed library failure; `kind` drives the localized message and never carries payload content. */
export class SavedLibraryError extends Error {
  /** Create a failure of one category; the message is diagnostic only and is not rendered. */
  constructor(readonly kind: SavedLibraryFailure, message: string) {
    super(message);
  }
}

// Lowercase canonical UUIDs only: the server emits this form, so anything else is foreign data.
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
// ISO-8601 instants as serialized by the backend; the exact precision may vary.
const INSTANT = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/;
// Page size requested from the server; the documented maximum keeps one page bounded.
const PAGE_LIMIT = 50;

/** Return true for a lowercase canonical UUID; any other value fails closed. */
export function isUuid(value: unknown): value is string {
  return typeof value === 'string' && UUID.test(value);
}

/** Throw an `invalid` failure; used by the validators so callers never see partial objects. */
function invalid(field: string): never {
  throw new SavedLibraryError('invalid', `Invalid library field: ${field}`);
}

/** Read a plain JSON object; arrays, null and primitives are rejected as invalid payloads. */
function record(value: unknown, field: string): Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) invalid(field);
  return value as Record<string, unknown>;
}

/** Read a UUID field; malformed identities would let one adventure's view address another. */
function uuid(source: Record<string, unknown>, field: string): string {
  const value = source[field];
  return isUuid(value) ? value : invalid(field);
}

/** Read a trimmed, non-blank string whose length matches the database constraint. */
function text(source: Record<string, unknown>, field: string, max: number): string {
  const value = source[field];
  if (typeof value !== 'string' || value.trim().length === 0 || value.length > max) invalid(field);
  return value as string;
}

/** Read a non-negative safe integer; larger values could not round-trip through JSON exactly. */
function count(source: Record<string, unknown>, field: string): number {
  const value = source[field];
  if (typeof value !== 'number' || !Number.isSafeInteger(value) || value < 0) invalid(field);
  return value as number;
}

/** Read a server instant; display code relies on it parsing as a real date. */
function instant(source: Record<string, unknown>, field: string): string {
  const value = source[field];
  if (typeof value !== 'string' || !INSTANT.test(value) || Number.isNaN(Date.parse(value))) invalid(field);
  return value as string;
}

/** Validate one adventure summary; throws `invalid` for any missing, malformed or unbounded field. */
export function parseAdventure(value: unknown): SavedAdventure {
  const source = record(value, 'adventure');
  const sourceLocale = source['sourceLocale'];
  if (sourceLocale !== 'en' && sourceLocale !== 'it') invalid('sourceLocale');
  return {
    adventureId: uuid(source, 'adventureId'),
    title: text(source, 'title', 200),
    genre: text(source, 'genre', 80),
    sourceLocale,
    metadataRevision: count(source, 'metadataRevision'),
    createdAt: instant(source, 'createdAt'),
    updatedAt: instant(source, 'updatedAt'),
  };
}

/** Validate an adventure page; duplicate identities are rejected because cards are keyed by ID. */
export function parseAdventurePage(value: unknown): SavedAdventurePage {
  const source = record(value, 'listing');
  const list = source['adventures'];
  if (!Array.isArray(list) || list.length > 100) invalid('adventures');
  const adventures = (list as unknown[]).map(parseAdventure);
  if (new Set(adventures.map(/** Identity, never title, distinguishes adventures. */ (item) => item.adventureId)).size !== adventures.length) invalid('adventures');
  const nextAfter = source['nextAfter'];
  if (nextAfter !== null && !isUuid(nextAfter)) invalid('nextAfter');
  return { adventures, nextAfter };
}

/**
 * Validate a playthrough listing for one requested adventure.
 *
 * @param value decoded JSON body
 * @param adventureId the adventure the caller asked about; a row for any other adventure is foreign
 * @returns validated playthroughs in server order
 * @throws SavedLibraryError `invalid` for malformed, duplicate or foreign rows
 */
export function parsePlaythroughs(value: unknown, adventureId: string): SavedPlaythrough[] {
  const source = record(value, 'listing');
  const list = source['campaigns'];
  if (!Array.isArray(list) || list.length > 100) invalid('campaigns');
  const playthroughs = (list as unknown[]).map(/** Validate each row independently. */ (item) => {
    const row = record(item, 'campaign');
    const mode = row['mode'];
    if (mode !== 'EXPLORATION' && mode !== 'ENCOUNTER') invalid('mode');
    if (typeof row['pendingDecisionAvailable'] !== 'boolean') invalid('pendingDecisionAvailable');
    const playthrough: SavedPlaythrough = {
      campaignId: uuid(row, 'campaignId'),
      adventureId: uuid(row, 'adventureId'),
      contentRevisionId: uuid(row, 'contentRevisionId'),
      title: text(row, 'title', 200),
      mode,
      stateRevision: count(row, 'stateRevision'),
      gameTurn: count(row, 'gameTurn'),
      updatedAt: instant(row, 'updatedAt'),
      pendingDecisionAvailable: row['pendingDecisionAvailable'] as boolean,
    };
    // A row from another adventure must never appear inside this adventure's header or list.
    if (playthrough.adventureId !== adventureId) invalid('adventureId');
    return playthrough;
  });
  if (new Set(playthroughs.map(/** Identity, never title, distinguishes playthroughs. */ (item) => item.campaignId)).size !== playthroughs.length) invalid('campaigns');
  if (source['nextAfter'] !== null && !isUuid(source['nextAfter'])) invalid('nextAfter');
  return playthroughs;
}

// The only fields a pack row may carry; anything else would be more than public author metadata.
const PACK_FIELDS = ['contentRevisionId', 'adventureId', 'packId', 'packVersion', 'sourceLocale', 'admittedAt',
  'title', 'summary', 'authors', 'license'];
// Manifest text limit of pack contract 1 (docs/09); identifiers follow the database checks.
const MANIFEST_TEXT = 4096;

/**
 * Validate an installed-pack listing for one requested adventure.
 *
 * Unlike the older listings, a row with any field outside the public allowlist is rejected, so an
 * interface built against this contract never renders more than author metadata.
 *
 * @param value decoded JSON body
 * @param adventureId the adventure the caller asked about; a row for any other adventure is foreign
 * @returns validated revisions in server order
 * @throws SavedLibraryError `invalid` for malformed, unknown-field, duplicate or foreign rows
 */
export function parsePacks(value: unknown, adventureId: string): InstalledPack[] {
  const source = record(value, 'listing');
  if (Object.keys(source).some(/** Only the page fields are known. */ (key) => key !== 'packs' && key !== 'nextAfter')) invalid('listing');
  const list = source['packs'];
  if (!Array.isArray(list) || list.length > 100) invalid('packs');
  const packs = (list as unknown[]).map(/** Validate each row independently. */ (item) => {
    const row = record(item, 'pack');
    if (Object.keys(row).some(/** Reject anything beyond public metadata. */ (key) => !PACK_FIELDS.includes(key))) invalid('pack');
    const sourceLocale = row['sourceLocale'];
    if (sourceLocale !== 'en' && sourceLocale !== 'it') invalid('sourceLocale');
    const authors = row['authors'];
    if (!Array.isArray(authors) || authors.length === 0 || authors.length > 100) invalid('authors');
    const pack: InstalledPack = {
      contentRevisionId: uuid(row, 'contentRevisionId'),
      adventureId: uuid(row, 'adventureId'),
      packId: text(row, 'packId', 128),
      packVersion: text(row, 'packVersion', 64),
      sourceLocale,
      admittedAt: instant(row, 'admittedAt'),
      title: text(row, 'title', MANIFEST_TEXT),
      summary: text(row, 'summary', MANIFEST_TEXT),
      authors: (authors as unknown[]).map(/** Each author is bounded manifest text. */ (author) => text({ author }, 'author', MANIFEST_TEXT)),
      license: text(row, 'license', MANIFEST_TEXT),
    };
    // A revision of another adventure must never be offered for this adventure's playthrough.
    if (pack.adventureId !== adventureId) invalid('adventureId');
    return pack;
  });
  if (new Set(packs.map(/** Identity distinguishes revisions. */ (item) => item.contentRevisionId)).size !== packs.length) invalid('packs');
  if (source['nextAfter'] !== null && !isUuid(source['nextAfter'])) invalid('nextAfter');
  return packs;
}

// Bounds of a creation profile (docs/09, `PackCompiler.creation`); local identifiers have at most 128 characters.
const MAX_CHARACTERS = 32;
const MAX_VALUES = 256;
const LOCAL_ID = /^[a-z][a-z0-9._:-]{0,127}$/;

/** Read an object that has exactly the named fields; a missing or additional one is outside the contract. */
function exact(value: unknown, field: string, keys: readonly string[]): Record<string, unknown> {
  const source = record(value, field);
  if (Object.keys(source).length !== keys.length || keys.some(/** Every field is required. */ (key) => !(key in source))) invalid(field);
  return source;
}

/** Read a pack name; the fallback flag must agree with the language that was asked for. */
function packName(value: unknown, locale: 'en' | 'it'): PackName {
  const source = exact(value, 'name', ['text', 'locale', 'fallback']);
  const actual = source['locale'];
  if (actual !== 'en' && actual !== 'it') invalid('name');
  if (source['fallback'] !== (actual !== locale)) invalid('name');
  return { text: text(source, 'text', MANIFEST_TEXT), locale: actual };
}

/** Read the attributes or skills of one ready-made character; identities are unique in one list. */
function startingValues(value: unknown, field: string, locale: 'en' | 'it'): StartingValue[] {
  if (!Array.isArray(value) || value.length > MAX_VALUES) invalid(field);
  const values = (value as unknown[]).map(/** Validate each value independently. */ (item) => {
    const source = exact(item, field, ['id', 'name', 'value']);
    return { id: text(source, 'id', 300), name: packName(source['name'], locale), value: count(source, 'value') };
  });
  if (new Set(values.map(/** Identity, never a name, distinguishes values. */ (item) => item.id)).size !== values.length) invalid(field);
  return values;
}

/**
 * Validate the ready-made characters of one revision.
 *
 * @param value decoded JSON body
 * @param contentRevisionId the revision the caller asked about; a reply for any other revision is foreign
 * @param locale the language the caller asked for
 * @returns validated characters in the pack's order, possibly none
 * @throws SavedLibraryError `invalid` for malformed, unknown-field, duplicate or foreign data
 */
export function parseReadyCharacters(value: unknown, contentRevisionId: string, locale: 'en' | 'it'): ReadyCharacter[] {
  const source = exact(value, 'characters', ['contentRevisionId', 'locale', 'characters']);
  if (source['contentRevisionId'] !== contentRevisionId) invalid('contentRevisionId');
  if (source['locale'] !== locale) invalid('locale');
  const list = source['characters'];
  if (!Array.isArray(list) || list.length > MAX_CHARACTERS) invalid('characters');
  const characters = (list as unknown[]).map(/** Validate each character independently. */ (item) => {
    const row = exact(item, 'character', ['archetypeId', 'name', 'attributes', 'skills']);
    const archetypeId = row['archetypeId'];
    if (typeof archetypeId !== 'string' || !LOCAL_ID.test(archetypeId)) invalid('archetypeId');
    return { archetypeId: archetypeId as string, name: packName(row['name'], locale),
      attributes: startingValues(row['attributes'], 'attributes', locale), skills: startingValues(row['skills'], 'skills', locale) };
  });
  if (new Set(characters.map(/** The identity is what creation receives. */ (item) => item.archetypeId)).size !== characters.length) invalid('characters');
  return characters;
}

/** Read-only persisted library access shared by the library and saved-adventure screens. */
@Injectable({ providedIn: 'root' })
export class SavedLibraryClient {
  private readonly fetcher = inject(LIBRARY_FETCH);
  // One in-flight bootstrap is shared so concurrent screens do not race to replace the cookie.
  private session: Promise<void> | undefined;

  /** List one page of saved adventures; `after` continues from a previous page's cursor. */
  async adventures(after: string | null, signal: AbortSignal): Promise<SavedAdventurePage> {
    if (after !== null && !isUuid(after)) throw new SavedLibraryError('invalid', 'Invalid cursor');
    const query = new URLSearchParams({ limit: String(PAGE_LIMIT) });
    if (after) query.set('after', after);
    return parseAdventurePage(await this.read(`/api/v1/adventures?${query}`, signal));
  }

  /** Read one adventure by identity; the returned summary must carry exactly that identity. */
  async adventure(adventureId: string, signal: AbortSignal): Promise<SavedAdventure> {
    if (!isUuid(adventureId)) throw new SavedLibraryError('missing', 'Unknown adventure identity');
    const adventure = parseAdventure(await this.read(`/api/v1/adventures/${adventureId}`, signal));
    if (adventure.adventureId !== adventureId) throw new SavedLibraryError('invalid', 'Foreign adventure');
    return adventure;
  }

  /** List the first page of playthroughs for one adventure; foreign rows fail validation. */
  async playthroughs(adventureId: string, signal: AbortSignal): Promise<SavedPlaythrough[]> {
    if (!isUuid(adventureId)) throw new SavedLibraryError('missing', 'Unknown adventure identity');
    const query = new URLSearchParams({ adventureId, limit: String(PAGE_LIMIT) });
    return parsePlaythroughs(await this.read(`/api/v1/campaigns?${query}`, signal), adventureId);
  }

  /** List the first page of sealed revisions of one adventure; a missing or foreign adventure is `missing`. */
  async packs(adventureId: string, signal: AbortSignal): Promise<InstalledPack[]> {
    if (!isUuid(adventureId)) throw new SavedLibraryError('missing', 'Unknown adventure identity');
    const query = new URLSearchParams({ adventureId, limit: String(PAGE_LIMIT) });
    return parsePacks(await this.read(`/api/v1/packs?${query}`, signal), adventureId);
  }

  /** List the ready-made characters of one sealed revision, named in `locale` where the pack has that language. */
  async readyCharacters(adventureId: string, contentRevisionId: string, locale: 'en' | 'it', signal: AbortSignal): Promise<ReadyCharacter[]> {
    if (!isUuid(adventureId) || !isUuid(contentRevisionId)) throw new SavedLibraryError('missing', 'Unknown revision identity');
    const query = new URLSearchParams({ adventureId, locale });
    return parseReadyCharacters(await this.read(`/api/v1/packs/${contentRevisionId}/characters?${query}`, signal), contentRevisionId, locale);
  }

  /**
   * Perform one admitted GET and decode its JSON body.
   *
   * A 403 may mean the session cookie expired or the server restarted, so the session is
   * bootstrapped again exactly once; a second denial is reported instead of looping.
   */
  private async read(path: string, signal: AbortSignal): Promise<unknown> {
    await this.ensureSession(false);
    let response = await this.get(path, signal);
    if (response.status === 403) {
      await this.ensureSession(true);
      response = await this.get(path, signal);
    }
    return this.decode(response);
  }

  /**
   * Bootstrap the HttpOnly session cookie once, or again when `renew` follows a denial.
   * The shared bootstrap is not tied to any caller's abort signal: one screen switching away
   * must not cancel the session another screen is still waiting for.
   */
  ensureSession(renew: boolean): Promise<void> {
    if (renew || !this.session) {
      const attempt = this.get('/api/v1/session', new AbortController().signal).then(/** Only a 200 JSON reply proves the session. */ async (response) => {
        await this.decode(response);
      });
      // A failed bootstrap is forgotten so the next screen can retry instead of inheriting it.
      attempt.catch(/** Reset on failure; the rejection still reaches this caller. */ () => {
        if (this.session === attempt) this.session = undefined;
      });
      this.session = attempt;
    }
    return this.session;
  }

  /** Issue a same-origin GET; network failures and aborts become typed library failures. */
  private async get(path: string, signal: AbortSignal): Promise<Response> {
    try {
      return await this.fetcher(path, {
        method: 'GET', credentials: 'same-origin', cache: 'no-store', signal,
        headers: { Accept: 'application/json' },
      });
    } catch {
      throw new SavedLibraryError(signal.aborted ? 'aborted' : 'unavailable', 'Library request failed');
    }
  }

  /** Map status codes to failure kinds and parse JSON; non-JSON bodies are invalid. */
  private async decode(response: Response): Promise<unknown> {
    if (response.status === 404) throw new SavedLibraryError('missing', 'Adventure scope unavailable');
    if (response.status === 403) throw new SavedLibraryError('denied', 'Local admission denied');
    if (response.status === 503) {
      // The owner-unconfigured case has a distinct, actionable explanation.
      const body = await response.json().catch(/** Unreadable error bodies are generic outages. */ () => undefined) as { code?: unknown } | undefined;
      throw new SavedLibraryError(body?.code === 'LOCAL_OWNER_UNCONFIGURED' ? 'unconfigured' : 'unavailable', 'Library unavailable');
    }
    if (response.status !== 200) throw new SavedLibraryError('unavailable', `Library status ${response.status}`);
    if (!(response.headers.get('Content-Type') ?? '').toLowerCase().startsWith('application/json')) {
      throw new SavedLibraryError('invalid', 'Library reply is not JSON');
    }
    try {
      return await response.json();
    } catch {
      throw new SavedLibraryError('invalid', 'Library reply is not valid JSON');
    }
  }
}
