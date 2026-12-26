/**
 * The in-game book (P22.9): strict parsing of both replies, and the screen, which reads nothing until it is opened, keeps what is open
 * until the next reply is there, leads back the way the player came, and reads again when the playthrough moves on. The server is
 * simulated; what it may say is covered by its own tests.
 */
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { routes } from '../app.routes';
import { LIBRARY_FETCH } from '../library/saved-library-client';
import { STORY_DRAFT_STORAGE } from '../preview/story-input-state';
import { CampaignBook } from './campaign-book';
import { BOOK_SECTIONS, BookSection, parseBookIndex, parseBookPage } from './campaign-book-protocol';
import { CampaignProtocolError } from './campaign-protocol';
import { ADVENTURE, CAMPAIGN, CampaignServer, MemoryStore, NEIGHBOUR, OP2, OTHER_CAMPAIGN, SCOPE, syncProvider } from './fixtures';

type Body = Record<string, any>;
const clock = (day: number) => ({ seconds: (day - 1) * 86_400, day, hour: 0, minute: 0, second: 0 });
const text = (value: string, locale = 'en', fallback = false) => ({ text: value, locale, fallback });
const link = (ref: string, name: string | null) => ({ ref, name: name === null ? null : text(name) });
const event = (sequence: number, statement: string, place: unknown = link('grove', 'Quiet Grove')) => ({ sequence, type: 'ACTOR_MOVED', stateRevision: 1,
  clock: clock(1), place, statement });

/** What both replies start with. */
function about(section: BookSection, revision = 2): Body {
  return { scope: { ...SCOPE, contentRevisionId: OP2, stateRevision: revision }, locale: 'en', contentAvailable: true, section };
}

function index(section: BookSection, entries: unknown[], options: Body = {}): Body {
  const past = section === 'chronicle';
  return { ...about(section, options['revision'] ?? 2), total: past ? null : options['total'] ?? entries.length,
    fresh: past ? null : options['fresh'] ?? entries.filter((entry) => (entry as Body)['fresh']).length, seen: options['seen'] ?? null, entries: past ? [] : entries, events: past ? entries : [], next: options['next'] ?? null };
}

/** One line of an index, read before and without a bookmark. */
const line = (ref: string, name: string | null, state: string, at: unknown = null, marks: Body = {}) => ({ ...link(ref, name), state, clock: at, fresh: false, pinned: false, ...marks });
const PLACES = [line('trailhead', 'Lantern Shelter', 'here', clock(2)), line('grove', 'Quiet Grove', 'visited', clock(1)), line('mill', null, 'heard')];
const BLANK = { pinned: false, note: null, shared: false, version: 0 };

/** One page; only the part of its section is there. */
function page(section: BookSection, entry: unknown, part: Body = {}): Body {
  return { ...about(section, part['revision'] ?? 2), entry, text: null, place: null, person: null, thing: null, recipe: null, quest: null, tale: null,
    faction: null, meetings: [], turn: null, events: [], nextBefore: null, seen: null, mark: section === 'chronicle' ? null : BLANK,
    ...Object.fromEntries(Object.entries(part).filter(([key]) => key !== 'revision')) };
}

const GROVE = page('places', PLACES[1], { text: text('Still air and old trees.'), place: { first: clock(1), last: clock(1), visits: 1,
  ways: [{ place: link('trailhead', 'Lantern Shelter'), seconds: 600 }], people: [], tales: [] }, events: [event(3, 'Mara moved from Lantern Shelter to Quiet Grove.')] });
const SHELTER = page('places', PLACES[0], { place: { first: clock(1), last: clock(2), visits: 2, ways: [{ place: link('grove', 'Quiet Grove'), seconds: 600 }], people: [], tales: [] } });
/** Two people under what the character calls them, and what one said about the other. */
const KEEPER = line(NEIGHBOUR, 'Gate keeper', 'here', clock(2));
const DEBT = line('0c8f1f8e-6a55-4d43-9d0c-1f4a2b7c9e10', 'The miller owes three sacks.', 'rumored', clock(2));
const PERSON = page('people', KEEPER, { text: text('Wears a grey coat.'), person: { role: text('Trail keeper'),
  first: { sequence: 3, place: link('grove', 'Quiet Grove'), clock: clock(1) },
  last: { place: link('grove', 'Quiet Grove'), clock: clock(2), seen: false, informant: link('9f1c2f55-0c0e-4b57-8a52-3f0d8a6f7b21', 'Old recluse'), missed: clock(3) },
  life: 'captive', bond: { actorId: NEIGHBOUR, name: 'Gate keeper', companion: true, stage: text('Trail friends'), strained: false, romance: 'courting',
    reasons: [{ cause: 'gift', effect: 'better', questId: null, questName: null, clock: clock(2) }], tastes: [{ itemId: 'coin', name: text('Coin'), taste: 'liked' }] },
  stages: [{ sequence: 5, name: text('Trail friends'), clock: clock(2) }],
  vows: [{ kind: 'PROMISE', owed: true, terms: text('I will bring the oil.'), status: 'open', made: clock(1), due: clock(4), ended: null },
    { kind: 'AGREEMENT', owed: false, terms: text('The gate stays open.'), status: 'fulfilled', made: clock(1), due: null, ended: clock(2) }],
  facts: [], told: [DEBT] } });
const TALE = page('tales', DEBT, { tale: { acquisition: 'told', informant: link(NEIGHBOUR, 'Gate keeper'), about: { section: 'places', ref: 'grove', name: text('Quiet Grove') } } });
const RECIPE = page('recipes', line('gust', 'Gust', 'learned', clock(1)), { recipe: { version: 2, actionPoints: 1, focus: 6, cooldownRounds: 3 } });
const WARDENS = page('factions', line('wardens', 'Wardens', 'friendly', clock(2)), { text: text('Keepers of the trail.'),
  faction: { changes: [{ quest: link('survey', 'Find the Waystone'), effect: 'better', clock: clock(2) }] } });
const COIN = page('things', line('coin', 'Coin', 'carried', clock(1)), { thing: { held: 10, appearance: text('A worn copper disc.'), rarity: 'common', rarityName: text('Common') } });
const WOLF = page('adversaries', line('ambush/wolf-1', null, 'escaped', clock(2)), { meetings: [
  { sequence: 9, fight: link('ambush', 'Ambush at the Mill'), place: link('mill', 'Old Mill'), clock: clock(2), round: 3, outcome: 'VICTORY', fate: 'escaped',
    known: { health: 14, guard: 2, resistance: 1, armor: 0 } }] });
const LAMP = page('endings', line('last-lamp', 'The Last Lamp', 'reached', clock(2)), { text: text('The lamp burned until spring.'),
  events: [event(11, 'The scene "The Last Lamp" begins: "Nobody speaks."')] });
const turn = (sequence: number, previous: number | null, next: number | null, passages: unknown[] = []) => page('chronicle', line(String(sequence), 'Quiet Grove', 'told', clock(sequence)),
  { turn: { place: link('grove', 'Quiet Grove'), previous, next, complete: true, passages }, events: [event(sequence, `Event ${sequence}.`)] });

const copy = (body: Body, change: (body: Body) => void): Body => { const next = JSON.parse(JSON.stringify(body)) as Body; change(next); return next; };

describe('Replies of the book', /** One broken field refuses the whole reply. */ () => {
  it('reads complete replies of every section', /** Values are carried exactly as sent. */ () => {
    expect(parseBookIndex(index('places', PLACES, { next: 25, total: 30 }), ADVENTURE, CAMPAIGN, 'places')).toMatchObject({ total: 30, next: 25, stateRevision: 2 });
    expect(parseBookIndex(index('chronicle', [event(3, 'It rains.', null)]), ADVENTURE, CAMPAIGN, 'chronicle').events[0].place).toBeNull();
    expect(parseBookPage(GROVE, ADVENTURE, CAMPAIGN, 'places', 'grove').place?.ways[0].seconds).toBe(600);
    expect(parseBookPage(COIN, ADVENTURE, CAMPAIGN, 'things', 'coin').thing?.held).toBe(10);
    expect(parseBookPage(WOLF, ADVENTURE, CAMPAIGN, 'adversaries', 'ambush/wolf-1').meetings[0].known?.health).toBe(14);
    expect(parseBookPage(PERSON, ADVENTURE, CAMPAIGN, 'people', NEIGHBOUR).person).toMatchObject({ life: 'captive', bond: { companion: true }, told: [{ state: 'rumored' }] });
    expect(parseBookPage(TALE, ADVENTURE, CAMPAIGN, 'tales', DEBT.ref).tale?.about?.section).toBe('places');
    expect(parseBookPage(RECIPE, ADVENTURE, CAMPAIGN, 'recipes', 'gust').recipe?.focus).toBe(6);
    expect(parseBookPage(WARDENS, ADVENTURE, CAMPAIGN, 'factions', 'wardens').faction?.changes[0].effect).toBe('better');
    expect(parseBookPage(LAMP, ADVENTURE, CAMPAIGN, 'endings', 'last-lamp').text?.text).toBe('The lamp burned until spring.');
    expect(parseBookPage(turn(3, 1, 5), ADVENTURE, CAMPAIGN, 'chronicle', '3').turn).toMatchObject({ previous: 1, next: 5 });
    for (const section of BOOK_SECTIONS) expect(parseBookIndex(index(section, []), ADVENTURE, CAMPAIGN, section).section).toBe(section);
  });

  it.each<[string, (body: Body) => void]>([
    ['another playthrough', (body) => { body['scope']['campaignId'] = OTHER_CAMPAIGN; }],
    ['another section', (body) => { body['section'] = 'things'; }],
    ['a state of another section', (body) => { body['entries'][0]['state'] = 'carried'; }],
    ['a field nobody promised', (body) => { body['entries'][0]['secret'] = 'vault'; }],
    ['a missing field', (body) => { delete body['entries'][0]['clock']; }],
    ['events outside the chronicle', (body) => { body['events'] = [event(3, 'It rains.')]; }],
    ['fewer entries counted than listed', (body) => { body['total'] = 1; }],
    ['no count', (body) => { body['total'] = null; }],
    ['a cursor before the beginning', (body) => { body['next'] = 0; }],
    ['an unsupported language', (body) => { body['locale'] = 'fr'; }],
    ['more new entries listed than counted', (body) => { body['entries'][0]['fresh'] = true; }],
    ['a reading of a section that has pages', (body) => { body['seen'] = 1; }],
  ])('refuses an index with %s', /** Nothing the server did not promise reaches the screen. */ (_name, change) => {
    expect(() => parseBookIndex(copy(index('places', PLACES), change), ADVENTURE, CAMPAIGN, 'places')).toThrow(CampaignProtocolError);
  });

  it.each<[string, (body: Body) => void]>([
    ['the page of something else', (body) => { body['entry']['ref'] = 'vault'; }],
    ['no facts of its section', (body) => { body['place'] = null; }],
    ['facts of another section', (body) => { body['thing'] = COIN['thing']; }],
    ['fights outside the adversaries', (body) => { body['meetings'] = WOLF['meetings']; }],
    ['a time that does not exist', (body) => { body['place']['first']['hour'] = 24; }],
    ['no place for a bookmark', (body) => { body['mark'] = null; }],
    ['a shared note without words', (body) => { body['mark'] = { ...BLANK, shared: true }; }],
    ['a shared note that is too long', (body) => { body['mark'] = { ...BLANK, note: 'x'.repeat(201), shared: true }; }],
    ['a way with a hidden mark', (body) => { body['place']['ways'][0]['knowledge'] = 'secret'; }],
  ])('refuses a page with %s', /** The page must be exactly the one that was asked for. */ (_name, change) => {
    expect(() => parseBookPage(copy(GROVE, change), ADVENTURE, CAMPAIGN, 'places', 'grove')).toThrow(CampaignProtocolError);
  });

  it.each<[string, (body: Body) => void]>([
    ['the stored place of a person beside the known one', (body) => { body['person']['last']['now'] = 'tower'; }],
    ['a life nobody can have', (body) => { body['person']['life'] = 'undead'; }],
    ['somebody seen and told of at once', (body) => { body['person']['last']['seen'] = true; }],
    ['an open promise that has ended', (body) => { body['person']['vows'][0]['ended'] = clock(2); }],
    ['a kept promise without an end', (body) => { body['person']['vows'][1]['ended'] = null; }],
    ['a value of the bond', (body) => { body['person']['stages'][0]['trust'] = 12; }],
    ['a statement that is a state of something else', (body) => { body['person']['told'][0]['state'] = 'here'; }],
  ])('refuses the page of a person with %s', /** What is known is all the server says. */ (_name, change) => {
    expect(() => parseBookPage(copy(PERSON, change), ADVENTURE, CAMPAIGN, 'people', NEIGHBOUR)).toThrow(CampaignProtocolError);
  });

  it('refuses a standing told as a number, and a statement about nothing the book has', /** Words and pages only. */ () => {
    expect(() => parseBookPage(copy(WARDENS, (body) => { body['faction']['changes'][0]['delta'] = 15; }), ADVENTURE, CAMPAIGN, 'factions', 'wardens')).toThrow(CampaignProtocolError);
    expect(() => parseBookPage(copy(TALE, (body) => { body['tale']['about']['section'] = 'secrets'; }), ADVENTURE, CAMPAIGN, 'tales', DEBT.ref)).toThrow(CampaignProtocolError);
  });

  it('refuses an ending without its epilogue, or with a part of another section', /** Its text is all there is to it. */ () => {
    for (const change of [{ text: null }, { recipe: RECIPE['recipe'] }, { entry: { ...LAMP['entry'], state: 'learned' } }]) {
      expect(() => parseBookPage({ ...LAMP, ...change }, ADVENTURE, CAMPAIGN, 'endings', 'last-lamp')).toThrow(CampaignProtocolError);
    }
  });

  it('refuses an unknown end of a fight', /** The names of the combat panel are closed. */ () => {
    for (const change of [{ outcome: 'DRAW' }, { fate: 'dead' }]) {
      expect(() => parseBookPage(copy(WOLF, (body) => Object.assign(body['meetings'][0], change)), ADVENTURE, CAMPAIGN, 'adversaries', 'ambush/wolf-1')).toThrow(CampaignProtocolError);
    }
  });
});

describe('The book on its own', /** The screen follows the replies. */ () => {
  let server: CampaignServer;
  let fixture: ComponentFixture<CampaignBook>;
  let root: HTMLElement;
  let replies: Record<string, unknown>;
  /** Addresses asked for, without the scope every one of them carries. */
  let asked: string[];
  beforeEach(/** A book of a few pages; an address that is not listed has no page. */ () => {
    server = new CampaignServer();
    asked = [];
    replies = { 'places': index('places', PLACES), 'places/page&ref=grove': GROVE, 'places/page&ref=trailhead': SHELTER, 'things': index('things', [COIN['entry']]),
      'things/page&ref=coin': COIN, 'people': index('people', [KEEPER]), [`people/page&ref=${NEIGHBOUR}`]: PERSON, [`tales/page&ref=${DEBT.ref}`]: TALE,
      'recipes': index('recipes', [RECIPE['entry']]), 'recipes/page&ref=gust': RECIPE, 'factions': index('factions', [WARDENS['entry']]),
      'factions/page&ref=wardens': WARDENS, 'adversaries': index('adversaries', [WOLF['entry']]), 'adversaries/page&ref=ambush%2Fwolf-1': WOLF,
      'endings': index('endings', [LAMP['entry']]), 'endings/page&ref=last-lamp': LAMP,
      'chronicle': index('chronicle', [event(5, 'Event 5.'), event(4, 'Event 4.')], { next: 4 }), 'chronicle/page&ref=3': turn(3, 1, 5, [
        { speaker: null, text: 'The grove is quiet.', locale: 'en' }, { speaker: 'Warden', text: 'Chi va là?', locale: 'it' }]),
      'chronicle/page&ref=5': turn(5, 3, null) };
    server.bookBody = /** A held or failing reply is a function. */ (address) => {
      const key = address.replace(`?adventureId=${ADVENTURE}`, '');
      asked.push(key);
      const reply = replies[key] ?? null;
      return typeof reply === 'function' ? reply() : reply;
    };
    TestBed.configureTestingModule({ providers: [{ provide: LIBRARY_FETCH, useValue: server.fetch }, syncProvider(new MemoryStore())] });
    fixture = TestBed.createComponent(CampaignBook);
    root = fixture.nativeElement as HTMLElement;
    document.body.append(root);
    fixture.componentRef.setInput('scope', SCOPE);
  });
  afterEach(/** Destroying the fixture aborts its reads. */ () => { TestBed.resetTestingModule(); root.remove(); });

  async function settle(ready: () => boolean): Promise<void> {
    for (let attempt = 0; attempt < 80 && !ready(); attempt++) {
      fixture.detectChanges();
      await new Promise((accept) => setTimeout(accept, 0));
      await fixture.whenStable();
    }
    expect(ready()).toBe(true);
  }
  const words = (selector: string) => root.querySelector(selector)?.textContent?.replace(/\s+/g, ' ').trim() ?? null;
  const click = (selector: string) => (root.querySelector(selector) as HTMLButtonElement).click();
  const heading = () => words('[data-book-title]');

  /** Open the book at the revision of the canned replies. */
  async function start(): Promise<void> {
    fixture.componentRef.setInput('revision', 2);
    await settle(() => root.querySelector('[data-book-index="places"]') !== null);
  }

  it('waits for the playthrough and then lists the places', /** An entry without a public name shows its identity. */ async () => {
    fixture.detectChanges();
    await fixture.whenStable();
    expect(asked).toEqual([]);
    await start();
    expect(asked).toEqual(['places']);
    expect([...root.querySelectorAll('[data-book-entry]')].map((row) => row.textContent!.replace(/\s+/g, ' ').trim())).toEqual([
      'Lantern Shelter · You are here · Last arrival: Day 2, 00:00', 'Quiet Grove · You have been here · Last arrival: Day 1, 00:00', 'mill · You only heard of it']);
    expect(words('[data-book-status]')).toBe('Entries: 3');
    expect(root.querySelector('[data-book-section="places"]')!.getAttribute('aria-current')).toBe('true');
    expect(root.querySelectorAll('[aria-current]').length).toBe(1);
  });

  it('opens a page, follows a link and leads back the same way', /** The focus is on the heading, and in the end on the entry it left from. */ async () => {
    await start();
    click('[data-book-ref="grove"]');
    await settle(() => heading() === 'Quiet Grove');
    expect(document.activeElement).toBe(root.querySelector('[data-book-title]'));
    expect(words('[data-book-text]')).toBe('Still air and old trees.');
    expect(words('[data-book-visits]')).toBe('First arrival: Day 1, 00:00Last arrival: Day 1, 00:00Arrivals: 1');
    expect(words('[data-book-ways] li')).toBe('Lantern Shelter · Takes 10 minutes.');
    click('[data-book-link="trailhead"]');
    await settle(() => heading() === 'Lantern Shelter');
    click('[data-book-back]');
    await settle(() => heading() === 'Quiet Grove');
    const before = asked.length;
    click('[data-book-back]');
    await settle(() => root.querySelector('[data-book-index="places"]') !== null);
    // The index is still that of the shown revision, so it is not read again.
    expect(asked.length).toBe(before);
    expect((document.activeElement as HTMLElement).dataset['bookRef']).toBe('grove');
  });

  it('shows a thing and an opponent with what was found out', /** Values come from the server; an unnamed opponent shows its own identity only. */ async () => {
    await start();
    click('[data-book-section="things"]');
    await settle(() => root.querySelector('[data-book-index="things"]') !== null);
    click('[data-book-ref="coin"]');
    await settle(() => heading() === 'Coin');
    expect(words('[data-book-held]')).toBe('You have: 10');
    expect(words('[data-book-rarity]')).toBe('Rarity: Common');
    click('[data-book-section="adversaries"]');
    await settle(() => root.querySelector('[data-book-index="adversaries"]') !== null);
    click('[data-book-ref="ambush/wolf-1"]');
    await settle(() => heading() === 'wolf-1');
    expect(words('[data-meeting-end]')).toBe('Victory · Escaped · Rounds: 3');
    expect(words('[data-meeting-known]')).toBe('What you found out: full Health 14, Guard 2, Resistance 1, armor 0');
  });

  it('tells of a person what the character knows, and leads to what they said and what it is about', /** Every link is a page of its own. */ async () => {
    await start();
    click('[data-book-section="people"]');
    await settle(() => root.querySelector('[data-book-index="people"]') !== null);
    expect(words('[data-book-entry]')).toBe('Gate keeper · Here with you · Last news: Day 2, 00:00');
    click(`[data-book-ref="${NEIGHBOUR}"]`);
    await settle(() => heading() === 'Gate keeper');
    expect(words('[data-book-role]')).toBe('Trail keeper');
    expect(words('[data-book-life]')).toBe('Held captive, as far as you know');
    expect(words('[data-book-last]')).toBe('You were told where, Day 2, 00:00 · Quiet Grove · Told by Old recluse');
    expect(words('[data-book-missed]')).toBe('No longer there when you came back: Day 3, 00:00');
    expect(words('[data-book-first]')).toBe('First met: Day 1, 00:00 · Quiet Grove · Whole turn');
    expect(words('[data-book-bond] [data-bond-stage]')).toBe('Trail friends');
    expect(words('[data-book-bond] [data-romance="courting"]')).toBe('You are seeing each other.');
    expect(words('[data-book-bond] [data-taste="liked"]')).toBe('Likes: Coin');
    expect([...root.querySelectorAll('[data-vow] > p:first-child')].map((row) => row.textContent!.replace(/\s+/g, ' ').trim())).toEqual([
      'Promise · you owe it · Open, made Day 1, 00:00 · Due Day 4, 00:00', 'Agreement · owed to you · Kept, Day 2, 00:00']);
    click(`[data-book-told] [data-book-link="${DEBT.ref}"]`);
    await settle(() => heading() === 'The miller owes three sacks.');
    expect(words('[data-book-state]')).toBe('A rumor you heard');
    expect(words('[data-book-source]')).toBe('Told by Gate keeper');
    click('[data-book-subject] [data-book-link="grove"]');
    await settle(() => heading() === 'Quiet Grove');
    click('[data-book-back]');
    await settle(() => heading() === 'The miller owes three sacks.');
  });

  it('shows a recipe with its values and a faction in words', /** A standing is never a number. */ async () => {
    await start();
    click('[data-book-section="recipes"]');
    await settle(() => root.querySelector('[data-book-index="recipes"]') !== null);
    click('[data-book-ref="gust"]');
    await settle(() => heading() === 'Gust');
    expect(words('[data-book-recipe]')).toBe('Version 2: Action Points 1, Focus 6, rounds of cooldown 3');
    click('[data-book-section="factions"]');
    await settle(() => root.querySelector('[data-book-index="factions"]') !== null);
    expect(words('[data-book-entry]')).toBe('Wardens · Friendly to you · Last change: Day 2, 00:00');
    click('[data-book-ref="wardens"]');
    await settle(() => heading() === 'Wardens');
    expect(words('[data-book-changes] li')).toBe('Find the Waystone · They think better of you · Day 2, 00:00');
  });

  it('tells an ending that was reached, and that the playthrough goes on', /** The epilogue is the page. */ async () => {
    await start();
    click('[data-book-section="endings"]');
    await settle(() => root.querySelector('[data-book-index="endings"]') !== null);
    expect(words('[data-book-entry]')).toBe('The Last Lamp · An ending of your story · Day 2, 00:00');
    click('[data-book-ref="last-lamp"]');
    await settle(() => heading() === 'The Last Lamp');
    expect(words('[data-book-text]')).toBe('The lamp burned until spring.');
    expect(words('[data-book-ending]')).toBe('The playthrough is not over: you can go on from here.');
    expect(root.querySelector('[data-event="11"] [data-book-ref]')).not.toBeNull();
    click('[data-book-section="recipes"]');
    await settle(() => root.querySelector('[data-book-index="recipes"]') !== null);
    click('[data-book-ref="gust"]');
    await settle(() => heading() === 'Gust');
    expect(root.querySelector('[data-book-ending]')).toBeNull();
  });

  it('opens the whole turn of an event and moves to the turns beside it', /** Back leads to where the first turn was opened. */ async () => {
    await start();
    click('[data-book-ref="grove"]');
    await settle(() => heading() === 'Quiet Grove');
    click('[data-event="3"] [data-book-ref]');
    await settle(() => heading() === 'Day 3, 00:00');
    expect([...root.querySelectorAll('[data-book-passage]')].map((piece) => [piece.querySelector('.speaker')?.textContent ?? null, piece.querySelector('.passage')!.textContent]))
      .toEqual([[null, 'The grove is quiet.'], ['Warden', 'Chi va là?']]);
    expect(root.querySelector('[data-book-passage] .speaker + .passage')!.getAttribute('lang')).toBe('it');
    click('[data-book-next]');
    await settle(() => heading() === 'Day 5, 00:00');
    expect(root.querySelector('[data-book-next]')).toBeNull();
    expect(root.querySelector('[data-book-untold]')).not.toBeNull();
    click('[data-book-back]');
    await settle(() => heading() === 'Quiet Grove');
  });

  it('searches the shown section and goes on with the same words', /** Older events can be searched after a part in which nothing was found. */ async () => {
    await start();
    click('[data-book-section="chronicle"]');
    await settle(() => root.querySelectorAll('[data-event]').length === 2);
    expect(words('[data-book-status]')).toBe('');
    replies['chronicle&q=red%20lamp'] = index('chronicle', [], { next: 40 });
    replies['chronicle&q=red%20lamp&cursor=40'] = index('chronicle', [event(12, 'A red lamp goes out.')]);
    (root.querySelector('#book-words') as HTMLInputElement).value = ' red lamp ';
    root.querySelector('form')!.dispatchEvent(new Event('submit', { cancelable: true }));
    await settle(() => words('[data-book-empty]') === 'Nothing found in the events searched so far.');
    click('[data-book-more]');
    await settle(() => root.querySelector('[data-event="12"]') !== null);
    expect(root.querySelector('[data-book-more]')).toBeNull();
    expect((document.activeElement as HTMLElement).dataset['bookRef']).toBe('12');
    // Another section is searched for the same words.
    replies['things&q=red%20lamp'] = index('things', []);
    click('[data-book-section="things"]');
    await settle(() => words('[data-book-empty]') === 'Nothing in this section contains these words.');
    expect((root.querySelector('#book-words') as HTMLInputElement).value).toBe('red lamp');
  });

  it('continues a list only while the playthrough stands still', /** A part of a later state could repeat or skip an entry. */ async () => {
    replies['places'] = index('places', PLACES.slice(0, 2), { total: 3, next: 2 });
    replies['places&cursor=2'] = index('places', PLACES.slice(2), { total: 3 });
    await start();
    click('[data-book-more]');
    await settle(() => root.querySelectorAll('[data-book-entry]').length === 3);
    click('[data-book-section="places"]');
    await settle(() => root.querySelectorAll('[data-book-entry]').length === 2);
    replies['places&cursor=2'] = index('places', PLACES.slice(2), { total: 3, revision: 3 });
    replies['places'] = index('places', PLACES.slice(0, 1), { revision: 3 });
    click('[data-book-more]');
    await settle(() => root.querySelectorAll('[data-book-entry]').length === 1);
  });

  it('reads the open page again when the playthrough moves on, and the index on the way back', /** Nothing on the screen is older than the playthrough. */ async () => {
    await start();
    click('[data-book-ref="grove"]');
    await settle(() => heading() === 'Quiet Grove');
    replies['places/page&ref=grove'] = copy(GROVE, (body) => { body['scope']['stateRevision'] = 3; body['text'] = text('The trees are burning.'); });
    replies['places'] = index('places', PLACES.slice(1, 2), { revision: 3 });
    fixture.componentRef.setInput('revision', 3);
    await settle(() => words('[data-book-text]') === 'The trees are burning.');
    click('[data-book-back]');
    await settle(() => root.querySelectorAll('[data-book-entry]').length === 1);
    expect(asked).toEqual(['places', 'places/page&ref=grove', 'places/page&ref=grove', 'places']);
  });

  it('keeps what is open when a read fails, and asks again on request', /** A lost reply is no empty page. */ async () => {
    await start();
    replies['places/page&ref=grove'] = () => { throw new TypeError('network'); };
    click('[data-book-ref="grove"]');
    await settle(() => root.querySelector('[data-book-error]') !== null);
    expect(words('[data-book-error]')).toContain('The book cannot be read right now.');
    expect(root.querySelectorAll('[data-book-entry]').length).toBe(3);
    replies['places/page&ref=grove'] = GROVE;
    click('[data-book-retry]');
    await settle(() => heading() === 'Quiet Grove');
    expect(root.querySelector('[data-book-error]')).toBeNull();
    // Something the character does not know has no page, whether it exists or not.
    click('[data-book-back]');
    await settle(() => root.querySelector('[data-book-ref="mill"]') !== null);
    click('[data-book-ref="mill"]');
    await settle(() => words('[data-book-error]')?.startsWith('Your character knows of nothing like that') === true);
  });

  it('lets only the newest request answer', /** A slow page must not cover the section the player chose after it. */ async () => {
    await start();
    let release: (body: unknown) => void = () => undefined;
    replies['places/page&ref=grove'] = () => new Promise((accept) => { release = accept; });
    click('[data-book-ref="grove"]');
    await settle(() => asked.includes('places/page&ref=grove'));
    click('[data-book-section="things"]');
    await settle(() => root.querySelector('[data-book-index="things"]') !== null);
    release(GROVE);
    await settle(() => root.querySelector('[data-book-index="things"]') !== null);
    await new Promise((accept) => setTimeout(accept, 5));
    fixture.detectChanges();
    expect(root.querySelector('[data-book-page]')).toBeNull();
  });

  it('marks what is new, says that a page was read, and takes the mark away', /** The line changes only once the server has it. */ async () => {
    replies['places'] = index('places', [PLACES[0], { ...PLACES[1], fresh: true }]);
    replies['places/page&ref=grove'] = { ...GROVE, entry: { ...PLACES[1], fresh: true }, seen: 1, events: [{ ...event(9, 'It rains.'), stateRevision: 2 }, event(3, 'Mara moved.')] };
    await start();
    expect(words('[data-book-news]')).toBe('New: 1 Mark all as read');
    expect(words('[data-book-entry="grove"]')).toBe('Quiet Grove · You have been here · Last arrival: Day 1, 00:00 · New');
    click('[data-book-ref="grove"]');
    await settle(() => heading() === 'Quiet Grove' && server.bookWrites.length === 1);
    expect(server.bookWrites).toEqual([{ address: 'places/opened', csrf: 'token', body: { ref: 'grove', revision: 2 } }]);
    // Only what happened after the last reading is marked on the page.
    expect(root.querySelector('[data-event="9"] [data-fresh]')).not.toBeNull();
    expect(root.querySelector('[data-event="3"] [data-fresh]')).toBeNull();
    click('[data-book-back]');
    await settle(() => root.querySelector('[data-book-index="places"]') !== null && root.querySelector('[data-fresh]') === null);
    expect(root.querySelector('[data-book-news]')).toBeNull();
    // A page read completely before is not reported again.
    replies['places/page&ref=trailhead'] = { ...SHELTER, seen: 2 };
    click('[data-book-ref="trailhead"]');
    await settle(() => heading() === 'Lantern Shelter');
    expect(server.bookWrites.length).toBe(1);
  });

  it('leaves the mark when the server did not hear of it, and marks a section as read on request', /** A lost mark is no error. */ async () => {
    replies['places'] = index('places', PLACES.map((entry) => ({ ...entry, fresh: true })));
    server.bookReply = () => { throw new TypeError('network'); };
    await start();
    click('[data-book-ref="grove"]');
    await settle(() => heading() === 'Quiet Grove' && server.bookWrites.length === 1);
    click('[data-book-back]');
    await settle(() => root.querySelector('[data-book-index="places"]') !== null);
    expect(root.querySelector('[data-book-error]')).toBeNull();
    expect(root.querySelectorAll('[data-book-entry] [data-fresh]').length).toBe(3);
    server.bookReply = () => new Response('{"seen":2}', { headers: { 'Content-Type': 'application/json' } });
    click('[data-book-read-all]');
    await settle(() => root.querySelector('[data-fresh]') === null);
    expect(server.bookWrites.at(-1)).toMatchObject({ address: 'places/opened', body: { ref: null, revision: 2 } });
    expect(document.activeElement).toBe(root.querySelector('[data-book-title]'));
  });

  it('reads the chronicle as a whole', /** A search shows only a part of it. */ async () => {
    replies['chronicle'] = index('chronicle', [{ ...event(5, 'Event 5.'), stateRevision: 2 }, event(4, 'Event 4.')], { seen: 1 });
    await start();
    click('[data-book-section="chronicle"]');
    await settle(() => server.bookWrites.length === 1);
    expect(server.bookWrites[0]).toMatchObject({ address: 'chronicle/opened', body: { ref: null, revision: 2 } });
    expect([...root.querySelectorAll('[data-event]')].map((row) => row.querySelector('[data-fresh]') !== null)).toEqual([true, false]);
  });

  it('shows the turning points of the chronicle alone', /** The server picks them; a part of the chronicle is not the whole of it. */ async () => {
    replies['chronicle'] = index('chronicle', [event(5, 'Event 5.')], { seen: 1 });
    replies['chronicle/turning-points'] = index('chronicle', [{ ...event(8, 'A promise is kept.'), stateRevision: 2 }], { next: 8, seen: 1 });
    replies['chronicle/turning-points&cursor=8'] = index('chronicle', [event(2, 'A quest begins.')], { seen: 1 });
    replies['chronicle/turning-points&q=quest'] = index('chronicle', [event(2, 'A quest begins.')], { seen: 1 });
    replies['places&q=quest'] = index('places', []);
    replies['chronicle&q=quest'] = index('chronicle', []);
    await start();
    expect(root.querySelector('[data-book-turning]')).toBeNull();
    const pressed = () => root.querySelector('[data-book-turning]')?.getAttribute('aria-pressed') ?? null;
    click('[data-book-section="chronicle"]');
    await settle(() => root.querySelector('[data-event="5"]') !== null);
    expect(pressed()).toBe('false');
    click('[data-book-turning]');
    await settle(() => pressed() === 'true');
    expect(root.querySelector('[data-event="5"]')).toBeNull();
    click('[data-book-more]');
    await settle(() => root.querySelectorAll('[data-event]').length === 2);
    // Only a part was shown, so what is new there is not marked as read.
    expect(root.querySelector('[data-event="8"] [data-fresh]')).not.toBeNull();
    expect(server.bookWrites).toEqual([]);
    // A search keeps to them, says so when it finds none, and another section has none.
    replies['chronicle/turning-points&q=waiting'] = index('chronicle', []);
    (root.querySelector('#book-words') as HTMLInputElement).value = 'waiting';
    root.querySelector('form')!.dispatchEvent(new Event('submit', { cancelable: true }));
    await settle(() => words('[data-book-empty]') === 'No turning point found.');
    (root.querySelector('#book-words') as HTMLInputElement).value = 'quest';
    root.querySelector('form')!.dispatchEvent(new Event('submit', { cancelable: true }));
    await settle(() => root.querySelectorAll('[data-event]').length === 1);
    expect(pressed()).toBe('true');
    click('[data-book-section="places"]');
    await settle(() => root.querySelector('[data-book-index="places"]') !== null);
    click('[data-book-section="chronicle"]');
    await settle(() => pressed() === 'false');
    expect(asked.at(-1)).toBe('chronicle&q=quest');
  });

  it('keeps the turning points through a page, a failure and the next turn', /** The choice changes only with a reply. */ async () => {
    await start();
    click('[data-book-section="chronicle"]');
    await settle(() => root.querySelector('[data-event="5"]') !== null);
    // Nothing answers yet, so everything stays as it was.
    click('[data-book-turning]');
    await settle(() => root.querySelector('[data-book-error]') !== null);
    expect(root.querySelector('[data-book-turning]')?.getAttribute('aria-pressed')).toBe('false');
    expect(root.querySelector('[data-event="5"]')).not.toBeNull();
    replies['chronicle/turning-points'] = index('chronicle', [event(3, 'A promise is kept.')]);
    click('[data-book-turning]');
    await settle(() => root.querySelectorAll('[data-event]').length === 1);
    click('[data-book-ref="3"]');
    await settle(() => root.querySelector('[data-book-index]') === null);
    replies['chronicle/turning-points'] = index('chronicle', [event(9, 'A quest ends.'), event(3, 'A promise is kept.')], { revision: 3 });
    replies['chronicle/page&ref=3'] = turn(3, 1, 5);
    click('[data-book-back]');
    await settle(() => root.querySelector('[data-book-index="chronicle"]') !== null);
    fixture.componentRef.setInput('revision', 3);
    await settle(() => root.querySelectorAll('[data-event]').length === 2);
    expect(root.querySelector('[data-book-turning]')?.getAttribute('aria-pressed')).toBe('true');
  });

  it('keeps a bookmark and a note, and shares the note only when told to', /** The player reads what sharing means beside the choice. */ async () => {
    await start();
    click('[data-book-ref="grove"]');
    await settle(() => root.querySelector('[data-book-mark]') !== null);
    const marks = () => server.bookWrites.filter((write) => write.address === 'places/mark').map((write) => write.body);
    const note = root.querySelector('#book-note') as HTMLTextAreaElement;
    const type = (value: string) => { note.value = value; note.dispatchEvent(new Event('input')); fixture.detectChanges(); };
    expect(root.querySelector('[data-book-note-save]')!.getAttribute('aria-disabled')).toBe('true');
    type(' Look under the stone. ');
    click('[data-book-pin]');
    await settle(() => root.querySelector('[data-book-pin]')!.getAttribute('aria-pressed') === 'true');
    expect(note.value, 'a bookmark leaves unsaved words alone').toBe(' Look under the stone. ');
    click('[data-book-note-save]');
    await settle(() => root.querySelector('[data-book-saved]') !== null);
    expect(marks()).toEqual([{ ref: 'grove', pinned: true, note: null, shared: false, version: 0 }, { ref: 'grove', pinned: true, note: 'Look under the stone.', shared: false, version: 1 }]);
    expect(words('#book-share-help')).toContain('as your opinion, never as a fact, and it is sent to the configured AI service');
    (root.querySelector('[data-book-share]') as HTMLInputElement).click();
    type('x'.repeat(201));
    expect(words('[data-book-share-long]')).toBe('Too long to share: 201 characters, at most 200.');
    click('[data-book-note-save]');
    expect(marks().length).toBe(2);
    type('Too quiet.');
    click('[data-book-note-save]');
    await settle(() => marks().length === 3 && root.querySelector('[data-book-saved]') !== null);
    expect(marks()[2]).toEqual({ ref: 'grove', pinned: true, note: 'Too quiet.', shared: true, version: 2 });
    click('[data-book-back]');
    await settle(() => root.querySelector('[data-book-entry="grove"] [data-pinned]') !== null);
  });

  it('keeps words that could not be saved, and never lets an old page overwrite a newer note', /** The stored note is shown beside them. */ async () => {
    await start();
    click('[data-book-ref="grove"]');
    await settle(() => root.querySelector('[data-book-mark]') !== null);
    const field = () => root.querySelector('#book-note') as HTMLTextAreaElement;
    field().value = 'Mine.';
    field().dispatchEvent(new Event('input'));
    fixture.detectChanges();
    click('[data-book-link="trailhead"]');
    await settle(() => heading() === 'Lantern Shelter');
    expect(field().value, 'another page has its own words').toBe('');
    click('[data-book-back]');
    await settle(() => heading() === 'Quiet Grove');
    expect(field().value).toBe('Mine.');
    server.bookReply = () => new Response('{"code":"BOOK_MARK_CHANGED"}', { status: 409, headers: { 'Content-Type': 'application/json' } });
    replies['places/page&ref=grove'] = { ...GROVE, mark: { ...BLANK, note: 'Theirs.', version: 4 } };
    click('[data-book-note-save]');
    await settle(() => root.querySelector('[data-book-note-stored]') !== null);
    expect(words('[data-book-mark-error]')).toContain('This page was changed in another window');
    expect(words('[data-book-note-stored]')).toBe('Saved now: Theirs.');
    expect(field().value).toBe('Mine.');
    server.bookReply = () => { throw new TypeError('network'); };
    click('[data-book-note-save]');
    await settle(() => words('[data-book-mark-error]') === 'This could not be saved. Saving again is safe.');
    expect(server.bookWrites.at(-1)!.body).toMatchObject({ note: 'Mine.', version: 4 });
  });

  it('says when names are missing or in the source language', /** The disclosure is the one of the panels. */ async () => {
    replies['places'] = index('places', [{ ...PLACES[1], name: text('Boschetto', 'it', true) }]);
    await start();
    expect(root.querySelector('[data-book-ref="grove"]')!.getAttribute('lang')).toBe('it');
    expect(words('[data-fallback]')).toContain('original Italian');
    replies['things'] = { ...index('things', [line('coin', null, 'past')]), contentAvailable: false };
    click('[data-book-section="things"]');
    await settle(() => root.querySelector('[data-book-missing]') !== null);
    expect(words('[data-book-entry]')).toBe('coin · You do not have it now');
  });
});

describe('The book in the playthrough', /** It is there, closed. */ () => {
  afterEach(/** Destroying the fixture aborts the long-poll follower. */ () => TestBed.resetTestingModule());

  it('is read only once the player opens it', /** A closed book costs nothing. */ async () => {
    const server = new CampaignServer();
    server.bookBody = () => index('places', PLACES);
    TestBed.configureTestingModule({ providers: [provideRouter(routes), { provide: LIBRARY_FETCH, useValue: server.fetch },
      { provide: STORY_DRAFT_STORAGE, useValue: new MemoryStore() }, syncProvider(new MemoryStore())] });
    const harness = await RouterTestingHarness.create();
    await harness.navigateByUrl(`/saved/${ADVENTURE}?playthrough=${CAMPAIGN}`);
    const root = harness.routeNativeElement as HTMLElement;
    const until = async (ready: () => boolean) => {
      for (let attempt = 0; attempt < 200 && !ready(); attempt++) {
        await new Promise((accept) => setTimeout(accept, 2));
        await harness.fixture.whenStable();
      }
      expect(ready()).toBe(true);
    };
    await until(() => root.querySelector('[data-panels]') !== null);
    const button = root.querySelector('[data-open-book]') as HTMLButtonElement;
    expect(button.getAttribute('aria-expanded')).toBe('false');
    expect(server.calls.some((url) => url.includes('/book/'))).toBe(false);
    button.click();
    await until(() => root.querySelectorAll('[data-book-entry]').length === 3);
    expect(button.getAttribute('aria-expanded')).toBe('true');
    button.click();
    await until(() => root.querySelector('[data-book]') === null);
  });
});
