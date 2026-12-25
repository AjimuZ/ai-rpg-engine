/**
 * Browser client for adventure files (P16.2-E, docs/13 "Import and export routes"): it uploads one ZIP for checking,
 * confirms or discards the checked preview, and downloads an installed adventure or a playthrough.
 *
 * Nothing is sent before the player chooses a file, and nothing is added before the player confirms the report of the
 * check. Every reply is validated field by field before it reaches a screen: a malformed one becomes a typed
 * {@link PackFileError}, never a half-filled report. Texts inside a report were written by the author of the file, so
 * screens show them as plain text only.
 */
import { inject, Injectable } from '@angular/core';
import { isUuid, LIBRARY_FETCH, SavedLibraryClient, SavedLibraryError } from './saved-library-client';

/** One problem or note of the content check: a stable code, the place inside the archive and an English sentence. */
export interface PackDiagnostic {
  readonly code: string;
  /** Name inside the uploaded archive, never a path of this computer. */
  readonly file: string;
  readonly line: number;
  readonly message: string;
}

/** One content pack of a checked file. */
export interface PackPreview {
  readonly id: string;
  readonly version: string;
  readonly title: string;
  readonly summary: string;
  readonly sourceLocale: 'en' | 'it';
  /** Locales the author also wrote, beyond the source language. */
  readonly overlays: readonly string[];
  readonly license: string;
  readonly authors: readonly string[];
  readonly source: string | null;
  readonly notice: string | null;
  readonly dependencies: readonly { readonly id: string; readonly version: string }[];
  readonly fileCount: number;
  readonly bytes: number;
  /** False when the sender sealed the pack with another version of the rules. */
  readonly rulesetMatches: boolean;
  /** What an import into the chosen adventure does with the pack. */
  readonly standing: 'NEW' | 'INSTALLED' | 'CONFLICT';
}

/** What the engine found in one uploaded file; the file is held for a few minutes and nothing is written yet. */
export interface ImportReport {
  readonly importId: string;
  /** SHA-256 of the uploaded bytes; confirming names it, so what is imported is what was read here. */
  readonly sha256: string;
  readonly expiresAt: string;
  readonly kind: 'BUNDLE' | 'PACK';
  /** The adventure that receives the packs, or null for a new one. */
  readonly destination: string | null;
  /** Every pack in dependency order; the last one is the adventure itself. */
  readonly packs: readonly PackPreview[];
  readonly warnings: readonly PackDiagnostic[];
  /** Number of notes found, which may exceed the number listed. */
  readonly warningsTotal: number;
  /** The problem that prevents the import, or null when it can be confirmed. */
  readonly blocking: PackDiagnostic | null;
}

/** Upload limit and the checked file still waiting for a decision, if any. */
export interface ImportCapability {
  readonly maximumBytes: number;
  readonly pending: ImportReport | null;
}

/** Identity of the adventure that holds the imported packs. */
export interface ImportedAdventure {
  readonly adventureId: string;
  readonly adventureCreated: boolean;
}

/** One downloaded file with the name and the SHA-256 the engine declared for it. */
export interface PackFile {
  readonly blob: Blob;
  readonly name: string;
  readonly sha256: string;
}

/**
 * Failure categories: `refused` carries a stable `code` of the engine, `unavailable` means that no usable reply arrived
 * (so a write may still have happened), and `aborted` that the screen cancelled the request.
 */
export type PackFileFailure = 'aborted' | 'denied' | 'invalid' | 'refused' | 'unavailable' | 'unconfigured';

/** Typed failure of an adventure-file request; the message is diagnostic only and is not rendered. */
export class PackFileError extends Error {
  /** @param diagnostic the place and English explanation of a refused file, when the engine gave one */
  constructor(readonly kind: PackFileFailure, message: string, readonly code: string | null = null,
    readonly diagnostic: PackDiagnostic | null = null) {
    super(message);
  }
}

const IMPORTS = '/api/v1/packs/imports';
const SHA256 = /^[0-9a-f]{64}$/;
const INSTANT = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/;
// The engine keeps only these characters in a download name (docs/13), so the browser never saves another one.
const DISPOSITION = /^attachment; filename="([A-Za-z0-9._-]{1,200})"$/;
// Manifest text limit of pack contract 1 (docs/09); diagnostics get the same bound.
const MANIFEST_TEXT = 4096;
// Limits of docs/13: at most 32 packs in one file and 100 listed notes.
const MAX_PACKS = 32;
const MAX_WARNINGS = 100;

type Fields = Record<string, unknown>;

/** Throw an `invalid` failure; callers therefore never see a partial object. */
function invalid(field: string): never {
  throw new PackFileError('invalid', `Invalid adventure file field: ${field}`);
}

/** Read a plain JSON object; arrays, null and primitives are invalid. */
function record(value: unknown, field: string): Fields {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) invalid(field);
  return value as Fields;
}

/** Read an array of at most `max` elements. */
function list(source: Fields, field: string, max: number): readonly unknown[] {
  const value = source[field];
  if (!Array.isArray(value) || value.length > max) invalid(field);
  return value as unknown[];
}

/** Read a non-blank string of at most `max` characters. */
function text(source: Fields, field: string, max = MANIFEST_TEXT): string {
  const value = source[field];
  if (typeof value !== 'string' || value.trim().length === 0 || value.length > max) invalid(field);
  return value as string;
}

/** Read an optional manifest text; null and a missing field are both "not declared". */
function optional(source: Fields, field: string): string | null {
  return source[field] === null || source[field] === undefined ? null : text(source, field);
}

/** Read a safe integer of at least `min`. */
function count(source: Fields, field: string, min = 0): number {
  const value = source[field];
  if (typeof value !== 'number' || !Number.isSafeInteger(value) || value < min) invalid(field);
  return value as number;
}

/** Read a string that matches a fixed shape. */
function shaped(source: Fields, field: string, shape: RegExp): string {
  const value = source[field];
  if (typeof value !== 'string' || !shape.test(value)) invalid(field);
  return value as string;
}

/** Read a boolean; anything else is invalid. */
function flag(source: Fields, field: string): boolean {
  const value = source[field];
  if (typeof value !== 'boolean') invalid(field);
  return value as boolean;
}

/** Read one of a closed set of words. */
function word<T extends string>(source: Fields, field: string, words: readonly T[]): T {
  const value = words.find((candidate) => candidate === source[field]);
  return value ?? invalid(field);
}

/** Read an identity; a malformed one could address another adventure. */
function uuid(source: Fields, field: string): string {
  const value = source[field];
  return isUuid(value) ? value : invalid(field);
}

/**
 * Validate one diagnostic or note. The file name may be empty when the problem concerns the whole archive. Both texts can
 * quote the author's content, so a very long one is cut instead of making the whole report unreadable.
 */
function parseDiagnostic(value: unknown): PackDiagnostic {
  const source = record(value, 'diagnostic');
  const file = source['file'];
  const message = source['message'];
  if (typeof file !== 'string') invalid('file');
  if (typeof message !== 'string') invalid('message');
  return { code: text(source, 'code', 128), file: (file as string).slice(0, MANIFEST_TEXT), line: count(source, 'line', 1),
    message: (message as string).slice(0, MANIFEST_TEXT) };
}

/** Validate one pack of a report. */
function parsePack(value: unknown): PackPreview {
  const source = record(value, 'pack');
  const provenance = source['provenance'] === null || source['provenance'] === undefined ? {} : record(source['provenance'], 'provenance');
  return {
    id: text(source, 'id', 128),
    version: text(source, 'version', 64),
    title: text(source, 'title'),
    summary: text(source, 'summary'),
    sourceLocale: word(source, 'sourceLocale', ['en', 'it']),
    overlays: list(source, 'overlays', 100).map((locale) => text({ locale }, 'locale', 35)),
    license: text(source, 'license'),
    authors: list(source, 'authors', 100).map((author) => text({ author }, 'author')),
    source: optional(provenance, 'source'),
    notice: optional(provenance, 'notice'),
    dependencies: list(source, 'dependencies', 100).map((item) => {
      const pin = record(item, 'dependency');
      return { id: text(pin, 'id', 128), version: text(pin, 'version', 64) };
    }),
    fileCount: count(source, 'fileCount'),
    bytes: count(source, 'bytes'),
    rulesetMatches: flag(source, 'rulesetMatches'),
    standing: word(source, 'standing', ['NEW', 'INSTALLED', 'CONFLICT']),
  };
}

/** Validate a report; throws `invalid` for any missing, malformed or unbounded field. */
export function parseReport(value: unknown): ImportReport {
  const source = record(value, 'report');
  const packs = list(source, 'packs', MAX_PACKS).map(parsePack);
  if (packs.length === 0) invalid('packs');
  const warnings = list(source, 'warnings', MAX_WARNINGS).map(parseDiagnostic);
  const warningsTotal = count(source, 'warningsTotal');
  if (warningsTotal < warnings.length) invalid('warningsTotal');
  const blocking = source['blocking'];
  return {
    importId: uuid(source, 'importId'),
    sha256: shaped(source, 'sha256', SHA256),
    expiresAt: shaped(source, 'expiresAt', INSTANT),
    kind: word(source, 'kind', ['BUNDLE', 'PACK']),
    destination: source['destination'] === null ? null : uuid(source, 'destination'),
    packs, warnings, warningsTotal,
    // A missing field is not "nothing blocks": only an explicit null permits a confirmation.
    blocking: blocking === null ? null : parseDiagnostic(blocking),
  };
}

/** Validate the capability reply. */
export function parseCapability(value: unknown): ImportCapability {
  const source = record(value, 'capability');
  return { maximumBytes: count(source, 'maximumBytes', 1), pending: source['pending'] === null ? null : parseReport(source['pending']) };
}

/** Upload, confirm and download adventure files for the library screens. */
@Injectable({ providedIn: 'root' })
export class PackImportClient {
  private readonly fetcher = inject(LIBRARY_FETCH);
  private readonly library = inject(SavedLibraryClient);
  // CSRF proof of the current session, shared by the writes of this client.
  private proof: Promise<string> | undefined;

  /** Read the upload limit and the checked file that still waits for a decision. */
  async capability(signal: AbortSignal): Promise<ImportCapability> {
    return parseCapability(await this.body(await this.read(IMPORTS, 'application/json', signal), 200));
  }

  /**
   * Send one file for checking; the engine writes nothing. A new upload replaces the file held before.
   *
   * @param destination an existing adventure, or null for a new one
   * @returns the report, also when its `blocking` names a problem
   */
  async stage(file: Blob, destination: string | null, signal: AbortSignal): Promise<ImportReport> {
    // The proof is renewed first. An engine that refuses an old one answers before it has read the file, and the
    // browser then reports a lost connection instead of the refusal.
    this.proof = undefined;
    const path = destination === null ? IMPORTS : `${IMPORTS}?${new URLSearchParams({ destination })}`;
    return parseReport(await this.body(await this.send(path, file, 'application/zip', signal), 200));
  }

  /** Import exactly the checked file. Repeating a confirmation whose reply was lost returns the same adventure. */
  async confirm(report: ImportReport, signal: AbortSignal): Promise<ImportedAdventure> {
    const source = record(await this.body(await this.send(`${IMPORTS}/${report.importId}/confirm`,
      JSON.stringify({ sha256: report.sha256 }), 'application/json', signal), 201), 'import');
    const imported = { adventureId: uuid(source, 'adventureId'), adventureCreated: flag(source, 'adventureCreated') };
    // An import into a chosen adventure that answers with another one must not send the player there.
    if (report.destination !== null && imported.adventureId !== report.destination) invalid('adventureId');
    return imported;
  }

  /** Forget the checked file. */
  async discard(importId: string, signal: AbortSignal): Promise<void> {
    const response = await this.send(`${IMPORTS}/${importId}/discard`, '{}', 'application/json', signal);
    if (response.status !== 204) throw await this.failure(response);
  }

  /** Download one installed revision with everything it needs, as a file another person can import. */
  bundle(adventureId: string, contentRevisionId: string, signal: AbortSignal): Promise<PackFile> {
    return this.file(`/api/v1/packs/${contentRevisionId}/bundle?${new URLSearchParams({ adventureId })}`, 'application/zip', signal);
  }

  /** Download one playthrough: what the player may know, or the full copy with the hidden facts. */
  playthrough(adventureId: string, campaignId: string, audience: 'player' | 'full-owner', signal: AbortSignal): Promise<PackFile> {
    return this.file(`/api/v1/campaigns/${campaignId}/export?${new URLSearchParams({ adventureId, audience })}`, 'application/json', signal);
  }

  /** Read one download completely; a reply without its declared name and digest is invalid. */
  private async file(path: string, type: string, signal: AbortSignal): Promise<PackFile> {
    // Refusals are JSON, and an engine asked for the file type alone could not send them.
    const response = await this.read(path, type === 'application/json' ? type : `${type}, application/json`, signal);
    if (response.status !== 200) throw await this.failure(response);
    const name = DISPOSITION.exec(response.headers.get('Content-Disposition') ?? '')?.[1];
    const sha256 = response.headers.get('X-Content-SHA256') ?? '';
    if (!name || !SHA256.test(sha256) || !(response.headers.get('Content-Type') ?? '').toLowerCase().startsWith(type)) invalid('download');
    try {
      return { blob: await response.blob(), name, sha256 };
    } catch {
      throw new PackFileError(signal.aborted ? 'aborted' : 'unavailable', 'Download interrupted');
    }
  }

  /** Issue one admitted GET; a denial renews the session once through the bootstrap shared with the library. */
  private async read(path: string, accept: string, signal: AbortSignal): Promise<Response> {
    const request = { method: 'GET', signal, headers: { Accept: accept } };
    await this.admit(false);
    const response = await this.request(path, request);
    if (response.status !== 403) return response;
    await this.admit(true);
    return this.request(path, request);
  }

  /** Issue one POST with the CSRF proof; a denial renews the proof once, and repeating is safe for every route here. */
  private async send(path: string, body: Blob | string, type: string, signal: AbortSignal): Promise<Response> {
    const attempt = async (): Promise<Response> => this.request(path, {
      method: 'POST', signal, body, headers: { Accept: 'application/json', 'Content-Type': type, 'X-CSRF-Token': await this.csrf() },
    });
    const response = await attempt();
    if (response.status !== 403) return response;
    this.proof = undefined;
    return attempt();
  }

  /** Issue one same-origin request; a network failure is `unavailable`, never a refusal. */
  private async request(path: string, init: RequestInit): Promise<Response> {
    try {
      return await this.fetcher(path, { ...init, credentials: 'same-origin', cache: 'no-store' });
    } catch {
      throw new PackFileError(init.signal?.aborted ? 'aborted' : 'unavailable', 'Adventure file request failed');
    }
  }

  /** Bootstrap the shared session, translating its failures. */
  private async admit(renew: boolean): Promise<void> {
    try {
      await this.library.ensureSession(renew);
    } catch (error) {
      const kind = error instanceof SavedLibraryError && error.kind !== 'missing' ? error.kind : 'unavailable';
      throw new PackFileError(kind, 'Session bootstrap failed');
    }
  }

  /**
   * Return the CSRF proof of the session, reading it once. The request is not tied to one caller's signal, because
   * another write may be waiting for the same proof; a failed read is not inherited by the next write.
   */
  private csrf(): Promise<string> {
    if (!this.proof) {
      const attempt = this.request('/api/v1/session', { method: 'GET', headers: { Accept: 'application/json' } }).then(async (response) => {
        const token = record(await this.body(response, 200), 'session')['csrfToken'];
        if (typeof token !== 'string' || !/^[A-Za-z0-9_-]{1,128}$/.test(token)) invalid('csrfToken');
        return token as string;
      });
      attempt.catch(/** The rejection still reaches the caller. */ () => { if (this.proof === attempt) this.proof = undefined; });
      this.proof = attempt;
    }
    return this.proof;
  }

  /** Decode the JSON body of the expected status; every other status is a typed failure. */
  private async body(response: Response, expected: number): Promise<unknown> {
    if (response.status !== expected) throw await this.failure(response);
    if (!(response.headers.get('Content-Type') ?? '').toLowerCase().startsWith('application/json')) invalid('content type');
    try {
      return await response.json();
    } catch {
      throw new PackFileError('unavailable', 'Reply interrupted or not valid JSON');
    }
  }

  /** Build a typed failure with an allowlist-shaped code and, when it is well formed, the diagnostic. */
  private async failure(response: Response): Promise<PackFileError> {
    const body = await response.json().catch(/** Unreadable error bodies carry no code. */ () => null) as Fields | null;
    const code = typeof body?.['code'] === 'string' && /^[A-Z][A-Z_]{2,63}$/.test(body['code']) ? body['code'] : null;
    let diagnostic: PackDiagnostic | null = null;
    try {
      if (body?.['diagnostic'] !== undefined) diagnostic = parseDiagnostic(body['diagnostic']);
    } catch { /* The code alone still explains the refusal. */ }
    const kind: PackFileFailure = response.status === 403 ? 'denied' : code === 'LOCAL_OWNER_UNCONFIGURED' ? 'unconfigured'
      : code === null ? 'unavailable' : 'refused';
    return new PackFileError(kind, `Adventure file status ${response.status}`, code, diagnostic);
  }
}
