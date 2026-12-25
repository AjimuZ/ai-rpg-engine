/**
 * Adventure-file checks (P16.2-E): nothing is sent before the player acts, a report is validated before it is shown,
 * the confirmation names the digest that was read, and refusals, lost replies and reloads leave a usable page.
 * A simulated local server replaces `fetch`.
 */
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { beforeEach, describe, expect, it } from 'vitest';
import { routes } from '../app.routes';
import { PackFileError, PackImportClient, parseReport } from './pack-import-client';
import { languagesText, packFileMessage, sizeText } from './pack-import-messages';
import { LIBRARY_FETCH } from './saved-library-client';

const EXISTING = '00000000-0000-4000-8000-00000000000a';
const IMPORTED = '00000000-0000-4000-8000-00000000000c';
const REVISION = '00000000-0000-4000-8000-0000000000ff';
const IMPORT = '00000000-0000-4000-8000-0000000000e1';
const RUN = '00000000-0000-4000-8000-0000000000a1';
const DIGEST = 'ab'.repeat(32);
const AT = '2026-12-25T10:00:00Z';
const LIMIT = 1_048_576;

/** One pack of a report; single fields are replaced by a test. */
function pack(changes: Record<string, unknown> = {}) {
  return { id: 'demo.lantern', version: '1.2.0', title: 'The Lantern', summary: 'A light in the fog.', sourceLocale: 'en', overlays: ['it'],
    license: 'CC BY 4.0', authors: ['Ada Example', 'Bo Example'], provenance: { source: 'Written for this test.', notice: null },
    dependencies: [{ id: 'demo.base', version: '1.0.0' }], fileCount: 12, bytes: 2_621_440, rulesetMatches: true, standing: 'NEW', ...changes };
}

/** A report without problems; single fields are replaced by a test. */
function report(changes: Record<string, unknown> = {}) {
  return { importId: IMPORT, sha256: DIGEST, expiresAt: AT, kind: 'BUNDLE', destination: null, packs: [pack()], warnings: [], warningsTotal: 0,
    blocking: null, ...changes };
}

const BLOCKING = { code: 'REFERENCE_UNKNOWN', file: 'content/actors.yaml', line: 7, column: 3, message: 'Unknown actor <b>keeper</b>.' };

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

/** One recorded request. */
interface Call { readonly method: string; readonly url: string; readonly body: unknown; readonly headers: Record<string, string> }

/** Simulated engine; `replies` answers the next write whose path ends with the key, once per entry. */
class FakeEngine {
  readonly calls: Call[] = [];
  adventures: unknown[] = [{ adventureId: EXISTING, title: 'Old Harbour', genre: 'Mystery', sourceLocale: 'en', metadataRevision: 0, createdAt: AT, updatedAt: AT }];
  pending: unknown = null;
  readonly replies = new Map<string, (() => Response | Promise<Response>)[]>();

  /** Queue one reply for a path ending. */
  next(ending: string, reply: () => Response | Promise<Response>): void {
    this.replies.set(ending, [...this.replies.get(ending) ?? [], reply]);
  }

  /** Requests other than the session, the adventure list and the capability. */
  writes(): Call[] {
    return this.calls.filter((call) => call.method === 'POST');
  }

  readonly fetch = (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
    const url = String(input);
    const method = init?.method ?? 'GET';
    this.calls.push({ method, url, body: init?.body, headers: { ...init?.headers as Record<string, string> } });
    if (method === 'POST') {
      for (const [ending, queue] of this.replies) {
        if (url.endsWith(ending) && queue.length > 0) return Promise.resolve(queue.shift()!());
      }
    }
    if (url === '/api/v1/session') return Promise.resolve(json({ csrfToken: 'token' }));
    if (url.startsWith('/api/v1/adventures?')) return Promise.resolve(json({ adventures: this.adventures, nextAfter: null }));
    if (method === 'GET' && url === '/api/v1/packs/imports') return Promise.resolve(json({ maximumBytes: LIMIT, pending: this.pending }));
    if (url.endsWith('/confirm')) return Promise.resolve(json({ adventureId: IMPORTED, adventureCreated: true, packs: [{ id: 'demo.lantern', version: '1.2.0', revisionId: REVISION, created: true }] }, 201));
    if (url.endsWith('/discard')) return Promise.resolve(new Response(null, { status: 204 }));
    if (method === 'POST') return Promise.resolve(json(report()));
    return Promise.resolve(json({ code: 'ADVENTURE_SCOPE_UNAVAILABLE' }, 404));
  };
}

/** Let pending promises and rendering run until the page satisfies a predicate; the bounded loop fails a stuck page. */
async function settle(harness: RouterTestingHarness, ready: () => boolean): Promise<void> {
  for (let attempt = 0; attempt < 50 && !ready(); attempt++) {
    await new Promise((accept) => setTimeout(accept, 0));
    await harness.fixture.whenStable();
  }
  expect(ready()).toBe(true);
}

describe('Adventure files', () => {
  let engine: FakeEngine;

  beforeEach(() => {
    engine = new FakeEngine();
    TestBed.configureTestingModule({ providers: [provideRouter(routes), { provide: LIBRARY_FETCH, useValue: engine.fetch }] });
  });

  /** Open the library and wait for one step of the import section. */
  async function library(step = 'choose') {
    const harness = await RouterTestingHarness.create('/library');
    const root = harness.routeNativeElement!;
    const section = () => root.querySelector<HTMLElement>('[data-pack-import]')!;
    const at = (name: string) => settle(harness, () => section().dataset['step'] === name);
    const press = (selector: string) => section().querySelector<HTMLButtonElement>(selector)!.click();
    /** Put a file into the picker as a person would, then wait for the rendering. */
    const choose = async (file: File) => {
      const picker = section().querySelector<HTMLInputElement>('input[type=file]')!;
      Object.defineProperty(picker, 'files', { configurable: true, value: [file] });
      picker.dispatchEvent(new Event('change', { bubbles: true }));
      await harness.fixture.whenStable();
    };
    await at(step);
    return { harness, root, section, at, press, choose };
  }
  const archive = (bytes = 4) => new File([new Uint8Array(bytes)], 'lantern.zip', { type: 'application/zip' });

  it('sends nothing before a file is chosen and refuses an oversized one on this side', async () => {
    const page = await library();
    expect(engine.writes()).toEqual([]);
    expect(page.section().querySelector<HTMLButtonElement>('[data-import-check]')!.disabled).toBe(true);
    await page.choose(archive(LIMIT + 1));
    expect(page.section().querySelector('[data-import-problem]')!.textContent).toContain('larger than 1 MB');
    expect(page.section().querySelector<HTMLButtonElement>('[data-import-check]')!.disabled).toBe(true);
    await page.choose(archive());
    expect(page.section().querySelector('[data-import-problem]')).toBeNull();
    expect(page.section().querySelector<HTMLButtonElement>('[data-import-check]')!.disabled).toBe(false);
    expect(engine.writes()).toEqual([]);
  });

  it('shows the report, confirms exactly its digest and then reads the library again', async () => {
    const page = await library();
    const file = archive();
    await page.choose(file);
    page.press('[data-import-check]');
    await page.at('review');
    const upload = engine.writes()[0];
    expect(upload.url).toBe('/api/v1/packs/imports');
    expect(upload.body).toBe(file);
    expect(upload.headers).toMatchObject({ 'Content-Type': 'application/zip', 'X-CSRF-Token': 'token' });
    const text = page.section().textContent!;
    for (const shown of ['The Lantern', 'A light in the fog.', 'demo.lantern 1.2.0', 'English, Italian', 'CC BY 4.0', 'Ada Example, Bo Example',
      'Written for this test.', 'demo.base 1.0.0', '2.5', 'It will be added.', 'A new adventure', DIGEST]) expect(text, shown).toContain(shown);
    expect(page.section().querySelector('[data-import-license]')!.getAttribute('lang')).toBe('en');
    expect(engine.writes()).toHaveLength(1);
    const lists = () => engine.calls.filter((call) => call.url.startsWith('/api/v1/adventures?')).length;
    expect(lists()).toBe(1);
    engine.adventures = [...engine.adventures, { ...engine.adventures[0] as object, adventureId: IMPORTED, title: 'The Lantern' }];
    page.press('[data-import-confirm]');
    await page.at('done');
    const confirmation = engine.writes()[1];
    expect(confirmation.url).toBe(`/api/v1/packs/imports/${IMPORT}/confirm`);
    expect(JSON.parse(String(confirmation.body))).toEqual({ sha256: DIGEST });
    expect(page.section().querySelector('[data-import-open]')!.getAttribute('href')).toBe(`/saved/${IMPORTED}`);
    await settle(page.harness, () => page.root.querySelectorAll('.saved-library .saved-card').length === 2);
    expect(lists()).toBe(2);
  });

  it('offers no confirmation for a blocked file and shows author text as text', async () => {
    engine.next('/imports', () => json(report({ blocking: BLOCKING, packs: [pack({ title: '<img src=x>', standing: 'CONFLICT', rulesetMatches: false })],
      warnings: [{ code: 'UNUSED', file: 'pack.yaml', line: 2, message: 'Unused entry.' }], warningsTotal: 140 })));
    const page = await library();
    await page.choose(archive());
    page.press('[data-import-check]');
    await page.at('review');
    expect(page.section().querySelector('[data-import-confirm]')).toBeNull();
    const blocked = page.section().querySelector('[data-import-blocked]')!;
    expect(blocked.textContent).toContain('content/actors.yaml, line 7');
    expect(blocked.textContent).toContain('Unknown actor <b>keeper</b>.');
    expect(blocked.querySelector('b')).toBeNull();
    expect(page.section().querySelector('img')).toBeNull();
    expect(page.section().textContent).toContain('different files');
    expect(page.section().textContent).toContain('another version of the rules');
    expect(page.section().querySelector('[data-import-notes]')!.textContent).toContain('The first 1 of 140 notes');
    page.press('[data-import-discard]');
    await page.at('choose');
    await settle(page.harness, () => engine.writes().length === 2);
    expect(engine.writes()[1]).toMatchObject({ url: `/api/v1/packs/imports/${IMPORT}/discard`, body: '{}' });
  });

  it('adds a file to the chosen adventure and names it in the report', async () => {
    const page = await library();
    await settle(page.harness, () => page.section().querySelector('select') !== null);
    const list = page.section().querySelector('select')!;
    list.value = EXISTING;
    list.dispatchEvent(new Event('change', { bubbles: true }));
    engine.next(`destination=${EXISTING}`, () => json(report({ destination: EXISTING })));
    await page.choose(archive());
    page.press('[data-import-check]');
    await page.at('review');
    expect(engine.writes()[0].url).toBe(`/api/v1/packs/imports?destination=${EXISTING}`);
    expect(page.section().querySelector('[data-import-target]')!.textContent).toContain('Old Harbour');
    // The default confirmation of this engine names another adventure, which must not be opened as if it were the chosen one.
    page.press('[data-import-confirm]');
    await settle(page.harness, () => page.section().querySelector('[data-import-problem]') !== null);
    expect(page.section().querySelector('[data-import-problem]')!.textContent).toContain('cannot verify');
    expect(page.section().querySelector('[data-import-open]')).toBeNull();
  });

  it('keeps the report after a lost reply, so that the same import can be repeated', async () => {
    const page = await library();
    await page.choose(archive());
    page.press('[data-import-check]');
    await page.at('review');
    engine.next('/confirm', () => Promise.reject(new TypeError('connection lost')));
    engine.next('/confirm', () => json({ code: 'IMPORT_BUSY' }, 429));
    page.press('[data-import-confirm]');
    await settle(page.harness, () => page.section().querySelector('[data-import-problem]') !== null);
    expect(page.section().dataset['step']).toBe('review');
    expect(page.section().querySelector('[data-import-problem]')!.textContent).toContain('is not repeated');
    page.press('[data-import-confirm]');
    await settle(page.harness, () => page.section().textContent!.includes('Another import or download is running'));
    page.press('[data-import-confirm]');
    await page.at('done');
    expect(engine.writes().filter((call) => call.url.endsWith('/confirm')).map((call) => call.body)).toEqual(Array(3).fill(JSON.stringify({ sha256: DIGEST })));
  });

  it('returns to the choice when the check expired and shows the reason of an unreadable file', async () => {
    const page = await library();
    await page.choose(archive());
    page.press('[data-import-check]');
    await page.at('review');
    engine.next('/confirm', () => json({ code: 'IMPORT_EXPIRED' }, 404));
    page.press('[data-import-confirm]');
    await page.at('choose');
    expect(page.section().querySelector('[data-import-problem]')!.textContent).toContain('has expired');
    engine.next('/imports', () => json({ code: 'IMPORT_REFUSED', diagnostic: { ...BLOCKING, file: '', message: 'Not a ZIP archive.' } }, 422));
    await page.choose(archive());
    page.press('[data-import-check]');
    await settle(page.harness, () => page.section().querySelector('[data-import-problem]') !== null);
    const problem = page.section().querySelector('[data-import-problem]')!;
    expect(problem.textContent).toContain('This file cannot be imported.');
    expect(problem.querySelector('[lang=en]')!.textContent).toBe('Not a ZIP archive.');
    // The chosen file is still selected, so the same button works again.
    expect(page.section().querySelector<HTMLButtonElement>('[data-import-check]')!.disabled).toBe(false);
  });

  it('shows a checked file again after a reload', async () => {
    engine.pending = report();
    const page = await library('review');
    expect(engine.writes()).toEqual([]);
    expect(page.section().textContent).toContain('The Lantern');
    expect(page.section().querySelector('[data-import-confirm]')).not.toBeNull();
  });

  it('explains an engine that cannot import and asks again only on request', async () => {
    let refused = true;
    TestBed.overrideProvider(LIBRARY_FETCH, { useValue: (input: RequestInfo | URL, init?: RequestInit) =>
      refused && String(input) === '/api/v1/packs/imports' ? Promise.resolve(json({}, 500)) : engine.fetch(input, init) });
    const page = await library('closed');
    expect(page.section().querySelector('[data-import-problem]')!.textContent).toContain('unavailable');
    expect(page.section().querySelector('form')).toBeNull();
    refused = false;
    page.press('[data-import-retry]');
    await page.at('choose');
    expect(page.section().querySelector('[data-import-problem]')).toBeNull();
  });

  it('renews an old CSRF proof once and reports a second denial', async () => {
    const client = TestBed.inject(PackImportClient);
    const signal = new AbortController().signal;
    engine.next('/discard', () => json({ code: 'LOCAL_ADMISSION_DENIED' }, 403));
    await client.discard(IMPORT, signal);
    const sessions = () => engine.calls.filter((call) => call.url === '/api/v1/session').length;
    expect(sessions()).toBe(2);
    engine.next('/discard', () => json({ code: 'LOCAL_ADMISSION_DENIED' }, 403));
    engine.next('/discard', () => json({ code: 'LOCAL_ADMISSION_DENIED' }, 403));
    await expect(client.discard(IMPORT, signal)).rejects.toMatchObject({ kind: 'denied' });
    expect(sessions()).toBe(3);
  });

  it('rejects malformed reports instead of showing a part of them', () => {
    expect(parseReport(report()).packs).toHaveLength(1);
    for (const changes of [{ importId: 'x' }, { sha256: DIGEST.toUpperCase() }, { expiresAt: 'soon' }, { kind: 'OTHER' }, { packs: [] },
      { packs: Array(33).fill(pack()) }, { packs: [pack({ standing: 'MAYBE' })] }, { packs: [pack({ rulesetMatches: 'yes' })] }, { packs: [pack({ sourceLocale: 'fr' })] },
      { warningsTotal: -1 }, { warnings: [{ code: 'A', file: 'a', line: 0, message: 'x' }], warningsTotal: 1 }, { blocking: undefined }, { destination: undefined }]) {
      expect(() => parseReport(report(changes)), JSON.stringify(changes)).toThrow(PackFileError);
    }
    // A long text of an author is cut rather than hiding the whole report.
    const long = parseReport(report({ blocking: { ...BLOCKING, message: 'x'.repeat(5000) } }));
    expect(long.blocking!.message).toHaveLength(4096);
  });

  it('accepts a download only with its declared name, type and digest', async () => {
    const headers = { 'Content-Type': 'application/zip', 'Content-Disposition': 'attachment; filename="demo.lantern-1.2.0.zip"', 'X-Content-SHA256': DIGEST };
    const replies: Response[] = [];
    TestBed.overrideProvider(LIBRARY_FETCH, { useValue: (input: RequestInfo | URL, init?: RequestInit) =>
      String(input).includes('/bundle?') ? Promise.resolve(replies.shift()!) : engine.fetch(input, init) });
    const client = TestBed.inject(PackImportClient);
    const signal = new AbortController().signal;
    replies.push(new Response('zip', { headers }));
    expect(await client.bundle(EXISTING, REVISION, signal)).toMatchObject({ name: 'demo.lantern-1.2.0.zip', sha256: DIGEST });
    for (const wrong of [{ 'Content-Disposition': 'attachment; filename="../x.zip"' }, { 'X-Content-SHA256': 'none' }, { 'Content-Type': 'text/html' }]) {
      replies.push(new Response('zip', { headers: { ...headers, ...wrong } }));
      await expect(client.bundle(EXISTING, REVISION, signal), JSON.stringify(wrong)).rejects.toMatchObject({ kind: 'invalid' });
    }
    replies.push(json({ code: 'EXPORT_BUSY' }, 429));
    await expect(client.bundle(EXISTING, REVISION, signal)).rejects.toMatchObject({ kind: 'refused', code: 'EXPORT_BUSY' });
  });

  it('downloads the player copy and the full copy of a playthrough from different addresses', async () => {
    const client = TestBed.inject(PackImportClient);
    const signal = new AbortController().signal;
    await expect(client.playthrough(EXISTING, RUN, 'player', signal)).rejects.toMatchObject({ code: 'ADVENTURE_SCOPE_UNAVAILABLE' });
    await expect(client.playthrough(EXISTING, RUN, 'full-owner', signal)).rejects.toBeInstanceOf(PackFileError);
    expect(engine.calls.map((call) => call.url).filter((url) => url.includes('/export?'))).toEqual([
      `/api/v1/campaigns/${RUN}/export?adventureId=${EXISTING}&audience=player`, `/api/v1/campaigns/${RUN}/export?adventureId=${EXISTING}&audience=full-owner`]);
  });

  it('explains every way a request can fail without showing a code', () => {
    const texts = [new PackFileError('refused', 'x', 'IMPORT_NEW_CODE'), new PackFileError('unavailable', 'x'), new Error('x')].map((error) => packFileMessage(error, 'check'));
    expect(new Set(texts).size).toBe(1);
    expect(texts[0]).not.toContain('IMPORT_NEW_CODE');
    expect(packFileMessage(new PackFileError('refused', 'x', 'constructor'), 'download')).toContain('could not be completed');
    expect(packFileMessage(new PackFileError('unconfigured', 'x'), 'open')).toContain('not configured');
    expect(languagesText('it', ['en', 'it', 'pt-BR'])).toBe('Italian, English, pt-BR');
    expect(sizeText(10, 'en')).toContain('1');
    expect(sizeText(2_621_440, 'en')).toContain('2.5');
  });
});
