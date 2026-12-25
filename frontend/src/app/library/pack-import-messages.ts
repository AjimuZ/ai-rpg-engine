/**
 * Localized explanations for adventure files (P16.2-E): one sentence for every stable error code of the import and export
 * routes, and one for every way a request can fail without a code.
 *
 * `python tools/repository_checks/checks.py localization` fails when a code of the two controllers has no entry here.
 */
import { languageName } from '../campaign/campaign-messages';
import { PackDiagnostic, PackFileError } from './pack-import-client';

/** What the player was doing when a request failed; it decides the advice when the engine gave no reason. */
export type PackFileAction = 'open' | 'check' | 'confirm' | 'discard' | 'download';

const ERRORS: Readonly<Record<string, () => string>> = {
  IMPORT_INPUT_INVALID: () => $localize`:@@library.error.importInput:The engine did not accept this request. Reload the page and choose the file again.`,
  IMPORT_DESTINATION_UNAVAILABLE: () => $localize`:@@library.error.importDestination:The chosen adventure is no longer available. Choose where to add the file and check it again.`,
  IMPORT_EXPIRED: () => $localize`:@@library.importExpired:This check has expired. Choose the file again.`,
  IMPORT_CHANGED: () => $localize`:@@library.error.importChanged:Another file was checked after this one. Choose the file again.`,
  IMPORT_TOO_LARGE: () => $localize`:@@library.error.importTooLarge:The file is larger than this installation accepts.`,
  IMPORT_REFUSED: () => $localize`:@@library.importBlocked:This file cannot be imported.`,
  IMPORT_BUSY: () => $localize`:@@library.importBusy:Another import or download is running. Try again in a moment.`,
  IMPORT_STORAGE_UNAVAILABLE: () => $localize`:@@library.error.importStorage:The engine could not read or save its data. You can try again; an interrupted import may leave an incomplete new adventure in your library.`,
  ZIP_REQUIRED: () => $localize`:@@library.error.zipRequired:Only a .zip file can be checked.`,
  EXPORT_INPUT_INVALID: () => $localize`:@@library.error.exportInput:The engine did not accept this download request. Reload the page and try again.`,
  EXPORT_SCOPE_UNAVAILABLE: () => $localize`:@@library.error.exportScope:This adventure or playthrough is no longer available. Reload the page.`,
  EXPORT_REFUSED: () => $localize`:@@library.error.exportRefused:This download cannot be made: a stored file did not pass its check, or the content is larger than a download may be.`,
  EXPORT_BUSY: () => $localize`:@@library.importBusy:Another import or download is running. Try again in a moment.`,
  EXPORT_STORAGE_UNAVAILABLE: () => $localize`:@@library.error.exportStorage:The engine could not read its data. Nothing was changed. Try again.`,
  LOCAL_ADMISSION_DENIED: () => $localize`:@@saved.denied:This browser session was not admitted. Reload the page to try again.`,
  LOCAL_CAPACITY_EXCEEDED: () => $localize`:@@library.error.capacity:The engine is answering too many requests. Try again in a moment.`,
  LOCAL_OWNER_UNCONFIGURED: () => $localize`:@@saved.unconfigured:The local owner is not configured, so saved adventures cannot be read.`,
};

/** Explain a failed request in the interface language; it never shows a code or a diagnostic of the engine. */
export function packFileMessage(error: unknown, action: PackFileAction): string {
  if (error instanceof PackFileError) {
    if (error.code !== null && Object.hasOwn(ERRORS, error.code)) return ERRORS[error.code]();
    if (error.kind === 'denied') return ERRORS['LOCAL_ADMISSION_DENIED']();
    if (error.kind === 'unconfigured') return ERRORS['LOCAL_OWNER_UNCONFIGURED']();
    if (error.kind === 'invalid') return $localize`:@@library.error.reply:The engine sent a reply this page cannot verify, so it was not used.`;
  }
  switch (action) {
    case 'open': return $localize`:@@library.error.openFailed:Importing is unavailable right now.`;
    case 'check': return $localize`:@@library.error.checkFailed:The file could not be checked. Nothing was added. Try again.`;
    case 'confirm': return $localize`:@@library.importFailed:The import could not be completed. Try again: an import that already finished is not repeated.`;
    case 'discard': return $localize`:@@library.error.discardFailed:The engine did not confirm that it forgot the file. Nothing was added, and the check expires on its own.`;
    default: return $localize`:@@library.error.downloadFailed:The download could not be completed. Try again.`;
  }
}

/** Name the place of a note or problem inside the file; the archive itself has no line. */
export function placeText(diagnostic: PackDiagnostic): string {
  return diagnostic.file === '' ? '' : $localize`:@@library.importAt:${diagnostic.file}:file:, line ${diagnostic.line}:line:`;
}

/** Name the languages of a pack, source language first; a locale this interface has no name for stays literal. */
export function languagesText(source: 'en' | 'it', overlays: readonly string[]): string {
  return [source, ...overlays.filter((locale) => locale !== source)]
    .map((locale) => locale === 'en' || locale === 'it' ? languageName(locale) : locale).join(', ');
}

/** Say what an import does with one pack. */
export function standingText(standing: 'NEW' | 'INSTALLED' | 'CONFLICT'): string {
  switch (standing) {
    case 'NEW': return $localize`:@@library.importStandingNew:It will be added.`;
    case 'INSTALLED': return $localize`:@@library.importInstalled:Already in this adventure; it will be reused.`;
    default: return $localize`:@@library.importStandingConflict:This adventure already has this version with different files.`;
  }
}

/** Format a size in the unit a reader expects, with the number format of the interface language. */
export function sizeText(bytes: number, locale: string): string {
  const [value, unit] = bytes >= 1048576 ? [bytes / 1048576, 'megabyte'] : [Math.max(1, Math.round(bytes / 1024)), 'kilobyte'];
  return new Intl.NumberFormat(locale, { style: 'unit', unit, maximumFractionDigits: 1 }).format(value);
}
