/**
 * Wire contract of a prepared fight (P13.2-C.6, docs/13): strict parsing of `GET` and `POST /api/v1/campaigns/{id}/encounter/plan`,
 * which answer with one shape. A reply for another playthrough, an unknown value, or a missing or extra field is refused whole, so
 * nothing about how a fight was prepared can reach the screen even if a server sent it.
 */
import { CampaignProtocolError, EncounterOffer, parseEncounterOffers } from './campaign-protocol';

/** Where the preparation of one revision stands. */
export const PLAN_STATES = ['none', 'preparing', 'ready', 'no-encounter', 'failed'] as const;
export type PlanState = (typeof PLAN_STATES)[number];

/** The preparation of a fight at one revision; `planId` and `offer` are present exactly when the state is `ready`. */
export interface EncounterPlan {
  readonly stateRevision: number;
  /** False when the owner's setting switches preparation off. */
  readonly enabled: boolean;
  readonly state: PlanState;
  readonly planId: string | null;
  readonly offer: EncounterOffer | null;
}

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const OFFER_FIELDS = ['templateId', 'playerZone', 'participants', 'escapeZones', 'objectives', 'openingPolicy', 'openingTargets', 'defeat'];

function invalid(field: string): never { throw new CampaignProtocolError('invalid', `Invalid prepared fight field: ${field}`); }

/** An object with exactly the named keys. */
function exact(value: unknown, keys: readonly string[], field: string): Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) invalid(field);
  if (Object.keys(value as object).sort().join(',') !== [...keys].sort().join(',')) invalid(field);
  return value as Record<string, unknown>;
}

/**
 * Validate a prepared fight against the route's scope.
 *
 * @throws CampaignProtocolError `invalid` for another scope, an unknown value, a missing or extra field, a plan or an offer without
 *   the state `ready` or the reverse, and an opening target, because a prepared fight is never entered with an attack
 */
export function parseEncounterPlan(value: unknown, adventureId: string, campaignId: string): EncounterPlan {
  const source = exact(value, ['scope', 'capability', 'state', 'planId', 'offer'], 'plan');
  const scope = exact(source['scope'], ['adventureId', 'campaignId', 'stateRevision'], 'scope');
  const stateRevision = scope['stateRevision'];
  if (scope['adventureId'] !== adventureId || scope['campaignId'] !== campaignId) invalid('scope');
  if (typeof stateRevision !== 'number' || !Number.isSafeInteger(stateRevision) || stateRevision < 0) invalid('stateRevision');
  const capability = source['capability'];
  if (capability !== 'enabled' && capability !== 'disabled') invalid('capability');
  const state = PLAN_STATES.find((known) => known === source['state']) ?? invalid('state');
  const planId = source['planId'];
  const ready = state === 'ready';
  if ((planId !== null) !== ready || (source['offer'] !== null) !== ready) invalid('state');
  if (!ready) return { stateRevision: stateRevision as number, enabled: capability === 'enabled', state, planId: null, offer: null };
  if (typeof planId !== 'string' || !UUID.test(planId)) invalid('planId');
  const [offer] = parseEncounterOffers([exact(source['offer'], OFFER_FIELDS, 'offer')]);
  if (offer.openingTargets.length > 0) invalid('openingTargets');
  if (offer.defeat !== null) invalid('defeat');
  return { stateRevision: stateRevision as number, enabled: capability === 'enabled', state, planId: planId as string, offer };
}
