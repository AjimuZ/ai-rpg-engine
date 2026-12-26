/** Panels and journal (P10.5): strict parsing, localized rendering, hidden-name fallback and older-event paging. */
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { routes } from '../app.routes';
import { LIBRARY_FETCH } from '../library/saved-library-client';
import { STORY_DRAFT_STORAGE } from '../preview/story-input-state';
import { CampaignProtocolError, PanelComing, parsePlayPanels } from './campaign-protocol';
import { bondReasonMessage, calendarPhrase, clockMessage, comingPhrase, conditionMessage, deadlineMessage, informantMessage, promiseConditionMessage, promiseDueMessage, promiseMessage, stanceMessage } from './campaign-messages';
import { ADVENTURE, CAMPAIGN, CampaignServer, MemoryStore, NEIGHBOUR, OP2, panelsBody, syncProvider } from './fixtures';

/** One dated event three days ahead with an Italian name, and the promise of {@link panelsBody} with its time (P22.10-B). */
const COMING: PanelComing = {
  events: [{ eventId: 'night-market', name: { text: 'Mercato notturno', locale: 'it', fallback: true },
    place: { id: 'grove', name: { text: 'Quiet Grove', locale: 'en', fallback: false } }, clock: { seconds: 410_400, day: 5, hour: 18, minute: 0, second: 0 },
    calendar: { part: { text: 'Dusk', locale: 'en', fallback: false }, weekday: { text: 'Market Day', locale: 'en', fallback: false }, date: null } }],
  deadlines: [{ commitmentId: OP2, creditor: 'Warden', terms: 'Guard the gate.', termsLocale: 'en',
    starts: null, clock: { seconds: 100_000, day: 2, hour: 3, minute: 46, second: 40 }, calendar: null }],
};

/** Wait until the routed screen satisfies a predicate. */
async function settle(harness: RouterTestingHarness, ready: () => boolean): Promise<void> {
  for (let attempt = 0; attempt < 80 && !ready(); attempt++) {
    await new Promise((accept) => setTimeout(accept, 0));
    await harness.fixture.whenStable();
  }
  expect(ready()).toBe(true);
}

/** Clone a body and change it, so a spec can break exactly one field. */
function mutate(change: (body: Record<string, any>) => void): unknown {
  const body = JSON.parse(JSON.stringify(panelsBody())) as Record<string, any>;
  change(body);
  return body;
}

describe('Panels parser', /** Every shape the server sends is checked; nothing partial reaches a screen. */ () => {
  it('reads a complete body', /** Values are carried exactly as sent. */ () => {
    const panels = parsePlayPanels(panelsBody(), ADVENTURE, CAMPAIGN);
    expect(panels.stateRevision).toBe(2);
    expect(panels.clock).toEqual({ seconds: 93_660, day: 2, hour: 2, minute: 1, second: 0 });
    expect(panels.character?.attributes[0]).toEqual({ key: 'awareness', name: { text: 'Awareness', locale: 'en', fallback: false }, base: 3, effective: 1 });
    expect(panels.quests.map((quest) => quest.status)).toEqual(['active', 'completed']);
    expect(panels.quests[1].outcome?.rewards[0].quantity).toBe(5);
    expect(panels.bonds.map((bond) => [bond.name, bond.companion, bond.stage?.text, bond.strained])).toEqual([['Ines', true, 'Amici di viaggio', true]]);
    expect(panels.bonds[0].reasons.map((reason) => [reason.cause, reason.effect, reason.questId])).toEqual([['promise-broken', 'worse', null], ['quest-ended', 'better', 'gate']]);
    expect(panels.journal.map((entry) => entry.sequence)).toEqual([4, 3]);
    expect(panels.nextBefore).toBeNull();
  });

  it('accepts a body without a character or any pack name', /** A legacy campaign and unavailable content stay readable. */ () => {
    const panels = parsePlayPanels(mutate((body) => { body['character'] = null; body['contentAvailable'] = false; body['resources'][0]['name'] = null; }), ADVENTURE, CAMPAIGN);
    expect(panels.character).toBeNull();
    expect(panels.resources[0].name).toBeNull();
  });

  it('reads the calendar an adventure declares', /** The member is absent, not null, without one (P22.10). */ () => {
    expect(parsePlayPanels(panelsBody(), ADVENTURE, CAMPAIGN).calendar).toBeNull();
    const name = (text: string) => ({ text, locale: 'en', fallback: false });
    const calendar = { part: name('Dusk'), weekday: name('Market Day'), date: { day: 3, month: name('Frost'), year: 412 } };
    expect(parsePlayPanels(mutate((body) => { body['calendar'] = calendar; }), ADVENTURE, CAMPAIGN).calendar).toEqual(calendar);
    const bare = { part: name('Dusk'), weekday: null, date: null };
    expect(parsePlayPanels(mutate((body) => { body['calendar'] = bare; }), ADVENTURE, CAMPAIGN).calendar).toEqual(bare);
    for (const broken of [null, { ...bare, part: null }, { ...bare, date: { day: 3, month: null, year: null } }, { ...bare, date: { day: -1, month: name('Frost'), year: null } }]) {
      expect(() => parsePlayPanels(mutate((body) => { body['calendar'] = broken; }), ADVENTURE, CAMPAIGN)).toThrow(CampaignProtocolError);
    }
  });

  it('reads what is coming', /** The member is absent, not null, when nothing is announced and no deadline is near (P22.10-B). */ () => {
    const read = (coming: unknown) => parsePlayPanels(mutate((body) => { body['coming'] = coming; }), ADVENTURE, CAMPAIGN).coming;
    expect(parsePlayPanels(panelsBody(), ADVENTURE, CAMPAIGN).coming).toBeNull();
    expect(read(COMING)).toEqual(COMING);
    const [event] = COMING.events;
    const [deadline] = COMING.deadlines;
    for (const broken of [null, { events: [] }, { ...COMING, events: [{ ...event, name: null }] }, { ...COMING, events: [{ ...event, calendar: null }] },
      { ...COMING, events: Array(21).fill(event) }, { ...COMING, deadlines: [{ ...deadline, commitmentId: 'x' }] },
      { ...COMING, deadlines: [{ ...deadline, terms: ' ' }] }, { ...COMING, deadlines: [{ ...deadline, clock: null }] }]) {
      expect(() => read(broken)).toThrow(CampaignProtocolError);
    }
  });

  it.each<[string, (body: Record<string, any>) => void]>([
    ['a foreign campaign', (body) => { body['scope']['campaignId'] = '00000000-0000-4000-8000-0000000000ff'; }],
    ['an unknown quest status', (body) => { body['quests'][0]['status'] = 'undiscovered'; }],
    ['an unknown stance', (body) => { body['knowledge']['discoveries'][0]['stance'] = 'CERTAIN'; }],
    ['a negative time of learning', (body) => { body['knowledge']['discoveries'][0]['learnedWorldTime'] = -1; }],
    ['an impossible hour', (body) => { body['clock']['hour'] = 24; }],
    ['a negative quantity', (body) => { body['inventory'][0]['quantity'] = -1; }],
    ['a non-integer value', (body) => { body['resources'][0]['current'] = 1.5; }],
    ['a zero journal cursor', (body) => { body['journal']['nextBefore'] = 0; }],
    ['an oversized journal page', (body) => { body['journal']['entries'] = Array.from({ length: 101 }, () => body['journal']['entries'][0]); }],
    ['a blank statement', (body) => { body['journal']['entries'][0]['statement'] = ' '; }],
    ['more listed discoveries than the total', (body) => { body['knowledge']['discoveriesTotal'] = 0; }],
    ['an unknown condition of a promise', (body) => { body['knowledge']['promises'][0]['keptBy'] = 'hope'; }],
    ['a promise kept by an unnamed quest', (body) => { body['knowledge']['promises'][0]['questId'] = null; }],
    ['a body without bonds', (body) => { delete body['bonds']; }],
    ['an unknown cause of a bond', (body) => { body['bonds'][0]['reasons'][0]['cause'] = 'magic'; }],
    ['an unknown effect on a bond', (body) => { body['bonds'][0]['reasons'][0]['effect'] = 'plus-3'; }],
    ['the end of an unnamed quest', (body) => { body['bonds'][0]['reasons'][1]['questId'] = null; }],
    ['a quest beside another cause', (body) => { body['bonds'][0]['reasons'][0]['questId'] = 'gate'; }],
    ['more reasons than the server tells', (body) => { body['bonds'][0]['reasons'] = Array.from({ length: 4 }, () => body['bonds'][0]['reasons'][0]); }],
    ['a strain on a bond that has not begun', (body) => { body['bonds'][0]['stage'] = null; }],
    ['a bond that does not say where a romance stands', (body) => { delete body['bonds'][0]['romance']; }],
    ['an unknown standing of a romance', (body) => { body['bonds'][0]['romance'] = 'married'; }],
    ['an unknown taste', (body) => { body['bonds'][0]['tastes'][0]['taste'] = 'neutral'; }],
    ['an unsupported text language', (body) => { body['quests'][0]['name']['locale'] = 'fr'; }],
    ['a non-object body', (body) => { for (const key of Object.keys(body)) delete body[key]; }],
  ])('refuses %s', /** One broken field rejects the whole body. */ (_name, change) => {
    expect(() => parsePlayPanels(mutate(change), ADVENTURE, CAMPAIGN)).toThrow(CampaignProtocolError);
  });
});

describe('Panels wording', /** Pure formatting of the display lines. */ () => {
  it('numbers days from one and pads the time', /** Matches the server's calendar reading. */ () => {
    expect(clockMessage({ seconds: 0, day: 1, hour: 0, minute: 0, second: 0 }, 'en')).toBe('Day 1, 00:00');
    expect(clockMessage({ seconds: 93_660, day: 2, hour: 2, minute: 1, second: 0 }, 'en')).toBe('Day 2, 02:01');
  });

  it('tells the moment in the words of the adventure', /** Every name keeps the language it is written in (P22.10). */ () => {
    const part = { text: 'Dusk', locale: 'en', fallback: true } as const;
    const weekday = { text: 'Giorno di mercato', locale: 'it', fallback: false } as const;
    const text = (calendar: Parameters<typeof calendarPhrase>[0]) => calendarPhrase(calendar).map((run) => run.text).join('');
    expect(text({ part, weekday, date: { day: 3, month: part, year: 412 } })).toBe('Giorno di mercato, Dusk, 3 Dusk 412');
    expect(text({ part, weekday: null, date: { day: 3, month: part, year: null } })).toBe('Dusk, 3 Dusk');
    expect(calendarPhrase({ part, weekday, date: null })).toEqual([{ text: 'Giorno di mercato', lang: 'it' }, { text: ', ', lang: null }, { text: 'Dusk', lang: 'en' }]);
  });

  it('says how far away a coming moment is', /** Days change at midnight, not after 24 hours (P22.10-B). */ () => {
    const at = (day: number, hour: number) => ({ seconds: (day - 1) * 86_400 + hour * 3_600, day, hour, minute: 0, second: 0 });
    const text = (...moment: Parameters<typeof comingPhrase>) => comingPhrase(...moment).map((run) => run.text).join('');
    expect(text(at(2, 23), at(2, 23), null, 'en')).toBe('Today · Day 2, 23:00');
    expect(text(at(2, 23), at(3, 1), null, 'en')).toBe('Tomorrow · Day 3, 01:00');
    expect(text(at(4, 0), at(3, 22), null, 'en')).toBe('Already begun · Day 3, 22:00');
    const [event] = COMING.events;
    expect(text(at(2, 2), event.clock, event.calendar, 'en')).toBe('In 3 days · Day 5, 18:00 · Market Day, Dusk');
    expect(comingPhrase(at(2, 2), event.clock, event.calendar, 'en').at(-1)).toEqual({ text: 'Dusk', lang: 'en' });
    const [deadline] = parsePlayPanels(mutate((body) => { body['coming'] = COMING; }), ADVENTURE, CAMPAIGN).coming!.deadlines;
    expect(deadlineMessage(deadline, 'en')).toBe('After that, you can no longer keep your promise to Warden.');
    expect(deadlineMessage({ ...deadline, creditor: null }, 'en')).toBe('After that, this promise can no longer be kept.');
    const meeting = { ...deadline, starts: at(2, 1) };
    expect(deadlineMessage(meeting, 'en')).toBe('You can arrive until Day 2, 03:46. After that, you have missed the meeting with Warden.');
    expect(deadlineMessage({ ...meeting, creditor: null }, 'en')).toBe('You can arrive until Day 2, 03:46. After that, you have missed the meeting.');
    // A definition ID has at most 128 characters, and one that long must not hide the other panels.
    const long = `e${'x'.repeat(127)}`;
    const distant = { ...COMING, events: [{ ...COMING.events[0], eventId: long }] };
    expect(parsePlayPanels(mutate((body) => { body['coming'] = distant; }), ADVENTURE, CAMPAIGN).coming!.events[0].eventId).toBe(long);
  });

  it('describes conditions, stances and promises without claiming truth', /** Stances name how the player holds a statement. */ () => {
    const panels = parsePlayPanels(panelsBody(), ADVENTURE, CAMPAIGN);
    expect(conditionMessage(panels.conditions[0], 'en')).toBe('Dazed ×1, 3 rounds left');
    expect(stanceMessage('RUMORED')).toBe('A rumor you heard');
    expect(informantMessage(panels.discoveries[0], 'en')).toBe('Heard from Warden, Day 1, 00:01. Not verified.');
    expect(informantMessage({ ...panels.discoveries[0], stance: 'KNOWS' }, 'en')).toBe('Told by Warden, Day 1, 00:01');
    expect(informantMessage({ ...panels.discoveries[0], informant: null }, 'en')).toBeNull();
    expect(promiseMessage(panels.promises[0])).toBe('Promise · you owe Warden');
    expect(promiseDueMessage(panels.promises[0], 'en')).toBe('Due Day 2, 03:46');
    expect(promiseDueMessage({ ...panels.promises[0], overdue: true }, 'en')).toBe('Overdue since Day 2, 03:46');
    expect(promiseDueMessage({ ...panels.promises[0], dueWorldTime: null }, 'en')).toBeNull();
  });

  it('says what keeps a promise the player owes', /** The quest keeps the language of its name; everything else ends some other way. */ () => {
    const { promises, quests } = parsePlayPanels(panelsBody(), ADVENTURE, CAMPAIGN);
    const text = (change: object, known = quests) => promiseConditionMessage({ ...promises[0], ...change }, known).map((run) => run.text).join('');
    const name = quests.find((quest) => quest.id === 'survey')!.name!;
    expect(promiseConditionMessage(promises[0], quests).at(-1)).toEqual({ text: name.text, lang: name.locale });
    expect(text({}, [])).toBe('Kept when you complete the quest: survey');
    expect(text({ keptBy: 'word', questId: null })).toBe('Kept when you tell Warden so in person');
    expect(text({ keptBy: 'return', questId: null })).toBe('Kept when you speak with Warden again after a journey');
    expect(text({ keptBy: 'meeting', questId: null })).toBe('Kept when you are there at the agreed time');
    expect(text({ keptBy: 'debt', questId: null })).toBe('Kept when you give Warden what you owe in person');
    expect(text({ keptBy: null, questId: null })).toBe('');
  });

  it('says what changed a bond, without a number', /** The quest keeps the language of its name and falls back to its identifier. */ () => {
    const reason = parsePlayPanels(panelsBody(), ADVENTURE, CAMPAIGN).bonds[0].reasons[1];
    const text = (change: object) => bondReasonMessage({ ...reason, ...change }).map((run) => run.text).join('');
    expect(bondReasonMessage({ ...reason, questName: { text: 'Accendi la porta', locale: 'it', fallback: true } })).toContainEqual({ text: 'Accendi la porta', lang: 'it' });
    expect(text({ questName: null })).toBe('Brought you closer: how the quest “gate” ended');
    const other = { questId: null, questName: null };
    expect(text({ ...other, cause: 'spoken-to' })).toBe('Brought you closer: talking together');
    expect(text({ ...other, cause: 'gift', effect: 'worse' })).toBe('Drove you apart: something you gave');
    expect(text({ ...other, cause: 'trade', effect: 'mixed' })).toBe('Did both good and harm: a trade');
    expect(text({ ...other, cause: 'promise-kept' })).toBe('Brought you closer: a promise you kept');
    expect(text({ ...other, cause: 'encounter-ended' })).toBe('Brought you closer: how a fight ended');
    expect(text({ ...other, cause: 'deed' })).toBe('Brought you closer: what they saw you do');
    expect(text({ ...other, cause: 'moment-chosen', effect: 'worse' })).toBe('Drove you apart: how you handled a moment that asked for a choice');
    expect(text({ ...other, cause: 'contest-ended' })).toBe('Brought you closer: how it ended when you tried to win them over');
  });
});

describe('Panels in the playthrough view', /** The routed view shows the server's panels and never submits anything. */ () => {
  let server: CampaignServer;
  beforeEach(/** Fresh server and router per test. */ () => {
    server = new CampaignServer();
    TestBed.configureTestingModule({ providers: [provideRouter(routes), { provide: LIBRARY_FETCH, useValue: server.fetch },
      { provide: STORY_DRAFT_STORAGE, useValue: new MemoryStore() }, syncProvider(new MemoryStore())] });
  });
  afterEach(/** Destroying the fixture aborts the long-poll follower. */ () => TestBed.resetTestingModule());

  /** Open the playthrough and wait for the panels. */
  async function open(): Promise<HTMLElement> {
    const harness = await RouterTestingHarness.create();
    await harness.navigateByUrl(`/saved/${ADVENTURE}?playthrough=${CAMPAIGN}`);
    const root = harness.routeNativeElement as HTMLElement;
    await settle(harness, () => root.querySelector('[data-panels]') !== null);
    current = harness;
    return root;
  }
  let current: RouterTestingHarness;

  it('shows the clock, sheet, conditions, equipment, quests, knowledge and events', /** Everything comes from one revision. */ async () => {
    const root = await open();
    expect(root.querySelector('[data-clock]')!.textContent).toContain('Day 2, 02:01');
    expect(root.querySelector('[data-place]')!.textContent).toContain('Lantern Shelter');
    // An attribute changed by a condition shows the effective value and the base.
    expect(root.querySelector('[data-attribute="awareness"] dd')!.textContent).toBe('1 (base 3)');
    expect(root.querySelector('[data-attribute="might"] dd')!.textContent).toBe('2');
    expect(root.querySelector('[data-resource="vigor"]')!.textContent).toContain('6 / 8');
    expect(root.querySelector('[data-resource="vigor"] meter')!.getAttribute('aria-label')).toBe('Vigor');
    expect(root.querySelector('[data-condition="dazed"]')!.textContent).toContain('3 rounds left');
    expect(root.querySelector('[data-item="sword"]')!.textContent).toContain('Worn (main-hand)');
    expect(root.querySelector('[data-item="coin"]')!.textContent).toContain('× 10');
    expect(root.querySelector('[data-slot="main-hand"]')!.textContent).toContain('Sword');
    const survey = root.querySelector('[data-quest="survey"]')!;
    expect(survey.textContent).toContain('In progress');
    expect(survey.querySelector('[data-objective="reach"]')!.textContent).toContain('Done');
    expect(survey.querySelector('[data-objective="provisions"]')!.textContent).toContain('Optional');
    const gate = root.querySelector('[data-quest="gate"]')!;
    expect(gate.querySelector('[data-outcome]')!.textContent).toContain('Success');
    expect(gate.querySelector('.rewards')!.textContent).toContain('Coin × 5');
    expect(root.querySelector('[data-stance="RUMORED"]')!.textContent).toContain('A rumor you heard');
    expect(root.querySelector('[data-stance="RUMORED"] [data-informant]')!.textContent).toBe('Heard from Warden, Day 1, 00:01. Not verified.');
    expect(root.querySelector('[data-direction="YOU_OWE"]')!.textContent).toContain('you owe Warden');
    expect(root.querySelector('[data-direction="YOU_OWE"] [data-kept-by]')!.textContent).toContain('Kept when you complete the quest: ');
    expect([...root.querySelectorAll('[data-event]')].map((node) => node.getAttribute('data-event'))).toEqual(['4', '3']);
    expect(root.querySelector('[data-older]')).toBeNull();
    // Reading the panels only issued GETs.
    expect(server.calls.some((url) => url.includes('/panels?'))).toBe(true);
    expect(server.calls.some((url) => url.includes('/commands'))).toBe(false);
  });

  it('shows what is coming: the events everybody knows of and the promises with a time', /** Nothing is shown when nothing is coming. */ async () => {
    server.panelsBody = mutate((body) => { body['coming'] = COMING; });
    const coming = (await open()).querySelector('[data-coming]')!;
    const text = (node: Element) => node.textContent!.replace(/\s+/g, ' ').trim();
    const event = coming.querySelector('[data-dated="night-market"]')!;
    expect([...event.querySelectorAll('p')].map(text)).toEqual(['Mercato notturno · Quiet Grove', 'In 3 days · Day 5, 18:00 · Market Day, Dusk']);
    expect(event.querySelector('strong')!.getAttribute('lang')).toBe('it');
    const deadline = coming.querySelector(`[data-deadline="${OP2}"]`)!;
    expect([...deadline.querySelectorAll('p')].map(text)).toEqual(['Guard the gate.', 'Today · Day 2, 03:46', 'After that, you can no longer keep your promise to Warden.']);
  });

  it('has no section for what is coming while nothing is', /** Most adventures declare no dates. */ async () => {
    expect((await open()).querySelector('[data-coming]')).toBeNull();
  });

  it('shows a bond in words: what it has become, what stands in its way, why, and what the person likes', /** No number is shown. */ async () => {
    const root = await open();
    const bond = root.querySelector(`[data-bond="${NEIGHBOUR}"]`)!;
    const text = (node: Element) => node.textContent!.replace(/\s+/g, ' ').trim();
    expect(text(bond.querySelector('p')!)).toBe('Ines · Amici di viaggio');
    expect(bond.querySelector('[data-bond-stage]')!.getAttribute('lang')).toBe('it');
    expect(bond.querySelector('[data-companion]')).not.toBeNull();
    expect(text(bond.querySelector('[data-strained]')!)).toBe('Something stands between you now.');
    expect([...bond.querySelectorAll('[data-cause]')].map(text)).toEqual(['Drove you apart: a promise you broke (Day 2, 01:00)',
      'Brought you closer: how the quest “Light the Gate” ended (Day 1, 00:01)']);
    expect(bond.querySelector('[data-romance]')).toBeNull();
    // What the person loves comes first; an item without a public name keeps its identifier.
    expect([...bond.querySelectorAll('[data-taste]')].map(text)).toEqual(['Loves: far:pack#pear', 'Dislikes: Coin']);
  });

  it.each([['together', 'You are a couple.'], ['left', 'Your romance is over: the other person stepped back.']])('says in words where a romance stands: %s',
    /** The server sends it only while the player has romance turned on. */ async (standing, words) => {
      server.panelsBody = mutate((body) => { body['bonds'][0]['romance'] = standing; });
      const told = (await open()).querySelector(`[data-bond="${NEIGHBOUR}"] [data-romance]`)!;
      expect([told.getAttribute('data-romance'), told.textContent]).toEqual([standing, words]);
    });

  it('has no section for bonds while there are none', /** Most adventures declare none. */ async () => {
    server.panelsBody = mutate((body) => { body['bonds'] = []; });
    expect((await open()).querySelector('[data-bonds]')).toBeNull();
  });

  it('falls back to identifiers and says so when pack names are unavailable', /** Hidden names are never invented. */ async () => {
    server.panelsBody = panelsBody({ contentAvailable: false });
    const root = await open();
    expect(root.querySelector('[data-content-missing]')!.textContent).toContain('cannot be shown');
    expect(root.querySelector('[data-item="sword"]')!.textContent).toContain('sword');
    expect(root.querySelector('[data-resource="vigor"]')!.textContent).toContain('vigor');
    expect(root.querySelector('[data-attribute="awareness"] dt')!.textContent).toBe('awareness');
  });

  it('shows what a question of a quest was answered with', /** In the language it was learned in; until then only the question is there. */ async () => {
    const question = { id: 'culprit', description: { text: 'Find out who moved the stone.', locale: 'en', fallback: false }, optional: false, satisfied: false, answer: null };
    server.panelsBody = mutate((body) => {
      body['quests'][0]['objectives'] = [question, { ...question, id: 'motive', satisfied: true, answer: { text: 'Il guardiano ha paura.', locale: 'it', fallback: true } }];
    });
    const survey = (await open()).querySelector('[data-quest="survey"]')!;
    expect(survey.querySelector('[data-objective="culprit"]')!.textContent).toContain('Find out who moved the stone.');
    expect([...survey.querySelectorAll('[data-answer]')].map((answer) => answer.closest('[data-objective]')!.getAttribute('data-objective'))).toEqual(['motive']);
    const answer = survey.querySelector('[data-answer]')!;
    expect(answer.textContent!.replace(/\s+/g, ' ').trim()).toBe('You found out: Il guardiano ha paura.');
    expect(answer.querySelector('[lang="it"]')!.textContent).toBe('Il guardiano ha paura.');
    expect(survey.querySelector('[data-fallback]')!.textContent).toContain('original Italian');
  });

  it('discloses source-language text and tags its language', /** A fallback quest text shows the shared notice. */ async () => {
    server.panelsBody = mutate((body) => { body['quests'][0]['name'] = { text: 'Trova la pietra', locale: 'it', fallback: true }; });
    const root = await open();
    const survey = root.querySelector('[data-quest="survey"]')!;
    expect(survey.querySelector('strong')!.getAttribute('lang')).toBe('it');
    expect(survey.querySelector('[data-fallback]')!.textContent).toContain('original Italian');
  });

  it('loads older journal events on request and appends them after the newest', /** The cursor comes from the server. */ async () => {
    server.panelsBody = panelsBody({ nextBefore: 3 });
    const older = JSON.parse(JSON.stringify(panelsBody()));
    older.journal = { entries: [{ sequence: 2, type: 'QUEST_ACCEPTED', stateRevision: 1, clock: { seconds: 0, day: 1, hour: 0, minute: 0, second: 0 },
      statement: 'Mara accepts the quest survey.' }], nextBefore: null };
    server.olderPages.set(3, older);
    const root = await open();
    const button = root.querySelector('[data-older]') as HTMLButtonElement;
    expect(button).not.toBeNull();
    button.click();
    await settle(current, () => root.querySelectorAll('[data-event]').length === 3);
    expect([...root.querySelectorAll('[data-event]')].map((node) => node.getAttribute('data-event'))).toEqual(['4', '3', '2']);
    expect(root.querySelector('[data-older]')).toBeNull();
    expect(server.calls.filter((url) => url.includes('before=3')).length).toBe(1);
  });
});
