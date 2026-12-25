/**
 * Simulated owner model settings server for the Models specs (P21.3-D).
 *
 * It answers the owner routes with the shapes `ModelSettingsController`, `ModelAdviceController`, `ModelBackendsController`,
 * `ModelDownloadController` and `RuntimeStatusController` produce and applies the same acknowledgement rule: an assignment whose class differs from the slot's current class
 * (an unassigned slot counts as `local`) is refused with 409 until `acknowledgeClass` names the new
 * class. It is a test double, not the backend; the backend's own behavior is covered by
 * `ModelSettingsHttpTest`, `ModelAdviceControllerTest`, `ModelBackendsControllerTest`, `ModelDownloadControllerTest` and
 * `RuntimeStatusControllerTest`.
 */

/** CSRF proof the simulated session hands out; long enough to satisfy the client's format check. */
export const PROOF = 'csrf-proof-0123456789abcdefghij';
export const AT = '2026-10-31T10:15:00Z';

const CLASSES: Readonly<Record<string, { class: string; billing: string; privacy: string; leavesMachine: boolean }>> = {
  local: { class: 'local', billing: 'free', privacy: 'this-machine', leavesMachine: false },
  subscription: { class: 'subscription', billing: 'plan', privacy: 'runtime-vendor', leavesMachine: true },
  metered: { class: 'metered', billing: 'per-use', privacy: 'api-vendor', leavesMachine: true },
};
const FIXED_CLASS: Readonly<Record<string, string>> = {
  codex: 'subscription', claude: 'subscription', local: 'local', 'local-image': 'local', 'a1111-http': 'local',
  'anthropic-api': 'metered', 'openai-images': 'metered',
};

/** One wire-format slot; `over` replaces fields of an unassigned slot. */
export function wireSlot(slot: string, over: Record<string, unknown> = {}): Record<string, unknown> {
  return { slot, source: 'unassigned', backend: null, model: null, effort: null, class: null, fallbacks: [], acknowledged: null,
    probe: { state: 'not-run', code: null, at: null, elapsedMillis: 0 }, updatedAt: null, ...over };
}

/** Four slots: a local one, a probed subscription one with a fallback, an unassigned text slot and an unassigned image slot. */
export function initialSlots(): Record<string, unknown>[] {
  return [
    wireSlot('text.light', { source: 'settings', backend: 'local', model: 'gemma-4', effort: 'low', class: CLASSES['local'],
      probe: { state: 'ready', code: null, at: AT, elapsedMillis: 42 }, updatedAt: AT }),
    wireSlot('text.standard', { source: 'settings', backend: 'codex', model: 'model-one', effort: 'medium', class: CLASSES['subscription'],
      fallbacks: [{ backend: 'claude', model: 'model-two', effort: 'low' }], acknowledged: { class: 'subscription', at: AT },
      probe: { state: 'failed', code: 'model-not-approved', at: AT, elapsedMillis: 7 }, updatedAt: AT }),
    wireSlot('text.deliberate'),
    wireSlot('image'),
  ];
}

/** The name to assign of the recommended text model below. */
export const LOCAL_TEXT = 'gemma-4-12b-it-qat-q4_0';

/**
 * Advice for a computer with one 12 GB card: an installed model that fits, one that fits and is not installed, one that is
 * too large, an image model, the three suggested sets, and offers of two text backends and one image backend.
 */
export function initialAdvice(): Record<string, unknown> {
  const image = { slot: 'image', backend: 'local-image', model: 'anima-aesthetic-v1.1', effort: null };
  const local = (slot: string) => ({ slot, backend: 'local', model: LOCAL_TEXT, effort: 'none' });
  const runtime = (slot: string) => ({ slot, backend: 'codex', model: null, effort: null });
  return {
    catalog: { revision: 4, reviewed: '2026-10-28' },
    profile: { state: 'ready', generatedAt: AT, gpu: 'NVIDIA GeForce RTX 4070', gpuTotalMiB: 12282, gpuFreeMiB: 11012, containerMemoryMiB: 7823 },
    hostNotes: ['container-gpu-unverified', 'single-memory-module'],
    text: [
      { id: LOCAL_TEXT, name: 'Gemma 4 12B', backend: 'local', model: LOCAL_TEXT, fit: 'gpu', requiredMiB: 8413, context: 32768,
        recommended: true, installed: true, license: 'apache-2.0', notes: ['estimate-only', 'italian-unconfirmed'] },
      { id: 'qwen3.5-9b-q4_k_m', name: 'Qwen3.5 9B', backend: 'local', model: 'Qwen3.5-9B-Q4_K_M', fit: 'gpu', requiredMiB: 7000, context: 16384,
        recommended: false, installed: false, license: 'apache-2.0', notes: [] },
      { id: 'gemma-4-26b-a4b-it-qat-q4_0', name: 'Gemma 4 26B', backend: 'local', model: 'gemma-4-26B_q4_0-it', fit: 'too-large', requiredMiB: 18000,
        context: null, recommended: false, installed: null, license: 'apache-2.0', notes: ['exceeds-vram', 'exceeds-memory'] },
    ],
    image: [
      { id: 'anima-aesthetic-v1.1', name: 'Anima Aesthetic v1.1', backend: 'local-image', model: 'anima-aesthetic-v1.1', fit: 'gpu', requiredMiB: 7928, context: null,
        recommended: true, installed: null, license: 'circlestone-labs-non-commercial-1.2', notes: ['style-anime', 'license-restricted', 'nsfw-capable'] },
    ],
    presets: [
      { name: 'local-only', available: true, slots: [local('text.light'), local('text.standard'), local('text.deliberate'), image] },
      { name: 'hybrid', available: true, slots: [local('text.light'), local('text.standard'), runtime('text.deliberate'), image] },
      { name: 'cloud-first', available: true, slots: [runtime('text.light'), runtime('text.standard'), runtime('text.deliberate'), image] },
    ],
    offers: [
      { backend: 'codex', models: [{ model: 'model-one', efforts: ['low', 'medium'], defaultEffort: 'medium' }, { model: 'model-five', efforts: [], defaultEffort: null }] },
      { backend: 'local', models: [{ model: LOCAL_TEXT, efforts: ['none', 'low'], defaultEffort: 'none' }] },
      { backend: 'local-image', models: [{ model: 'anima-aesthetic-v1.1', efforts: [], defaultEffort: null }] },
    ],
  };
}

/** One wire-format backend without a gateway destination; `over` replaces fields. */
export function wireBackend(backend: string, over: Record<string, unknown> = {}): Record<string, unknown> {
  return { backend, state: 'not-installed', code: null, key: null, budget: null, ...over };
}

/**
 * A gateway with a text service that has its key and counts calls, one whose key is missing, an owner-run image server
 * without a key or a limit, and no hosted images service.
 */
export function initialBackends(): Record<string, unknown> {
  const budget = (daily: number | null, monthly: number | null) => ({ daily: { cap: 200, used: daily }, monthly: { cap: 2000, used: monthly } });
  return { gateway: 'ready', backends: [
    wireBackend('codex', { state: 'ready' }), wireBackend('claude'), wireBackend('local', { state: 'starting', code: 'model-server-starting' }),
    wireBackend('openai-compatible', { state: 'ready', key: 'ready', budget: budget(3, 1041) }),
    wireBackend('anthropic-api', { state: 'unavailable', code: 'key-missing', key: 'missing', budget: budget(0, 0) }),
    wireBackend('local-image', { state: 'installed' }), wireBackend('a1111-http', { state: 'installed', key: 'none' }),
    wireBackend('openai-images', { state: 'unavailable', code: 'destination-not-configured' }),
  ] };
}

/** The catalog ID of the image model below. */
export const LOCAL_IMAGE = 'anima-aesthetic-v1.1';

/** One wire-format catalog model of the downloads route; `over` replaces fields. */
export function wireDownload(id: string, over: Record<string, unknown> = {}): Record<string, unknown> {
  return { id, kind: 'text', name: id, state: null, bytes: 6_975_879_296,
    license: { id: 'apache-2.0', class: 'permissive', url: 'https://example.org/apache' }, source: 'https://example.org/model',
    attribution: 'Published by an example laboratory.', notes: [], ...over };
}

/** A start without a local backend: the catalog is listed and nothing can be downloaded. */
export function initialDownloads(): Record<string, unknown> {
  return { service: 'not-configured', freeBytes: null, job: null, models: [
    wireDownload(LOCAL_TEXT, { name: 'Gemma 4 12B' }),
    wireDownload(LOCAL_IMAGE, { kind: 'image', name: 'Anima Aesthetic v1.1', bytes: 5_628_171_998, notes: ['nsfw-capable', 'monetized-use-forbidden'],
      license: { id: 'circlestone-labs-non-commercial-1.2', class: 'restricted', url: 'https://example.org/anima' } }),
  ] };
}

/** A start with local backends: one model of each file state, room on the disk for all but the largest, and no download yet. */
export function readyDownloads(): Record<string, unknown> {
  const [text, image] = initialDownloads()['models'] as Record<string, unknown>[];
  return { service: 'ready', freeBytes: 12_000_000_000, job: null, models: [
    wireDownload('gemma-4-26b-a4b-it-qat-q4_0', { name: 'Gemma 4 26B', state: 'missing', bytes: 14_439_363_584 }),
    { ...text, state: 'installed' },
    wireDownload('qwen3.5-9b-q4_k_m', { name: 'Qwen3.5 9B', state: 'missing', bytes: 5_680_522_464, notes: ['third-party-quantization'] }),
    wireDownload('conflicting', { name: 'Conflicting', state: 'conflict' }),
    { ...image, state: 'incomplete' },
  ] };
}

/** One wire-format download of the image model; `over` replaces fields. */
export function wireJob(over: Record<string, unknown> = {}): Record<string, unknown> {
  return { id: 'job-1', model: LOCAL_IMAGE, state: 'running', receivedBytes: 0, totalBytes: 5_628_171_998, error: null, ...over };
}

/** State of a runtime that is ready, paid for by the plan and never changed; `over` replaces members. */
export function wireRuntime(over: Record<string, unknown> = {}): Record<string, unknown> {
  return { runtime: 'codex', version: '0.164.0', billing: 'subscription', experimental: false, state: 'ready', reason: null, signIn: null,
    loginExpiresAt: null, unavailableUntil: null, estimatedCostUsd: null, queued: 0, active: 0, suspension: null, lastChange: null, ...over };
}

/** State of an engine without a narration runtime. */
export function noRuntime(): Record<string, unknown> {
  return wireRuntime({ runtime: 'none', version: null, billing: null, state: 'disabled', reason: 'runtime-not-configured' });
}

/** A request the server received. */
export interface Call {
  readonly method: string;
  readonly path: string;
  readonly headers: Record<string, string>;
  readonly body: string | null;
}

/** Build a JSON response with the server's content type. */
export function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

/** Simulated local server; every request is recorded in {@link calls}. */
export class ModelsServer {
  readonly calls: Call[] = [];
  slots = initialSlots();
  /** Body of the advice route; null makes the route answer 404. */
  advice: Record<string, unknown> | null = initialAdvice();
  /** Body of the backends route; null makes the route answer 404. */
  backends: Record<string, unknown> | null = initialBackends();
  /** Body of the downloads route; null makes the route answer 404. */
  downloads: Record<string, unknown> | null = initialDownloads();
  /** Body of the runtime status route. */
  runtime: Record<string, unknown> = wireRuntime();
  /** Status and code of the next requests to start or stop a download; null when they are accepted. */
  downloadRefusal: { readonly status: number; readonly code: string } | null = null;
  /** Number of upcoming non-session requests answered 403 before the server recovers. */
  denyNext = 0;
  /** When set, every non-session request is answered with this status and a storage-unavailable body. */
  outage: number | null = null;
  /** Reason code of the next probe answers; the backend sends one of a fixed set. */
  probeCode = 'adapter-not-installed';
  /** Reason code of the next live tests; null when the model answers as asked. */
  liveCode: string | null = null;
  /** When set, a save is answered only after this promise settles, so a test can observe the in-flight state. */
  gate: Promise<void> | null = null;

  /** Serve one request like the owner routes do. */
  readonly fetch = (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
    const path = String(input);
    const method = init?.method ?? 'GET';
    this.calls.push({ method, path, headers: { ...(init?.headers as Record<string, string> | undefined) }, body: typeof init?.body === 'string' ? init.body : null });
    if (path === '/api/v1/session') return Promise.resolve(json({ csrfToken: PROOF }));
    if (this.denyNext > 0) { this.denyNext--; return Promise.resolve(json({ code: 'LOCAL_ADMISSION_DENIED' }, 403)); }
    if (this.outage !== null) return Promise.resolve(json({ code: 'MODEL_SETTINGS_STORAGE_UNAVAILABLE' }, this.outage));
    const csrf = (init?.headers as Record<string, string> | undefined)?.['X-CSRF-Token'];
    if (method !== 'GET' && csrf !== PROOF) return Promise.resolve(json({ code: 'LOCAL_ADMISSION_DENIED' }, 403));
    if (method === 'GET' && path === '/api/v1/models/status') return Promise.resolve(json({ slots: this.slots }));
    if (method === 'GET' && path === '/api/v1/models/advice' && this.advice !== null) return Promise.resolve(json(this.advice));
    if (method === 'GET' && path === '/api/v1/models/backends' && this.backends !== null) return Promise.resolve(json(this.backends));
    if (method === 'GET' && path === '/api/v1/models/downloads' && this.downloads !== null) return Promise.resolve(json(this.downloads));
    if (method === 'GET' && path === '/api/v1/runtime/status') return Promise.resolve(json(this.runtime));
    if (method === 'POST' && path.startsWith('/api/v1/models/downloads')) return Promise.resolve(this.download(path, JSON.parse(String(init?.body))));
    if (method === 'PUT' && path === '/api/v1/settings/models') {
      const request = JSON.parse(String(init?.body));
      return (this.gate ?? Promise.resolve()).then(() => this.save(request));
    }
    if (method === 'POST' && path === '/api/v1/models/probe') {
      const request = JSON.parse(String(init?.body));
      return Promise.resolve(this.probe(request.slot, request.live === true));
    }
    return Promise.resolve(json({ code: 'NOT_FOUND' }, 404));
  };

  /** @returns the requests of one method and path, in order */
  of(method: string, path: string): Call[] {
    return this.calls.filter((call) => call.method === method && call.path === path);
  }

  private find(slot: string): Record<string, unknown> {
    return this.slots.find((candidate) => candidate['slot'] === slot)!;
  }

  private save(request: Record<string, unknown>): Response {
    const slot = this.find(request['slot'] as string);
    const backend = request['backend'] as string;
    if (!/^[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}$/.test(request['model'] as string)) return json({ code: 'SLOT_MODEL_INVALID' }, 422);
    const declared = request['declaredClass'] as string | undefined;
    const next = backend === 'openai-compatible' ? declared : FIXED_CLASS[backend];
    if (next === undefined) return json({ code: 'SLOT_CLASS_DECLARATION_INVALID' }, 422);
    const current = (slot['class'] as { class: string } | null)?.class ?? 'local';
    if (current !== next && request['acknowledgeClass'] !== next) return json({ code: 'CLASS_ACKNOWLEDGEMENT_REQUIRED', from: current, to: next }, 409);
    const listed = request['fallbacks'] as Record<string, string>[] | undefined ?? [];
    // Like the backend, a fallback outside the primary's class is refused and nothing is stored.
    if (listed.some((entry) => (entry['backend'] === 'openai-compatible' ? declared : FIXED_CLASS[entry['backend']]) !== next)) {
      return json({ code: 'FALLBACK_CLASS_CROSSING' }, 422);
    }
    const fallbacks = listed.map(
      (entry) => ({ backend: entry['backend'], model: entry['model'], effort: entry['effort'] ?? 'none' }));
    const acknowledged = current !== next ? { class: next, at: AT } : slot['acknowledged'];
    Object.assign(slot, { source: 'settings', backend, model: request['model'], effort: request['effort'] ?? 'none', class: CLASSES[next],
      fallbacks, acknowledged, probe: { state: 'not-run', code: null, at: null, elapsedMillis: 0 }, updatedAt: AT });
    return json({ slot });
  }

  private probe(id: string, live: boolean): Response {
    const slot = this.find(id);
    if (live && id === 'image') return json({ code: 'MODEL_SETTINGS_MALFORMED' }, 400);
    if (slot['backend'] === null) return json({ code: 'MODEL_SLOT_NOT_ASSIGNED' }, 404);
    slot['probe'] = !live ? { state: 'unreachable', code: this.probeCode, at: AT, elapsedMillis: 3 }
      : { state: this.liveCode === null ? 'ready' : 'failed', code: this.liveCode, at: AT, elapsedMillis: 900 };
    if (live) this.charge(slot['backend'] as string);
    return json({ slot });
  }

  /** Accept a start or a stop; a test ends the download by replacing the job. */
  private download(path: string, request: Record<string, unknown>): Response {
    if (this.downloadRefusal !== null) return json({ code: this.downloadRefusal.code }, this.downloadRefusal.status);
    const report = this.downloads!;
    if (path === '/api/v1/models/downloads') {
      const model = (report['models'] as Record<string, unknown>[]).find((entry) => entry['id'] === request['model'])!;
      report['job'] = wireJob({ model: model['id'], totalBytes: model['bytes'] });
    }
    return json({ job: report['job'] }, 202);
  }

  /** Count one call of a backend, as the gateway does. */
  private charge(backend: string): void {
    const listed = this.backends?.['backends'] as Record<string, unknown>[] | undefined;
    const budget = listed?.find((entry) => entry['backend'] === backend)?.['budget'] as Record<string, { used: number }> | null | undefined;
    for (const usage of Object.values(budget ?? {})) usage.used++;
  }
}
