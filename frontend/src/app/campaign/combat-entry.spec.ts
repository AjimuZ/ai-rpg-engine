/**
 * Starting an offered fight (P13.2-B): strict parsing of the offers, `ENGAGE` built only for an offered template and a listed
 * opening target, never during a fight, never without the player's own read and confirmation, and a lost reply retried with the
 * same request identity. A prepared fight (P13.2-C.7) is asked for by the player, followed while it is prepared and started by the
 * same review.
 */
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { routes } from '../app.routes';
import { LIBRARY_FETCH } from '../library/saved-library-client';
import { STORY_DRAFT_STORAGE } from '../preview/story-input-state';
import { CampaignProtocolError, CombatView, parseCombatView } from './campaign-protocol';
import { entryEntries, entryKey, planEntry, resolveEntry } from './combat-entry';
import { refusalMessage } from './combat-messages';
import { ENCOUNTER_PLAN_POLL_MS, MAX_PLAN_READS } from './encounter-plan';
import { parseEncounterPlan } from './encounter-plan-protocol';
import { ADVENTURE, CAMPAIGN, CampaignServer, encounterBody, json, MemoryStore, PLAN, planBody, resumeCard, syncProvider } from './fixtures';

/** The fixture body outside a fight with its two offers, optionally changed first, parsed as the page parses it. */
function offered(change: (body: Record<string, any>) => void = () => undefined): CombatView {
  const body = JSON.parse(JSON.stringify(encounterBody({ none: true, offers: true }))) as Record<string, any>;
  change(body);
  return parseCombatView(body, ADVENTURE, CAMPAIGN);
}

describe('Offered encounters', /** Only what the projection offers can become an ENGAGE. */ () => {
  it('reads the offers exactly as sent and lists the plain start before each opening attack', /** Offer order is kept. */ () => {
    const view = offered();
    expect(view.encounter).toBeNull();
    expect(view.offers.map((offer) => offer.templateId)).toEqual(['trail-ambush', 'toll-parley']);
    expect(view.offers[0].participants).toEqual([{ participantId: 'raider', side: 'hostile', zone: 'yard' }, { participantId: 'keeper', side: 'ally', zone: 'entry' }]);
    expect(view.offers[0].objectives[1]).toEqual({ objectiveId: 'hold', kind: 'survive', zone: null, participantId: null, rounds: 3 });
    expect(view.offers[0].defeat).toEqual({ text: { text: 'The raiders strip you and leave you by the road.', locale: 'en' },
      place: { text: 'Old Mill', locale: 'en' }, seconds: 5_400, risks: [{ name: { text: 'Copper Coin', locale: 'en' }, quantity: 1_200 }],
      debt: { person: 'Old miller', name: { text: 'Sacco', locale: 'it' }, quantity: 3, seconds: 864_000 } });
    expect(offered((body) => { delete body['offers'][0]['defeat']['debt']; }).offers[0].defeat!.debt).toBeNull();
    expect(view.offers[1].defeat).toBeNull();
    // So does an offer of a server that does not know the member yet.
    expect(offered((body) => { delete body['offers'][0]['defeat']; }).offers[0].defeat).toBeNull();
    expect(entryEntries(view).map((entry) => entry.key)).toEqual(['engage:trail-ambush:', 'engage:trail-ambush:raider', 'engage:toll-parley:']);
    // A body without the member, as an older server would send, offers nothing.
    expect(offered((body) => { delete body['offers']; }).offers).toEqual([]);
  });

  it.each<[string, (body: Record<string, any>) => void]>([
    ['an offer during a fight', (body) => { Object.assign(body, encounterBody()); body['offers'] = encounterBody({ none: true, offers: true })['offers']; }],
    ['an ally as opening target', (body) => { body['offers'][0]['openingTargets'] = ['keeper']; }],
    ['an opening target under the forbidden policy', (body) => { body['offers'][1]['openingTargets'] = ['smuggler']; }],
    ['an unknown opening policy', (body) => { body['offers'][0]['openingPolicy'] = 'ambush'; }],
    ['the player as an offered participant', (body) => { body['offers'][0]['participants'][0]['side'] = 'player'; }],
    ['a repeated template', (body) => { body['offers'][1] = body['offers'][0]; }],
    ['an unknown stake', (body) => { body['offers'][0]['objectives'][0]['kind'] = 'conquer'; }],
    ['a defeat without words', (body) => { body['offers'][0]['defeat']['text']['text'] = ' '; }],
    ['a defeat in an unknown language', (body) => { body['offers'][0]['defeat']['place']['locale'] = 'xx'; }],
    ['a loss without a quantity', (body) => { delete body['offers'][0]['defeat']['risks'][0]['quantity']; }],
    ['a debt to nobody', (body) => { delete body['offers'][0]['defeat']['debt']['person']; }],
    ['a debt without a time', (body) => { delete body['offers'][0]['defeat']['debt']['seconds']; }],
  ])('refuses %s', /** One broken field rejects the whole body. */ (_name, change) => {
    expect(() => offered(change)).toThrow(CampaignProtocolError);
  });

  it('builds the closed ENGAGE payload only for an offered template and a listed opening target', /** Nothing else is sent. */ () => {
    const view = offered();
    const built = (templateId: string, openingStrike: string | null) => {
      const resolved = resolveEntry(view, { templateId, openingStrike });
      return resolved.ok ? resolved.command : resolved.refusal;
    };
    expect(built('trail-ambush', null)).toEqual({ commandType: 'ENGAGE', payload: { encounterId: 'trail-ambush' } });
    expect(built('trail-ambush', 'raider')).toEqual({ commandType: 'ENGAGE', payload: { encounterId: 'trail-ambush', openingStrike: 'raider' } });
    expect(built('toll-parley', null)).toEqual({ commandType: 'ENGAGE', payload: { encounterId: 'toll-parley' } });
    expect(built('toll-parley', 'smuggler')).toBe('NOT_LISTED');
    expect(built('trail-ambush', 'keeper')).toBe('NOT_LISTED');
    expect(built('grove-watch', null)).toBe('NOT_LISTED');
    // During a fight, and without a projection, nothing can be started.
    const fighting = parseCombatView(encounterBody(), ADVENTURE, CAMPAIGN);
    expect(entryEntries(fighting)).toEqual([]);
    expect(resolveEntry(fighting, { templateId: 'trail-ambush', openingStrike: null })).toEqual({ ok: false, refusal: 'NOT_YOUR_TURN' });
    expect(resolveEntry(null, { templateId: 'trail-ambush', openingStrike: null })).toEqual({ ok: false, refusal: 'NOT_YOUR_TURN' });
    expect(refusalMessage('COMMAND_ENCOUNTER_UNAVAILABLE')).toBe('That fight cannot be started now. Nothing changed.');
  });

  it('builds ENGAGE with a plan only for the plan that is ready at the shown revision', /** Never with an opening attack. */ () => {
    const view = offered();
    const plan = (state: string, change: object = {}) => parseEncounterPlan(planBody(state, change), ADVENTURE, CAMPAIGN);
    const ready = plan('ready');
    const choice = { templateId: 'trail-ambush', openingStrike: null, planId: PLAN };
    expect(planEntry(view, ready)).toEqual({ key: `engage:trail-ambush::plan:${PLAN}`, choice });
    // The plain start of the same template keeps its own identity.
    expect(entryKey({ templateId: 'trail-ambush', openingStrike: null })).toBe('engage:trail-ambush:');
    const resolved = resolveEntry(view, choice, ready);
    expect(resolved.ok && resolved.command).toEqual({ commandType: 'ENGAGE', payload: { encounterId: 'trail-ambush', planId: PLAN } });
    const refused = { ok: false, refusal: 'NOT_LISTED' };
    expect(resolveEntry(view, choice)).toEqual(refused);
    expect(resolveEntry(view, choice, plan('preparing'))).toEqual(refused);
    expect(resolveEntry(view, choice, plan('ready', { planId: '00000000-0000-4000-8000-0000000000b2' }))).toEqual(refused);
    expect(resolveEntry(view, choice, plan('ready', { capability: 'disabled' }))).toEqual(refused);
    expect(resolveEntry(view, { ...choice, openingStrike: 'raider' }, ready)).toEqual(refused);
    expect(resolveEntry(view, { ...choice, templateId: 'toll-parley' }, ready)).toEqual(refused);
    // A plan of an older revision, and any plan during a fight, is not an entry.
    const later = plan('ready', { scope: { adventureId: ADVENTURE, campaignId: CAMPAIGN, stateRevision: 3 } });
    expect(planEntry(view, later)).toBeNull();
    expect(planEntry(parseCombatView(encounterBody(), ADVENTURE, CAMPAIGN), ready)).toBeNull();
  });
});

describe('Starting a fight in the playthrough view', /** Read on request, review first, send only on confirmation. */ () => {
  let server: CampaignServer;
  beforeEach(/** Fresh server and router per test, outside a fight. */ () => {
    server = new CampaignServer();
    server.encounterBody = encounterBody({ none: true, offers: true });
    TestBed.configureTestingModule({ providers: [provideRouter(routes), { provide: LIBRARY_FETCH, useValue: server.fetch },
      { provide: STORY_DRAFT_STORAGE, useValue: new MemoryStore() }, syncProvider(new MemoryStore()), { provide: ENCOUNTER_PLAN_POLL_MS, useValue: 5 }] });
  });
  afterEach(/** Destroying the fixture aborts the long-poll follower. */ () => TestBed.resetTestingModule());

  async function settle(harness: RouterTestingHarness, ready: () => boolean, attempts = 80): Promise<void> {
    for (let attempt = 0; attempt < attempts && !ready(); attempt++) {
      await new Promise((accept) => setTimeout(accept, 0));
      await harness.fixture.whenStable();
    }
    expect(ready()).toBe(true);
  }
  async function open(): Promise<{ harness: RouterTestingHarness; root: HTMLElement }> {
    const harness = await RouterTestingHarness.create();
    await harness.navigateByUrl(`/saved/${ADVENTURE}?playthrough=${CAMPAIGN}`);
    const root = harness.routeNativeElement as HTMLElement;
    await settle(harness, () => root.querySelector('[data-look-for-fights]') !== null && root.querySelector('[data-panels]') !== null);
    return { harness, root };
  }
  const text = (root: HTMLElement, selector: string) => (root.querySelector(selector)?.textContent ?? '').replace(/\s+/g, ' ').trim();
  async function press(harness: RouterTestingHarness, root: HTMLElement, selector: string): Promise<void> {
    (root.querySelector(selector) as HTMLButtonElement).click();
    await new Promise((accept) => setTimeout(accept, 0));
    harness.fixture.detectChanges();
    await harness.fixture.whenStable();
  }
  const reads = () => server.calls.filter((url) => url.includes('/encounter?')).length;

  it('reads the offers only when asked and shows only what entry reveals, sending nothing', /** Reading is not starting. */ async () => {
    const { harness, root } = await open();
    expect(reads()).toBe(0);
    expect(root.querySelector('[data-offers]')).toBeNull();
    await press(harness, root, '[data-look-for-fights]');
    await settle(harness, () => root.querySelector('[data-offers]') !== null);
    expect(reads()).toBe(1);
    expect(text(root, '[data-offer="trail-ambush"] [data-offer-start]')).toBe('You start in entry');
    expect(text(root, '[data-offer="trail-ambush"] [data-participant="raider"]')).toBe('raider · Hostile · yard');
    expect(text(root, '[data-offer="trail-ambush"] [data-participant="keeper"]')).toBe('keeper · Ally · entry');
    expect(text(root, '[data-offer="trail-ambush"] [data-offer-escape]')).toBe('escape-route');
    expect([...root.querySelectorAll('[data-offer="trail-ambush"] [data-stake]')].map((stake) => stake.textContent!.trim()))
      .toEqual(['Defeat every hostile participant', 'Survive 3 rounds']);
    // What a defeat would bring stands there before anything is confirmed (P22.12-D).
    expect(text(root, '[data-offer="trail-ambush"] [data-offer-defeat]')).toBe('The raiders strip you and leave you by the road.');
    expect([...root.querySelectorAll('[data-offer="trail-ambush"] [data-offer-defeat-facts] li')].map((fact) => fact.textContent!.replace(/\s+/g, ' ').trim()))
      .toEqual(['You end up here: Old Mill', 'Time that would pass: 1 hour, 30 minutes', 'You can lose: 1,200 × Copper Coin', 'You would owe Old miller: 3 × Sacco',
        'Time to pay it: 10 days']);
    expect([...root.querySelectorAll('[data-offer="trail-ambush"] [data-offer-defeat-facts] [lang]')].map((words) => words.getAttribute('lang'))).toEqual(['en', 'en', 'it']);
    expect(text(root, '[data-offer="toll-parley"] [data-offer-defeat]'))
      .toBe('You stay here and nothing is taken from you. If you have no strength left, you must recover before you can fight again.');
    expect(root.querySelector('[data-offer="toll-parley"] [data-offer-defeat-facts]')).toBeNull();
    expect(text(root, '[data-offer="toll-parley"] [data-offer-opening]')).toBe('This fight cannot be started with an attack.');
    expect([...root.querySelectorAll('[data-entry]')].map((button) => button.textContent!.trim())).toEqual([
      'Start the fight trail-ambush', 'Start the fight trail-ambush by attacking raider', 'Start the fight toll-parley']);
    await press(harness, root, '[data-entry="engage:trail-ambush:raider"]');
    expect(text(root, '[data-entry-review-action]')).toBe('Start the fight trail-ambush by attacking raider');
    await press(harness, root, '[data-entry-cancel]');
    expect(root.querySelector('[data-entry-review]')).toBeNull();
    expect(server.commands).toEqual([]);
  });

  it('says so when nothing can be started here', /** An empty answer confirms nothing. */ async () => {
    server.encounterBody = encounterBody({ none: true });
    const { harness, root } = await open();
    await press(harness, root, '[data-look-for-fights]');
    await settle(harness, () => root.querySelector('[data-offers-none]') !== null);
    expect(text(root, '[data-offers-none]')).toBe('No fight can be started here right now.');
    expect(root.querySelector('[data-entry]')).toBeNull();
    expect(server.commands).toEqual([]);
  });

  it('does not say that words are being sent while a fight is being started', /** The composer reports only the player's own words. */ async () => {
    const { harness, root } = await open();
    await press(harness, root, '[data-look-for-fights]');
    await settle(harness, () => root.querySelector('[data-entry]') !== null);
    await press(harness, root, '[data-entry="engage:trail-ambush:raider"]');
    let answer: () => void = () => {};
    const committed = server.commandReply;
    server.commandReply = () => new Promise<Response>((done) => { answer = () => done(committed() as Response); });
    await press(harness, root, '[data-entry-confirm]');
    await settle(harness, () => server.commands.length === 1);
    expect(root.querySelector('[data-send-note]')!.textContent).toBe('');
    answer();
    await settle(harness, () => root.querySelector('[data-offers]') === null);
  });

  it('offers no fight to start during one', /** Never out of turn. */ async () => {
    server.resumeBody = resumeCard({ fight: true });
    server.encounterBody = encounterBody();
    const harness = await RouterTestingHarness.create();
    await harness.navigateByUrl(`/saved/${ADVENTURE}?playthrough=${CAMPAIGN}`);
    const root = harness.routeNativeElement as HTMLElement;
    await settle(harness, () => root.querySelector('[data-combat]') !== null);
    expect(root.querySelector('[data-look-for-fights]')).toBeNull();
    expect(root.querySelector('[data-offers]')).toBeNull();
    expect(root.querySelector('[data-offers-none]')).toBeNull();
    expect(server.commands).toEqual([]);
  });

  it('offers no way to look for a fight while the playthrough is paused', /** Paused content cannot start one. */ async () => {
    server.resumeBody = resumeCard({ paused: true });
    const harness = await RouterTestingHarness.create();
    await harness.navigateByUrl(`/saved/${ADVENTURE}?playthrough=${CAMPAIGN}`);
    const root = harness.routeNativeElement as HTMLElement;
    await settle(harness, () => root.querySelector('[data-paused]') !== null && root.querySelector('[data-panels]') !== null);
    expect(root.querySelector('[data-look-for-fights]')).toBeNull();
    expect(reads()).toBe(0);
  });

  it('sends one ENGAGE only after confirmation and retries a lost reply with the same identity', /** Never started twice. */ async () => {
    let lost = true;
    const committed = server.commandReply;
    server.commandReply = () => { if (lost) throw new TypeError('network'); return committed(); };
    const { harness, root } = await open();
    await press(harness, root, '[data-look-for-fights]');
    await settle(harness, () => root.querySelector('[data-entry]') !== null);
    await press(harness, root, '[data-entry="engage:trail-ambush:raider"]');
    expect(server.commands.length).toBe(0);
    await press(harness, root, '[data-entry-confirm]');
    await settle(harness, () => root.querySelector('[data-entry-problem]') !== null);
    expect(text(root, '[data-entry-problem]')).toBe('The reply was lost. If you repeat the action, it is played at most once.');
    const first = server.commands[0].body;
    expect(Object.keys(first).sort()).toEqual(['commandType', 'expectedRevision', 'payload', 'requestId']);
    expect([first['commandType'], first['expectedRevision']]).toEqual(['ENGAGE', 2]);
    expect(first['payload']).toEqual({ encounterId: 'trail-ambush', openingStrike: 'raider' });
    lost = false;
    await press(harness, root, '[data-entry-confirm]');
    await settle(harness, () => server.commands.length === 2 && root.querySelector('[data-offers]') === null);
    expect(server.commands[1].body).toEqual(first);
    // The accepted start re-reads the playthrough; nothing else is sent by itself.
    expect(server.commands.length).toBe(2);
  });

  /** Open the page and look for fights; the section of the prepared fight is then on screen when the server offers one. */
  async function look(): Promise<{ harness: RouterTestingHarness; root: HTMLElement }> {
    const page = await open();
    await press(page.harness, page.root, '[data-look-for-fights]');
    await settle(page.harness, () => page.root.querySelector('[data-offers]') !== null && server.calls.some((url) => url.includes('/encounter/plan?')));
    return page;
  }
  const planState = (root: HTMLElement) => root.querySelector('[data-plan]')?.getAttribute('data-plan-state') ?? null;

  it('prepares a fight only when asked, follows it, and starts it after the review', /** Ask, wait, review, one ENGAGE. */ async () => {
    let state = 'none';
    server.planBody = () => planBody(state);
    server.planReply = () => { state = 'preparing'; return json(planBody('preparing'), 202); };
    const { harness, root } = await look();
    await settle(harness, () => planState(root) === 'none');
    expect(server.planAsks).toEqual([]);
    expect(text(root, '[data-plan-status]')).toBe('');
    await press(harness, root, '[data-plan-ask]');
    await settle(harness, () => planState(root) === 'preparing');
    expect(server.planAsks).toEqual([{}]);
    expect(text(root, '[data-plan-status]')).toContain('Preparing the fight…');
    // While it runs, another press asks for nothing, the button keeps its focus, and the listed fights can still be started.
    const button = root.querySelector('[data-plan-ask]') as HTMLButtonElement;
    expect([button.disabled, button.getAttribute('aria-disabled')]).toEqual([false, 'true']);
    await press(harness, root, '[data-plan-ask]');
    expect(server.planAsks).toHaveLength(1);
    expect((root.querySelector('[data-entry="engage:trail-ambush:"]') as HTMLButtonElement).disabled).toBe(false);

    state = 'ready';
    await settle(harness, () => root.querySelector('[data-plan-offer="trail-ambush"]') !== null);
    expect(text(root, '[data-plan-status]')).toBe('The prepared fight is ready. Review it before starting.');
    expect(text(root, '[data-plan-offer] [data-participant="raider"]')).toBe('raider · Hostile · gate');
    // The authored fight stays as the adventure declares it, and the prepared one names no opening attack.
    expect(text(root, '[data-offer="trail-ambush"] [data-participant="raider"]')).toBe('raider · Hostile · yard');
    expect(root.querySelectorAll('[data-plan-offer] [data-entry]')).toHaveLength(1);
    expect(root.querySelector('[data-plan-offer] [data-offer-opening]')).toBeNull();
    // A prepared fight is lost like the listed one it was built from (P22.12-D).
    expect(text(root, '[data-plan-offer] [data-offer-defeat]')).toBe('The raiders strip you and leave you by the road.');
    expect(server.commands).toEqual([]);

    let lost = true;
    const committed = server.commandReply;
    server.commandReply = () => { if (lost) throw new TypeError('network'); return committed(); };
    await press(harness, root, '[data-plan-offer] [data-entry]');
    expect(text(root, '[data-entry-review-action]')).toBe('Start the prepared fight trail-ambush');
    await press(harness, root, '[data-entry-confirm]');
    await settle(harness, () => root.querySelector('[data-entry-problem]') !== null);
    const first = server.commands[0].body;
    expect([first['commandType'], first['expectedRevision'], first['payload']]).toEqual(['ENGAGE', 2, { encounterId: 'trail-ambush', planId: PLAN }]);
    lost = false;
    await press(harness, root, '[data-entry-confirm]');
    await settle(harness, () => server.commands.length === 2 && root.querySelector('[data-offers]') === null);
    expect(server.commands[1].body).toEqual(first);
  });

  it.each<[string, (() => unknown) | null]>([
    ['is switched off', () => planBody('none', { capability: 'disabled' })],
    ['has no such route', null],
    ['answers something else', () => ({ ...planBody('none'), cause: 'hidden' })],
  ])('shows the listed fights alone when preparation %s', /** Preparation is optional. */ async (_name, body) => {
    server.planBody = body;
    const { harness, root } = await look();
    await settle(harness, () => root.querySelector('[data-entry]') !== null);
    expect(root.querySelector('[data-plan]')).toBeNull();
    expect(root.querySelector('[data-error]')).toBeNull();
    expect(server.planAsks).toEqual([]);
  });

  it('tells when no fight suits the player or the preparation failed, and lets the player ask again', /** Neither blocks play. */ async () => {
    let state = 'failed';
    server.planBody = () => planBody(state);
    server.planReply = () => { throw new TypeError('lost'); };
    const { harness, root } = await look();
    await settle(harness, () => planState(root) === 'failed');
    expect(text(root, '[data-plan-status]')).toContain('could not be prepared and nothing changed');
    await press(harness, root, '[data-plan-ask]');
    await settle(harness, () => server.planAsks.length === 1 && root.querySelector('[data-plan-ask]')!.getAttribute('aria-disabled') === null);
    expect(text(root, '[data-plan-status]')).toContain('could not be prepared and nothing changed');
    state = 'no-encounter';
    server.planReply = () => json(planBody('no-encounter'));
    await press(harness, root, '[data-plan-ask]');
    await settle(harness, () => planState(root) === 'no-encounter');
    expect(text(root, '[data-plan-status]')).toContain('No fight here suits how you are now.');
    // The answer holds for this revision, so asking again would change nothing.
    expect(root.querySelector('[data-plan-ask]')!.getAttribute('aria-disabled')).toBe('true');
    expect(root.querySelector('[data-entry="engage:trail-ambush:"]')).not.toBeNull();
  });

  it('stops re-reading a preparation that never ends', /** A bounded number of reads, then a sentence. */ async () => {
    TestBed.overrideProvider(ENCOUNTER_PLAN_POLL_MS, { useValue: 0 });
    server.planBody = () => planBody('preparing');
    const { harness, root } = await look();
    await settle(harness, () => text(root, '[data-plan-status]').includes('taking longer than expected'), 600);
    const planReads = () => server.calls.filter((url) => url.includes('/encounter/plan?')).length;
    expect(planReads()).toBe(MAX_PLAN_READS + 1);
    await new Promise((accept) => setTimeout(accept, 10));
    expect(planReads()).toBe(MAX_PLAN_READS + 1);
  });

  it('reads the playthrough again when the preparation belongs to another revision', /** Revisions are never mixed. */ async () => {
    server.planBody = () => planBody('ready', { scope: { adventureId: ADVENTURE, campaignId: CAMPAIGN, stateRevision: 3 } });
    const states = () => server.calls.filter((url) => url.includes('/state?')).length;
    const { harness, root } = await open();
    const before = states();
    await press(harness, root, '[data-look-for-fights]');
    await settle(harness, () => states() > before);
    expect(root.querySelector('[data-plan]')).toBeNull();
    expect(server.commands).toEqual([]);
  });
});
