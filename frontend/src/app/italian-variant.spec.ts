/**
 * The Italian variant rendered with the reviewed catalog (P05.6, QA-35).
 *
 * Production builds inline `src/locale/messages.it.xlf` into the `it` bundle at compile time, and
 * jsdom cannot load that ES-module bundle. This suite therefore loads the same reviewed targets into
 * `$localize` at run time, before any application module is evaluated (all application code is
 * imported dynamically after `loadTranslations`), and renders the real routes with `LOCALE_ID` `it`:
 *
 * - every routed preview screen, the navigation shell and the saved playthrough show no English-only
 *   catalog text in visible text or accessible attributes, apart from content explicitly marked with
 *   another `lang`, and every control, link, image and landmark keeps a non-empty accessible name;
 * - the recorded real-server replies (`campaign/contract/campaign-reload-transcript.json`) render
 *   with the reviewed Italian statuses, receipts, narration and connection notices, receipt list
 *   label, composer label/placeholder/help and document title;
 * - a real `CAMPAIGN_SCOPE_UNAVAILABLE` reply and unknown codes produce the Italian sentences, never
 *   the raw code; Italian receipts carry exactly the committed numbers, with only digit grouping
 *   following the locale.
 *
 * What this does not establish: it is jsdom, not a browser, so layout, focus rings, contrast and
 * actual screen-reader output are not exercised, and it does not replace independent review of
 * the Italian wording. The serializer below mirrors Angular's `Xliff2TranslationParser` for the
 * inline elements the catalog uses (`ph`, `pc`, ICU text); a wrong placeholder name makes
 * `$localize` throw, so a serializer mismatch fails loudly instead of rendering English.
 */
import { formatDate, formatNumber, registerLocaleData } from '@angular/common';
import italianLocaleData from '@angular/common/locales/it';
import { LOCALE_ID } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { clearTranslations, loadTranslations } from '@angular/localize';
import { provideRouter, Router } from '@angular/router';
import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest';
import catalogXml from '../locale/messages.it.xlf' with { loader: 'text' };
import type { App } from './app';
import type { CampaignPlaythrough } from './campaign/campaign-view';
import type { PublicReceipt } from './campaign/campaign-protocol';
import {
  ADVENTURE, CAMPAIGN, EXCHANGES, FOREIGN_CAMPAIGN, MOVE, ROUTE, SYNC_KEY, TranscriptServer, WAIT,
} from './campaign/contract/transcript-server';

const XLIFF = 'urn:oasis:names:tc:xliff:document:2.0';

/** One reviewed catalog entry as `$localize` message strings (`{$NAME}` marks a placeholder). */
interface CatalogMessage {
  readonly source: string;
  readonly target: string;
}

/**
 * Serialize an XLIFF 2 `source`/`target` element as a `$localize` message string.
 *
 * `ph` becomes `{$equiv}`; `pc` becomes `{$equivStart}…{$equivEnd}` around its children; ICU text is
 * kept verbatim. Inside an ICU expression (brace depth above zero) placeholders are plain `{NAME}`
 * text instead, because Angular substitutes ICU interpolations itself rather than through
 * `$localize`; the parser used by the build renders them the same way. Any other inline element
 * and unbalanced ICU braces throw, so a catalog that starts using them cannot silently lose text.
 */
function serialize(element: Element): string {
  let text = '';
  let depth = 0;
  const placeholder = (name: string | null): string => depth > 0 ? `{${name}}` : `{$${name}}`;
  const visit = (parent: Element): void => {
    for (const node of Array.from(parent.childNodes)) {
      if (node.nodeType === node.TEXT_NODE) {
        const value = node.textContent ?? '';
        text += value;
        for (const character of value) depth += character === '{' ? 1 : character === '}' ? -1 : 0;
      } else if (node.nodeType === node.ELEMENT_NODE && (node as Element).localName === 'ph') {
        text += placeholder((node as Element).getAttribute('equiv'));
      } else if (node.nodeType === node.ELEMENT_NODE && (node as Element).localName === 'pc') {
        const container = node as Element;
        text += placeholder(container.getAttribute('equivStart'));
        visit(container);
        text += placeholder(container.getAttribute('equivEnd'));
      } else {
        throw new Error(`Unsupported XLIFF inline node ${node.nodeName}`);
      }
    }
  };
  visit(element);
  if (depth !== 0) throw new Error(`Unbalanced ICU braces in ${element.parentElement?.parentElement?.getAttribute('id')}`);
  return text;
}

/**
 * Parse the reviewed catalog into messages keyed by stable ID.
 *
 * @throws Error on malformed XML, a duplicate ID or a unit without exactly one source and target
 */
function readCatalog(xml: string): ReadonlyMap<string, CatalogMessage> {
  const document = new DOMParser().parseFromString(xml, 'application/xml');
  if (document.getElementsByTagName('parsererror').length > 0) throw new Error('Malformed Italian catalog');
  const messages = new Map<string, CatalogMessage>();
  for (const unit of Array.from(document.getElementsByTagNameNS(XLIFF, 'unit'))) {
    const id = unit.getAttribute('id') ?? '';
    const sources = unit.getElementsByTagNameNS(XLIFF, 'source');
    const targets = unit.getElementsByTagNameNS(XLIFF, 'target');
    if (!id || messages.has(id) || sources.length !== 1 || targets.length !== 1) throw new Error(`Invalid catalog unit ${id}`);
    messages.set(id, { source: serialize(sources[0]), target: serialize(targets[0]) });
  }
  return messages;
}

const CATALOG = readCatalog(catalogXml);
/** A `$localize` placeholder outside ICU expressions; only used with `replace`, which resets the global state. */
const PLACEHOLDER = /\{\$([^}]+)\}/g;
/** Splits a message string at placeholders and ICU braces, leaving only literal runs. */
const LITERAL_BOUNDARY = /\{\$[^}]+\}|[{}]/;

/** Collapse whitespace runs so template indentation does not affect comparisons. */
function normalize(value: string): string {
  return value.replace(/\s+/g, ' ').trim();
}

/** Normalized literal runs of a message string. */
function literals(value: string): string[] {
  return value.split(LITERAL_BOUNDARY).map(normalize).filter(Boolean);
}

/**
 * Return a catalog message with its placeholders substituted, as `$localize` renders it.
 *
 * @param id stable message ID
 * @param values substitution per placeholder name; a missing name throws
 * @param side `target` (Italian, default) or `source` (English)
 */
function message(id: string, values: Readonly<Record<string, string>> = {}, side: keyof CatalogMessage = 'target'): string {
  const entry = CATALOG.get(id);
  if (!entry) throw new Error(`Unknown message ${id}`);
  return normalize(entry[side].replace(PLACEHOLDER, (_, name: string) => {
    if (!Object.hasOwn(values, name)) throw new Error(`Missing placeholder ${name} for ${id}`);
    return values[name];
  }));
}

/** Literal runs of every Italian target; English text Italian shares (names, units, "px") is not a leftover. */
const ITALIAN_RUNS = new Set([...CATALOG.values()].flatMap((entry) => literals(entry.target)));
const ITALIAN_TEXT = [...ITALIAN_RUNS].join('\n');
/** English messages whose Italian target differs. */
const TRANSLATED = [...CATALOG.values()].filter((entry) => entry.source !== entry.target);

/** Whole English messages without placeholders whose Italian target differs; seeing one means an untranslated string. */
const ENGLISH_MESSAGES = new Set(TRANSLATED
  .filter((entry) => !entry.source.includes('{$'))
  .map((entry) => normalize(entry.source))
  .filter((value) => /\p{L}/u.test(value) && !ITALIAN_RUNS.has(value)));

/** English literal runs of two or more words that no Italian target contains. */
const ENGLISH_RUNS = [...new Set(TRANSLATED.flatMap((entry) => literals(entry.source))
  .filter((run) => run.split(' ').length >= 2 && /\p{L}{2}/u.test(run) && !ITALIAN_TEXT.includes(run)))];

/** Attributes whose values reach assistive technology or tooltips. */
const ACCESSIBLE_ATTRIBUTES = ['aria-label', 'aria-valuetext', 'aria-roledescription', 'aria-placeholder', 'title', 'placeholder', 'alt'];

/** A human-facing string found in the rendered DOM, with a short location for diagnostics. */
interface Found {
  readonly where: string;
  readonly value: string;
}

/** Language that applies to a node: its nearest explicit `lang`, or the variant language when none is set. */
function languageOf(node: Node): string {
  const element = node.nodeType === node.ELEMENT_NODE ? node as Element : node.parentElement;
  return element?.closest('[lang]')?.getAttribute('lang') ?? 'it';
}

/** Describe an element briefly (tag, id or first class) for failure messages. */
function where(element: Element | null): string {
  if (!element) return '?';
  return element.localName + (element.id ? `#${element.id}` : element.classList.length ? `.${element.classList[0]}` : '');
}

/**
 * Collect visible text nodes and accessible attribute values under a root that are declared to be in
 * the Italian variant's language. Text inside `style`/`script` and form-control values (user drafts)
 * are not interface strings.
 */
function interfaceStrings(root: Element): Found[] {
  const found: Found[] = [];
  const walker = root.ownerDocument.createTreeWalker(root, NodeFilter.SHOW_ELEMENT | NodeFilter.SHOW_TEXT);
  for (let node: Node | null = walker.currentNode; node; node = walker.nextNode()) {
    if (node.nodeType === node.TEXT_NODE) {
      const value = normalize(node.textContent ?? '');
      const parent = node.parentElement;
      if (value && parent && !['style', 'script', 'textarea'].includes(parent.localName) && languageOf(node) === 'it') found.push({ where: where(parent), value });
    } else {
      const element = node as Element;
      for (const name of ACCESSIBLE_ATTRIBUTES) {
        const value = normalize(element.getAttribute(name) ?? '');
        if (value && languageOf(element) === 'it') found.push({ where: `${where(element)}[${name}]`, value });
      }
    }
  }
  return found;
}

/** Strings that are English catalog text the Italian variant should have replaced. */
function englishLeftovers(root: Element): string[] {
  return interfaceStrings(root)
    .filter(({ value }) => ENGLISH_MESSAGES.has(value) || ENGLISH_RUNS.some((run) => value.includes(run)))
    .map(({ where: location, value }) => `${location}: ${value}`);
}

/**
 * English function words that do not occur as whole words in Italian interface text. A string in
 * the Italian variant containing one is English that never went through the catalog (for example a
 * hard-coded label or server text missing its `lang`), whether or not the catalog knows it.
 */
const ENGLISH_WORDS = /(?:^|[^\p{L}])(?:the|and|your|you|this|that|with|from|not|is|are|was|of|to|for|has|have|been|will|can)(?=$|[^\p{L}])/iu;

/** Italian-language strings that read as English sentences or phrases; identifiers in `code` are exempt. */
function englishText(root: Element): string[] {
  return interfaceStrings(root)
    .filter(({ where: location, value }) => !location.startsWith('code') && ENGLISH_WORDS.test(value))
    .map(({ where: location, value }) => `${location}: ${value}`);
}

/** Text referenced by an `aria-labelledby`/`aria-describedby` list, or null when an ID is missing. */
function referencedText(element: Element, attribute: string): string | null {
  const ids = (element.getAttribute(attribute) ?? '').split(/\s+/).filter(Boolean);
  const parts = ids.map((id) => element.ownerDocument.getElementById(id));
  return parts.every((part) => part !== null) ? normalize(parts.map((part) => part!.textContent ?? '').join(' ')) : null;
}

/**
 * Accessible name approximating the accname rules this interface relies on: `aria-labelledby`,
 * `aria-label`, an associated or wrapping `label` for form controls, `alt` for images, then text.
 */
function accessibleName(element: Element): string {
  if (element.hasAttribute('aria-labelledby')) return referencedText(element, 'aria-labelledby') ?? '';
  const label = normalize(element.getAttribute('aria-label') ?? '');
  if (label) return label;
  if (['input', 'select', 'textarea'].includes(element.localName)) {
    const explicit = element.id ? element.ownerDocument.querySelector(`label[for="${element.id}"]`) : null;
    return normalize((explicit ?? element.closest('label'))?.textContent ?? '');
  }
  if (element.localName === 'img') return normalize(element.getAttribute('alt') ?? '');
  return normalize(element.textContent ?? '');
}

/**
 * Report controls, links and images that assistive technology could not name, empty translated
 * labels, broken ARIA ID references, alerts without text and `lang` values outside the allowlist.
 * Landmarks are not named from their content, and a single unlabeled landmark is valid, so only
 * labels that exist are checked for them.
 */
function accessibilityProblems(root: Element): string[] {
  const problems: string[] = [];
  for (const element of Array.from(root.querySelectorAll('a[href], button, input, select, textarea, [role="button"], [role="link"], [role="img"]'))) {
    if (element.closest('[aria-hidden="true"]')) continue;
    if (!accessibleName(element)) problems.push(`unnamed ${where(element)}`);
  }
  for (const element of Array.from(root.querySelectorAll('[aria-label]'))) {
    if (!normalize(element.getAttribute('aria-label')!)) problems.push(`empty aria-label on ${where(element)}`);
  }
  for (const image of Array.from(root.querySelectorAll('img'))) {
    // An empty alt is the explicit decorative marker; a missing alt leaves the file name to be read.
    if (!image.hasAttribute('alt') && !image.closest('[aria-hidden="true"]')) problems.push(`image without alt ${where(image)}`);
  }
  for (const svg of Array.from(root.querySelectorAll('svg'))) {
    if (!svg.closest('[aria-hidden="true"]') && svg.getAttribute('role') !== 'img') problems.push(`exposed decorative svg ${where(svg.parentElement)}`);
    if (svg.getAttribute('role') === 'img' && !accessibleName(svg)) problems.push(`unnamed svg ${where(svg.parentElement)}`);
  }
  for (const attribute of ['aria-labelledby', 'aria-describedby']) {
    for (const element of Array.from(root.querySelectorAll(`[${attribute}]`))) {
      if (referencedText(element, attribute) === null) problems.push(`${attribute} points to a missing ID on ${where(element)}`);
    }
  }
  for (const element of Array.from(root.querySelectorAll('[lang]'))) {
    if (!['en', 'it'].includes(element.getAttribute('lang') ?? '')) problems.push(`unsupported lang on ${where(element)}`);
  }
  for (const region of Array.from(root.querySelectorAll('[role="alert"]'))) {
    if (!normalize(region.textContent ?? '')) problems.push(`empty alert ${where(region)}`);
  }
  return problems;
}

/** Device/tab storage double that never denies (denial paths are covered by `ui-language.spec.ts`). */
class Memory {
  readonly values = new Map<string, string>();
  getItem(key: string): string | null { return this.values.get(key) ?? null; }
  setItem(key: string, value: string): void { this.values.set(key, value); }
}

/** Application modules, imported only after the Italian translations are loaded. */
async function application() {
  return {
    ...await import('./app'), ...await import('./app.routes'), ...await import('./campaign/campaign-messages'),
    ...await import('./campaign/campaign-view'), ...await import('./campaign/campaign-session'), ...await import('./campaign/campaign-protocol'),
    ...await import('./library/saved-library-client'), ...await import('./models/models-messages'), ...await import('./preview/story-input-state'),
    ...await import('./preview/ui-language'), fixtures: await import('./campaign/fixtures'),
  };
}
let modules: Awaited<ReturnType<typeof application>>;

/** Recorded adventure reply, reused to answer the library list the transcript does not contain. */
const RECORDED_ADVENTURE = EXCHANGES.find((entry) => entry.path === `/api/v1/adventures/${ADVENTURE}`)!.body;

/** Instant and duration of the probe in the Models fixture below. */
const PROBED_AT = '2026-10-31T10:15:00Z';
/** Status body shaped like the real `GET /api/v1/models/status` reply: assigned, acknowledged, probed and unassigned slots. */
const MODELS_STATUS = JSON.stringify({ slots: [
  { slot: 'text.light', source: 'settings', backend: 'local', model: 'gemma-4', effort: 'low',
    class: { class: 'local', billing: 'free', privacy: 'this-machine', leavesMachine: false }, fallbacks: [], acknowledged: null,
    probe: { state: 'ready', code: null, at: PROBED_AT, elapsedMillis: 42 }, updatedAt: PROBED_AT },
  { slot: 'text.standard', source: 'settings', backend: 'codex', model: 'model-one', effort: 'medium',
    class: { class: 'subscription', billing: 'plan', privacy: 'runtime-vendor', leavesMachine: true },
    fallbacks: [{ backend: 'claude', model: 'model-two', effort: 'low' }], acknowledged: { class: 'subscription', at: PROBED_AT },
    probe: { state: 'failed', code: 'model-not-approved', at: PROBED_AT, elapsedMillis: 7 }, updatedAt: PROBED_AT },
  { slot: 'text.deliberate', source: 'environment', backend: 'openai-compatible', model: 'model-three', effort: 'high', class: null,
    fallbacks: [], acknowledged: null, probe: { state: 'unreachable', code: 'unheard-of-code', at: PROBED_AT, elapsedMillis: 1 }, updatedAt: null },
  { slot: 'image', source: 'unassigned', backend: null, model: null, effort: null, class: null, fallbacks: [], acknowledged: null,
    probe: { state: 'not-run', code: null, at: null, elapsedMillis: 0 }, updatedAt: null },
] });
/** Advice body shaped like the real `GET /api/v1/models/advice` reply, with a known and an unknown note and a set that is not available. */
const MODELS_ADVICE = JSON.stringify({
  catalog: { revision: 2, reviewed: '2026-10-28' },
  profile: { state: 'ready', generatedAt: PROBED_AT, gpu: 'NVIDIA GeForce RTX 4070', gpuTotalMiB: 12282, gpuFreeMiB: 11012, containerMemoryMiB: 7823 },
  hostNotes: ['single-memory-module', 'unheard-of-note'],
  text: [{ id: 'qwen3.5-9b-q4_k_m', name: 'A model for the card', backend: 'local', model: 'Qwen3.5-9B-Q4_K_M', fit: 'gpu', requiredMiB: 8413,
    context: 32768, recommended: true, installed: false, license: 'apache-2.0', notes: ['estimate-only'] }],
  image: [], offers: [],
  presets: [{ name: 'local-only', available: false, slots: [] },
    { name: 'cloud-first', available: true, slots: [{ slot: 'text.light', backend: 'codex', model: null, effort: null }] }],
});
/** Backends body shaped like the real `GET /api/v1/models/backends` reply: a key with counts, a missing key, no key and no service. */
const MODELS_BACKENDS = JSON.stringify({ gateway: 'ready', backends: [
  ...['codex', 'claude', 'local', 'local-image'].map((backend) => ({ backend, state: 'not-installed', code: null, key: null, budget: null })),
  { backend: 'openai-compatible', state: 'unavailable', code: 'key-rejected', key: 'ready', budget: { daily: { cap: 200, used: 3 }, monthly: { cap: 2000, used: 1041 } } },
  { backend: 'anthropic-api', state: 'unavailable', code: 'key-missing', key: 'missing', budget: { daily: { cap: 200, used: null }, monthly: { cap: 2000, used: null } } },
  { backend: 'a1111-http', state: 'installed', code: null, key: 'none', budget: null },
  { backend: 'openai-images', state: 'unavailable', code: 'destination-not-configured', key: null, budget: null },
] });

/** Downloads body shaped like the real `GET /api/v1/models/downloads` reply: one model to download, one installed, and a failed download. */
const MODELS_DOWNLOADS = JSON.stringify({ service: 'ready', freeBytes: 52_300_000_000,
  job: { id: 'job-1', model: 'anima-aesthetic-v1.1', state: 'failed', receivedBytes: 0, totalBytes: 5_628_171_998, error: 'no-space' },
  models: [
    { id: 'qwen3.5-9b-q4_k_m', kind: 'text', name: 'Qwen3.5 9B', state: 'installed', bytes: 5_680_522_464, source: 'https://example.org/qwen',
      license: { id: 'apache-2.0', class: 'permissive', url: 'https://example.org/apache' }, attribution: 'Qwen3.5 by the Qwen team.', notes: ['third-party-quantization'] },
    { id: 'anima-aesthetic-v1.1', kind: 'image', name: 'Anima Aesthetic v1.1', state: 'missing', bytes: 5_628_171_998, source: 'https://example.org/anima',
      license: { id: 'circlestone-labs-non-commercial-1.2', class: 'restricted', url: 'https://example.org/license' }, attribution: 'Anima by CircleStone Labs.',
      notes: ['nsfw-capable', 'unheard-of-download-note'] },
  ] });

/** Runtime body shaped like the real `GET /api/v1/runtime/status` reply: a held runtime with an estimate and an earlier one. */
const RUNTIME_STATUS = JSON.stringify({ runtime: 'claude', version: '2.1.323', billing: 'api-key', experimental: true, state: 'unavailable',
  reason: 'billing-action-required', signIn: 'api-key', loginExpiresAt: null, unavailableUntil: PROBED_AT, estimatedCostUsd: '1234.500000',
  queued: 0, active: 0, suspension: { code: 'billing-action-required', until: PROBED_AT },
  lastChange: { from: { runtime: 'codex', version: '0.164.0' }, to: { runtime: 'claude', version: '2.1.323' }, billing: 'api-key', at: PROBED_AT } });

/** Import body shaped like the real `GET /api/v1/packs/imports` reply: a checked file with a blocking problem still waits. */
const PACK_IMPORTS = JSON.stringify({ maximumBytes: 67_108_864, pending: {
  importId: '00000000-0000-4000-8000-0000000000e1', sha256: 'ab'.repeat(32), expiresAt: PROBED_AT, kind: 'BUNDLE', destination: null,
  packs: [{ id: 'demo.lantern', version: '1.2.0', title: 'The Lantern', summary: 'A light in the fog.', sourceLocale: 'en', overlays: ['it'],
    license: 'CC BY 4.0', authors: ['Ada Example'], provenance: { source: 'Written for this test.', notice: null },
    dependencies: [{ id: 'demo.base', version: '1.0.0' }], fileCount: 12, bytes: 2_621_440, rulesetMatches: false, standing: 'CONFLICT' }],
  warnings: [{ code: 'UNUSED', file: 'pack.yaml', line: 2, message: 'Unused entry.' }], warningsTotal: 140,
  blocking: { code: 'BUNDLE_CONFLICT', file: 'bundle.json', line: 7, column: 1, message: 'This version is already installed with other files.' } } });

/**
 * Configure the Italian variant with the replaying origin. The library list is answered with the
 * recorded adventure so the library cards render, the model status, advice, backends, downloads, runtime and pending import with the fixtures above, and
 * every other request goes to the strict replay.
 */
function configure(server: { readonly fetch: TranscriptServer['fetch'] }): void {
  const json = (body: string) => Promise.resolve(new Response(body, { headers: { 'Content-Type': 'application/json' } }));
  const fetcher = (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => String(input).startsWith('/api/v1/adventures?')
    ? json(`{"adventures":[${RECORDED_ADVENTURE}],"nextAfter":null}`)
    : String(input) === '/api/v1/models/status' ? json(MODELS_STATUS)
    : String(input) === '/api/v1/models/advice' ? json(MODELS_ADVICE)
    : String(input) === '/api/v1/models/backends' ? json(MODELS_BACKENDS)
    : String(input) === '/api/v1/models/downloads' ? json(MODELS_DOWNLOADS)
    : String(input) === '/api/v1/runtime/status' ? json(RUNTIME_STATUS)
    : String(input) === '/api/v1/packs/imports' ? json(PACK_IMPORTS)
    : String(input).startsWith('/api/v1/packs/imports/') ? Promise.resolve(new Response(null, { status: 204 }))
    // Any save is answered like the real server answers a class change that was not acknowledged.
    : String(input) === '/api/v1/settings/models' && init?.method === 'PUT'
      ? Promise.resolve(new Response('{"code":"CLASS_ACKNOWLEDGEMENT_REQUIRED","from":"local","to":"metered"}', { status: 409, headers: { 'Content-Type': 'application/json' } }))
    : server.fetch(input, init);
  const tab = new Memory();
  TestBed.configureTestingModule({ providers: [
    provideRouter(modules.routes), { provide: LOCALE_ID, useValue: 'it' }, { provide: modules.LIBRARY_FETCH, useValue: fetcher },
    { provide: modules.STORY_DRAFT_STORAGE, useValue: new Memory() }, { provide: modules.CAMPAIGN_SYNC_STORAGE, useValue: new Memory() },
    { provide: modules.LANGUAGE_BROWSER, useValue: { base: 'http://127.0.0.1:8080/it/', href: 'http://127.0.0.1:8080/it/settings',
      device: new Memory(), tab, navigate: () => undefined } },
  ] });
}

/** Wait in real time until a predicate holds; the replayed stream uses the view's real pauses. */
async function until(fixture: ComponentFixture<unknown>, ready: () => boolean, label: string): Promise<void> {
  for (let attempt = 0; attempt < 300 && !ready(); attempt++) {
    await new Promise((accept) => setTimeout(accept, 20));
    fixture.detectChanges();
    await fixture.whenStable();
  }
  expect(ready(), label).toBe(true);
}

/** Render the full shell and navigate it; returns the fixture whose element contains shell and route. */
async function shell(url: string): Promise<ComponentFixture<App>> {
  const fixture = TestBed.createComponent(modules.App);
  await TestBed.inject(Router).navigateByUrl(url);
  fixture.detectChanges();
  await fixture.whenStable();
  return fixture;
}

describe('Italian variant with the reviewed catalog', /** Register Italian rendering, wording and naming checks. */ () => {
  beforeAll(/** Translations must exist before any application module evaluates a `$localize` call. */ async () => {
    loadTranslations(Object.fromEntries([...CATALOG].map(([id, entry]) => [id, entry.target])));
    registerLocaleData(italianLocaleData);
    modules = await application();
  });
  afterAll(/** Leave `$localize` as it was found. Every spec file has its own modules (`isolate`), so none sees these texts. */ () => clearTranslations());
  afterEach(/** Destroying fixtures aborts long polls. */ () => TestBed.resetTestingModule());

  it('loads every reviewed message and detects English leftovers', /** The detector itself must have something to find. */ () => {
    expect(CATALOG.size).toBe(1542);
    expect(ENGLISH_MESSAGES.has('Send')).toBe(true);
    expect(ENGLISH_RUNS).toContain(message('campaign.view.composerHelp', {}, 'source'));
    // ICU branches are checked too: an untranslated plural would show "One passage".
    expect(ENGLISH_RUNS).toContain('One passage');
    // Uncatalogued English is caught by function words; Italian interface text is not.
    const probe = document.createElement('div');
    probe.innerHTML = '<p>Open the map</p><p lang="en">Read this aloud</p><p>Apri la mappa del sentiero</p><code>is-ready</code>';
    expect(englishText(probe)).toEqual(['p: Open the map']);
    expect([...CATALOG.values()].filter((entry) => ENGLISH_WORDS.test(normalize(entry.target.replace(PLACEHOLDER, ' ')))).length).toBe(0);
    // The accessibility rules report each defect class and accept the valid patterns this interface uses.
    const page = document.createElement('div');
    page.innerHTML = `<label for="named">Nome</label><input id="named"><textarea id="orphan"></textarea>
      <button aria-describedby="absent">Invia</button><button aria-label=" "></button><img src="a.svg"><img src="b.svg" alt="">
      <p lang="fr">Bonjour</p><svg></svg><span aria-hidden="true"><svg></svg></span><nav><a href="/">Libreria</a></nav>
      <p role="alert"></p>`;
    document.body.append(page);
    expect(accessibilityProblems(page)).toEqual(['unnamed textarea#orphan', 'unnamed button', 'empty aria-label on button',
      'image without alt img', 'exposed decorative svg div', 'aria-describedby points to a missing ID on button', 'unsupported lang on p',
      'empty alert p']);
    page.remove();
    expect($localize`:@@campaign.view.send:Send`).toBe(message('campaign.view.send'));
    expect($localize`:@@campaign.view.send:Send`).not.toBe('Send');
  });

  it('pins the Italian wording fixed in the first-pass review', /** Parity and render checks pass with or without these fixes. */ () => {
    // The target must keep the space before the placeholder: "dal" + clock text, not "dalGiorno".
    expect(message('campaign.panels.overdue', { due: 'Giorno 2, 03:46' })).toBe('Scadenza superata dal Giorno 2, 03:46');
    // Every cue text uses the typographic apostrophe like the rest of the catalog.
    for (const id of ['campaign.cues.help', 'campaign.cues.play', 'campaign.cues.stop', 'campaign.cues.unavailable']) {
      expect(message(id), id).toMatch(/\bl’audio/i);
      expect(message(id), id).not.toContain("'");
    }
  });

  it('shows no English-only catalog text and names every control on each routed screen', /** Shell, previews and Settings. */ async () => {
    const screens = ['/library', '/settings', '/interface-kit', '/adventures/mosslight/story', '/adventures/mosslight/create',
      '/adventures/mosslight/sheet', '/adventures/mosslight/inventory', '/adventures/mosslight/journal', '/adventures/mosslight/guide',
      '/adventures/relay/story', '/adventures/relay/creative', '/adventures/unknown/story'];
    const report: Record<string, string[]> = {};
    for (const url of screens) {
      configure(new TranscriptServer());
      const fixture = await shell(url);
      if (url === '/library') {
        await until(fixture, () => fixture.nativeElement.querySelector('.saved-library .saved-card') !== null, 'library cards');
        await until(fixture, () => fixture.nativeElement.querySelector('[data-import-review]') !== null, 'pending import');
        // Author metadata stays literal and is announced in the adventure's own language.
        expect(fixture.nativeElement.querySelector('.saved-card h3').getAttribute('lang')).toBe('en');
        expect(fixture.nativeElement.querySelector('.saved-card .badge').getAttribute('lang')).toBe('en');
      }
      if (url === '/settings') await until(fixture, () => fixture.nativeElement.querySelectorAll('[data-slot]').length === 4, 'model slots');
      const root = fixture.nativeElement as HTMLElement;
      const problems = [...englishLeftovers(root), ...englishText(root), ...accessibilityProblems(root)];
      if (problems.length > 0) report[url] = problems;
      expect(document.title, url).not.toMatch(/Adventure engine/);
      TestBed.resetTestingModule();
    }
    expect(report).toEqual({});
  });

  it('renders the Models panel with the reviewed Italian wording, a held class change and no raw codes', /** P21.3-D. */ async () => {
    configure(new TranscriptServer());
    const fixture = await shell('/settings');
    await until(fixture, () => fixture.nativeElement.querySelectorAll('[data-slot]').length === 4, 'model slots');
    const root = fixture.nativeElement as HTMLElement;
    const text = (selector: string) => normalize(root.querySelector(selector)?.textContent ?? '');
    const when = formatDate(PROBED_AT, 'medium', 'it');
    const timing = (milliseconds: string) => message('models.probe.timing', { when, milliseconds });
    expect(text('#models-title')).toBe(message('models.title'));
    expect(text('[data-slot="text.light"] h3')).toBe(message('models.slot.light'));
    expect(text('[data-slot="text.light"] [data-source]')).toBe(message('models.source.settings'));
    expect(text('[data-slot="text.light"] [data-class]')).toBe(`${message('models.field.class')}: ${message('models.class.local')}`);
    expect(Array.from(root.querySelectorAll('[data-slot="text.light"] [data-badge] li'), (item) => normalize(item.textContent!)))
      .toEqual([message('models.billing.free'), message('models.privacy.thisMachine')]);
    expect(text('[data-slot="text.light"] [data-probe]')).toBe(`${message('models.probe.ready')} · ${timing('42')}`);
    expect(text('[data-slot="text.standard"] [data-acknowledged]')).toBe(message('models.acknowledged', { class: message('models.class.subscription'), at: when }));
    expect(text('[data-slot="text.standard"] [data-probe]')).toBe(`${message('models.probe.failed')} · ${message('models.probe.code.modelNotApproved')} ${timing('7')}`);
    // An unknown probe code gets the generic Italian sentence and an environment endpoint's class stays unknown.
    expect(text('[data-slot="text.deliberate"] [data-probe]')).toBe(`${message('models.probe.unreachable')} · ${message('models.probe.code.unknown')} ${timing('1')}`);
    expect(text('[data-slot="text.deliberate"] [data-class]')).toBe(`${message('models.field.class')}: ${message('models.class.unknown')}`);
    expect(root.textContent).not.toContain('unheard-of-code');
    expect(text('[data-slot="image"] [data-source]')).toBe(message('models.source.unassigned'));
    expect(root.querySelector('[data-slot="image"] [data-probe]')).toBeNull();

    // The advice section (P21.3-F.5) is Italian too, with numbers and dates in the Italian format and no raw note code.
    await until(fixture, () => root.querySelector('[data-model]') !== null, 'advice');
    const number = (value: number) => formatNumber(value, 'it');
    expect(text('[data-advice-state]')).toBe(message('models.advice.profile', { when, gpu: 'NVIDIA GeForce RTX 4070', free: number(11012) }));
    expect(Array.from(root.querySelectorAll('[data-host-notes] li'), (item) => normalize(item.textContent!)))
      .toEqual([message('models.advice.note.singleMemoryModule'), message('models.advice.note.unknown')]);
    expect(Array.from(root.querySelectorAll('[data-model] > ul > li'), (item) => normalize(item.textContent!))).toEqual([
      message('models.advice.fit.gpu'), message('models.advice.sizeContext', { required: number(8413), context: number(32768) }),
      message('models.advice.installed.no', { id: 'qwen3.5-9b-q4_k_m' }), message('models.advice.slotModel', { model: 'Qwen3.5-9B-Q4_K_M' }),
      message('models.advice.license', { license: 'apache-2.0' }), message('models.advice.note.estimateOnly')]);
    expect(text('[data-preset="local-only"]')).toBe(`${message('models.advice.preset.localOnly')}: ${message('models.advice.preset.unavailable')}`);
    expect(text('[data-preset="cloud-first"] button')).toBe(message('models.advice.preset.apply', { name: message('models.advice.preset.cloudFirst') }));
    expect(root.textContent).not.toContain('unheard-of-note');

    // Keys and budgets (P21.3-E.7): states and counts are Italian, commands stay as they are typed.
    await until(fixture, () => root.querySelector('[data-service]') !== null, 'keys and budgets');
    const facts = (service: string) => Array.from(root.querySelectorAll(`[data-service="${service}"] [data-facts] li`), (item) => normalize(item.textContent!));
    expect(text('[data-keys-state]')).toBe(message('models.keys.gatewayReady'));
    expect(facts('openai-compatible')).toEqual([message('models.keys.ready'), message('models.probe.code.keyRejected'),
      message('models.budget.daily', { used: number(3), cap: number(200) }), message('models.budget.monthly', { used: number(1041), cap: number(2000) })]);
    expect(facts('anthropic-api')).toEqual([message('models.keys.missing'), message('models.budget.unknown')]);
    expect(facts('a1111-http')).toEqual([message('models.keys.none'), message('models.budget.none')]);
    expect(facts('openai-images')).toEqual([message('models.keys.notConfigured')]);
    expect(Array.from(root.querySelectorAll('[data-live-probe-button]'), (button) => normalize(button.textContent!))).toEqual([message('models.live.button')]);
    expect(text('#model-text-deliberate-live-note')).toBe(message('models.live.note'));
    expect(text('#model-text-deliberate-effort-hosted')).toBe(message('models.field.effortHosted'));

    // Downloads (P21.3-F.11): states, sizes and the reason of a failure are Italian; names, licenses and credits stay as published.
    await until(fixture, () => root.querySelector('[data-download]') !== null, 'downloads');
    const size = (bytes: number) => formatNumber(bytes / 1e9, 'it', '1.1-1');
    const download = (id: string) => Array.from(root.querySelectorAll(`[data-download="${id}"] > ul > li:not([lang])`), (item) => normalize(item.textContent!));
    expect(text('[data-downloads-state]')).toBe(message('models.downloads.readyFree', { free: size(52_300_000_000) }));
    expect(text('[data-download-notice]')).toBe(message('models.downloads.jobFailed', { name: 'Anima Aesthetic v1.1', reason: message('models.downloads.failure.space') }));
    expect(download('qwen3.5-9b-q4_k_m')).toEqual([message('models.downloads.size', { size: size(5_680_522_464) }), message('models.advice.fit.gpu'),
      message('models.advice.installed.yes'), `${message('models.downloads.license')}: apache-2.0`, message('models.downloads.licensePermissive'),
      message('models.advice.note.thirdParty')]);
    expect(download('anima-aesthetic-v1.1')).toEqual([message('models.downloads.size', { size: size(5_628_171_998) }), message('models.downloads.missing'),
      `${message('models.downloads.license')}: circlestone-labs-non-commercial-1.2`, message('models.advice.note.licenseRestricted'),
      message('models.advice.note.nsfwCapable'), message('models.advice.note.unknown')]);
    expect(text('[data-download="anima-aesthetic-v1.1"] label')).toBe(message('models.downloads.accept', { name: 'Anima Aesthetic v1.1' }));
    expect(text('[data-download-start]')).toBe(message('models.downloads.start', { name: 'Anima Aesthetic v1.1' }));

    // Runtime (P20.3-D): state, billing and notes are Italian; product names and commands stay as they are.
    await until(fixture, () => root.querySelector('[data-runtime-state]') !== null, 'runtime');
    expect(text('#runtime-title')).toBe(message('settings.runtime'));
    expect(text('[data-runtime-name]')).toBe('Claude Code 2.1.323');
    expect(text('[data-runtime-state]')).toBe(message('runtime.reason.billing'));
    expect(text('[data-runtime-billing]')).toBe(message('runtime.billing.apiKey'));
    expect(Array.from(root.querySelectorAll('[data-runtime-notes] li'), (item) => normalize(item.textContent!))).toEqual([
      message('runtime.experimental'), message('runtime.until', { time: when }), message('runtime.paused', { time: when }),
      message('runtime.cost', { amount: formatNumber(1234.5, 'it', '1.2-6') }),
      message('runtime.changed', { earlier: 'Codex 0.164.0', later: 'Claude Code 2.1.323', time: when })]);

    // A save that changes the class is held, with the Italian explanation of both classes.
    (root.querySelector('[data-slot="text.light"] [data-save]') as HTMLButtonElement).click();
    await until(fixture, () => root.querySelector('[data-acknowledge]') !== null, 'held class change');
    expect(text('[data-acknowledge] h4')).toBe(message('models.ack.title'));
    expect(text('[data-acknowledge] p')).toBe(message('models.ack.change', { from: message('models.class.local'), to: message('models.class.metered') }));
    expect(Array.from(root.querySelectorAll('[data-acknowledge] li'), (item) => normalize(item.textContent!)))
      .toEqual([message('models.billing.perUse'), message('models.privacy.apiVendor')]);
    expect(text('[data-acknowledge] [data-confirm]')).toBe(message('models.ack.confirm'));
    expect(text('[data-slot="text.light"] [data-notice]')).toBe(message('models.ack.needed'));
    expect([...englishLeftovers(root), ...englishText(root)]).toEqual([]);
    expect(accessibilityProblems(root)).toEqual([]);

    // Refusal sentences come from the closed table; unknown codes and prototype names fall back to one Italian sentence.
    expect(modules.modelsErrorMessage('FALLBACK_CLASS_CROSSING')).toBe(message('models.error.fallbackClassCrossing'));
    expect(modules.modelsErrorMessage('NOT_A_REAL_CODE')).toBe(message('models.error.generic'));
    expect(modules.modelsErrorMessage('constructor')).toBe(message('models.error.generic'));
    expect(modules.modelsErrorMessage(null)).toBe(message('models.error.generic'));
  });

  it('imports an adventure file with the Italian wording and keeps author text in its own language', /** P16.2-E. */ async () => {
    configure(new TranscriptServer());
    const fixture = await shell('/library');
    const root = fixture.nativeElement as HTMLElement;
    const text = (selector: string) => normalize(root.querySelector(selector)?.textContent ?? '');
    await until(fixture, () => root.querySelector('[data-import-review]') !== null, 'pending import');
    expect(text('[data-import-review]')).toBe(message('library.importReview'));
    expect(text('[data-import-blocked]')).toContain(message('library.importAt', { file: 'bundle.json', line: '7' }));
    expect(text('[data-import-blocked]')).toContain(message('library.importBlocked'));
    expect(root.querySelector('[data-import-blocked] [lang=en]')).not.toBeNull();
    expect(text('[data-import-standing]')).toBe(message('library.importStandingConflict'));
    expect(text('[data-import-notes] p')).toBe(message('library.importNotesCount', { shown: '1', total: '140' }));
    expect(text('[data-import-pack] dl')).toContain('inglese, italiano');
    expect(text('[data-import-pack] dl')).toContain('2,5');
    expect(root.querySelector('[data-import-confirm]')).toBeNull();
    (root.querySelector('[data-import-discard]') as HTMLButtonElement).click();
    await until(fixture, () => root.querySelector('#pack-import-file') !== null, 'empty choice');
    expect(text('[data-import-check]')).toBe(message('library.importCheck'));
    expect(text('label[for="pack-import-destination"]')).toBe(message('library.importWhere'));
    expect(text('#pack-import-destination option')).toBe(message('library.importNew'));
    expect([...englishLeftovers(root), ...englishText(root)]).toEqual([]);
    expect(accessibilityProblems(root)).toEqual([]);
  });

  it('renders recorded real replies with the reviewed Italian statuses, receipts and notices', /** Same bytes as the contract spec. */ async () => {
    const server = new TranscriptServer();
    configure(server);
    const fixture = await shell(ROUTE);
    const root = fixture.nativeElement as HTMLElement;
    const sync = TestBed.inject(modules.CAMPAIGN_SYNC_STORAGE) as unknown as Memory;
    const cursor = () => (JSON.parse(sync.values.get(SYNC_KEY) ?? '{}') as { cursor?: string }).cursor;
    const text = (selector: string) => normalize(root.querySelector(selector)?.textContent ?? '');
    await until(fixture, () => cursor() === '0:0' && root.querySelector('.starting-situation .passage') !== null &&
      text('[data-connection]') === message('campaign.view.liveIdle'), 'first load');

    expect(document.title).toBe(message('shell.savedTitle'));
    expect(text('#starting-title')).toBe(message('campaign.view.startingTitle'));
    expect(root.querySelector('.starting-situation .passage')?.getAttribute('lang')).toBe('it');
    expect(root.querySelector('[data-fallback]')).toBeNull();
    expect(text('.selected-playthrough')).toBe(message('saved.selected', { INTERPOLATION: 'Lantern walk' }));
    expect(text('label[for="campaign-input"]')).toBe(message('campaign.view.inputLabel'));
    expect(root.querySelector('#campaign-input')?.getAttribute('placeholder')).toBe(message('story.draftPlaceholder'));
    expect(text('#campaign-composer-help')).toBe(message('campaign.view.composerHelp'));
    expect(text('[data-send]')).toBe(message('campaign.view.send'));
    expect((root.querySelector('[data-send]') as HTMLButtonElement).disabled).toBe(true);
    // P09.5 resume card: reviewed Italian labels around the server's Italian location name.
    expect(text('#resume-title')).toBe(message('campaign.resume.title'));
    expect(text('[data-location]')).toBe('Inizio del sentiero di Mosslight');
    expect(root.querySelector('[data-location]')?.getAttribute('lang')).toBe('it');
    expect(text('[data-decision]')).toBe(message('campaign.resume.decisionStart'));
    // P10.5 panels: reviewed Italian headings and clock around the server's own values and pack names.
    expect(text('#panels-title')).toBe(message('campaign.panels.title'));
    expect(text('[data-clock]')).toBe(`${message('campaign.panels.clockLabel')}: ${message('campaign.panels.clock', { day: '1', time: '00:00' })}`);
    expect(text('#conditions-title')).toBe(message('campaign.panels.conditions'));
    expect(text('[data-conditions] p')).toBe(message('campaign.panels.noConditions'));
    expect([...englishLeftovers(root), ...englishText(root)]).toEqual([]);
    expect(accessibilityProblems(root)).toEqual([]);

    // Another client's move commits and a second action stays in flight; the page follows the stream.
    server.advance('before-reload');
    const row = (id: string) => root.querySelector(`[data-operation-id="${id}"]`);
    await until(fixture, () => row(WAIT)?.getAttribute('data-status') === 'ACCEPTED' && cursor() === '0:6' &&
      root.querySelector('.starting-situation') === null, 'stream delivery and state re-read');
    expect(normalize(row(MOVE)!.querySelector('p')!.textContent!)).toBe(
      `${message('campaign.command.move')} · ${message('campaign.status.narrationPending')}`);
    expect(normalize(row(MOVE)!.querySelector('p.muted')!.textContent!)).toBe(message('campaign.narration.unavailable'));
    expect(row(MOVE)!.querySelector('.receipt')!.getAttribute('aria-label')).toBe(message('campaign.view.receiptLabel'));
    // The committed receipt (revision 1, move to grove, no world time, turn advanced) with Italian wording only.
    expect(Array.from(row(MOVE)!.querySelectorAll('.receipt li'), (item) => normalize(item.textContent!))).toEqual([
      message('campaign.receipt.revision', { revision: '1' }), message('campaign.receipt.moved', { destination: 'grove' }),
      message('campaign.receipt.elapsed', { seconds: '0' }), message('campaign.receipt.turnAdvanced')]);
    expect(normalize(row(WAIT)!.querySelector('p')!.textContent!)).toBe(
      `${message('campaign.command.wait')} · ${message('campaign.status.accepted')}`);
    expect(text('[data-connection]')).toBe(message('campaign.view.live'));
    expect([...englishLeftovers(root), ...englishText(root)]).toEqual([]);
    expect(accessibilityProblems(root)).toEqual([]);
    expect(server.unrecorded).toEqual([]);
  });

  it('explains real and unknown error codes in Italian without showing the code', /** Recorded 404 and the generic fallback. */ async () => {
    const server = new TranscriptServer();
    server.advance('after-reload');
    configure(server);
    const fixture = TestBed.createComponent<CampaignPlaythrough>(modules.CampaignPlaythrough);
    fixture.componentRef.setInput('adventureId', ADVENTURE);
    fixture.componentRef.setInput('campaignId', FOREIGN_CAMPAIGN);
    const root = fixture.nativeElement as HTMLElement;
    await until(fixture, () => root.querySelector('[data-error]') !== null, 'recorded 404');
    expect(normalize(root.querySelector('[data-error]')!.textContent!)).toBe(message('campaign.error.scopeUnavailable'));
    expect(root.textContent).not.toContain('CAMPAIGN_SCOPE_UNAVAILABLE');
    expect(normalize(root.querySelector('[data-connection]')!.textContent!)).toBe(message('campaign.view.disconnected'));
    expect(englishLeftovers(root)).toEqual([]);
    expect(modules.campaignErrorMessage('NOT_A_REAL_CODE')).toBe(message('campaign.error.generic'));
    expect(modules.campaignErrorMessage('constructor')).toBe(message('campaign.error.generic'));
    expect(server.unrecorded).toEqual([]);

    // A playthrough that the adventure does not list is refused with the Italian notice.
    TestBed.resetTestingModule();
    configure(new TranscriptServer());
    const page = await shell(`/saved/${ADVENTURE}?playthrough=${FOREIGN_CAMPAIGN}`);
    await until(page, () => page.nativeElement.querySelector('[role="alert"]') !== null, 'foreign playthrough');
    expect(normalize(page.nativeElement.querySelector('[role="alert"]').textContent)).toBe(message('saved.unknownPlaythrough'));
    expect(page.nativeElement.querySelector(`[data-campaign-id="${CAMPAIGN}"]`)).not.toBeNull();
  });

  it('renders the combat panel with the reviewed Italian wording and no English leftovers', /** P12.1-B. */ async () => {
    const { fixtures } = modules;
    const server = new fixtures.CampaignServer();
    server.resumeBody = fixtures.resumeCard({ fight: true });
    server.encounterBody = fixtures.encounterBody({ replies: [
      fixtures.combatReply(11, { state: 'shown', locale: 'it', name: 'Sentinella', speech: 'Vattene.' }), fixtures.combatReply(12)] });
    configure(server);
    const fixture = await shell(`/saved/${fixtures.ADVENTURE}?playthrough=${fixtures.CAMPAIGN}`);
    const root = fixture.nativeElement as HTMLElement;
    await until(fixture, () => root.querySelector('[data-combat]') !== null, 'combat panel');
    const panel = root.querySelector('[data-combat]')!;
    const text = (selector: string) => normalize(panel.querySelector(selector)?.textContent ?? '');
    expect(text('#combat-title')).toBe(message('combat.title'));
    expect(text('[data-phase]')).toBe(message('combat.phaseYourTurn'));
    expect(text('[data-round]')).toBe(message('combat.round', { round: '2', cap: '8' }));
    expect(text('[data-acting]')).toBe(message('combat.acting', { who: message('combat.you'), points: '2', total: '3' }));
    const sentry = text('[data-participants] [data-participant="sentry"]');
    expect(sentry).toContain(message('combat.sideHostile'));
    expect(sentry).toContain(message('combat.learned', { round: '1', revision: '2' }));
    expect(text('[data-participants] [data-participant="scout"]')).toContain(message('combat.notAssessed'));
    expect(text('[data-edge="yard>tower"]')).toContain(message('combat.blocked'));
    expect(text('[data-edge="yard>gate"]')).toContain(message('combat.crossing', { cost: '2' }));
    expect(text('[data-objective="hold"]')).toContain(message('combat.objectiveSurvive', { rounds: '8' }));
    expect(text('[data-attack="bow"]')).toContain(message('combat.disabledAmmunition'));
    expect(text('[data-ability="surge"]')).toContain(message('combat.disabledFocus'));
    expect(text('[data-reaction="parry"]')).toContain(message('combat.policyHealth', { value: '50' }));
    expect([...englishLeftovers(panel), ...englishText(panel)]).toEqual([]);
    expect(accessibilityProblems(panel)).toEqual([]);
    // Generated replies (P12.4-C.2) are attributed and explained in Italian too.
    const chat = root.querySelector('[data-chat]')!;
    const line = (kind: string) => normalize(chat.querySelector(`[data-line-kind="${kind}"]`)?.textContent ?? '');
    expect(line('voice')).toBe(`${message('combat.kindVoice')} · ${message('combat.replySpeech', { speaker: 'Sentinella', speech: 'Vattene.' })}`);
    expect(line('answering')).toContain(message('combat.replyPending', { speaker: 'sentry' }));
    expect(normalize(chat.querySelector('[data-chat-voice-note]')?.textContent ?? '')).toBe(message('combat.voiceNote'));
    expect([...englishLeftovers(chat), ...englishText(chat)]).toEqual([]);
    expect(accessibilityProblems(chat)).toEqual([]);
  });

  it('renders the in-game help with the reviewed Italian wording and no English leftovers', /** P15.3-B.4. */ async () => {
    const { fixtures } = modules;
    const server = new fixtures.CampaignServer();
    server.guideBody = fixtures.guideBody({ locale: 'it', mode: 'ai', answers: 'enabled',
      topics: [{ id: 'topic:time', title: 'Il tempo', text: 'Il tempo passa solo quando agisci.' }] });
    server.guideReply = () => fixtures.json(fixtures.guideReply({ outcome: 'answered',
      answer: { text: 'Il tempo avanza quando aspetti.', uncertain: true, sources: [{ id: 'topic:time', label: 'Il tempo' }],
        suggestions: [{ id: 'wait', label: 'Aspettare' }] },
      matches: [{ id: 'topic:time', kind: 'topic', title: 'Il tempo', text: 'Il tempo passa solo quando agisci.' },
        { id: 'place', kind: 'knowledge', title: 'Rifugio della Lanterna', text: 'Ti trovi qui.' }] }));
    configure(server);
    const fixture = await shell(`/saved/${fixtures.ADVENTURE}?playthrough=${fixtures.CAMPAIGN}`);
    const root = fixture.nativeElement as HTMLElement;
    await until(fixture, () => root.querySelector('[data-guide]') !== null, 'help section');
    const guide = root.querySelector('[data-guide]')!;
    const field = guide.querySelector('#guide-question') as HTMLInputElement;
    field.value = 'Come passa il tempo?';
    field.dispatchEvent(new Event('input'));
    guide.querySelector('form')!.dispatchEvent(new Event('submit', { cancelable: true }));
    await until(fixture, () => guide.querySelector('[data-guide-answer]') !== null, 'written answer');
    const text = (selector: string) => normalize(guide.querySelector(selector)?.textContent ?? '');
    expect(text('#guide-title')).toBe(message('campaign.guide.title'));
    expect(text('[data-guide-notice]')).toBe(message('campaign.guide.aiNotice'));
    expect(text('[data-guide-ask]')).toBe(message('campaign.guide.ask'));
    expect(text('[data-guide-uncertain]')).toBe(message('campaign.guide.uncertain'));
    expect(text('[data-guide-matches] [data-kind="topic"] dt')).toContain(message('campaign.guide.kindTopic'));
    expect(text('[data-guide-matches] [data-kind="knowledge"] dt')).toContain(message('campaign.panels.knowledge'));
    expect([...englishLeftovers(guide), ...englishText(guide)]).toEqual([]);
    expect(accessibilityProblems(guide)).toEqual([]);
  });

  it('renders a prepared fight with the reviewed Italian wording and no English leftovers', /** P13.2-C.7. */ async () => {
    const { fixtures } = modules;
    const server = new fixtures.CampaignServer();
    server.encounterBody = fixtures.encounterBody({ none: true, offers: true });
    server.planBody = () => fixtures.planBody('ready');
    configure(server);
    const fixture = await shell(`/saved/${fixtures.ADVENTURE}?playthrough=${fixtures.CAMPAIGN}`);
    const root = fixture.nativeElement as HTMLElement;
    await until(fixture, () => root.querySelector('[data-look-for-fights]') !== null, 'resume card');
    (root.querySelector('[data-look-for-fights]') as HTMLButtonElement).click();
    await until(fixture, () => root.querySelector('[data-plan-offer]') !== null, 'prepared fight');
    const plan = root.querySelector('[data-plan]')!;
    const text = (selector: string) => normalize(plan.querySelector(selector)?.textContent ?? '');
    expect(text('#plan-title')).toBe(message('combat.planTitle'));
    expect(text('[data-plan-ask]')).toBe(message('combat.planAsk'));
    expect(text('[data-plan-status]')).toBe(message('combat.planReady'));
    expect(text('[data-entry]')).toBe(message('combat.planStart', { fight: 'trail-ambush' }));
    expect([...englishLeftovers(plan), ...englishText(plan)]).toEqual([]);
    expect(accessibilityProblems(plan)).toEqual([]);
  });

  it('renders growth and items left behind with the reviewed Italian wording and no English leftovers', /** P13.6-G. */ async () => {
    const { fixtures } = modules;
    const server = new fixtures.CampaignServer();
    server.panelsBody = fixtures.panelsBody({ growth: true, loot: true });
    configure(server);
    const fixture = await shell(`/saved/${fixtures.ADVENTURE}?playthrough=${fixtures.CAMPAIGN}`);
    const root = fixture.nativeElement as HTMLElement;
    await until(fixture, () => root.querySelector('[data-growth]') !== null, 'growth section');
    const section = root.querySelector('app-player-choices')!;
    const text = (selector: string) => normalize(section.querySelector(selector)?.textContent ?? '');
    expect(text('#growth-title')).toBe(message('growth.title'));
    expect(text('[data-growth-points]')).toBe(message('growth.points', { training: '3', attribute: '0' }));
    expect(text('[data-decision="advance:skill:lore"] [data-refusal]')).toBe(message('growth.refusedRank'));
    expect(text('#loot-title')).toBe(message('growth.lootTitle'));
    (section.querySelector('[data-choose="advance:skill:fieldwork"]') as HTMLButtonElement).click();
    await until(fixture, () => section.querySelector('[data-choice-review]') !== null, 'review');
    expect(text('[data-choice-confirm]')).toBe(message('combat.confirm'));
    expect([...englishLeftovers(section), ...englishText(section)]).toEqual([]);
    expect(accessibilityProblems(section)).toEqual([]);
  });

  it('renders the shops with the reviewed Italian wording and no English leftovers', /** P17.1-D.5. */ async () => {
    const { fixtures } = modules;
    const server = new fixtures.CampaignServer();
    server.shopsBody = () => fixtures.shopsBody();
    configure(server);
    const fixture = await shell(`/saved/${fixtures.ADVENTURE}?playthrough=${fixtures.CAMPAIGN}`);
    const root = fixture.nativeElement as HTMLElement;
    await until(fixture, () => root.querySelector('[data-look-for-shops]') !== null, 'resume card');
    const look = root.querySelector('[data-look-for-shops]') as HTMLButtonElement;
    expect(normalize(look.textContent ?? '')).toBe(message('campaign.resume.lookForShops'));
    look.click();
    await until(fixture, () => root.querySelector('[data-shops]') !== null, 'shops');
    const section = root.querySelector('app-shop-offers')!;
    const text = (selector: string) => normalize(section.querySelector(selector)?.textContent ?? '');
    expect(text('#shops-title')).toBe(message('shop.title'));
    expect(text('[data-purse]')).toBe(message('shop.purse', { money: '60 Moneta' }));
    expect(text('[data-price]')).toBe(message('shop.price', { money: '12 Moneta' }));
    (section.querySelector('[data-trade]') as HTMLButtonElement).click();
    await until(fixture, () => section.querySelector('[data-trade-review]') !== null, 'review');
    expect(text('[data-trade-total]')).toBe(message('shop.pay', { money: '12 Moneta' }));
    expect(text('[data-trade-confirm]')).toBe(message('combat.confirm'));
    expect([...englishLeftovers(section), ...englishText(section)]).toEqual([]);
    expect(accessibilityProblems(section)).toEqual([]);
  });

  it('renders the interpretation of a draft with the reviewed Italian wording and no English leftovers', /** P08.8-F. */ async () => {
    const { fixtures } = modules;
    const server = new fixtures.CampaignServer();
    server.actionsBody = () => fixtures.actionListing({ interpretation: 'enabled' });
    // The first answer is a question, the second the proposal; both arrive at once, so the test waits for no poll.
    server.interpretationReply = (body) => fixtures.json(body['reading'] === null
      ? fixtures.interpretation(body['requestId'], 'clarification', { locale: 'it', clarification: { question: 'Dove vai?', readings: [{ readingId: 'go', label: 'Al bosco' }, { readingId: 'stay', label: 'Resto qui' }] } })
      : fixtures.interpretation(body['requestId'], 'proposed', { command: { commandType: 'WAIT', payload: { seconds: 600 } } }));
    configure(server);
    const fixture = await shell(`/saved/${fixtures.ADVENTURE}?playthrough=${fixtures.CAMPAIGN}`);
    const root = fixture.nativeElement as HTMLElement;
    await until(fixture, () => root.querySelector('[data-interpret]') !== null, 'actions');
    const block = root.querySelector('app-campaign-interpretation')!;
    const text = (selector: string) => normalize(root.querySelector(selector)?.textContent ?? '');
    expect(text('[data-interpret]')).toBe(message('campaign.intent.ask'));
    expect(text('#intent-help')).toBe(message('campaign.intent.help'));
    const field = root.querySelector('#campaign-input') as HTMLTextAreaElement;
    field.value = 'Aspetto un poco.';
    field.dispatchEvent(new Event('input'));
    await until(fixture, () => root.querySelector('[data-interpret]')!.getAttribute('aria-disabled') === null, 'ready');
    (root.querySelector('[data-interpret]') as HTMLButtonElement).click();
    await until(fixture, () => root.querySelector('[data-interpret-question]') !== null, 'question');
    expect(text('#intent-question-title')).toBe(message('campaign.intent.questionTitle'));
    expect(text('[data-reading-none]')).toBe(message('campaign.intent.none'));
    expect([...englishLeftovers(block), ...englishText(block)]).toEqual([]);
    expect(accessibilityProblems(block)).toEqual([]);
    (root.querySelector('[data-reading="go"]') as HTMLButtonElement).click();
    await until(fixture, () => root.querySelector('[data-action-understood]') !== null, 'card');
    expect(text('[data-action-understood]')).toBe(message('campaign.intent.understood'));
    const card = root.querySelector('[data-action-review]')!;
    expect([...englishLeftovers(card), ...englishText(card)]).toEqual([]);
    expect(accessibilityProblems(card)).toEqual([]);
    expect(server.commands).toEqual([]);
  });

  it('renders the page of a person in the book with the reviewed Italian wording and no English leftovers', /** P22.9-B. */ async () => {
    const { fixtures } = modules;
    const clock = { seconds: 3_600, day: 1, hour: 1, minute: 0, second: 0 };
    const said = (text: string) => ({ text, locale: 'it', fallback: false });
    const line = (ref: string, name: string, state: string) => ({ ref, name: said(name), state, clock, fresh: false, pinned: false });
    const entry = line(fixtures.NEIGHBOUR, 'Custode', 'seen');
    const place = { ref: 'grove', name: said('Bosco') };
    const about = { scope: { ...fixtures.SCOPE, contentRevisionId: fixtures.OP2, stateRevision: 2 }, locale: 'it', contentAvailable: true, section: 'people' };
    const server = new fixtures.CampaignServer();
    server.bookBody = (address) => !address.startsWith('people') ? { ...about, section: 'places', total: 0, fresh: 0, seen: null, entries: [], events: [], next: null }
      : !address.startsWith('people/page') ? { ...about, total: 1, fresh: 0, seen: null, entries: [entry], events: [], next: null }
      : { ...about, entry, text: said('Porta un mantello.'), place: null, thing: null, recipe: null, quest: null, tale: null, faction: null, meetings: [], turn: null,
        events: [], nextBefore: null, seen: null, mark: { pinned: false, note: null, shared: false, version: 0 }, person: { role: said('Guardia'), first: { sequence: 3, place, clock }, last: { place, clock, seen: true, informant: null, missed: clock },
          life: 'dead', bond: { actorId: fixtures.NEIGHBOUR, name: 'Custode', companion: true, stage: said('Amici'), strained: true, reasons: [], tastes: [], romance: null },
          stages: [{ sequence: 3, name: said('Amici'), clock }], vows: [{ kind: 'PROMISE', owed: true, terms: said('Torno presto.'), status: 'open', made: clock, due: clock, ended: null }],
          facts: [line('uno', 'Dorme poco.', 'knows')], told: [line('due', 'Il ponte cede.', 'rumored')] } };
    configure(server);
    const fixture = await shell(`/saved/${fixtures.ADVENTURE}?playthrough=${fixtures.CAMPAIGN}`);
    const root = fixture.nativeElement as HTMLElement;
    const text = (selector: string) => normalize(root.querySelector(selector)?.textContent ?? '');
    await until(fixture, () => root.querySelector('[data-open-book]') !== null, 'playthrough');
    (root.querySelector('[data-open-book]') as HTMLButtonElement).click();
    await until(fixture, () => root.querySelector('[data-book-index="places"]') !== null, 'book');
    (root.querySelector('[data-book-section="people"]') as HTMLButtonElement).click();
    await until(fixture, () => root.querySelector('[data-book-index="people"]') !== null, 'people');
    expect(text('[data-book-section="tales"]')).toBe(message('campaign.book.tales'));
    expect(text('[data-book-section="endings"]')).toBe(message('campaign.book.endings'));
    (root.querySelector(`[data-book-ref="${fixtures.NEIGHBOUR}"]`) as HTMLButtonElement).click();
    await until(fixture, () => root.querySelector('[data-book-page]') !== null, 'person');
    expect(text('[data-book-state]')).toBe(message('campaign.book.personSeen'));
    expect(text('[data-book-life]')).toBe(message('campaign.book.lifeDead'));
    const book = root.querySelector('app-campaign-book')!;
    expect([...englishLeftovers(book), ...englishText(book)]).toEqual([]);
    expect(accessibilityProblems(book)).toEqual([]);
  });

  it('formats Italian receipts with the committed numbers and only locale digit grouping', /** Same mechanics as English. */ () => {
    // The simulated server's richer receipt (resources, a check and a draw), read through the real validator.
    const { fixtures } = modules;
    const receipt = modules.parseOperation(fixtures.operation(fixtures.OP1, 'COMMITTED', 5, true), fixtures.CAMPAIGN).receipt as PublicReceipt;
    const italian = modules.receiptLines(receipt, 'it');
    expect(italian).toEqual([
      message('campaign.receipt.revision', { revision: '2' }), message('campaign.receipt.elapsed', { seconds: '1500' }),
      message('campaign.receipt.turnAdvanced'), message('campaign.receipt.resource', { resource: 'vigor', before: '12.000', after: '11.000' }),
      message('campaign.receipt.check', { path: '/effects/0', kind: 'CHECK', outcome: message('campaign.receipt.succeeded') }),
      message('campaign.receipt.draw', { ordinal: '0', value: '17', sides: '20' })]);
    // The English source sentences with English grouping carry the same digit sequence line by line.
    const english = [
      message('campaign.receipt.revision', { revision: '2' }, 'source'), message('campaign.receipt.elapsed', { seconds: '1,500' }, 'source'),
      message('campaign.receipt.turnAdvanced', {}, 'source'),
      message('campaign.receipt.resource', { resource: 'vigor', before: '12,000', after: '11,000' }, 'source'),
      message('campaign.receipt.check', { path: '/effects/0', kind: 'CHECK', outcome: message('campaign.receipt.succeeded', {}, 'source') }, 'source'),
      message('campaign.receipt.draw', { ordinal: '0', value: '17', sides: '20' }, 'source')];
    const digits = (lines: string[]) => lines.map((line) => line.replace(/\D/g, ''));
    expect(digits(italian)).toEqual(digits(english));
    expect(italian.join('\n')).not.toMatch(/Saved as|Moved to|World time|Draw \d/);
    // A tactic that fell back is told in Italian, and its code is never shown (P12.3-B.3).
    for (const [notice, id] of [['invalid', 'tacticInvalid'], ['unavailable', 'tacticUnavailable'], ['interrupted', 'tacticInterrupted']]) {
      const told = modules.receiptLines({ ...receipt, tacticNotice: `tactic-fallback.${notice}` } as PublicReceipt, 'it');
      expect(told.filter((line) => !italian.includes(line))).toEqual([message(`campaign.receipt.${id}`)]);
    }
    // Growth and items keep the committed numbers too (P13.6-G, P17.1-D.5).
    const items = ['CREATED', 'RECEIVED', 'GIVEN', 'CONSUMED', 'EQUIPPED', 'UNEQUIPPED'].map((kind) => ({ kind, definitionId: 'coin', quantity: 1200 }));
    const grown = modules.receiptLines({ ...receipt, items, advancement: { gained: 1200, experience: 1400,
      fromLevel: 4, level: 5, trainingPoints: 3, attributePoints: 1, changes: [{ kind: 'skill', id: 'fieldwork', from: 2, to: 3 }] } } as PublicReceipt, 'it');
    expect(grown.filter((line) => !italian.includes(line))).toEqual([
      message('campaign.receipt.experience', { amount: '1200', total: '1400' }), message('campaign.receipt.level', { level: '5' }),
      message('campaign.receipt.improved', { name: 'fieldwork', before: '2', after: '3' }), message('campaign.receipt.points', { training: '3', attribute: '1' }),
      ...['obtained', 'received', 'given', 'consumed'].map((id) => message(`campaign.receipt.${id}`, { quantity: '1200', item: 'coin' })),
      message('campaign.receipt.equipped', { item: 'coin' }), message('campaign.receipt.unequipped', { item: 'coin' })]);
    expect(CAMPAIGN).not.toBe(FOREIGN_CAMPAIGN);
  });
});
