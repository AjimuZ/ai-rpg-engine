/**
 * Model settings client checks (P21.3-D): strict payload validation, CSRF-protected writes, one
 * session renewal after a denial, typed failures, and a request body that carries identifiers only.
 */
import { TestBed } from '@angular/core/testing';
import { beforeEach, describe, expect, it } from 'vitest';
import { LIBRARY_FETCH } from '../library/saved-library-client';
import {
  AT, initialAdvice, initialBackends, initialDownloads, initialSlots, json, LOCAL_IMAGE, LOCAL_TEXT, ModelsServer, noRuntime, PROOF, readyDownloads, wireBackend, wireDownload,
  wireJob, wireRuntime, wireSlot,
} from './models-fixtures';
import { ModelsClient, ModelsError, parseAdvice, parseBackends, parseDownloads, parseRuntime, parseSlot, parseStatus, requestBody, SlotRequest } from './models-client';

const SIGNAL = new AbortController().signal;
const LIGHT: SlotRequest = { slot: 'text.light', backend: 'local', model: 'gemma-4', effort: 'low', declaredClass: null, fallbacks: [], acknowledgeClass: null };

/** Run a promise that must reject with a {@link ModelsError} and return its category. */
async function failureOf(work: Promise<unknown>): Promise<string> {
  try {
    await work;
  } catch (error) {
    expect(error).toBeInstanceOf(ModelsError);
    return (error as ModelsError).kind;
  }
  throw new Error('expected a ModelsError');
}

describe('Model settings client', /** Register owner-route client checks. */ () => {
  let server: ModelsServer;
  let client: ModelsClient;

  beforeEach(/** Each test gets a fresh simulated server and client. */ () => {
    server = new ModelsServer();
    TestBed.configureTestingModule({ providers: [{ provide: LIBRARY_FETCH, useValue: server.fetch }] });
    client = TestBed.inject(ModelsClient);
  });

  it('validates the status payload and fails closed on foreign shapes', /** Nothing partial reaches a screen. */ () => {
    const slots = parseStatus({ slots: initialSlots().reverse() });
    expect(slots.map((slot) => slot.slot)).toEqual(['text.light', 'text.standard', 'text.deliberate', 'image']);
    expect(slots[1].badge).toEqual({ class: 'subscription', billing: 'plan', privacy: 'runtime-vendor', leavesMachine: true });
    expect(slots[1].fallbacks).toEqual([{ backend: 'claude', model: 'model-two', effort: 'low' }]);
    expect(slots[3].badge).toBeNull();

    const light = initialSlots()[0];
    for (const value of [{ slots: initialSlots().slice(1) }, { slots: [...initialSlots().slice(0, 3), initialSlots()[0]] },
      { slots: [...initialSlots(), wireSlot('text.light')] }, []]) {
      expect(() => parseStatus(value), JSON.stringify(value).slice(0, 80)).toThrow(ModelsError);
    }
    const broken: unknown[] = [
      { ...light, slot: 'text.extra' },
      { ...light, source: 'database' },
      { ...light, model: null },
      { ...wireSlot('image'), backend: 'local-image' },
      { ...light, class: { class: 'local', billing: 'per-use', privacy: 'this-machine', leavesMachine: false } },
      { ...light, class: { class: 'gold', billing: 'free', privacy: 'this-machine', leavesMachine: false } },
      { ...light, probe: { state: 'ready', code: null, at: 'yesterday', elapsedMillis: 1 } },
      { ...light, probe: { state: 'failed', code: 'Not A Code', at: AT, elapsedMillis: 1 } },
      { ...light, probe: { state: 'ready', code: null, at: AT, elapsedMillis: -1 } },
      { ...light, probe: { state: 'ready', code: 'adapter-not-installed', at: AT, elapsedMillis: 1 } },
      { ...light, probe: { state: 'failed', code: null, at: AT, elapsedMillis: 1 } },
      { ...light, probe: { state: 'not-run', code: null, at: AT, elapsedMillis: 0 } },
      { ...light, fallbacks: Array.from({ length: 5 }, () => ({ backend: 'local', model: 'm', effort: 'low' })) },
      { ...light, fallbacks: [{ backend: 'local', model: '', effort: 'low' }] },
      { ...light, acknowledged: { class: 'gold', at: AT } },
    ];
    for (const value of broken) expect(() => parseSlot(value), JSON.stringify(value).slice(0, 80)).toThrow(ModelsError);
  });

  it('validates the advice payload and fails closed on foreign shapes', /** P21.3-F.5. */ () => {
    const advice = parseAdvice(initialAdvice());
    expect(advice.profile).toEqual({ state: 'ready', generatedAt: AT, gpu: 'NVIDIA GeForce RTX 4070', gpuFreeMiB: 11012 });
    expect(advice.text.map((model) => model.fit)).toEqual(['gpu', 'gpu', 'too-large']);
    expect(advice.text.map((model) => model.installed)).toEqual([true, false, null]);
    expect(advice.presets[1].slots[2]).toEqual({ slot: 'text.deliberate', backend: 'codex', model: null, effort: null });
    expect(advice.offers.map((entry) => entry.backend)).toEqual(['codex', 'local', 'local-image']);

    // Without a profile the lists are empty and the offers stay.
    const empty = { state: 'missing', generatedAt: null, gpu: null, gpuTotalMiB: null, gpuFreeMiB: null, containerMemoryMiB: null };
    const missing = parseAdvice({ ...initialAdvice(), profile: empty, hostNotes: [], text: [], image: [], presets: [] });
    expect(missing.profile.state).toBe('missing');
    expect(missing.offers).toHaveLength(3);

    // Every backend of both families may offer models; a name no slot can hold is left out; an unknown note is kept.
    const model = (initialAdvice()['text'] as Record<string, unknown>[])[0];
    const names = ['codex', 'claude', 'local', 'openai-compatible', 'anthropic-api', 'local-image', 'a1111-http', 'openai-images'];
    const wide = parseAdvice({ ...initialAdvice(), text: [{ ...model, notes: ['a-later-note'] }],
      offers: names.map((backend) => ({ backend, models: [{ model: 'm'.repeat(129), efforts: [], defaultEffort: null }, { model: 'm', efforts: [], defaultEffort: null }] })) });
    expect(wide.offers.map((entry) => entry.models)).toEqual(names.map(() => [{ model: 'm', efforts: [] }]));
    expect(wide.text[0].notes).toEqual(['a-later-note']);

    const profile = initialAdvice()['profile'] as Record<string, unknown>;
    const preset = (slot: Record<string, unknown>) => ({ presets: [{ name: 'hybrid', available: true, slots: [slot] }] });
    const broken: Record<string, unknown>[] = [
      { profile: { ...profile, state: 'stale' } },
      { profile: { ...profile, generatedAt: null } },
      { profile: { ...empty, generatedAt: AT } },
      { profile: { ...profile, gpuFreeMiB: -1 } },
      { hostNotes: ['Not A Note'] },
      { text: null },
      { text: [{ ...model, fit: 'maybe' }] },
      { text: [{ ...model, requiredMiB: 1.5 }] },
      { text: [{ ...model, installed: 'yes' }] },
      { text: [{ ...model, model: '' }] },
      { presets: [{ name: 'fastest', available: true, slots: [] }] },
      preset({ slot: 'image', backend: 'local', model: LOCAL_TEXT, effort: null }),
      preset({ slot: 'text.light', backend: 'local-image', model: null, effort: null }),
      { offers: [{ backend: 'elsewhere', models: [] }] },
      { offers: [{ backend: 'local', models: [{ model: 'm', efforts: 'low' }] }] },
    ];
    for (const over of broken) expect(() => parseAdvice({ ...initialAdvice(), ...over }), JSON.stringify(over).slice(0, 80)).toThrow(ModelsError);
  });

  it('reads the advice with a plain GET and reports an outage as a typed failure', /** Reads carry no CSRF proof. */ async () => {
    expect((await client.advice(SIGNAL)).text).toHaveLength(3);
    expect(server.of('GET', '/api/v1/models/advice')[0].headers['X-CSRF-Token']).toBeUndefined();
    server.outage = 503;
    expect(await failureOf(client.advice(SIGNAL))).toBe('unavailable');
  });

  it('validates the backends payload and fails closed on foreign shapes', /** P21.3-E.7. */ () => {
    const wire = initialBackends()['backends'] as Record<string, unknown>[];
    const report = parseBackends({ gateway: 'ready', backends: [...wire].reverse() });
    expect(report.gateway).toBe('ready');
    expect(report.backends.map((entry) => entry.backend)).toEqual(
      ['codex', 'claude', 'local', 'openai-compatible', 'anthropic-api', 'local-image', 'a1111-http', 'openai-images']);
    expect(report.backends[3]).toEqual({ backend: 'openai-compatible', state: 'ready', code: null, key: 'ready',
      budget: { daily: { cap: 200, used: 3 }, monthly: { cap: 2000, used: 1041 } } });
    expect(report.backends[6]).toEqual({ backend: 'a1111-http', state: 'installed', code: null, key: 'none', budget: null });

    /** The same report with fields of the hosted text backend replaced. */
    const changed = (over: Record<string, unknown>) => ({ gateway: 'ready', backends: wire.map((entry) => entry['backend'] === 'openai-compatible' ? { ...entry, ...over } : entry) });
    // A count the gateway cannot read is null, and one above a lowered limit is possible.
    const counts = parseBackends(changed({ budget: { daily: { cap: 5, used: 9 }, monthly: { cap: 0, used: null } } }));
    expect(counts.backends[3].budget).toEqual({ daily: { cap: 5, used: 9 }, monthly: { cap: 0, used: null } });

    const usage = { cap: 200, used: 3 };
    const broken: unknown[] = [
      [], { gateway: 'ready' }, { gateway: 'maybe', backends: wire },
      { gateway: 'ready', backends: wire.slice(1) }, { gateway: 'ready', backends: [...wire, wire[0]] },
      { gateway: 'ready', backends: [...wire.slice(1), wireBackend('elsewhere')] },
      // Without an answer of the gateway nobody knows a key.
      { gateway: 'unreachable', backends: wire }, { gateway: 'not-configured', backends: wire },
      changed({ state: 'busy' }), changed({ code: 'key-rejected' }), changed({ state: 'unavailable', code: 'Not A Code' }),
      changed({ key: 'expired' }), changed({ key: null }), changed({ key: undefined }),
      changed({ budget: usage }), changed({ budget: { daily: usage } }), changed({ budget: { daily: usage, monthly: null } }),
      changed({ budget: { daily: usage, monthly: { cap: null, used: 3 } } }), changed({ budget: { daily: usage, monthly: { cap: 200, used: -1 } } }),
      changed({ budget: { daily: usage, monthly: { cap: 200, used: 1.5 } } }), changed({ budget: { daily: usage, monthly: { cap: 200 } } }),
    ];
    for (const value of broken) expect(() => parseBackends(value), JSON.stringify(value).slice(0, 80)).toThrow(ModelsError);
  });

  it('reads the backends with a plain GET and reports an outage as a typed failure', /** Reads carry no CSRF proof. */ async () => {
    expect((await client.backends(SIGNAL)).backends).toHaveLength(8);
    expect(server.of('GET', '/api/v1/models/backends')[0].headers['X-CSRF-Token']).toBeUndefined();
    server.outage = 503;
    expect(await failureOf(client.backends(SIGNAL))).toBe('unavailable');
  });

  it('validates the downloads payload and fails closed on foreign shapes', /** P21.3-F.11. */ () => {
    const off = parseDownloads(initialDownloads());
    expect(off.service).toBe('not-configured');
    expect(off.models.map((model) => model.state)).toEqual([null, null]);
    const report = parseDownloads({ ...readyDownloads(), job: wireJob({ receivedBytes: 7 }) });
    expect(report.models.map((model) => model.state)).toEqual(['missing', 'installed', 'missing', 'conflict', 'incomplete']);
    expect(report.models[4]).toEqual({ id: LOCAL_IMAGE, kind: 'image', name: 'Anima Aesthetic v1.1', state: 'incomplete', bytes: 5_628_171_998,
      license: { id: 'circlestone-labs-non-commercial-1.2', class: 'restricted', url: 'https://example.org/anima' },
      attribution: 'Published by an example laboratory.', notes: ['nsfw-capable', 'monetized-use-forbidden'] });
    expect(report.job).toEqual({ id: 'job-1', model: LOCAL_IMAGE, state: 'running', receivedBytes: 7, totalBytes: 5_628_171_998, error: null });
    expect(parseDownloads({ ...readyDownloads(), freeBytes: null }).freeBytes).toBeNull();

    const license = (url: unknown, over: Record<string, unknown> = {}) => ({ license: { id: 'mit', class: 'permissive', url, ...over } });
    const model = (over: Record<string, unknown>) => ({ ...readyDownloads(), models: [wireDownload('m', over)] });
    const job = (over: Record<string, unknown>) => ({ ...readyDownloads(), job: wireJob(over) });
    const broken: unknown[] = [null, [], { ...readyDownloads(), service: 'asleep' }, { ...readyDownloads(), freeBytes: -1 }, { ...readyDownloads(), models: {} },
      // Without an answer of the service nothing about files, space or a download can be known.
      { ...readyDownloads(), service: 'unreachable' }, { ...initialDownloads(), freeBytes: 1 }, { ...initialDownloads(), job: wireJob() },
      model({ state: 'broken' }), model({ kind: 'voice' }), model({ bytes: 1.5 }), model({ notes: ['Not A Code'] }), model({ attribution: null }),
      model(license('http://example.org')), model(license('javascript:alert(1)')), model(license('https://user@example.org')), model(license('https://example.org/a b')),
      model(license('https://example.org', { class: 'free' })),
      job({ state: 'paused' }), job({ receivedBytes: 5_628_171_999 }), job({ error: 'no-space' }), job({ state: 'failed' }), job({ state: 'failed', error: 'C:\\models' })];
    for (const value of broken) expect(() => parseDownloads(value), JSON.stringify(value).slice(0, 80)).toThrow(ModelsError);
  });

  it('starts and stops a download with a closed body and returns the job or a fixed code', /** One consent per request. */ async () => {
    server.downloads = readyDownloads();
    const started = await client.startDownload(LOCAL_IMAGE, 'circlestone-labs-non-commercial-1.2', SIGNAL);
    expect(started).toEqual({ kind: 'accepted', job: { ...wireJob() } });
    expect((await client.cancelDownload(SIGNAL)).kind).toBe('accepted');
    const [start] = server.of('POST', '/api/v1/models/downloads');
    expect(JSON.parse(start.body!)).toEqual({ model: LOCAL_IMAGE, license: 'circlestone-labs-non-commercial-1.2' });
    expect(start.headers['X-CSRF-Token']).toBe(PROOF);
    expect(server.of('POST', '/api/v1/models/downloads/cancel')[0].body).toBe('{}');

    for (const refusal of [{ status: 409, code: 'MODEL_DOWNLOAD_BUSY' }, { status: 404, code: 'MODEL_DOWNLOAD_UNKNOWN_MODEL' },
      { status: 400, code: 'MODEL_DOWNLOAD_INVALID' }, { status: 503, code: 'MODEL_DOWNLOAD_UNAVAILABLE' }]) {
      server.downloadRefusal = refusal;
      expect(await client.startDownload(LOCAL_TEXT, 'apache-2.0', SIGNAL)).toEqual({ kind: 'refused', code: refusal.code });
    }
    server.downloadRefusal = { status: 503, code: 'LOCAL_OWNER_UNCONFIGURED' };
    expect(await failureOf(client.cancelDownload(SIGNAL))).toBe('unconfigured');
  });

  it('asks for a live test only when told to', /** A live test may be billed. */ async () => {
    server.slots[0] = wireSlot('text.light', { source: 'environment', backend: 'openai-compatible', model: 'm', effort: 'default' });
    await client.probe('text.light', SIGNAL);
    const tested = await client.probe('text.light', SIGNAL, true);
    expect(server.of('POST', '/api/v1/models/probe').map((call) => JSON.parse(call.body!))).toEqual([{ slot: 'text.light' }, { slot: 'text.light', live: true }]);
    if (tested.kind === 'probed') expect(tested.slot.probe.state).toBe('ready');
    expect(await client.probe('image', SIGNAL, true)).toEqual({ kind: 'refused', code: 'MODEL_SETTINGS_MALFORMED' });
  });

  it('reads the status with a plain same-origin GET and no write headers', /** Reads carry no CSRF proof. */ async () => {
    const slots = await client.status(SIGNAL);
    expect(slots).toHaveLength(4);
    const read = server.of('GET', '/api/v1/models/status')[0];
    expect(read.headers['X-CSRF-Token']).toBeUndefined();
    expect(read.body).toBeNull();
  });

  it('sends writes with the CSRF proof and a closed JSON body, and returns the stored slot', /** PUT and POST are admitted. */ async () => {
    const saved = await client.save({ ...LIGHT, model: 'gemma-4-small' }, SIGNAL);
    expect(saved.kind).toBe('saved');
    const put = server.of('PUT', '/api/v1/settings/models')[0];
    expect(put.headers['X-CSRF-Token']).toBe(PROOF);
    expect(put.headers['Content-Type']).toBe('application/json');
    expect(JSON.parse(put.body!)).toEqual({ slot: 'text.light', backend: 'local', model: 'gemma-4-small', effort: 'low' });
    if (saved.kind === 'saved') expect(saved.slot.model).toBe('gemma-4-small');

    const probed = await client.probe('text.light', SIGNAL);
    expect(probed.kind).toBe('probed');
    const post = server.of('POST', '/api/v1/models/probe')[0];
    expect(post.headers['X-CSRF-Token']).toBe(PROOF);
    expect(JSON.parse(post.body!)).toEqual({ slot: 'text.light' });
    if (probed.kind === 'probed') expect(probed.slot.probe).toEqual({ state: 'unreachable', code: 'adapter-not-installed', at: AT, elapsedMillis: 3 });
  });

  it('serializes only identifiers: the image slot has no effort and unset fields are omitted', /** No key or endpoint field exists. */ () => {
    const image: SlotRequest = { slot: 'image', backend: 'local-image', model: 'sdxl', effort: null, declaredClass: null,
      fallbacks: [{ backend: 'a1111-http', model: 'other', effort: 'none' }], acknowledgeClass: null };
    expect(JSON.parse(requestBody(image))).toEqual({ slot: 'image', backend: 'local-image', model: 'sdxl', fallbacks: [{ backend: 'a1111-http', model: 'other' }] });
    const custom: SlotRequest = { ...LIGHT, backend: 'openai-compatible', declaredClass: 'metered', acknowledgeClass: 'metered',
      fallbacks: [{ backend: 'openai-compatible', model: 'x', effort: 'low' }] };
    expect(Object.keys(JSON.parse(requestBody(custom))).sort()).toEqual(['acknowledgeClass', 'backend', 'declaredClass', 'effort', 'fallbacks', 'model', 'slot']);
  });

  it('reports an unacknowledged class change with both classes and stores nothing', /** The 409 contract. */ async () => {
    const held = await client.save({ ...LIGHT, backend: 'anthropic-api', model: 'm', effort: 'low' }, SIGNAL);
    expect(held).toEqual({ kind: 'acknowledge', from: 'local', to: 'metered' });
    expect(server.slots[0]['backend']).toBe('local');
    const accepted = await client.save({ ...LIGHT, backend: 'anthropic-api', model: 'm', effort: 'low', acknowledgeClass: 'metered' }, SIGNAL);
    expect(accepted.kind).toBe('saved');
  });

  it('validates the runtime state and fails closed on foreign shapes', /** P20.3-D. */ () => {
    const earlier = { runtime: 'codex', version: '0.164.0' };
    const later = { runtime: 'claude', version: '2.1.323' };
    const full = wireRuntime({ ...later, billing: 'api-key', experimental: true, state: 'unavailable', reason: 'a-later-reason', signIn: 'api-key',
      unavailableUntil: AT, estimatedCostUsd: '1.250000', suspension: { code: 'account-usage-limit', until: AT },
      lastChange: { from: earlier, to: later, billing: 'api-key', at: AT }, aLaterMember: 1 });
    // An unknown reason is kept, because the engine can add one; unused members are left out.
    expect(parseRuntime(full)).toEqual({ ...later, billing: 'api-key', experimental: true, state: 'unavailable', reason: 'a-later-reason',
      unavailableUntil: AT, estimatedCostUsd: '1.250000', pausedUntil: AT, lastChange: { from: earlier, to: later, at: AT } });
    expect(parseRuntime(noRuntime())).toEqual({ runtime: null, version: null, billing: null, experimental: false, state: 'disabled',
      reason: 'runtime-not-configured', unavailableUntil: null, estimatedCostUsd: null, pausedUntil: null, lastChange: null });
    expect(parseRuntime({ ...full, lastChange: { from: null, to: later, billing: 'api-key', at: AT } }).lastChange).toEqual({ from: null, to: later, at: AT });

    const broken: Record<string, unknown>[] = [
      { runtime: 'elsewhere' }, { runtime: 'none' }, { billing: null }, { billing: 'free' }, { version: 2 }, { experimental: 'yes' }, { state: 'READY' },
      { reason: 'Text of the server' }, { unavailableUntil: 'soon' }, { estimatedCostUsd: 1.25 }, { estimatedCostUsd: '1.25' }, { suspension: 'yes' },
      { suspension: { code: 'account-usage-limit', until: 'soon' } }, { lastChange: { from: earlier, to: null, at: AT } },
      { lastChange: { from: { runtime: 'none', version: '1' }, to: later, at: AT } }, { lastChange: { from: null, to: later, at: null } },
    ];
    for (const over of broken) expect(() => parseRuntime({ ...full, ...over }), JSON.stringify(over)).toThrow(ModelsError);
  });

  it('reads the runtime with a plain GET in the session of the other reads', /** Two sessions at once would replace each other's cookie. */ async () => {
    const [runtime] = await Promise.all([client.runtime(SIGNAL), client.status(SIGNAL)]);
    expect(runtime.runtime).toBe('codex');
    expect(server.of('GET', '/api/v1/session')).toHaveLength(1);
    expect(server.of('GET', '/api/v1/runtime/status')[0].headers['X-CSRF-Token']).toBeUndefined();
    server.outage = 503;
    expect(await failureOf(client.runtime(SIGNAL))).toBe('unavailable');
  });

  it('returns fixed refusal codes and drops anything that is not a public code', /** Server text never reaches a screen. */ async () => {
    expect(await client.save({ ...LIGHT, model: 'bad model!' }, SIGNAL)).toEqual({ kind: 'refused', code: 'SLOT_MODEL_INVALID' });
    expect(await client.probe('image', SIGNAL)).toEqual({ kind: 'refused', code: 'MODEL_SLOT_NOT_ASSIGNED' });
    const hostile: typeof fetch = (input) => Promise.resolve(String(input) === '/api/v1/session'
      ? json({ csrfToken: PROOF }) : json({ code: 'unexpected text from the server' }, 422));
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({ providers: [{ provide: LIBRARY_FETCH, useValue: hostile }] });
    expect(await TestBed.inject(ModelsClient).save(LIGHT, SIGNAL)).toEqual({ kind: 'refused', code: '' });
  });

  it('renews the session exactly once after a denial and then reports it', /** No retry loop. */ async () => {
    server.denyNext = 1;
    await client.status(SIGNAL);
    expect(server.of('GET', '/api/v1/session')).toHaveLength(2);
    server.calls.length = 0;
    server.denyNext = 2;
    expect(await failureOf(client.save(LIGHT, SIGNAL))).toBe('denied');
    expect(server.of('PUT', '/api/v1/settings/models')).toHaveLength(2);
  });

  it('maps outages, an unconfigured owner and malformed replies to typed failures', /** Each has its own sentence. */ async () => {
    server.outage = 503;
    expect(await failureOf(client.status(SIGNAL))).toBe('unavailable');
    server.outage = null;
    server.slots = [];
    expect(await failureOf(client.status(SIGNAL))).toBe('invalid');

    const unconfigured: typeof fetch = (input) => Promise.resolve(String(input) === '/api/v1/session'
      ? json({ code: 'LOCAL_OWNER_UNCONFIGURED' }, 503) : json({}, 503));
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({ providers: [{ provide: LIBRARY_FETCH, useValue: unconfigured }] });
    expect(await failureOf(TestBed.inject(ModelsClient).status(SIGNAL))).toBe('unconfigured');

    const offline: typeof fetch = () => Promise.reject(new TypeError('offline'));
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({ providers: [{ provide: LIBRARY_FETCH, useValue: offline }] });
    expect(await failureOf(TestBed.inject(ModelsClient).status(SIGNAL))).toBe('unavailable');

    const notJson: typeof fetch = (input) => Promise.resolve(String(input) === '/api/v1/session' ? json({ csrfToken: PROOF }) : new Response('<html>', { status: 200 }));
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({ providers: [{ provide: LIBRARY_FETCH, useValue: notJson }] });
    expect(await failureOf(TestBed.inject(ModelsClient).status(SIGNAL))).toBe('invalid');
  });
});
