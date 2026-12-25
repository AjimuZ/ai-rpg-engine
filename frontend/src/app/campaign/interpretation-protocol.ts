/**
 * Wire contract of `/api/v1/campaigns/{id}/interpretations` (P08.8-E, docs/13 "P08.8 interpretation of typed words"): strict parsing of
 * what became of the player's words. A reply for another playthrough or request, an unknown status, a missing or extra field or an
 * inconsistent combination is refused whole. A proposed command becomes a choice of the actions list, so the page never sends or shows
 * a payload it does not know.
 */
import { CampaignProtocolError } from './campaign-protocol';
import { ActionChoice } from './exploration-actions';

/** The reading of an earlier question that the player chose. */
export interface ChosenReading { readonly interpretationId: string; readonly readingId: string }
/** Words to interpret at the shown revision; an equal request under the same identity returns the same interpretation. */
export interface InterpretationRequest {
  readonly requestId: string;
  readonly expectedRevision: number;
  readonly text: string;
  readonly reading: ChosenReading | null;
}
/** One answer the player can give to a question; its label is written by the runtime and is shown as plain text only. */
export interface IntentReading { readonly readingId: string; readonly label: string }

/** What became of the words. A `choice` is null when the engine proposed something this page does not know. */
export type Interpretation = { readonly baseRevision: number; readonly locale: 'en' | 'it' } & (
  | { readonly status: 'pending' | 'cancelled' | 'stale' }
  | { readonly status: 'proposed'; readonly choice: ActionChoice | null }
  | { readonly status: 'clarification'; readonly question: string; readonly readings: readonly IntentReading[] }
  /** `refused` has the code a submission would get; the others have a fixed word. */
  | { readonly status: 'declined' | 'refused' | 'failed'; readonly reason: string });

const MAX_READINGS = 4;
const READING_ID = /^[a-z][a-z0-9-]{0,31}$/;
const REASON = /^[a-z][a-z-]{1,39}$/;
const REFUSAL = /^COMMAND_[A-Z_]{2,55}$/;

function invalid(field: string): never { throw new CampaignProtocolError('invalid', `Invalid interpretation field: ${field}`); }

/** An object with exactly the named keys. */
function exact(value: unknown, keys: readonly string[], field: string): Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) invalid(field);
  if (Object.keys(value as object).sort().join(',') !== [...keys].sort().join(',')) invalid(field);
  return value as Record<string, unknown>;
}

/** Text with something to read in it, at most `longest` UTF-16 units. */
function shown(value: unknown, longest: number, field: string): string {
  return typeof value === 'string' && value.trim() !== '' && value.length <= longest ? value : invalid(field);
}

/**
 * The proposed command as a choice of the actions list, or null for a type or payload the page does not know. Whether the list offers
 * the choice is decided by `resolveAction`, as for a pressed row.
 */
export function proposedChoice(commandType: unknown, payload: Readonly<Record<string, unknown>>): ActionChoice | null {
  const holds = (...keys: string[]) => Object.keys(payload).sort().join(',') === keys.sort().join(',');
  const { destinationId, seconds, recipientActorId, text, abilityId, targetActorIds } = payload;
  if (commandType === 'MOVE' && holds('destinationId') && typeof destinationId === 'string') return { kind: 'travel', destinationId };
  if (commandType === 'WAIT' && holds('seconds') && typeof seconds === 'number') return { kind: 'wait', seconds };
  if (commandType === 'SPEAK' && holds('recipientActorId', 'text') && typeof recipientActorId === 'string' && typeof text === 'string') {
    return { kind: 'say', recipientActorId, text };
  }
  if (commandType === 'USE_ABILITY' && holds('abilityId', 'targetActorIds') && typeof abilityId === 'string' && Array.isArray(targetActorIds)
    && targetActorIds.every((id): id is string => typeof id === 'string')) return { kind: 'ability', abilityId, targetActorIds };
  return null;
}

/**
 * Validate an interpretation against the route's campaign and the page's request.
 *
 * @throws CampaignProtocolError `invalid` for another scope or request, an unknown status, a missing or extra field, or a command, a
 *   question or a reason that does not belong to the status
 */
export function parseInterpretation(value: unknown, campaignId: string, requestId: string): Interpretation {
  const source = exact(value, ['requestId', 'campaignId', 'baseRevision', 'status', 'reason', 'command', 'clarification', 'locale'], 'interpretation');
  const { status, reason, baseRevision, locale } = source;
  if (source['campaignId'] !== campaignId || source['requestId'] !== requestId) invalid('scope');
  if (typeof baseRevision !== 'number' || !Number.isSafeInteger(baseRevision) || baseRevision < 0) invalid('baseRevision');
  if (locale !== 'en' && locale !== 'it') invalid('locale');
  const base = { baseRevision: baseRevision as number, locale: locale as 'en' | 'it' };
  if ((source['command'] !== null) !== (status === 'proposed')) invalid('command');
  if ((source['clarification'] !== null) !== (status === 'clarification')) invalid('clarification');
  if ((reason !== null) !== (status === 'declined' || status === 'refused' || status === 'failed')) invalid('reason');
  switch (status) {
    case 'pending': case 'cancelled': case 'stale': return { ...base, status };
    case 'proposed': {
      const command = exact(source['command'], ['commandType', 'payload'], 'command');
      const payload = command['payload'];
      if (typeof payload !== 'object' || payload === null || Array.isArray(payload)) invalid('payload');
      return { ...base, status, choice: proposedChoice(command['commandType'], payload as Record<string, unknown>) };
    }
    case 'clarification': {
      const asked = exact(source['clarification'], ['question', 'readings'], 'clarification');
      const entries = asked['readings'];
      if (!Array.isArray(entries) || entries.length < 2 || entries.length > MAX_READINGS) invalid('readings');
      const readings = (entries as unknown[]).map((entry): IntentReading => {
        const reading = exact(entry, ['readingId', 'label'], 'reading');
        const readingId = shown(reading['readingId'], 32, 'readingId');
        if (!READING_ID.test(readingId)) invalid('readingId');
        return { readingId, label: shown(reading['label'], 240, 'label') };
      });
      if (new Set(readings.map((reading) => reading.readingId)).size !== readings.length) invalid('readings');
      return { ...base, status, question: shown(asked['question'], 600, 'question'), readings };
    }
    case 'declined': case 'refused': case 'failed': {
      if (typeof reason !== 'string' || !(status === 'refused' ? REFUSAL : REASON).test(reason)) invalid('reason');
      return { ...base, status, reason: reason as string };
    }
    default: return invalid('status');
  }
}
