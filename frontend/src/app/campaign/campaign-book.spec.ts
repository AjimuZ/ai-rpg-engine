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
import { ADVENTURE, CAMPAIGN, CampaignServer, MemoryStore, OP2, OTHER_CAMPAIGN, SCOPE, syncProvider } from './fixtures';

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
  return { ...about(section, options['revision'] ?? 2), total: past ? null : options['total'] ?? entries.length, entries: past ? [] : entries, events: past ? entries : [], next: options['next'] ?? null };
}

const PLACES = [{ ...link('trailhead', 'Lantern Shelter'), state: 'here', clock: clock(2) }, { ...link('grove', 'Quiet Grove'), state: 'visited', clock: clock(1) },
  { ...link('mill', null), state: 'heard', clock: null }];

/** One page; only the part of its section is there. */
function page(section: BookSection, entry: unknown, part: Body = {}): Body {
  return { ...about(section, part['revision'] ?? 2), entry, text: null, place: null, thing: null, quest: null, meetings: [], turn: null, events: [], nextBefore: null,
    ...Object.fromEntries(Object.entries(part).filter(([key]) => key !== 'revision')) };
}

const GROVE = page('places', PLACES[1], { text: text('Still air and old trees.'), place: { first: clock(1), last: clock(1), visits: 1,
  ways: [{ place: link('trailhead', 'Lantern Shelter'), seconds: 600 }] }, events: [event(3, 'Mara moved from Lantern Shelter to Quiet Grove.')] });
const SHELTER = page('places', PLACES[0], { place: { first: clock(1), last: clock(2), visits: 2, ways: [{ place: link('grove', 'Quiet Grove'), seconds: 600 }] } });
const COIN = page('things', { ...link('coin', 'Coin'), state: 'carried', clock: clock(1) }, { thing: { held: 10, appearance: text('A worn copper disc.'), rarity: 'common', rarityName: text('Common') } });
const WOLF = page('adversaries', { ref: 'ambush/wolf-1', name: null, state: 'escaped', clock: clock(2) }, { meetings: [
  { sequence: 9, fight: link('ambush', 'Ambush at the Mill'), place: link('mill', 'Old Mill'), clock: clock(2), round: 3, outcome: 'VICTORY', fate: 'escaped',
    known: { health: 14, guard: 2, resistance: 1, armor: 0 } }] });
const turn = (sequence: number, previous: number | null, next: number | null, passages: unknown[] = []) => page('chronicle', { ...link(String(sequence), 'Quiet Grove'), state: 'told', clock: clock(sequence) },
  { turn: { place: link('grove', 'Quiet Grove'), previous, next, complete: true, passages }, events: [event(sequence, `Event ${sequence}.`)] });

const copy = (body: Body, change: (body: Body) => void): Body => { const next = JSON.parse(JSON.stringify(body)) as Body; change(next); return next; };

describe('Replies of the book', /** One broken field refuses the whole reply. */ () => {
  it('reads complete replies of every section', /** Values are carried exactly as sent. */ () => {
    expect(parseBookIndex(index('places', PLACES, { next: 25, total: 30 }), ADVENTURE, CAMPAIGN, 'places')).toMatchObject({ total: 30, next: 25, stateRevision: 2 });
    expect(parseBookIndex(index('chronicle', [event(3, 'It rains.', null)]), ADVENTURE, CAMPAIGN, 'chronicle').events[0].place).toBeNull();
    expect(parseBookPage(GROVE, ADVENTURE, CAMPAIGN, 'places', 'grove').place?.ways[0].seconds).toBe(600);
    expect(parseBookPage(COIN, ADVENTURE, CAMPAIGN, 'things', 'coin').thing?.held).toBe(10);
    expect(parseBookPage(WOLF, ADVENTURE, CAMPAIGN, 'adversaries', 'ambush/wolf-1').meetings[0].known?.health).toBe(14);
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
  ])('refuses an index with %s', /** Nothing the server did not promise reaches the screen. */ (_name, change) => {
    expect(() => parseBookIndex(copy(index('places', PLACES), change), ADVENTURE, CAMPAIGN, 'places')).toThrow(CampaignProtocolError);
  });

  it.each<[string, (body: Body) => void]>([
    ['the page of something else', (body) => { body['entry']['ref'] = 'vault'; }],
    ['no facts of its section', (body) => { body['place'] = null; }],
    ['facts of another section', (body) => { body['thing'] = COIN['thing']; }],
    ['fights outside the adversaries', (body) => { body['meetings'] = WOLF['meetings']; }],
    ['a time that does not exist', (body) => { body['place']['first']['hour'] = 24; }],
    ['a way with a hidden mark', (body) => { body['place']['ways'][0]['knowledge'] = 'secret'; }],
  ])('refuses a page with %s', /** The page must be exactly the one that was asked for. */ (_name, change) => {
    expect(() => parseBookPage(copy(GROVE, change), ADVENTURE, CAMPAIGN, 'places', 'grove')).toThrow(CampaignProtocolError);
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
      'things/page&ref=coin': COIN, 'adversaries': index('adversaries', [WOLF['entry']]), 'adversaries/page&ref=ambush%2Fwolf-1': WOLF,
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

  it('says when names are missing or in the source language', /** The disclosure is the one of the panels. */ async () => {
    replies['places'] = index('places', [{ ...PLACES[1], name: text('Boschetto', 'it', true) }]);
    await start();
    expect(root.querySelector('[data-book-ref="grove"]')!.getAttribute('lang')).toBe('it');
    expect(words('[data-fallback]')).toContain('original Italian');
    replies['things'] = { ...index('things', [{ ...link('coin', null), state: 'past', clock: null }]), contentAvailable: false };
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
