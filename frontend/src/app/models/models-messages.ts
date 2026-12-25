/**
 * Localized wording of the Models and Runtime sections of Settings: slot, class, billing, privacy, probe, key, advice,
 * download, runtime and refusal text.
 *
 * Every stable code the model settings controllers can answer is a key of {@link ERRORS}; the
 * repository `localization` check fails when a controller code has no entry, so a new backend code
 * cannot reach the owner as a raw identifier. Unknown codes use one generic sentence. Backend and
 * model names are identifiers and are never translated here.
 */
import {
  BillingCode, ClassId, FileState, FitId, GatewayState, KeyState, LicenseClass, ModelsFailure, PresetId, PrivacyCode, ProbeState,
  RUNTIME_IDS, RuntimeBilling, RuntimeState, SlotId, SlotSource,
} from './models-client';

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
  MODEL_DOWNLOAD_INVALID: () => $localize`:@@models.error.downloadInvalid:The engine did not accept the download request. Reload the page and try again.`,
  MODEL_DOWNLOAD_UNKNOWN_MODEL: () => $localize`:@@models.error.downloadUnknown:This model is not in the catalog of the download service. Nothing was downloaded.`,
  MODEL_DOWNLOAD_LICENSE_CHANGED: () => $localize`:@@models.error.downloadLicense:The license of this model is not the one shown here. Nothing was downloaded. Reload the page and read it again.`,
  MODEL_DOWNLOAD_BUSY: () => $localize`:@@models.error.downloadBusy:Another download is running. Wait for it or cancel it first.`,
  MODEL_DOWNLOAD_INSTALLED: () => $localize`:@@models.error.downloadInstalled:This model is already installed.`,
  MODEL_DOWNLOAD_FILE_CONFLICT: () => $localize`:@@models.error.downloadConflict:Another file in the model folder has the name of one of its files. Move or rename that file, then try again.`,
  MODEL_DOWNLOAD_NOT_RUNNING: () => $localize`:@@models.error.downloadNotRunning:No download is running.`,
  MODEL_DOWNLOAD_UNAVAILABLE: () => $localize`:@@models.error.downloadUnavailable:The download service did not answer. Read the list again to see whether the request arrived.`,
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

/** The model replied, but the engine cannot use the reply; several codes say why. */
const outputInvalid = (): string => $localize`:@@models.probe.code.outputInvalid:The model answered, but not in the required form.`;
/** A live test ended without a reply, so nobody knows whether the provider did the work. */
const noAnswer = (): string => $localize`:@@models.probe.code.noAnswer:No answer arrived, so the result is not known. The request may still be billed.`;

/** The runtime cannot be reached, or stopped answering in the middle of an exchange. */
const runtimeSilent = (): string => $localize`:@@runtime.reason.unreachable:The runtime does not answer. Run ./start.sh --logs to see why.`;
/** The end of work that an earlier task or an earlier start began is not confirmed yet. */
const earlierWork = (): string => $localize`:@@runtime.reason.earlierWork:The engine is waiting for earlier work of the runtime to end.`;
/** The runtime answered outside the protocol the engine was written for. */
const badAnswer = (): string => $localize`:@@runtime.reason.protocol:The runtime gave an answer the engine does not accept.`;

/** Why a narration runtime is unavailable, keyed by the fixed codes of both adapters. */
const RUNTIME_REASONS: Readonly<Record<string, () => string>> = {
  'sign-in-required': () => $localize`:@@models.probe.code.signInRequired:The runtime needs your sign-in. Run ./start.sh --login in the project folder.`,
  'unsupported-auth': () => $localize`:@@models.probe.code.unsupportedAuth:The runtime is signed in with a method the engine does not accept. Run ./start.sh --login again.`,
  'sign-in-unknown': () => $localize`:@@runtime.reason.signInUnknown:The runtime could not check your sign-in.`,
  'unsupported-runtime-version': () => $localize`:@@runtime.reason.version:The runtime has a version this engine does not support.`,
  'auth-mode-mismatch': () => $localize`:@@runtime.reason.billingMode:The engine and the runtime are set to different billing. Restart with ./start.sh.`,
  'runtime-guard-refused': () => $localize`:@@runtime.reason.guard:The runtime found credentials or files it does not accept, so it refused to work. Run ./start.sh --logs for details, then restart.`,
  'account-usage-limit': () => $localize`:@@runtime.reason.usageLimit:The account has reached its usage limit.`,
  'billing-action-required': () => $localize`:@@runtime.reason.billing:The engine stopped using the runtime so that nothing extra is billed. Check the billing of your account, then restart.`,
  'account-action-required': () => $localize`:@@runtime.reason.account:The account needs your attention. Check it with the provider, then sign in again or restart.`,
  'adapter-failure': () => $localize`:@@runtime.reason.internal:The engine had an internal error and no longer uses the runtime. Restart the engine.`,
  'reconciliation-pending': earlierWork,
  'runtime-busy': earlierWork,
  'runtime-unreachable': runtimeSilent,
  'runtime-launch': runtimeSilent,
  'runtime-timeout': runtimeSilent,
  'connection-lost': runtimeSilent,
  'handshake-timeout': runtimeSilent,
  'handshake-eof': runtimeSilent,
  'handshake-failed': badAnswer,
  'invalid-initialize': badAnswer,
  'invalid-account': badAnswer,
  'invalid-catalog': badAnswer,
  'frame-invalid': badAnswer,
  'frame-too-large': badAnswer,
  'status-invalid': badAnswer,
  'request-refused': badAnswer,
};

/** Probe reason sentences keyed by the fixed code the backend stores; two codes mean something else for other backends. */
const PROBE_CODES: Readonly<Record<string, () => string>> = {
  ...RUNTIME_REASONS,
  'adapter-not-installed': () => $localize`:@@models.probe.code.adapterNotInstalled:No adapter for this backend is installed in this engine.`,
  'model-not-approved': () => $localize`:@@models.probe.code.modelNotApproved:This model is not on your approved list.`,
  'runtime-starting': () => $localize`:@@models.probe.code.runtimeStarting:The runtime is still starting.`,
  'runtime-unavailable': () => $localize`:@@models.probe.code.runtimeUnavailable:The runtime is unavailable.`,
  'runtime-stopped': () => $localize`:@@models.probe.code.runtimeStopped:The runtime is stopped.`,
  'model-not-listed': () => $localize`:@@models.probe.code.modelNotListed:The backend does not list this model. Use the name exactly as the backend lists it.`,
  'runtime-unreachable': () => $localize`:@@models.probe.code.runtimeUnreachable:The runtime or the model server does not answer.`,
  'model-server-starting': () => $localize`:@@models.probe.code.modelServerStarting:The model server is still starting.`,
  'model-unknown': () => $localize`:@@models.probe.code.modelUnknown:The provider does not know this model.`,
  'model-lacks-structured-output': () => $localize`:@@models.probe.code.structuredOutput:This model cannot give the structured answers the engine needs.`,
  'effort-not-supported': () => $localize`:@@models.probe.code.effort:This model does not accept this effort.`,
  'destination-not-configured': () => $localize`:@@models.probe.code.destinationNotConfigured:This backend is not set up. See Keys and budgets on this page.`,
  'destination-protocol-mismatch': () => $localize`:@@models.probe.code.destinationMismatch:The gateway settings for this backend are wrong.`,
  'key-missing': () => $localize`:@@models.probe.code.keyMissing:The key for this backend is missing or unreadable.`,
  'key-rejected': () => $localize`:@@models.probe.code.keyRejected:The provider refused the key.`,
  'gateway-unreachable': () => $localize`:@@models.probe.code.gatewayUnreachable:The gateway for hosted models does not answer.`,
  'gateway-busy': () => $localize`:@@models.probe.code.gatewayBusy:The gateway is busy. Try again shortly.`,
  'provider-unreachable': () => $localize`:@@models.probe.code.providerUnreachable:The service behind this backend does not answer.`,
  'provider-error': () => $localize`:@@models.probe.code.providerError:The service behind this backend answered with an error.`,
  'provider-rate-limited': () => $localize`:@@models.probe.code.providerLimited:The provider is limiting requests, or your credit or spending limit is used up.`,
  'provider-refused': () => $localize`:@@models.probe.code.providerRefused:The model refused the test request.`,
  'catalog-malformed': () => $localize`:@@models.probe.code.catalogMalformed:The model list of this service could not be read.`,
  'response-refused': () => $localize`:@@models.probe.code.responseRefused:The gateway refused the answer of the provider.`,
  'turn-rejected': () => $localize`:@@models.probe.code.requestRejected:The provider rejected the request. Check the model and the effort.`,
  'budget-exhausted-daily': () => $localize`:@@models.probe.code.budgetDaily:The call limit of today is used up.`,
  'budget-exhausted-monthly': () => $localize`:@@models.probe.code.budgetMonthly:The call limit of this month is used up.`,
  'budget-unavailable': () => $localize`:@@models.probe.code.budgetUnavailable:The call counts cannot be read, so calls with a limit are refused.`,
  'image-server-busy': () => $localize`:@@models.probe.code.imageServerBusy:The image server is busy with other work.`,
  'live-reply-invalid': outputInvalid,
  'malformed-completion': outputInvalid,
  'output-truncated': outputInvalid,
  'empty-output': outputInvalid,
  'unexpected-finish': outputInvalid,
  'tool-call-refused': outputInvalid,
  'connection-lost': noAnswer,
  timeout: noAnswer,
  'probe-error': () => $localize`:@@models.probe.code.probeError:The check could not finish.`,
};

/**
 * @param backend the probed backend; a narration runtime explains its codes in its own words
 * @returns the sentence for a probe reason code; unknown codes get a generic sentence, never the raw code
 */
export function probeCodeMessage(code: string, backend: string | null = null): string {
  const runtime = RUNTIME_IDS.some((id) => id === backend) && Object.hasOwn(RUNTIME_REASONS, code);
  const known = runtime ? RUNTIME_REASONS[code] : Object.hasOwn(PROBE_CODES, code) ? PROBE_CODES[code] : undefined;
  return known ? known() : $localize`:@@models.probe.code.unknown:The check failed for a reason this page does not know.`;
}

/** @returns the state of the narration runtime, with the reason when it cannot work; never the raw code */
export function runtimeStateMessage(state: RuntimeState, reason: string | null): string {
  switch (state) {
    case 'ready': return $localize`:@@models.probe.ready:Ready`;
    case 'starting': return PROBE_CODES['runtime-starting']();
    case 'stopping':
    case 'stopped': return PROBE_CODES['runtime-stopped']();
    default: {
      const known = reason !== null && Object.hasOwn(RUNTIME_REASONS, reason) ? RUNTIME_REASONS[reason] : undefined;
      return known ? known() : $localize`:@@runtime.reason.unknown:The runtime is unavailable for a reason this page does not know.`;
    }
  }
}

/** @returns who bills for the narration runtime */
export function runtimeBillingLabel(billing: RuntimeBilling): string {
  return billing === 'subscription' ? $localize`:@@runtime.billing.subscription:Your plan, with its limits`
    : $localize`:@@runtime.billing.apiKey:API key; every task is billed`;
}

/** @returns whether the hosted services can be used in this start */
export function gatewayText(state: GatewayState): string {
  switch (state) {
    case 'ready': return $localize`:@@models.keys.gatewayReady:The gateway for hosted models is running.`;
    case 'unreachable': return $localize`:@@models.keys.gatewayDown:The gateway for hosted models does not answer.`;
    default: return $localize`:@@models.keys.gatewayOff:The gateway for hosted models is not part of this start.`;
  }
}

/** @returns the key state of a service the gateway answered for; null means the gateway has no such service */
export function keyLabel(key: KeyState | null): string {
  switch (key) {
    case 'ready': return $localize`:@@models.keys.ready:Key loaded`;
    case 'missing': return $localize`:@@models.keys.missing:Key missing or unreadable`;
    case 'none': return $localize`:@@models.keys.none:No key needed`;
    default: return $localize`:@@models.keys.notConfigured:Not set up`;
  }
}

/** @returns where a catalog model runs on this computer */
export function fitLabel(fit: FitId): string {
  switch (fit) {
    case 'gpu': return $localize`:@@models.advice.fit.gpu:Fits in the GPU memory`;
    case 'cpu': return $localize`:@@models.advice.fit.cpu:Runs on the processor only`;
    default: return $localize`:@@models.advice.fit.tooLarge:Too large for this computer`;
  }
}

/** @returns whether the local server has the model, with both ways to get one it lacks */
export function installedLabel(installed: boolean | null, id: string): string {
  if (installed === null) return $localize`:@@models.advice.installed.unknown:The local server is not running, so installed files are not known.`;
  return installed ? $localize`:@@models.advice.installed.yes:Installed`
    : $localize`:@@models.advice.installed.no:Not installed. Download it below or with ./start.sh --models fetch ${id}:id:.`;
}

/** @returns whether the files of a model are there; null means that the download service does not know the model */
export function fileStateLabel(state: FileState | null): string {
  switch (state) {
    case 'installed': return $localize`:@@models.advice.installed.yes:Installed`;
    case 'missing': return $localize`:@@models.downloads.missing:Not installed`;
    case 'incomplete': return $localize`:@@models.downloads.incomplete:Some of its files are missing`;
    case 'conflict': return $localize`:@@models.downloads.conflict:Cannot be downloaded: another file in the model folder has the name of one of its files`;
    default: return $localize`:@@models.downloads.notOffered:The download service does not know this model`;
  }
}

/** @returns how far the license of a model limits its use */
export function licenseClassLabel(value: LicenseClass): string {
  switch (value) {
    case 'permissive': return $localize`:@@models.downloads.licensePermissive:The license allows commercial use.`;
    case 'use-restricted': return $localize`:@@models.downloads.licenseUse:The license forbids some uses. Read it first.`;
    case 'restricted': return $localize`:@@models.advice.note.licenseRestricted:The license has extra limits, such as no commercial use. Read it first.`;
    default: return $localize`:@@models.downloads.licenseUnknown:The project does not know the terms of this license. Read it first.`;
  }
}

/** The file that arrived is not the pinned one; its size or its digest can show it. */
const wrongFile = (): string => $localize`:@@models.downloads.failure.wrongFile:The file was not the one the catalog describes, so it was not installed.`;

/** Reasons of a failed download, keyed by the fixed code of the download service. */
const DOWNLOAD_FAILURES: Readonly<Record<string, () => string>> = {
  'source-refused': () => $localize`:@@models.downloads.failure.refused:The source refused the download. Some sources ask for a sign-in, which this page cannot do.`,
  'source-unreachable': () => $localize`:@@models.downloads.failure.unreachable:The source did not answer, or the connection was lost.`,
  'size-mismatch': wrongFile,
  'digest-mismatch': wrongFile,
  'file-conflict': () => $localize`:@@models.downloads.failure.conflict:Another file with the same name appeared in the model folder.`,
  'no-space': () => $localize`:@@models.downloads.failure.space:The disk was full.`,
  'directory-failure': () => $localize`:@@models.downloads.failure.folder:The model folder could not be read or written.`,
  'internal-error': () => $localize`:@@models.downloads.failure.internal:The download service had an internal error.`,
};

/** @returns why a download failed; an unknown code gets a generic sentence, never the raw code */
export function downloadFailure(code: string | null): string {
  const known = code !== null && Object.hasOwn(DOWNLOAD_FAILURES, code) ? DOWNLOAD_FAILURES[code] : undefined;
  return known ? known() : $localize`:@@models.downloads.failure.unknown:The reason is one this page does not know.`;
}

/** @returns the name of a suggested set */
export function presetLabel(preset: PresetId): string {
  switch (preset) {
    case 'local-only': return $localize`:@@models.advice.preset.localOnly:Everything on this computer`;
    case 'hybrid': return $localize`:@@models.advice.preset.hybrid:Local, with the runtime for deliberate text`;
    default: return $localize`:@@models.advice.preset.cloudFirst:Text on the runtime`;
  }
}

/** Sentences keyed by the note codes of the hardware advisor and by the content notes of the model catalog. */
const ADVICE_NOTES: Readonly<Record<string, () => string>> = {
  'style-anime': () => $localize`:@@models.advice.note.styleAnime:Draws in an anime or illustrated style.`,
  'style-photorealistic': () => $localize`:@@models.advice.note.stylePhotorealistic:Makes pictures that look like photographs.`,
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
  'third-party-quantization': () => $localize`:@@models.advice.note.thirdParty:Converted by a third party, not by the publisher of the model.`,
  'sign-in-may-be-required': () => $localize`:@@models.advice.note.signIn:The source may ask for a sign-in, and then the download fails.`,
  'monetized-use-forbidden': () => $localize`:@@models.advice.note.monetized:Use in paid services is not allowed.`,
};

/** @returns the sentence for a note about a model or this computer; an unknown code gets a generic one, never the raw code */
export function adviceNote(code: string): string {
  const known = Object.hasOwn(ADVICE_NOTES, code) ? ADVICE_NOTES[code] : undefined;
  return known ? known() : $localize`:@@models.advice.note.unknown:The advisor added a note this page does not know.`;
}
