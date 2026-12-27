/**
 * Wire contract of the story memory (P22.13-D, docs/13): strict parsing of the reply to a `GET` or a `POST` on
 * `/api/v1/campaigns/{id}/story-memory`. A reply for another playthrough, or with a missing, extra or impossible value, is refused whole.
 */
import { CampaignProtocolError } from './campaign-protocol';

/** Whether summaries of one playthrough are written in the background. */
export interface StoryMemoryView {
  /** Whether this installation lets a playthrough have a story memory. */
  readonly offered: boolean;
  /** What the player decided; it has no effect where it is not offered. */
  readonly on: boolean;
  /** Attempts made in the last 24 hours, and the most there can be. */
  readonly attempts: { readonly used: number; readonly limit: number };
}

function invalid(field: string): never { throw new CampaignProtocolError('invalid', `Invalid story memory field: ${field}`); }

/** An object with exactly the named keys, so a field the server adds is refused instead of ignored. */
function exact(value: unknown, keys: readonly string[], field: string): Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) invalid(field);
  if (Object.keys(value as object).sort().join(',') !== [...keys].sort().join(',')) invalid(field);
  return value as Record<string, unknown>;
}

function flag(value: unknown, field: string): boolean { return typeof value === 'boolean' ? value : invalid(field); }

function count(value: unknown, field: string): number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0 && value <= 1_000_000 ? value : invalid(field);
}

/**
 * Validate a reply against the route's scope.
 *
 * @throws CampaignProtocolError `invalid` for another scope, an unknown value, or a missing or extra field
 */
export function parseStoryMemory(value: unknown, adventureId: string, campaignId: string): StoryMemoryView {
  const source = exact(value, ['scope', 'offered', 'on', 'attempts'], 'reply');
  const scope = exact(source['scope'], ['adventureId', 'campaignId'], 'scope');
  if (scope['adventureId'] !== adventureId || scope['campaignId'] !== campaignId) invalid('scope');
  const attempts = exact(source['attempts'], ['used', 'limit'], 'attempts');
  return { offered: flag(source['offered'], 'offered'), on: flag(source['on'], 'on'),
    attempts: { used: count(attempts['used'], 'used'), limit: count(attempts['limit'], 'limit') } };
}
