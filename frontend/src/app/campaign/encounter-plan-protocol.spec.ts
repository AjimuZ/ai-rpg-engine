/** Replies about a prepared fight (P13.2-C.7): exact shapes, one playthrough only, and nothing about how it was prepared. */
import { describe, expect, it } from 'vitest';
import { CampaignProtocolError } from './campaign-protocol';
import { EncounterPlan, parseEncounterPlan } from './encounter-plan-protocol';
import { ADVENTURE, CAMPAIGN, PLAN, planBody } from './fixtures';

/** The fixture body in one state, optionally changed first, parsed as the page parses it. */
function parsed(state: string, change: (body: Record<string, any>) => void = () => undefined): EncounterPlan {
  const body = JSON.parse(JSON.stringify(planBody(state))) as Record<string, any>;
  change(body);
  return parseEncounterPlan(body, ADVENTURE, CAMPAIGN);
}

describe('Prepared fight replies', /** Everything the server sends is checked before the page shows it. */ () => {
  it('reads every state, and a plan with its fight only when ready', /** Values are carried exactly as sent. */ () => {
    for (const state of ['none', 'preparing', 'no-encounter', 'failed']) {
      expect(parsed(state)).toEqual({ stateRevision: 2, enabled: true, state, planId: null, offer: null });
    }
    const ready = parsed('ready');
    expect([ready.state, ready.planId, ready.offer?.templateId, ready.offer?.openingTargets]).toEqual(['ready', PLAN, 'trail-ambush', []]);
    expect(ready.offer?.participants).toEqual([{ participantId: 'raider', side: 'hostile', zone: 'gate' }]);
    expect(parsed('none', (body) => { body['capability'] = 'disabled'; }).enabled).toBe(false);
  });

  it.each<[string, string, (body: Record<string, any>) => void]>([
    ['another playthrough', 'none', (body) => { body['scope']['campaignId'] = '00000000-0000-4000-8000-0000000000ff'; }],
    ['a missing revision', 'none', (body) => { delete body['scope']['stateRevision']; }],
    ['an unknown capability', 'none', (body) => { body['capability'] = 'maybe'; }],
    ['an unknown state', 'none', (body) => { body['state'] = 'queued'; }],
    ['a cause beside a failure', 'failed', (body) => { body['cause'] = 'PLANNER_TIMEOUT'; }],
    ['a plan that is not ready', 'preparing', (body) => { body['planId'] = PLAN; }],
    ['a ready plan without its identity', 'ready', (body) => { body['planId'] = null; }],
    ['a ready plan without its fight', 'ready', (body) => { body['offer'] = null; }],
    ['an identity that is not a UUID', 'ready', (body) => { body['planId'] = '../plan'; }],
    ['a threat cost in the fight', 'ready', (body) => { body['offer']['threat'] = 12; }],
    ['an opening target', 'ready', (body) => { body['offer']['openingTargets'] = ['raider']; }],
    ['words on a defeat', 'ready', (body) => { body['offer']['defeat'] = { text: { text: 'Lost', locale: 'en' }, place: null, seconds: 0, risks: [] }; }],
  ])('refuses %s', /** One broken field rejects the whole reply. */ (_name, state, change) => {
    expect(() => parsed(state, change)).toThrow(CampaignProtocolError);
  });
});
