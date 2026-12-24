/**
 * Localized wording of the Models panel: slot, class, billing, privacy, probe, advice and refusal text.
 *
 * Every stable code the model settings controllers can answer is a key of {@link ERRORS}; the
 * repository `localization` check fails when a controller code has no entry, so a new backend code
 * cannot reach the owner as a raw identifier. Unknown codes use one generic sentence. Backend and
 * model names are identifiers and are never translated here.
 */
import type { BillingCode, ClassId, FitId, ModelsFailure, PresetId, PrivacyCode, ProbeState, SlotId, SlotSource } from './models-client';

/** Refusal sentences keyed by the exact public code; keys are scanned by the repository check. */
const ERRORS: Readonly<Record<string, () => string>> = {
  LOCAL_ADMISSION_DENIED: () => $localize`:@@models.error.admissionDenied:This browser session is not allowed to change model settings. Reload the page and try again.`,
  MODEL_SETTINGS_STORAGE_UNAVAILABLE: () => $localize`:@@models.error.storageUnavailable:Model settings could not be read or saved. Nothing was changed; try again later.`,
  MODEL_SETTINGS_MALFORMED: () => $localize`:@@models.error.malformed:The assignment was not in a form the engine accepts. Check each field and try again.`,
  MODEL_SETTINGS_TOO_LARGE: () => $localize`:@@models.error.tooLarge:The assignment is too large. Nothing was saved.`,
  MODEL_SLOT_NOT_ASSIGNED: () => $localize`:@@models.error.slotNotAssigned:Assign a model to this slot before checking it.`,
  CLASS_ACKNOWLEDGEMENT_REQUIRED: () => $localize`:@@models.error.acknowledgementRequired:Changing the class of a slot needs your acknowledgement. Nothing was saved.`,
  SLOT_BACKEND_UNSUPPORTED: () => $localize`:@@models.error.backendUnsupported:This backend cannot serve this slot.`,
  SLOT_MODEL_INVALID: () => $localize`:@@models.error.modelInvalid:The model or the effort is not a valid identifier. Nothing was saved.`,
  SLOT_CLASS_DECLARATION_INVALID: () => $localize`:@@models.error.classDeclarationInvalid:A custom endpoint needs a declared class of local or metered, and no other backend takes one. Nothing was saved.`,
  FALLBACK_INVALID: () => $localize`:@@models.error.fallbackInvalid:A fallback is invalid or repeated, or there are more than four. Nothing was saved.`,
  FALLBACK_CLASS_CROSSING: () => $localize`:@@models.error.fallbackClassCrossing:A fallback must stay in the same class as the main assignment. Nothing was saved.`,
};

/**
 * @param code a public error code from the model settings API, or null
 * @returns a specific sentence for known codes, otherwise a safe generic sentence; never the raw code
 */
export function modelsErrorMessage(code: string | null): string {
  const known = code !== null && Object.hasOwn(ERRORS, code) ? ERRORS[code] : undefined;
  return known ? known() : $localize`:@@models.error.generic:The change was not accepted. Nothing was saved; check the fields and try again.`;
}

/** @returns the sentence for a failure to reach or read the model settings */
export function modelsFailureMessage(kind: ModelsFailure): string {
  switch (kind) {
    case 'denied': return $localize`:@@models.failure.denied:This browser session is not allowed to use model settings. Reload the page; only the installation owner can open them.`;
    case 'unconfigured': return $localize`:@@models.failure.unconfigured:This installation has no owner configured, so model settings are unavailable.`;
    case 'invalid': return $localize`:@@models.failure.invalid:The engine sent model settings in a form this page does not understand. Nothing was changed.`;
    default: return $localize`:@@models.failure.unavailable:Model settings could not be reached. Nothing was changed; try again.`;
  }
}

/** @returns the visible name of a slot */
export function slotLabel(slot: SlotId): string {
  switch (slot) {
    case 'text.light': return $localize`:@@models.slot.light:Light text`;
    case 'text.standard': return $localize`:@@models.slot.standard:Standard text`;
    case 'text.deliberate': return $localize`:@@models.slot.deliberate:Deliberate text`;
    default: return $localize`:@@models.slot.image:Images`;
  }
}

/** @returns where a slot's current assignment comes from */
export function sourceLabel(source: SlotSource): string {
  switch (source) {
    case 'settings': return $localize`:@@models.source.settings:Saved in settings`;
    case 'environment': return $localize`:@@models.source.environment:Set when the engine started`;
    default: return $localize`:@@models.source.unassigned:Not assigned`;
  }
}

/** @returns the class name, or the unknown label when the class cannot be established */
export function classLabel(value: ClassId | null): string {
  switch (value) {
    case 'local': return $localize`:@@models.class.local:Local`;
    case 'subscription': return $localize`:@@models.class.subscription:Subscription`;
    case 'metered': return $localize`:@@models.class.metered:Metered`;
    default: return $localize`:@@models.class.unknown:Not known`;
  }
}

/** @returns what the class costs the owner */
export function billingLabel(code: BillingCode): string {
  switch (code) {
    case 'free': return $localize`:@@models.billing.free:Free; uses your own hardware`;
    case 'plan': return $localize`:@@models.billing.plan:Counts against your plan limits`;
    default: return $localize`:@@models.billing.perUse:Billed per use by the vendor`;
  }
}

/** @returns who receives the prompts under the class */
export function privacyLabel(code: PrivacyCode): string {
  switch (code) {
    case 'this-machine': return $localize`:@@models.privacy.thisMachine:Prompts stay on this machine`;
    case 'runtime-vendor': return $localize`:@@models.privacy.runtimeVendor:Prompts leave this machine for the runtime vendor`;
    default: return $localize`:@@models.privacy.apiVendor:Prompts leave this machine for the API vendor`;
  }
}

/** @returns the outcome of the last readiness probe */
export function probeStateLabel(state: ProbeState): string {
  switch (state) {
    case 'ready': return $localize`:@@models.probe.ready:Ready`;
    case 'failed': return $localize`:@@models.probe.failed:Not ready`;
    case 'unreachable': return $localize`:@@models.probe.unreachable:Unreachable`;
    default: return $localize`:@@models.probe.notRun:Not checked yet`;
  }
}

/** Probe reason sentences keyed by the fixed code the backend stores. */
const PROBE_CODES: Readonly<Record<string, () => string>> = {
  'adapter-not-installed': () => $localize`:@@models.probe.code.adapterNotInstalled:No adapter for this backend is installed in this engine.`,
  'model-not-approved': () => $localize`:@@models.probe.code.modelNotApproved:This model is not on your approved list.`,
  'runtime-starting': () => $localize`:@@models.probe.code.runtimeStarting:The runtime is still starting.`,
  'runtime-unavailable': () => $localize`:@@models.probe.code.runtimeUnavailable:The runtime is unavailable.`,
  'runtime-stopped': () => $localize`:@@models.probe.code.runtimeStopped:The runtime is stopped.`,
  'model-not-listed': () => $localize`:@@models.probe.code.modelNotListed:The backend does not list this model. Use the name exactly as the backend lists it.`,
  'sign-in-required': () => $localize`:@@models.probe.code.signInRequired:The runtime needs your sign-in. Run ./start.sh --login in the project folder.`,
  'unsupported-auth': () => $localize`:@@models.probe.code.unsupportedAuth:The runtime is signed in with a method the engine does not accept. Run ./start.sh --login again.`,
  'runtime-unreachable': () => $localize`:@@models.probe.code.runtimeUnreachable:The runtime or the model server does not answer.`,
  'model-server-starting': () => $localize`:@@models.probe.code.modelServerStarting:The model server is still starting.`,
  'probe-error': () => $localize`:@@models.probe.code.probeError:The check could not finish.`,
};

/** @returns the sentence for a probe reason code; unknown codes get a generic sentence, never the raw code */
export function probeCodeMessage(code: string): string {
  const known = Object.hasOwn(PROBE_CODES, code) ? PROBE_CODES[code] : undefined;
  return known ? known() : $localize`:@@models.probe.code.unknown:The check failed for a reason this page does not know.`;
}

/** @returns where a catalog model runs on this computer */
export function fitLabel(fit: FitId): string {
  switch (fit) {
    case 'gpu': return $localize`:@@models.advice.fit.gpu:Fits in the GPU memory`;
    case 'cpu': return $localize`:@@models.advice.fit.cpu:Runs on the processor only`;
    default: return $localize`:@@models.advice.fit.tooLarge:Too large for this computer`;
  }
}

/** @returns whether the local server has the model, with the command that fetches one it lacks */
export function installedLabel(installed: boolean | null, id: string): string {
  if (installed === null) return $localize`:@@models.advice.installed.unknown:The local server is not running, so installed files are not known.`;
  return installed ? $localize`:@@models.advice.installed.yes:Installed`
    : $localize`:@@models.advice.installed.no:Not installed. Fetch it with ./start.sh --models fetch ${id}:id:.`;
}

/** @returns the name of a suggested set */
export function presetLabel(preset: PresetId): string {
  switch (preset) {
    case 'local-only': return $localize`:@@models.advice.preset.localOnly:Everything on this computer`;
    case 'hybrid': return $localize`:@@models.advice.preset.hybrid:Local, with the runtime for deliberate text`;
    default: return $localize`:@@models.advice.preset.cloudFirst:Text on the runtime`;
  }
}

/** Advice sentences keyed by the note code of the hardware advisor. */
const ADVICE_NOTES: Readonly<Record<string, () => string>> = {
  'no-gpu': () => $localize`:@@models.advice.note.noGpu:No usable NVIDIA GPU was found.`,
  'gpu-tool-failed': () => $localize`:@@models.advice.note.gpuToolFailed:The NVIDIA driver tool returned an error.`,
  'container-gpu-unverified': () => $localize`:@@models.advice.note.containerGpuUnverified:GPU access from a container was not tested. Run ./start.sh --models profile --gpu-check.`,
  'container-gpu-not-visible': () => $localize`:@@models.advice.note.containerGpuNotVisible:Containers cannot see the GPU, so local models cannot use it.`,
  'context-reduced': () => $localize`:@@models.advice.note.contextReduced:The context is shorter than the default of the model.`,
  'cpu-only-slow': () => $localize`:@@models.advice.note.cpuOnlySlow:Expect slow answers on the processor.`,
  'exceeds-vram': () => $localize`:@@models.advice.note.exceedsVram:Needs more GPU memory than is free.`,
  'exceeds-memory': () => $localize`:@@models.advice.note.exceedsMemory:Needs more memory than containers can use.`,
  'estimate-only': () => $localize`:@@models.advice.note.estimateOnly:Estimated size, not measured.`,
  'hash-unverified': () => $localize`:@@models.advice.note.hashUnverified:The project has not checked the digest of this file from a download.`,
  'license-confirmation': () => $localize`:@@models.advice.note.licenseConfirmation:You must accept the license before the download.`,
  'license-restricted': () => $localize`:@@models.advice.note.licenseRestricted:The license has extra limits, such as no commercial use. Read it first.`,
  'italian-unconfirmed': () => $localize`:@@models.advice.note.italianUnconfirmed:Italian support is not confirmed.`,
  'nsfw-capable': () => $localize`:@@models.advice.note.nsfwCapable:Can produce explicit content; safe defaults apply.`,
  'single-memory-module': () => $localize`:@@models.advice.note.singleMemoryModule:One memory module is installed, so models on the processor run slower.`,
};

/** @returns the sentence for an advisor note; an unknown code gets a generic sentence, never the raw code */
export function adviceNote(code: string): string {
  const known = Object.hasOwn(ADVICE_NOTES, code) ? ADVICE_NOTES[code] : undefined;
  return known ? known() : $localize`:@@models.advice.note.unknown:The advisor added a note this page does not know.`;
}
