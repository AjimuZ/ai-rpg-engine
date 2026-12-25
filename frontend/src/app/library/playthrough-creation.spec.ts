/**
 * Playthrough creation checks (P14.1-C): strict installed-pack and creation-reply parsing, no write before the
 * explicit submit, the exact creation body, a lost reply retried under the same request identity, a new identity
 * for changed choices, and the created playthrough opening in the saved adventure's live view. Since P22.1-B also the
 * ready-made characters: strict parsing, the preselected first one, the untrained choice, and a failed or empty list
 * that never blocks creation. A simulated local server replaces `fetch`.
 */
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { routes } from '../app.routes';
import { parseCreated } from '../campaign/campaign-session';
import { MemoryStore, syncProvider } from '../campaign/fixtures';
import { STORY_DRAFT_STORAGE } from '../preview/story-input-state';
import { LIBRARY_FETCH, parsePacks, parseReadyCharacters } from './saved-library-client';

const ADVENTURE = '00000000-0000-4000-8000-0000000000c1';
const OTHER = '00000000-0000-4000-8000-0000000000c2';
const REVISION = '00000000-0000-4000-8000-0000000000c3';
const CAMPAIGN = '00000000-0000-4000-8000-0000000000c4';
const ACTOR = '00000000-0000-4000-8000-0000000000c5';
const LATER = '00000000-0000-4000-8000-0000000000c6';
const AT = '2026-11-20T10:00:00Z';

/** Build one installed-pack row as the server publishes it. */
function pack(adventureId = ADVENTURE, contentRevisionId = REVISION) {
  return { contentRevisionId, adventureId, packId: 'sample:lantern-ford', packVersion: '1.0.0', sourceLocale: 'en',
    admittedAt: AT, title: 'Lantern Ford', summary: 'A river crossing.', authors: ['Project contributors'], license: 'MIT' };
}

/** Return a JSON response with the server's content type. */
function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

/** The bundled sample's entrypoint text (backend/src/main/resources/sample-adventure/adventure.json). */
const SITUATION = 'You reach the camp beside the ford at dusk. A raider waits by the crossing; you can face them, or look for another way to the far bank.';
const SCOPE = { adventureId: ADVENTURE, campaignId: CAMPAIGN, contentRevisionId: REVISION, stateRevision: 0 };
const english = (text: string) => ({ text, locale: 'en', fallback: false });

/** One ready-made character with the sample's two attributes and skills, as the server lists it. */
function character(archetypeId: string, name: string, awareness: number, might: number) {
  return { archetypeId, name: english(name),
    attributes: [{ id: 'awareness', name: english('Awareness'), value: awareness }, { id: 'might', name: english('Might'), value: might }],
    skills: [{ id: 'fieldwork', name: english('Trailcraft'), value: 1 }, { id: 'bladework', name: english('Bladework'), value: 2 }] };
}

/** The reply of `GET /api/v1/packs/{id}/characters` for one revision. */
function characters(list: unknown[] = [character('scout', 'Scout', 2, 2)], contentRevisionId = REVISION) {
  return { contentRevisionId, locale: 'en', characters: list };
}

/**
 * Live-view reads of the new playthrough, shaped like a fresh Lantern Ford campaign: revision 0 at Ford Camp, the starting
 * situation waiting, full vigor, the crossing quest available, no fight and nothing journaled. These are the bodies
 * `FirstStartProvisioningTest` checks the real reads produce in their essentials (title, text, location, no pause).
 */
const LIVE = {
  state: { scope: SCOPE, campaign: { campaignId: CAMPAIGN, adventureId: ADVENTURE, contentRevisionId: REVISION, title: 'First watch',
    mode: 'EXPLORATION', stateRevision: 0, gameTurn: 0, worldTimeSeconds: 0, eventSequence: 0, updatedAt: AT, pendingDecisionAvailable: true },
  player: {}, resources: [], inventory: [], abilities: [], knownFacts: [], quests: [],
  startingSituation: { text: SITUATION, locale: 'en', fallback: false }, pendingDecision: null },
  resume: { scope: SCOPE, title: 'First watch', mode: 'EXPLORATION', gameTurn: 0, worldTimeSeconds: 0,
    location: { id: 'ford-camp', name: 'Ford Camp', nameLocale: 'en', nameFallback: false }, presentActors: [],
    resources: [{ key: 'vigor', minimum: 0, current: 12, maximum: 12 }], encounter: null, pendingDecision: 'STARTING_SITUATION',
    awaitingNarrationTotal: 0, awaitingNarration: [], dependencies: { status: 'AVAILABLE', mutationPaused: false, issues: [] },
    continuity: { checkpoint: 'VALID', publicSummary: 'NONE' } },
  panels: { scope: SCOPE, locale: 'en', contentAvailable: true, clock: { seconds: 0, day: 1, hour: 0, minute: 0, second: 0 },
    character: { actorId: ACTOR, name: 'Mara', role: null, location: { id: 'ford-camp', name: english('Ford Camp') },
      attributes: [{ key: 'awareness', name: english('Awareness'), base: 2, effective: 2 }, { key: 'might', name: english('Might'), base: 2, effective: 2 }],
      skills: [], derived: [] },
    resources: [{ key: 'vigor', name: english('Vigor'), minimum: 0, current: 12, maximum: 12 }], conditions: [], abilities: [],
    inventory: [], equipment: [],
    quests: [{ id: 'crossing', name: english('Cross the Ford'), summary: english('Reach the far bank of the river.'), status: 'available',
      updatedRevision: 0, objectives: [{ id: 'reach', description: english('Reach the far bank.'), optional: false, satisfied: false }], outcome: null }],
    knowledge: { discoveriesTotal: 0, discoveries: [], promisesTotal: 0, promises: [] }, bonds: [], journal: { entries: [], nextBefore: null } },
};

/**
 * Simulated local server; `lose` makes the next creation POST fail like a dropped connection. Reads of the created
 * playthrough answer only after it was created, so the live view cannot render a playthrough that does not exist yet.
 */
class FakeServer {
  readonly posts: Record<string, any>[] = [];
  /** Every requested URL, in order. */
  readonly calls: string[] = [];
  /** True once a creation POST was answered with 201. */
  created = false;
  lose = 0;
  /** Refusals of the next creations that arrive, as `[code, status]`, in order. */
  readonly refusals: [string, number][] = [];
  /** Sealed revisions the adventure lists. */
  packs: unknown[] = [pack()];
  /** Answer to a read of the ready-made characters of one revision. */
  characters: (revision: string) => Response = (revision) => json(characters(undefined, revision));

  /** Serve one request; every creation POST is recorded before its outcome is decided. */
  readonly fetch = (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
    const url = String(input);
    this.calls.push(url);
    if (url === '/api/v1/session') return Promise.resolve(json({ csrfToken: 'token' }));
    const live = /^\/api\/v1\/campaigns\/([0-9a-f-]{36})\/(state|resume|panels|stream)\?adventureId=([0-9a-f-]{36})(&|$)/.exec(url);
    if (live && live[1] === CAMPAIGN && live[3] === ADVENTURE && this.created) {
      // An empty held poll that ends: the stream has nothing yet for a new playthrough.
      if (live[2] === 'stream') {
        return Promise.resolve(new Response(new ReadableStream({ start: (controller) => controller.close() }),
          { status: 200, headers: { 'Content-Type': 'text/event-stream;charset=UTF-8' } }));
      }
      return Promise.resolve(json(LIVE[live[2] as 'state' | 'resume' | 'panels']));
    }
    if (url === '/api/v1/campaigns' && init?.method === 'POST') {
      this.posts.push(JSON.parse(String(init.body)));
      if (this.lose > 0) { this.lose--; return Promise.reject(new TypeError('Network connection lost')); }
      const refusal = this.refusals.shift();
      if (refusal) return Promise.resolve(json({ code: refusal[0] }, refusal[1]));
      this.created = true;
      return Promise.resolve(json({ campaignId: CAMPAIGN, actorId: ACTOR, contentRevisionId: REVISION }, 201));
    }
    if (url === `/api/v1/adventures/${ADVENTURE}`) {
      return Promise.resolve(json({ adventureId: ADVENTURE, title: 'Lantern Ford', genre: 'fantasy', sourceLocale: 'en',
        metadataRevision: 0, createdAt: AT, updatedAt: AT }));
    }
    if (url.startsWith('/api/v1/packs?')) return Promise.resolve(json({ packs: this.packs, nextAfter: null }));
    const ready = /^\/api\/v1\/packs\/([0-9a-f-]{36})\/characters\?adventureId=([0-9a-f-]{36})&locale=en$/.exec(url);
    if (ready && ready[2] === ADVENTURE) return Promise.resolve(this.characters(ready[1]));
    if (url.startsWith('/api/v1/campaigns?')) {
      return Promise.resolve(json({ campaigns: !this.created ? [] : [{ campaignId: CAMPAIGN, adventureId: ADVENTURE,
        contentRevisionId: REVISION, title: 'First watch', mode: 'EXPLORATION', stateRevision: 0, gameTurn: 0, updatedAt: AT,
        pendingDecisionAvailable: true }], nextAfter: null }));
    }
    return Promise.resolve(json({ code: 'CAMPAIGN_SCOPE_UNAVAILABLE' }, 404));
  };
}

/** Wait until the routed screen satisfies a predicate; the bounded loop fails a stuck screen. */
async function settle(harness: RouterTestingHarness, ready: () => boolean): Promise<void> {
  for (let attempt = 0; attempt < 50 && !ready(); attempt++) {
    await new Promise(/** Let pending promises and change detection run. */ (accept) => setTimeout(accept, 0));
    await harness.fixture.whenStable();
  }
  expect(ready()).toBe(true);
}

/** Type into one input the way the browser reports it. */
function type(root: HTMLElement, selector: string, value: string): void {
  const input = root.querySelector<HTMLInputElement>(selector)!;
  input.value = value;
  input.dispatchEvent(new Event('input', { bubbles: true }));
}

/** Submit the creation form explicitly, as the player's button press does. */
function submit(root: HTMLElement): void {
  root.querySelector('form')!.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
}

describe('Playthrough creation', /** Register creation checks. */ () => {
  let server: FakeServer;

  beforeEach(/** Each test gets a fresh simulated server, router and device storage. */ () => {
    server = new FakeServer();
    TestBed.configureTestingModule({ providers: [provideRouter(routes), { provide: LIBRARY_FETCH, useValue: server.fetch },
      { provide: STORY_DRAFT_STORAGE, useValue: new MemoryStore() }, syncProvider(new MemoryStore())] });
  });
  afterEach(/** Destroying the fixture aborts the live view's long-poll follower. */ () => TestBed.resetTestingModule());

  it('accepts only public pack metadata of the requested adventure', /** Validation fails closed. */ () => {
    expect(parsePacks({ packs: [pack()], nextAfter: null }, ADVENTURE)).toHaveLength(1);
    expect(() => parsePacks({ packs: [{ ...pack(), contentHash: 'a'.repeat(64) }], nextAfter: null }, ADVENTURE)).toThrow();
    expect(() => parsePacks({ packs: [pack(OTHER)], nextAfter: null }, ADVENTURE)).toThrow();
    expect(() => parsePacks({ packs: [pack(), pack()], nextAfter: null }, ADVENTURE)).toThrow();
    expect(() => parsePacks({ packs: [{ ...pack(), authors: [] }], nextAfter: null }, ADVENTURE)).toThrow();
    expect(() => parsePacks({ packs: [{ ...pack(), contentRevisionId: REVISION.toUpperCase() }], nextAfter: null }, ADVENTURE)).toThrow();
    expect(() => parsePacks({ packs: [], nextAfter: null, owner: 'x' }, ADVENTURE)).toThrow();
    expect(() => parseCreated({ campaignId: CAMPAIGN, actorId: ACTOR, contentRevisionId: REVISION, seed: 'x' }, REVISION)).toThrow();
    expect(() => parseCreated({ campaignId: CAMPAIGN, actorId: ACTOR, contentRevisionId: OTHER }, REVISION)).toThrow();
    expect(parseCreated({ campaignId: CAMPAIGN, actorId: ACTOR, contentRevisionId: REVISION }, REVISION).campaignId).toBe(CAMPAIGN);
  });

  it('creates only on submit, retries a lost reply with the same identity and opens the playthrough', /** The creation journey. */ async () => {
    const harness = await RouterTestingHarness.create(`/adventures/${ADVENTURE}/create`);
    const root = harness.routeNativeElement!;
    await settle(harness, () => !!root.querySelector('[data-characters]'));
    expect(root.textContent).toContain('Project contributors');
    expect(root.querySelector<HTMLInputElement>(`#revision-${REVISION}`)!.checked).toBe(true);
    type(root, '#playthrough-title', '  First watch ');
    type(root, '#character-name', 'Mara');
    await harness.fixture.whenStable();
    expect(server.posts).toHaveLength(0);

    type(root, '#character-name', '   ');
    submit(root);
    await harness.fixture.whenStable();
    expect(server.posts).toHaveLength(0);
    expect(root.textContent).toContain('Enter a name of 1–60 characters.');

    type(root, '#character-name', 'Mara');
    server.lose = 1;
    submit(root);
    await settle(harness, () => root.textContent!.includes('The reply was lost'));
    expect(server.posts).toHaveLength(1);
    const first = server.posts[0];
    expect(first).toEqual({ requestId: first['requestId'], adventureId: ADVENTURE, contentRevisionId: REVISION, title: 'First watch',
      narrativeLocale: 'en', choices: { name: 'Mara', archetypeId: 'scout', attributes: {}, skills: {} } });
    expect(TestBed.inject(Router).url).toBe(`/adventures/${ADVENTURE}/create`);

    submit(root);
    await settle(harness, () => TestBed.inject(Router).url.startsWith('/saved/'));
    expect(server.posts).toHaveLength(2);
    expect(server.posts[1]).toEqual(first);
    expect(TestBed.inject(Router).url).toBe(`/saved/${ADVENTURE}?playthrough=${CAMPAIGN}`);
    const opened = harness.routeNativeElement!;
    await settle(harness, () => !!opened.querySelector(`.selected-playthrough[data-campaign-id="${CAMPAIGN}"]`));

    // The live campaign view of the new playthrough renders its state, resume card and panels, not an error.
    await settle(harness, () => !!opened.querySelector(`.campaign-playthrough[data-campaign-id="${CAMPAIGN}"] [data-panels]`));
    const live = opened.querySelector<HTMLElement>(`.campaign-playthrough[data-campaign-id="${CAMPAIGN}"]`)!;
    expect(live.querySelector('#campaign-title')!.textContent).toBe('First watch');
    const passage = live.querySelector('.starting-situation .passage')!;
    expect(passage.textContent).toBe(SITUATION);
    expect(passage.getAttribute('lang')).toBe('en');
    expect(live.querySelector('[data-fallback]')).toBeNull();
    expect(live.querySelector('[data-location]')!.textContent).toContain('Ford Camp');
    expect(live.querySelector('[data-paused]')).toBeNull();
    expect(live.querySelector('[data-sheet] h4')!.textContent).toBe('Mara');
    expect(live.querySelector('[data-error]')).toBeNull();
    for (const read of ['state', 'resume', 'panels']) {
      expect(server.calls).toContain(`/api/v1/campaigns/${CAMPAIGN}/${read}?adventureId=${ADVENTURE}`);
    }
    // Opening the playthrough wrote nothing more: the two creation attempts are the only writes.
    expect(server.posts).toHaveLength(2);
    expect(server.calls.some((url) => url.includes('/commands'))).toBe(false);
  });

  it('uses a new identity when the choices change after a lost reply', /** Identity follows the choices. */ async () => {
    const harness = await RouterTestingHarness.create(`/adventures/${ADVENTURE}/create`);
    const root = harness.routeNativeElement!;
    await settle(harness, () => !!root.querySelector('[data-characters]'));
    type(root, '#playthrough-title', 'First watch');
    type(root, '#character-name', 'Mara');
    server.lose = 2;
    submit(root);
    await settle(harness, () => server.posts.length === 1 && root.textContent!.includes('The reply was lost'));
    type(root, '#character-name', 'Iris');
    submit(root);
    await settle(harness, () => server.posts.length === 2 && !root.querySelector('[role="status"]'));
    expect(server.posts[1]['choices']['name']).toBe('Iris');
    expect(server.posts[1]['requestId']).not.toBe(server.posts[0]['requestId']);
  });

  it.each<[string, number]>([['CREATION_BUSY', 409], ['CREATION_STORAGE_UNAVAILABLE', 503], ['LOCAL_CAPACITY_EXCEEDED', 429],
  ])('repeats a lost creation after %s and never says that nothing was created', /** The refusal says nothing about the first request. */ async (code, status) => {
    const harness = await RouterTestingHarness.create(`/adventures/${ADVENTURE}/create`);
    const root = harness.routeNativeElement!;
    await settle(harness, () => !!root.querySelector('[data-characters]'));
    type(root, '#playthrough-title', 'First watch');
    type(root, '#character-name', 'Mara');
    server.lose = 1;
    server.refusals.push([code, status]);
    submit(root);
    await settle(harness, () => server.posts.length === 1 && root.textContent!.includes('The reply was lost'));
    submit(root);
    await settle(harness, () => server.posts.length === 2 && !root.querySelector('[role="status"]'));
    expect(root.textContent).toContain('The reply was lost');
    expect(root.textContent).not.toContain('Nothing was created');
    submit(root);
    await settle(harness, () => TestBed.inject(Router).url.startsWith('/saved/'));
    expect(server.posts).toEqual([server.posts[0], server.posts[0], server.posts[0]]);
  });

  it('gives the reason of a refusal that judges the choices, or that no lost request came before', /** Then nothing was created indeed. */ async () => {
    const harness = await RouterTestingHarness.create(`/adventures/${ADVENTURE}/create`);
    const root = harness.routeNativeElement!;
    await settle(harness, () => !!root.querySelector('[data-characters]'));
    type(root, '#playthrough-title', 'First watch');
    type(root, '#character-name', 'Mara');
    server.refusals.push(['CREATION_BUSY', 409], ['CREATION_CHOICES_INVALID', 422], ['CREATION_REQUEST_CONFLICT', 409]);
    submit(root);
    await settle(harness, () => root.textContent!.includes('The engine is busy. Nothing was created'));
    server.lose = 1;
    submit(root);
    await settle(harness, () => root.textContent!.includes('The reply was lost'));
    submit(root);
    await settle(harness, () => root.textContent!.includes('did not accept these choices'));
    submit(root);
    await settle(harness, () => root.textContent!.includes('already used with other choices'));
    submit(root);
    await settle(harness, () => TestBed.inject(Router).url.startsWith('/saved/'));
    expect(new Set(server.posts.slice(0, 4).map((sent) => sent['requestId'])).size).toBe(1);
    expect(server.posts[4]['requestId']).not.toBe(server.posts[0]['requestId']);
  });

  it('accepts only the ready-made characters of the revision and language it asked for', /** Validation fails closed. */ () => {
    const parse = (body: unknown) => parseReadyCharacters(body, REVISION, 'en');
    const scout = character('scout', 'Scout', 2, 2);
    expect(parse(characters([]))).toEqual([]);
    expect(parse(characters())[0].attributes.map((value) => [value.id, value.name.text, value.value])).toEqual([['awareness', 'Awareness', 2], ['might', 'Might', 2]]);
    // A pack without the language answers in its own and says so; the flag must agree with the language.
    const italian = { text: 'Esploratore', locale: 'it', fallback: true };
    expect(parse(characters([{ ...scout, name: italian }]))[0].name).toEqual({ text: 'Esploratore', locale: 'it' });
    for (const bad of [
      characters([scout], OTHER), { ...characters(), locale: 'it' }, { ...characters(), owner: 'x' }, { contentRevisionId: REVISION, locale: 'en' },
      characters([scout, scout]), characters([{ ...scout, archetypeId: 'Not an id' }]), characters([{ ...scout, items: [] }]),
      characters([{ ...scout, name: { ...italian, fallback: false } }]), characters([{ ...scout, name: { ...english('Scout'), locale: 'fr' } }]),
      characters([{ ...scout, skills: [{ id: 'bladework', name: english('Bladework'), value: -1 }] }]),
      characters([{ ...scout, skills: [scout.skills[0], scout.skills[0]] }]), characters(Array.from({ length: 33 }, (_, index) => character(`c${index}`, 'C', 0, 0))),
    ]) expect(() => parse(bad), JSON.stringify(bad).slice(0, 120)).toThrow();
  });

  it('preselects the first ready-made character and creates the one the player chose', /** What is shown is what is sent. */ async () => {
    server.characters = () => json(characters([character('scout', 'Scout', 2, 2), character('watcher', 'Watcher', 4, 0)]));
    const harness = await RouterTestingHarness.create(`/adventures/${ADVENTURE}/create`);
    const root = harness.routeNativeElement!;
    await settle(harness, () => !!root.querySelector('[data-characters]'));
    const radio = (id: string) => root.querySelector<HTMLInputElement>(`[data-archetype-id="${id}"] input`)!;
    expect([radio('scout').checked, radio('watcher').checked, radio('').checked]).toEqual([true, false, false]);
    const values = root.querySelector(`#${radio('scout').getAttribute('aria-describedby')}`)!;
    expect([...values.querySelectorAll('p')].map((line) => line.textContent)).toEqual(['Attributes: Awareness 2, Might 2', 'Skills: Trailcraft 1, Bladework 2']);
    type(root, '#playthrough-title', 'First watch');
    type(root, '#character-name', 'Mara');
    server.lose = 3;
    for (const [id, choices] of [
      ['scout', { name: 'Mara', archetypeId: 'scout', attributes: {}, skills: {} }],
      ['watcher', { name: 'Mara', archetypeId: 'watcher', attributes: {}, skills: {} }],
      ['', { name: 'Mara', attributes: {}, skills: {} }],
    ] as const) {
      const sent = server.posts.length;
      radio(id).click();
      await harness.fixture.whenStable();
      submit(root);
      await settle(harness, () => server.posts.length === sent + 1 && !root.querySelector('[role="status"]'));
      expect(server.posts[sent]['choices']).toEqual(choices);
    }
    expect(new Set(server.posts.map((body) => body['requestId'])).size).toBe(3);
  });

  it('says when the ready-made characters cannot be read, each time, and reads them again', /** A failed read is not an empty list. */ async () => {
    server.characters = () => json({ code: 'PACK_READ_CONTENT_UNAVAILABLE' }, 503);
    const harness = await RouterTestingHarness.create(`/adventures/${ADVENTURE}/create`);
    const root = harness.routeNativeElement!;
    const warning = () => root.querySelector('[data-characters-unavailable] [role="alert"]');
    const again = () => root.querySelector<HTMLButtonElement>('[data-characters-unavailable] button')!;
    await settle(harness, () => warning() !== null);
    expect(root.querySelector('[data-characters], [data-no-characters]')).toBeNull();
    // An alert is announced when it is inserted, so a second failure needs a new one; the button keeps the focus.
    const first = warning();
    again().focus();
    again().click();
    await settle(harness, () => warning() !== null && warning() !== first);
    expect(document.activeElement).toBe(again());

    server.characters = (revision) => json(characters(undefined, revision));
    again().click();
    await settle(harness, () => !!root.querySelector('[data-characters]'));
    expect(root.querySelector('[data-characters-unavailable]')).toBeNull();
    await settle(harness, () => document.activeElement === root.querySelector('[data-archetype-id="scout"] input:checked'));
  });

  it('repeats a lost creation although the characters were read again meanwhile', /** A list that arrives late may not change the request. */ async () => {
    server.characters = () => json({ code: 'PACK_READ_CONTENT_UNAVAILABLE' }, 503);
    const harness = await RouterTestingHarness.create(`/adventures/${ADVENTURE}/create`);
    const root = harness.routeNativeElement!;
    await settle(harness, () => !!root.querySelector('[data-characters-unavailable]'));
    type(root, '#playthrough-title', 'First watch');
    type(root, '#character-name', 'Mara');
    server.lose = 2;
    submit(root);
    await settle(harness, () => server.posts.length === 1 && root.textContent!.includes('The reply was lost'));
    expect(server.posts[0]['choices']).toEqual({ name: 'Mara', attributes: {}, skills: {} });
    server.characters = (revision) => json(characters(undefined, revision));
    root.querySelector<HTMLButtonElement>('[data-characters-unavailable] button')!.click();
    await settle(harness, () => !!root.querySelector('[data-archetype-id=""] input:checked'));
    submit(root);
    await settle(harness, () => server.posts.length === 2 && !root.querySelector('[role="status"]'));
    expect(server.posts[1]).toEqual(server.posts[0]);
  });

  it('keeps the character of a lost request for its own version only', /** Another version is another request, so it starts from its own first character. */ async () => {
    server.packs = [pack(), { ...pack(ADVENTURE, LATER), packVersion: '1.1.0' }];
    server.characters = (revision) => revision === LATER ? json(characters([character('watcher', 'Watcher', 4, 0)], revision)) : json({ code: 'PACK_READ_CONTENT_UNAVAILABLE' }, 503);
    const harness = await RouterTestingHarness.create(`/adventures/${ADVENTURE}/create`);
    const root = harness.routeNativeElement!;
    await settle(harness, () => !!root.querySelector('form'));
    root.querySelector<HTMLInputElement>(`#revision-${REVISION}`)!.click();
    await settle(harness, () => !!root.querySelector('[data-characters-unavailable] [role="alert"]'));
    type(root, '#playthrough-title', 'First watch');
    type(root, '#character-name', 'Mara');
    server.lose = 1;
    submit(root);
    await settle(harness, () => root.textContent!.includes('The reply was lost'));
    root.querySelector<HTMLInputElement>(`#revision-${LATER}`)!.click();
    await settle(harness, () => !!root.querySelector('[data-archetype-id="watcher"] input:checked'));
    // Back at the version of the lost request its untrained character is selected again, until the player selects one.
    server.characters = (revision) => json(characters(undefined, revision));
    root.querySelector<HTMLInputElement>(`#revision-${REVISION}`)!.click();
    await settle(harness, () => !!root.querySelector('[data-archetype-id=""] input:checked'));
    root.querySelector<HTMLInputElement>('[data-archetype-id="scout"] input')!.click();
    await settle(harness, () => !!root.querySelector('[data-archetype-id="scout"] input:checked'));
  });

  it('says when an adventure has no ready-made characters', /** The only character left is named, not implied. */ async () => {
    server.characters = () => json(characters([]));
    const harness = await RouterTestingHarness.create(`/adventures/${ADVENTURE}/create`);
    const root = harness.routeNativeElement!;
    await settle(harness, () => !!root.querySelector('[data-no-characters]'));
    expect(root.querySelector('input[name="character"]')).toBeNull();
  });

  it('offers the characters of the chosen version only', /** Two versions of a sample list two sets. */ async () => {
    server.packs = [pack(), { ...pack(ADVENTURE, LATER), packVersion: '1.1.0' }];
    server.characters = (revision) => json(characters([revision === LATER ? character('watcher', 'Watcher', 4, 0) : character('scout', 'Scout', 2, 2)], revision));
    const harness = await RouterTestingHarness.create(`/adventures/${ADVENTURE}/create`);
    const root = harness.routeNativeElement!;
    await settle(harness, () => !!root.querySelector('form'));
    expect(server.calls.some((url) => url.includes('/characters'))).toBe(false);
    root.querySelector<HTMLInputElement>(`#revision-${REVISION}`)!.click();
    await settle(harness, () => !!root.querySelector('[data-archetype-id="scout"] input:checked'));
    root.querySelector<HTMLInputElement>(`#revision-${LATER}`)!.click();
    await settle(harness, () => !!root.querySelector('[data-archetype-id="watcher"] input:checked'));
    expect(root.querySelector('[data-archetype-id="scout"]')).toBeNull();
  });

  it('keeps the preview creation screen for preview identities', /** The matcher only takes UUIDs. */ async () => {
    const harness = await RouterTestingHarness.create('/adventures/mosslight/create');
    expect(harness.routeNativeElement!.textContent).toContain('This preview does not save it.');
    expect(server.posts).toHaveLength(0);
  });
});
