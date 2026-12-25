/**
 * Same-origin browser client for the owner's model slots (P21.3-D, docs/13, docs/34 section 12) and for the state of the
 * narration runtime (P20.3-D).
 *
 * It reads `GET /api/v1/models/status`, `advice`, `backends` and `downloads` and `GET /api/v1/runtime/status`, and sends
 * `PUT /api/v1/settings/models`, `POST /api/v1/models/probe`, `POST /api/v1/models/downloads` and
 * `POST /api/v1/models/downloads/cancel` with the local
 * session cookie and the CSRF proof the session bootstrap returns. Responses are validated field by field, so a malformed or foreign payload
 * becomes a typed {@link ModelsError} instead of partly rendered state. The API publishes identifiers
 * only; the client never asks for, stores or sends a key or an endpoint.
 */
import { inject, Injectable } from '@angular/core';
import { LIBRARY_FETCH } from '../library/saved-library-client';

/** The four slots in the order the server lists them. */
export const SLOT_IDS = ['text.light', 'text.standard', 'text.deliberate', 'image'] as const;
export type SlotId = typeof SLOT_IDS[number];

/** Billing and privacy classes of an assignment; the API fixes the codes of each. */
export const CLASS_IDS = ['local', 'subscription', 'metered'] as const;
export type ClassId = typeof CLASS_IDS[number];
export type BillingCode = 'free' | 'plan' | 'per-use';
export type PrivacyCode = 'this-machine' | 'runtime-vendor' | 'api-vendor';

/** Protocol adapters each slot family accepts; membership names the protocol, not an installed adapter. */
export const TEXT_BACKENDS = ['codex', 'claude', 'local', 'openai-compatible', 'anthropic-api'] as const;
export const IMAGE_BACKENDS = ['local-image', 'a1111-http', 'openai-images'] as const;
/** The one backend whose class the owner declares. */
export const DECLARED_CLASS_BACKEND = 'openai-compatible';
/** Backends behind the owner's gateway, which holds their keys and counts their calls; text before images. */
export const HOSTED_BACKENDS = ['openai-compatible', 'anthropic-api', 'openai-images', 'a1111-http'] as const;
export type HostedBackend = typeof HOSTED_BACKENDS[number];
/** Text backends whose probe can send one real request, which may be billed. */
export const LIVE_TEST_BACKENDS: readonly string[] = ['openai-compatible', 'anthropic-api'];
/** Fallbacks the server accepts per slot. */
export const MAX_FALLBACKS = 4;

/** Fixed billing and privacy codes per class, as the backend publishes them; used where only a class name is known. */
export const CLASS_BADGES: Readonly<Record<ClassId, ClassBadge>> = {
  local: { class: 'local', billing: 'free', privacy: 'this-machine', leavesMachine: false },
  subscription: { class: 'subscription', billing: 'plan', privacy: 'runtime-vendor', leavesMachine: true },
  metered: { class: 'metered', billing: 'per-use', privacy: 'api-vendor', leavesMachine: true },
};

/** Class badge of an assignment. */
export interface ClassBadge {
  readonly class: ClassId;
  readonly billing: BillingCode;
  readonly privacy: PrivacyCode;
  readonly leavesMachine: boolean;
}

/** One configured same-class alternative. */
export interface Fallback {
  readonly backend: string;
  readonly model: string;
  readonly effort: string;
}

export type ProbeState = 'not-run' | 'ready' | 'failed' | 'unreachable';

/** Last readiness probe: a state, a fixed reason code and timing; never provider text. */
export interface ProbeResult {
  readonly state: ProbeState;
  readonly code: string | null;
  readonly at: string | null;
  readonly elapsedMillis: number;
}

export type SlotSource = 'settings' | 'environment' | 'unassigned';

/** One slot exactly as the status route publishes it. */
export interface SlotStatus {
  readonly slot: SlotId;
  readonly source: SlotSource;
  readonly backend: string | null;
  readonly model: string | null;
  readonly effort: string | null;
  /** Null for an unassigned slot and for an environment endpoint whose class is not known. */
  readonly badge: ClassBadge | null;
  readonly fallbacks: readonly Fallback[];
  readonly acknowledged: { readonly class: ClassId; readonly at: string } | null;
  readonly probe: ProbeResult;
  readonly updatedAt: string | null;
}

/** An assignment to save; `effort` is null only for the image slot. */
export interface SlotRequest {
  readonly slot: SlotId;
  readonly backend: string;
  readonly model: string;
  readonly effort: string | null;
  readonly declaredClass: ClassId | null;
  readonly fallbacks: readonly Fallback[];
  readonly acknowledgeClass: ClassId | null;
}

/** Result of a save: stored, awaiting acknowledgement of a class change, or refused with a fixed code. */
export type SaveOutcome =
  | { readonly kind: 'saved'; readonly slot: SlotStatus }
  | { readonly kind: 'acknowledge'; readonly from: ClassId | null; readonly to: ClassId }
  | { readonly kind: 'refused'; readonly code: string };

/** Result of a probe: the stored result, or a fixed refusal code. */
export type ProbeOutcome =
  | { readonly kind: 'probed'; readonly slot: SlotStatus }
  | { readonly kind: 'refused'; readonly code: string };

/** Where a catalog model fits on the owner's computer. */
export const FIT_IDS = ['gpu', 'cpu', 'too-large'] as const;
export type FitId = typeof FIT_IDS[number];

/** Suggested sets of assignments, in the order the server lists them. */
export const PRESET_IDS = ['local-only', 'hybrid', 'cloud-first'] as const;
export type PresetId = typeof PRESET_IDS[number];

/** What the engine knows of the hardware profile; every value is null unless `state` is `ready`. */
export interface HardwareSummary {
  readonly state: 'ready' | 'missing' | 'invalid';
  readonly generatedAt: string | null;
  readonly gpu: string | null;
  readonly gpuFreeMiB: number | null;
}

/** One catalog model rated for this computer. */
export interface AdvisedModel {
  /** Catalog ID, which the launcher's fetch command takes. */
  readonly id: string;
  readonly name: string;
  /** The name a slot needs, which can differ from `id`. */
  readonly model: string;
  readonly fit: FitId;
  readonly requiredMiB: number;
  /** Proposed text context in tokens; null for an image model and for one that does not fit. */
  readonly context: number | null;
  readonly recommended: boolean;
  /** Null when the local server gives no answer. */
  readonly installed: boolean | null;
  readonly license: string;
  /** Lower-case codes; an unknown one is kept and shown with a generic sentence. */
  readonly notes: readonly string[];
}

/** One slot of a suggested set; null model and effort leave the choice to the owner. */
export interface PresetSlot {
  readonly slot: SlotId;
  readonly backend: string;
  readonly model: string | null;
  readonly effort: string | null;
}

/** A suggested set; one that is not available needs a local text model this computer cannot run. */
export interface Preset {
  readonly name: PresetId;
  readonly available: boolean;
  readonly slots: readonly PresetSlot[];
}

/** A model a backend says it can run now; `efforts` is empty when the backend does not say which it accepts. */
export interface ModelOffer {
  readonly model: string;
  readonly efforts: readonly string[];
}

/** The offers of one backend; a backend that is not listed did not say. */
export interface BackendOffers {
  readonly backend: string;
  readonly models: readonly ModelOffer[];
}

/** Rating of the model catalog for this computer, and what each backend offers. */
export interface ModelAdvice {
  readonly profile: HardwareSummary;
  readonly hostNotes: readonly string[];
  readonly text: readonly AdvisedModel[];
  readonly image: readonly AdvisedModel[];
  readonly presets: readonly Preset[];
  readonly offers: readonly BackendOffers[];
}

/** Whether this start has the gateway to hosted services, and whether it answered. */
export const GATEWAY_STATES = ['not-configured', 'unreachable', 'ready'] as const;
export type GatewayState = typeof GATEWAY_STATES[number];

/** What the engine knows of a backend; `installed` is an image backend that only a check of its slot can judge. */
export const BACKEND_STATES = ['ready', 'starting', 'unavailable', 'installed', 'not-installed'] as const;
export type BackendState = typeof BACKEND_STATES[number];

/** Whether the gateway holds the key of a service; `none` is a service that needs no key. */
export const KEY_STATES = ['ready', 'missing', 'none'] as const;
export type KeyState = typeof KEY_STATES[number];

/** Calls of one period; `used` is null when the gateway cannot read its count, and it then refuses the calls. */
export interface CallUsage {
  readonly cap: number;
  readonly used: number | null;
}

/** Calls allowed and used in the current UTC day and month. */
export interface BackendBudget {
  readonly daily: CallUsage;
  readonly monthly: CallUsage;
}

/** One backend as the backends route publishes it: never a key, an address or a model. */
export interface BackendInfo {
  readonly backend: string;
  readonly state: BackendState;
  /** Fixed reason of `unavailable` or `starting`, when one is known. */
  readonly code: string | null;
  /** Null when the gateway has no service for this backend, or gave no answer. */
  readonly key: KeyState | null;
  /** Null without a call limit. */
  readonly budget: BackendBudget | null;
}

/** State of the gateway and of every backend, in the order the panel offers them. */
export interface BackendsReport {
  readonly gateway: GatewayState;
  readonly backends: readonly BackendInfo[];
}

/** Whether this start has the download service, and whether it answered. */
export const DOWNLOAD_SERVICES = ['not-configured', 'unreachable', 'ready'] as const;
export type DownloadService = typeof DOWNLOAD_SERVICES[number];

/** Whether the files of a model are in the model folder; `conflict` means that another file has the name of one of them. */
export const FILE_STATES = ['installed', 'incomplete', 'missing', 'conflict'] as const;
export type FileState = typeof FILE_STATES[number];

/** How far a license limits what the owner may do. */
export const LICENSE_CLASSES = ['permissive', 'use-restricted', 'restricted', 'unknown'] as const;
export type LicenseClass = typeof LICENSE_CLASSES[number];

/** One catalog model as the downloads route publishes it. */
export interface CatalogDownload {
  readonly id: string;
  readonly kind: 'text' | 'image';
  readonly name: string;
  /** Null without an answer of the service, and for a model that the service does not know. */
  readonly state: FileState | null;
  /** Size of all its files. */
  readonly bytes: number;
  readonly license: { readonly id: string; readonly class: LicenseClass; readonly url: string };
  /** The publisher's credit line, in English. */
  readonly attribution: string;
  /** Lower-case codes; an unknown one is kept and shown with a generic sentence. */
  readonly notes: readonly string[];
}

/** One download, running or ended; `error` is a fixed code and is set only for `failed`. */
export interface DownloadJob {
  readonly id: string;
  readonly model: string;
  readonly state: 'running' | 'completed' | 'failed' | 'cancelled';
  readonly receivedBytes: number;
  readonly totalBytes: number;
  readonly error: string | null;
}

/** The catalog with the state of its files, the free disk space and the running or last download. */
export interface DownloadsReport {
  readonly service: DownloadService;
  readonly freeBytes: number | null;
  readonly models: readonly CatalogDownload[];
  readonly job: DownloadJob | null;
}

/** Result of a request to start or to stop a download. */
export type DownloadOutcome =
  | { readonly kind: 'accepted'; readonly job: DownloadJob }
  | { readonly kind: 'refused'; readonly code: string };

/** The narration runtimes, of which an installation uses one at a time. */
export const RUNTIME_IDS = ['codex', 'claude'] as const;
export type RuntimeId = typeof RUNTIME_IDS[number];

/** Readiness of the selected runtime alone, whatever other backends serve. */
export const RUNTIME_STATES = ['starting', 'ready', 'unavailable', 'disabled', 'stopping', 'stopped'] as const;
export type RuntimeState = typeof RUNTIME_STATES[number];

/** How the owner pays for a runtime. */
export const RUNTIME_BILLINGS = ['subscription', 'api-key'] as const;
export type RuntimeBilling = typeof RUNTIME_BILLINGS[number];

/** The state of the selected narration runtime. */
export interface RuntimeReport {
  /** Null when the engine runs without one; then `version` and `billing` are null too. */
  readonly runtime: RuntimeId | null;
  readonly version: string | null;
  readonly billing: RuntimeBilling | null;
  /** True while the runtime is not a supported mode. */
  readonly experimental: boolean;
  readonly state: RuntimeState;
  /** Fixed code explaining a state other than `ready`; an unknown one is kept and shown with a generic sentence. */
  readonly reason: string | null;
  /** Expected end of a usage limit. */
  readonly unavailableUntil: string | null;
  /** Dollars since the engine started, as text with six decimals; an estimate, never a bill. */
  readonly estimatedCostUsd: string | null;
  /** End of the pause of background work; null when it is not paused. */
  readonly pausedUntil: string | null;
  /** Latest recorded change of runtime, version or billing; `from` is null for the first one. */
  readonly lastChange: { readonly from: RuntimeVersion | null; readonly to: RuntimeVersion; readonly at: string } | null;
}

/** A runtime with its version. */
export interface RuntimeVersion {
  readonly runtime: RuntimeId;
  readonly version: string;
}

/** Failure categories a panel can explain without exposing server detail. */
export type ModelsFailure = 'denied' | 'invalid' | 'unavailable' | 'unconfigured';

/** Typed failure; `kind` selects the localized message and the diagnostic text is never rendered. */
export class ModelsError extends Error {
  /** Create a failure of one category. */
  constructor(readonly kind: ModelsFailure, message: string) {
    super(message);
  }
}

// ISO-8601 instants as serialized by the backend; the exact precision may vary.
const INSTANT = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/;
// Stable public codes are upper snake case; lowercase probe codes are matched separately.
const ERROR_CODE = /^[A-Z][A-Z0-9_]{0,63}$/;
const PROBE_CODE = /^[a-z][a-z0-9-]{0,63}$/;
const HTTPS_URL = /^https:\/\/[^\s/?#@]+(?:[/?#]\S*)?$/;
const DOLLARS = /^\d{1,12}\.\d{6}$/;
const BILLING: readonly string[] = ['free', 'plan', 'per-use'];
const PRIVACY: readonly string[] = ['this-machine', 'runtime-vendor', 'api-vendor'];
const PROBE_STATES: readonly string[] = ['not-run', 'ready', 'failed', 'unreachable'];
const SOURCES: readonly string[] = ['settings', 'environment', 'unassigned'];

/** Throw an `invalid` failure; used by the validators so callers never see partial objects. */
function invalid(field: string): never {
  throw new ModelsError('invalid', `Invalid model field: ${field}`);
}

/** Read a plain JSON object; arrays, null and primitives are rejected. */
function record(value: unknown, field: string): Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) invalid(field);
  return value as Record<string, unknown>;
}

/** Read a bounded, non-blank string identifier. */
function identifier(value: unknown, field: string): string {
  if (typeof value !== 'string' || value.length === 0 || value.length > 128) invalid(field);
  return value as string;
}

/** Read a non-blank string of at most 200 characters, the length the hardware profile allows for a name. */
function text(value: unknown, field: string): string {
  if (typeof value !== 'string' || value.trim() === '' || value.length > 200) invalid(field);
  return value as string;
}

/** Read an identifier or null. */
function optionalIdentifier(value: unknown, field: string): string | null {
  return value === null ? null : identifier(value, field);
}

/** Read a server instant that parses as a real date. */
function instant(value: unknown, field: string): string {
  if (typeof value !== 'string' || !INSTANT.test(value) || Number.isNaN(Date.parse(value))) invalid(field);
  return value as string;
}

/** Read a class identifier from the closed set. */
function classId(value: unknown, field: string): ClassId {
  if (!CLASS_IDS.includes(value as ClassId)) invalid(field);
  return value as ClassId;
}

/** Validate one class badge; codes outside the closed sets or disagreeing with the class are foreign. */
function parseBadge(value: unknown): ClassBadge {
  const source = record(value, 'class');
  const id = classId(source['class'], 'class.class');
  if (!BILLING.includes(source['billing'] as string) || !PRIVACY.includes(source['privacy'] as string)
    || typeof source['leavesMachine'] !== 'boolean') invalid('class');
  const badge: ClassBadge = { class: id, billing: source['billing'] as BillingCode, privacy: source['privacy'] as PrivacyCode,
    leavesMachine: source['leavesMachine'] };
  const fixed = CLASS_BADGES[id];
  if (badge.billing !== fixed.billing || badge.privacy !== fixed.privacy || badge.leavesMachine !== fixed.leavesMachine) invalid('class');
  return badge;
}

/** Validate one slot; throws `invalid` for any missing, malformed or inconsistent field. */
export function parseSlot(value: unknown): SlotStatus {
  const source = record(value, 'slot');
  if (!SLOT_IDS.includes(source['slot'] as SlotId)) invalid('slot');
  if (!SOURCES.includes(source['source'] as string)) invalid('source');
  const fallbacksValue = source['fallbacks'];
  if (!Array.isArray(fallbacksValue) || fallbacksValue.length > MAX_FALLBACKS) invalid('fallbacks');
  const fallbacks = (fallbacksValue as unknown[]).map(/** Validate each fallback independently. */ (entry) => {
    const item = record(entry, 'fallback');
    return { backend: identifier(item['backend'], 'fallback.backend'), model: identifier(item['model'], 'fallback.model'),
      effort: identifier(item['effort'], 'fallback.effort') };
  });
  const acknowledged = source['acknowledged'] === null ? null : (() => {
    const item = record(source['acknowledged'], 'acknowledged');
    return { class: classId(item['class'], 'acknowledged.class'), at: instant(item['at'], 'acknowledged.at') };
  })();
  const probe = record(source['probe'], 'probe');
  const state = probe['state'];
  if (!PROBE_STATES.includes(state as string)) invalid('probe.state');
  const code = probe['code'];
  if (code !== null && (typeof code !== 'string' || !PROBE_CODE.test(code))) invalid('probe.code');
  const at = probe['at'] === null ? null : instant(probe['at'], 'probe.at');
  const elapsed = probe['elapsedMillis'];
  if (typeof elapsed !== 'number' || !Number.isSafeInteger(elapsed) || elapsed < 0) invalid('probe.elapsedMillis');
  // The backend stores a reason exactly for a failed or unreachable result, and a time exactly for a run one.
  if ((state === 'failed' || state === 'unreachable') !== (code !== null) || (state !== 'not-run') !== (at !== null)) invalid('probe');
  const slot: SlotStatus = {
    slot: source['slot'] as SlotId, source: source['source'] as SlotSource,
    backend: optionalIdentifier(source['backend'], 'backend'), model: optionalIdentifier(source['model'], 'model'),
    effort: optionalIdentifier(source['effort'], 'effort'),
    badge: source['class'] === null ? null : parseBadge(source['class']),
    fallbacks, acknowledged,
    probe: { state: state as ProbeState, code: code as string | null, at, elapsedMillis: elapsed as number },
    updatedAt: source['updatedAt'] === null ? null : instant(source['updatedAt'], 'updatedAt'),
  };
  // An unassigned slot has no assignment fields at all; an assigned one always has backend and model.
  if ((slot.source === 'unassigned') !== (slot.backend === null) || (slot.backend === null) !== (slot.model === null)) invalid('assignment');
  return slot;
}

/** Validate a status body: exactly the four known slots, once each, returned in canonical order. */
export function parseStatus(value: unknown): SlotStatus[] {
  const source = record(value, 'status');
  const list = source['slots'];
  if (!Array.isArray(list) || list.length !== SLOT_IDS.length) invalid('slots');
  const slots = (list as unknown[]).map(parseSlot);
  if (SLOT_IDS.some(/** Every known slot must be present exactly once. */ (id) => slots.filter((slot) => slot.slot === id).length !== 1)) invalid('slots');
  return SLOT_IDS.map(/** Canonical order, whatever order the server used. */ (id) => slots.find((slot) => slot.slot === id)!);
}

/** Read an array and validate each item. */
function list<T>(value: unknown, field: string, parse: (item: unknown) => T): T[] {
  if (!Array.isArray(value)) invalid(field);
  return (value as unknown[]).map((item) => parse(item));
}

/** Read a non-negative whole number. */
function count(value: unknown, field: string): number {
  if (typeof value !== 'number' || !Number.isSafeInteger(value) || value < 0) invalid(field);
  return value as number;
}

/** Read a flag. */
function flag(value: unknown, field: string): boolean {
  if (typeof value !== 'boolean') invalid(field);
  return value as boolean;
}

/** Read one value of a closed set. */
function oneOf<T extends string>(value: unknown, allowed: readonly T[], field: string): T {
  if (!allowed.includes(value as T)) invalid(field);
  return value as T;
}

/** Read a lower-case code such as an advisor note; its meaning is looked up later. */
function note(value: unknown): string {
  if (typeof value !== 'string' || !PROBE_CODE.test(value)) invalid('note');
  return value as string;
}

/** Validate one rated model. */
function parseModel(value: unknown): AdvisedModel {
  const source = record(value, 'model');
  return {
    id: identifier(source['id'], 'model.id'), name: identifier(source['name'], 'model.name'), model: identifier(source['model'], 'model.model'),
    fit: oneOf(source['fit'], FIT_IDS, 'model.fit'), requiredMiB: count(source['requiredMiB'], 'model.requiredMiB'),
    context: source['context'] === null ? null : count(source['context'], 'model.context'),
    recommended: flag(source['recommended'], 'model.recommended'),
    installed: source['installed'] === null ? null : flag(source['installed'], 'model.installed'),
    license: identifier(source['license'], 'model.license'), notes: list(source['notes'], 'model.notes', note),
  };
}

/** Validate one slot of a suggested set: a backend that cannot serve the slot is foreign. */
function parsePresetSlot(value: unknown): PresetSlot {
  const source = record(value, 'preset.slot');
  const slot = oneOf(source['slot'], SLOT_IDS, 'preset.slot');
  return { slot, backend: oneOf<string>(source['backend'], slot === 'image' ? IMAGE_BACKENDS : TEXT_BACKENDS, 'preset.backend'),
    model: optionalIdentifier(source['model'], 'preset.model'), effort: optionalIdentifier(source['effort'], 'preset.effort') };
}

/** Validate the offers of one backend. A name too long for a slot cannot be assigned, so it is left out. */
function parseOffers(value: unknown): BackendOffers {
  const source = record(value, 'offers');
  const models = list(source['models'], 'offers.models', (item) => {
    const offer = record(item, 'offer');
    if (typeof offer['model'] !== 'string' || offer['model'] === '') invalid('offer.model');
    return { model: offer['model'] as string, efforts: list(offer['efforts'], 'offer.efforts', (effort) => identifier(effort, 'offer.effort')) };
  });
  return { backend: oneOf<string>(source['backend'], [...TEXT_BACKENDS, ...IMAGE_BACKENDS], 'offers.backend'),
    models: models.filter((offer) => offer.model.length <= 128) };
}

/** Validate an advice body; throws `invalid` for any missing or malformed field the panel uses. */
export function parseAdvice(value: unknown): ModelAdvice {
  const source = record(value, 'advice');
  const profile = record(source['profile'], 'profile');
  const state = oneOf(profile['state'], ['ready', 'missing', 'invalid'] as const, 'profile.state');
  const generatedAt = profile['generatedAt'] === null ? null : instant(profile['generatedAt'], 'profile.generatedAt');
  if ((state === 'ready') !== (generatedAt !== null)) invalid('profile');
  return {
    profile: { state, generatedAt, gpu: profile['gpu'] === null ? null : text(profile['gpu'], 'profile.gpu'),
      gpuFreeMiB: profile['gpuFreeMiB'] === null ? null : count(profile['gpuFreeMiB'], 'profile.gpuFreeMiB') },
    hostNotes: list(source['hostNotes'], 'hostNotes', note),
    text: list(source['text'], 'text', parseModel), image: list(source['image'], 'image', parseModel),
    presets: list(source['presets'], 'presets', (item) => {
      const preset = record(item, 'preset');
      return { name: oneOf(preset['name'], PRESET_IDS, 'preset.name'), available: flag(preset['available'], 'preset.available'),
        slots: list(preset['slots'], 'preset.slots', parsePresetSlot) };
    }),
    offers: list(source['offers'], 'offers', parseOffers),
  };
}

/** Validate the calls of one period. */
function parseUsage(value: unknown, field: string): CallUsage {
  const source = record(value, field);
  return { cap: count(source['cap'], `${field}.cap`), used: source['used'] === null ? null : count(source['used'], `${field}.used`) };
}

/** Validate one backend; a reason, a key state or a budget where none can exist is foreign. */
function parseBackend(value: unknown): BackendInfo {
  const source = record(value, 'backend');
  const state = oneOf(source['state'], BACKEND_STATES, 'backend.state');
  const code = source['code'] === null ? null : note(source['code']);
  if (code !== null && state !== 'unavailable' && state !== 'starting') invalid('backend.code');
  const key = source['key'] === null ? null : oneOf(source['key'], KEY_STATES, 'backend.key');
  const budget = source['budget'] === null ? null : (() => {
    const item = record(source['budget'], 'budget');
    return { daily: parseUsage(item['daily'], 'budget.daily'), monthly: parseUsage(item['monthly'], 'budget.monthly') };
  })();
  if (budget !== null && key === null) invalid('backend.budget');
  return { backend: oneOf<string>(source['backend'], [...TEXT_BACKENDS, ...IMAGE_BACKENDS], 'backend.backend'), state, code, key, budget };
}

/** Validate a backends body: every known backend, once each, returned in canonical order. */
export function parseBackends(value: unknown): BackendsReport {
  const source = record(value, 'backends');
  const gateway = oneOf(source['gateway'], GATEWAY_STATES, 'gateway');
  const backends = list(source['backends'], 'backends', parseBackend);
  const names: readonly string[] = [...TEXT_BACKENDS, ...IMAGE_BACKENDS];
  if (backends.length !== names.length || names.some((name) => !backends.some((entry) => entry.backend === name))) invalid('backends');
  // Keys and counts come from the gateway, so without its answer there can be none.
  if (gateway !== 'ready' && backends.some((entry) => entry.key !== null)) invalid('backend.key');
  return { gateway, backends: names.map((name) => backends.find((entry) => entry.backend === name)!) };
}

/** Read an https address for a link; any other scheme is foreign. */
function httpsUrl(value: unknown, field: string): string {
  if (typeof value !== 'string' || value.length > 2048 || !HTTPS_URL.test(value)) invalid(field);
  return value as string;
}

/** Validate one catalog model of the downloads route. */
function parseDownload(value: unknown): CatalogDownload {
  const source = record(value, 'download');
  const license = record(source['license'], 'download.license');
  const attribution = source['attribution'];
  if (typeof attribution !== 'string' || attribution.length > 1000) invalid('download.attribution');
  return {
    id: identifier(source['id'], 'download.id'), kind: oneOf(source['kind'], ['text', 'image'] as const, 'download.kind'),
    name: identifier(source['name'], 'download.name'), state: source['state'] === null ? null : oneOf(source['state'], FILE_STATES, 'download.state'),
    bytes: count(source['bytes'], 'download.bytes'),
    license: { id: identifier(license['id'], 'license.id'), class: oneOf(license['class'], LICENSE_CLASSES, 'license.class'), url: httpsUrl(license['url'], 'license.url') },
    attribution: attribution as string, notes: list(source['notes'], 'download.notes', note),
  };
}

/** Validate one download; a reason exists exactly for a failed one, and nobody receives more than the whole model. */
function parseJob(value: unknown): DownloadJob {
  const source = record(value, 'job');
  const job: DownloadJob = {
    id: identifier(source['id'], 'job.id'), model: identifier(source['model'], 'job.model'),
    state: oneOf(source['state'], ['running', 'completed', 'failed', 'cancelled'] as const, 'job.state'),
    receivedBytes: count(source['receivedBytes'], 'job.receivedBytes'), totalBytes: count(source['totalBytes'], 'job.totalBytes'),
    error: source['error'] === null ? null : note(source['error']),
  };
  if ((job.state === 'failed') !== (job.error !== null) || job.receivedBytes > job.totalBytes) invalid('job');
  return job;
}

/** Validate a downloads body; without an answer of the service nothing about files, space or a download can be known. */
export function parseDownloads(value: unknown): DownloadsReport {
  const source = record(value, 'downloads');
  const report: DownloadsReport = {
    service: oneOf(source['service'], DOWNLOAD_SERVICES, 'service'),
    freeBytes: source['freeBytes'] === null ? null : count(source['freeBytes'], 'freeBytes'),
    models: list(source['models'], 'models', parseDownload), job: source['job'] === null ? null : parseJob(source['job']),
  };
  if (report.service !== 'ready' && (report.freeBytes !== null || report.job !== null || report.models.some((model) => model.state !== null))) invalid('service');
  return report;
}

/** Validate one runtime with its version. */
function parseRuntimeVersion(value: unknown): RuntimeVersion {
  const source = record(value, 'change');
  return { runtime: oneOf(source['runtime'], RUNTIME_IDS, 'change.runtime'), version: identifier(source['version'], 'change.version') };
}

/** Validate a runtime status body. Members the page does not show are ignored, so the server can add some. */
export function parseRuntime(value: unknown): RuntimeReport {
  const source = record(value, 'runtime');
  const name = oneOf(source['runtime'], [...RUNTIME_IDS, 'none'] as const, 'runtime.runtime');
  const cost = source['estimatedCostUsd'];
  if (cost !== null && (typeof cost !== 'string' || !DOLLARS.test(cost))) invalid('runtime.estimatedCostUsd');
  const optionalInstant = (time: unknown, field: string) => time === null ? null : instant(time, field);
  const report: RuntimeReport = {
    runtime: name === 'none' ? null : name, version: optionalIdentifier(source['version'], 'runtime.version'),
    billing: source['billing'] === null ? null : oneOf(source['billing'], RUNTIME_BILLINGS, 'runtime.billing'),
    experimental: flag(source['experimental'], 'runtime.experimental'), state: oneOf(source['state'], RUNTIME_STATES, 'runtime.state'),
    reason: source['reason'] === null ? null : note(source['reason']),
    unavailableUntil: optionalInstant(source['unavailableUntil'], 'runtime.unavailableUntil'), estimatedCostUsd: cost as string | null,
    pausedUntil: source['suspension'] === null ? null : optionalInstant(record(source['suspension'], 'suspension')['until'], 'suspension.until'),
    lastChange: source['lastChange'] === null ? null : (() => {
      const change = record(source['lastChange'], 'change');
      return { from: change['from'] === null ? null : parseRuntimeVersion(change['from']), to: parseRuntimeVersion(change['to']),
        at: instant(change['at'], 'change.at') };
    })(),
  };
  // Every runtime is paid for in one of the two ways, and without a runtime there is nothing to pay.
  if ((report.runtime === null) !== (report.billing === null)) invalid('runtime.billing');
  return report;
}

/** Owner access to the model slots, shared by every screen that shows them. */
@Injectable({ providedIn: 'root' })
export class ModelsClient {
  private readonly fetcher = inject(LIBRARY_FETCH);
  // One in-flight bootstrap is shared so concurrent calls do not race to replace the cookie.
  private session: Promise<string> | undefined;

  /**
   * Read the four slots.
   *
   * @throws ModelsError `denied` after one session renewal, `unconfigured` when the installation has
   *         no owner, `unavailable` for outages and `invalid` for a payload that fails validation
   */
  async status(signal: AbortSignal): Promise<SlotStatus[]> {
    const reply = await this.send('GET', '/api/v1/models/status', null, signal);
    if (reply.status !== 200) throw this.failure(reply);
    return parseStatus(reply.body);
  }

  /**
   * Read the hardware advice and the offers of the backends.
   *
   * @throws ModelsError as {@link status}
   */
  async advice(signal: AbortSignal): Promise<ModelAdvice> {
    const reply = await this.send('GET', '/api/v1/models/advice', null, signal);
    if (reply.status !== 200) throw this.failure(reply);
    return parseAdvice(reply.body);
  }

  /**
   * Read the state, key and call budget of every backend. The server contacts no provider for it.
   *
   * @throws ModelsError as {@link status}
   */
  async backends(signal: AbortSignal): Promise<BackendsReport> {
    const reply = await this.send('GET', '/api/v1/models/backends', null, signal);
    if (reply.status !== 200) throw this.failure(reply);
    return parseBackends(reply.body);
  }

  /**
   * Read the state of the selected narration runtime. The server sends nothing to the runtime for it.
   *
   * @throws ModelsError as {@link status}
   */
  async runtime(signal: AbortSignal): Promise<RuntimeReport> {
    const reply = await this.send('GET', '/api/v1/runtime/status', null, signal);
    if (reply.status !== 200) throw this.failure(reply);
    return parseRuntime(reply.body);
  }

  /**
   * Save one slot. A class change that was not acknowledged comes back as `acknowledge` and stores
   * nothing; nothing is stored on any other non-`saved` outcome either.
   */
  async save(request: SlotRequest, signal: AbortSignal): Promise<SaveOutcome> {
    const reply = await this.send('PUT', '/api/v1/settings/models', requestBody(request), signal);
    if (reply.status === 200) return { kind: 'saved', slot: parseSlot(record(reply.body, 'reply')['slot']) };
    if (reply.status === 409) {
      const body = record(reply.body, 'conflict');
      if (body['code'] !== 'CLASS_ACKNOWLEDGEMENT_REQUIRED') throw this.failure(reply);
      return { kind: 'acknowledge', from: body['from'] === null ? null : classId(body['from'], 'from'), to: classId(body['to'], 'to') };
    }
    if ([400, 413, 422].includes(reply.status)) return { kind: 'refused', code: refusalCode(reply.body) };
    throw this.failure(reply);
  }

  /**
   * Probe the stored assignment of one slot and return the slot with its new result. With `live` the engine sends one
   * short request to a backend of {@link LIVE_TEST_BACKENDS}, which counts against its budget and may be billed.
   */
  async probe(slot: SlotId, signal: AbortSignal, live = false): Promise<ProbeOutcome> {
    const reply = await this.send('POST', '/api/v1/models/probe', JSON.stringify(live ? { slot, live } : { slot }), signal);
    if (reply.status === 200) return { kind: 'probed', slot: parseSlot(record(reply.body, 'reply')['slot']) };
    if ([400, 404, 413].includes(reply.status)) return { kind: 'refused', code: refusalCode(reply.body) };
    throw this.failure(reply);
  }

  /**
   * Read the catalog with the state of its files, and the running or last download.
   *
   * @throws ModelsError as {@link status}
   */
  async downloads(signal: AbortSignal): Promise<DownloadsReport> {
    const reply = await this.send('GET', '/api/v1/models/downloads', null, signal);
    if (reply.status !== 200) throw this.failure(reply);
    return parseDownloads(reply.body);
  }

  /**
   * Start the download of one catalog model.
   *
   * @param license the license ID that was shown to the owner and accepted
   */
  startDownload(model: string, license: string, signal: AbortSignal): Promise<DownloadOutcome> {
    return this.requestDownload('/api/v1/models/downloads', JSON.stringify({ model, license }), signal);
  }

  /** Ask the running download to stop; it ends shortly after. */
  cancelDownload(signal: AbortSignal): Promise<DownloadOutcome> {
    return this.requestDownload('/api/v1/models/downloads/cancel', '{}', signal);
  }

  /** A 503 of the route itself is a refusal with a code; one of the admission filter is a failure. */
  private async requestDownload(path: string, body: string, signal: AbortSignal): Promise<DownloadOutcome> {
    const reply = await this.send('POST', path, body, signal);
    if (reply.status === 202) return { kind: 'accepted', job: parseJob(record(reply.body, 'reply')['job']) };
    const code = refusalCode(reply.body);
    if ([400, 404, 409].includes(reply.status) || code === 'MODEL_DOWNLOAD_UNAVAILABLE') return { kind: 'refused', code };
    throw this.failure(reply);
  }

  /** Map a non-success reply to the failure category a screen can explain. */
  private failure(reply: Reply): ModelsError {
    if (reply.status === 403) return new ModelsError('denied', 'Local admission denied');
    if (reply.status === 503 && reply.body !== null && typeof reply.body === 'object'
      && (reply.body as { code?: unknown }).code === 'LOCAL_OWNER_UNCONFIGURED') return new ModelsError('unconfigured', 'Owner not configured');
    return new ModelsError('unavailable', `Model settings status ${reply.status}`);
  }

  /**
   * Perform one admitted request. A 403 may mean the session cookie expired or the server restarted,
   * so the session is bootstrapped again exactly once; a second denial is reported instead of looping.
   * A denied request was refused before it was processed, so repeating a write is safe.
   */
  private async send(method: string, path: string, body: string | null, signal: AbortSignal): Promise<Reply> {
    let reply = await this.exchange(method, path, body, await this.csrf(false, signal), signal);
    if (reply.status === 403) reply = await this.exchange(method, path, body, await this.csrf(true, signal), signal);
    return reply;
  }

  /** Bootstrap the HttpOnly session once, or again after a denial, and return its CSRF proof. */
  private csrf(renew: boolean, signal: AbortSignal): Promise<string> {
    if (renew || !this.session) {
      const attempt = this.exchange('GET', '/api/v1/session', null, null, signal).then(/** Only a 200 reply with a token proves the session. */ (reply) => {
        const token = reply.status === 200 && reply.body !== null && typeof reply.body === 'object' ? (reply.body as { csrfToken?: unknown }).csrfToken : undefined;
        if (typeof token !== 'string' || !/^[A-Za-z0-9_-]{16,128}$/.test(token)) throw this.failure(reply);
        return token;
      });
      // A failed bootstrap is forgotten so the next call can retry instead of inheriting it.
      attempt.catch(/** Reset on failure; the rejection still reaches this caller. */ () => {
        if (this.session === attempt) this.session = undefined;
      });
      this.session = attempt;
    }
    return this.session;
  }

  /** Issue one same-origin request and decode a JSON body; network failures become `unavailable`. */
  private async exchange(method: string, path: string, body: string | null, csrf: string | null, signal: AbortSignal): Promise<Reply> {
    const headers: Record<string, string> = { Accept: 'application/json' };
    if (body !== null) headers['Content-Type'] = 'application/json';
    if (csrf !== null && method !== 'GET') headers['X-CSRF-Token'] = csrf;
    let response: Response;
    try {
      response = await this.fetcher(path, { method, credentials: 'same-origin', cache: 'no-store', signal, headers, ...(body === null ? {} : { body }) });
    } catch {
      throw new ModelsError('unavailable', 'Model settings request failed');
    }
    let decoded: unknown = null;
    if ((response.headers.get('Content-Type') ?? '').toLowerCase().startsWith('application/json')) {
      try {
        decoded = await response.json();
      } catch {
        if (response.status === 200) throw new ModelsError('invalid', 'Model settings reply is not valid JSON');
      }
    } else if (response.status === 200) {
      throw new ModelsError('invalid', 'Model settings reply is not JSON');
    }
    return { status: response.status, body: decoded };
  }
}

/** A decoded reply; `body` is null when the reply carried no JSON. */
interface Reply {
  readonly status: number;
  readonly body: unknown;
}

/** Serialize a request as the closed object the API accepts; unset optional fields are omitted. */
export function requestBody(request: SlotRequest): string {
  const image = request.slot === 'image';
  const body: Record<string, unknown> = { slot: request.slot, backend: request.backend, model: request.model };
  if (!image) body['effort'] = request.effort;
  if (request.declaredClass !== null) body['declaredClass'] = request.declaredClass;
  if (request.fallbacks.length > 0) {
    body['fallbacks'] = request.fallbacks.map(/** Image entries carry no effort. */ (entry) => image
      ? { backend: entry.backend, model: entry.model } : { backend: entry.backend, model: entry.model, effort: entry.effort });
  }
  if (request.acknowledgeClass !== null) body['acknowledgeClass'] = request.acknowledgeClass;
  return JSON.stringify(body);
}

/** Read the fixed public code of an error body; anything else is the empty code, which maps to a generic message. */
function refusalCode(body: unknown): string {
  const code = body !== null && typeof body === 'object' ? (body as { code?: unknown }).code : undefined;
  return typeof code === 'string' && ERROR_CODE.test(code) ? code : '';
}
