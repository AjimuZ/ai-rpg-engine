/**
 * Wire contract of the in-game book (P22.9, docs/13 "P22.9 in-game book"): strict parsing of the index of a section
 * (`GET /api/v1/campaigns/{id}/book/{section}`), of one page (`…/{section}/page`) and of what the player keeps on it. A reply with another scope or section, an
 * unknown value, a missing or extra field, or a part that belongs to another section is refused whole, so nothing the server did not
 * promise reaches the screen.
 */
import {
  CampaignProtocolError, COMBAT_OUTCOMES, PanelBond, panelBond, PanelClock, panelClock, PanelQuest, panelQuest, PanelText, panelText, PROMISE_KINDS, QUEST_STATUSES,
} from './campaign-protocol';

/** The parts of the book, in the order the page shows them. */
export const BOOK_SECTIONS = ['places', 'people', 'things', 'recipes', 'quests', 'tales', 'factions', 'adversaries', 'endings', 'chronicle'] as const;
export type BookSection = (typeof BOOK_SECTIONS)[number];
/** How a fight left an opponent. */
export const BOOK_FATES = ['standing', 'defeated', 'surrendered', 'escaped'] as const;
export type BookFate = (typeof BOOK_FATES)[number];
/** What an entry can be, by section. */
const STATES = {
  places: ['here', 'visited', 'reachable', 'heard'],
  people: ['here', 'seen', 'heard'],
  things: ['carried', 'past'],
  recipes: ['learned'],
  quests: QUEST_STATUSES,
  tales: ['knows', 'believes', 'rumored', 'suspects', 'doubts', 'common'],
  factions: ['hostile', 'wary', 'neutral', 'friendly', 'trusted'],
  adversaries: ['fighting', ...BOOK_FATES],
  endings: ['reached'],
  chronicle: ['told'],
} as const satisfies Record<BookSection, readonly string[]>;
export type BookState = (typeof STATES)[BookSection][number];
/** What the character knows has become of somebody. */
export const BOOK_LIVES = ['active', 'away', 'captive', 'dead'] as const;
export type BookLife = (typeof BOOK_LIVES)[number];
/** How a promise stands. */
export const BOOK_VOWS = ['open', 'fulfilled', 'broken', 'released'] as const;
export type BookVowStatus = (typeof BOOK_VOWS)[number];
/** How the character came to know a statement. */
export const BOOK_SOURCES = ['observed', 'told', 'read', 'inferred'] as const;
export type BookSource = (typeof BOOK_SOURCES)[number];

/** A thing with its reference; a name is null when the pack has no public one, and the page then shows the reference. */
export interface BookLink { readonly ref: string; readonly name: PanelText | null }
/** One line of an index; `ref` names its page inside the section. */
export interface BookEntry extends BookLink {
  readonly state: BookState;
  readonly clock: PanelClock | null;
  /** Whether the character learned of it, or more of it, since the player last read its page. */
  readonly fresh: boolean;
  /** Whether the player put a bookmark on its page. */
  readonly pinned: boolean;
}
/** What the player keeps on a page. `version` counts the changes and goes back with the next one, so an old page overwrites nothing. */
export interface BookMark { readonly pinned: boolean; readonly note: string | null; readonly shared: boolean; readonly version: number }
/** One event of the past; `sequence` names its turn in the chronicle. */
export interface BookEvent {
  readonly sequence: number;
  readonly type: string;
  readonly stateRevision: number;
  readonly clock: PanelClock;
  /** Where the character was, or null. */
  readonly place: BookLink | null;
  readonly statement: string;
}
/** What both replies say about themselves. */
interface BookReply {
  readonly stateRevision: number;
  /** Language of the sentences. */
  readonly locale: 'en' | 'it';
  /** False when the adventure cannot be loaded: nothing has a name then. */
  readonly contentAvailable: boolean;
  readonly section: BookSection;
}
export interface BookIndex extends BookReply {
  /** Entries found, or null for the chronicle, whose events nobody counts. */
  readonly total: number | null;
  /** How many entries of the whole section are new, or null for the chronicle. */
  readonly fresh: number | null;
  /** Revision up to which the player has read the chronicle, or null when they never opened it and in every other section. */
  readonly seen: number | null;
  readonly entries: readonly BookEntry[];
  readonly events: readonly BookEvent[];
  /** Cursor of the next part, or null after the last; the chronicle can have one after a part in which nothing was found. */
  readonly next: number | null;
}
export interface BookWay { readonly place: BookLink; readonly seconds: number }
export interface BookPlaceFacts {
  readonly first: PanelClock | null;
  readonly last: PanelClock | null;
  readonly visits: number;
  readonly ways: readonly BookWay[];
  /** Whom the character last knew to be there. */
  readonly people: readonly BookEntry[];
  /** What they have learned about it. */
  readonly tales: readonly BookEntry[];
}
/** Something promised between the character and a person; `owed` says whether the character owes it. */
export interface BookVow {
  readonly kind: (typeof PROMISE_KINDS)[number];
  readonly owed: boolean;
  readonly terms: PanelText;
  readonly status: BookVowStatus;
  readonly made: PanelClock;
  readonly due: PanelClock | null;
  /** Null exactly while it is open. */
  readonly ended: PanelClock | null;
}
export interface BookStage { readonly sequence: number; readonly name: PanelText; readonly clock: PanelClock }
export interface BookPersonFacts {
  readonly role: PanelText | null;
  readonly first: { readonly sequence: number; readonly place: BookLink | null; readonly clock: PanelClock } | null;
  /** Where the character last knew them to be: seen there, or told by somebody; `missed` is when they were looked for there in vain. */
  readonly last: { readonly place: BookLink; readonly clock: PanelClock; readonly seen: boolean; readonly informant: BookLink | null; readonly missed: PanelClock | null } | null;
  /** Null when the character knows nothing of it. */
  readonly life: BookLife | null;
  readonly bond: PanelBond | null;
  readonly stages: readonly BookStage[];
  readonly vows: readonly BookVow[];
  /** What the character has learned about them, and what they have learned from them. */
  readonly facts: readonly BookEntry[];
  readonly told: readonly BookEntry[];
}
export interface BookRecipeFacts { readonly version: number; readonly actionPoints: number; readonly focus: number; readonly cooldownRounds: number }
export interface BookTaleFacts {
  /** Null for common knowledge. */
  readonly acquisition: BookSource | null;
  readonly informant: BookLink | null;
  /** What it is about, or null when the character knows no such thing. */
  readonly about: { readonly section: BookSection; readonly ref: string; readonly name: PanelText | null } | null;
}
/** A quest that changed how a faction sees the character. */
export interface BookChange { readonly quest: BookLink; readonly effect: 'better' | 'worse'; readonly clock: PanelClock }
export interface BookFactionFacts { readonly changes: readonly BookChange[] }
export interface BookThingFacts { readonly held: number; readonly appearance: PanelText | null; readonly rarity: string | null; readonly rarityName: PanelText | null }
/** What an assessment made known of an opponent. */
export interface BookInsight { readonly health: number; readonly guard: number; readonly resistance: number; readonly armor: number }
export interface BookMeeting {
  readonly sequence: number;
  readonly fight: BookLink;
  readonly place: BookLink;
  readonly clock: PanelClock;
  readonly round: number;
  /** Null while the fight goes on. */
  readonly outcome: (typeof COMBAT_OUTCOMES)[number] | null;
  readonly fate: BookFate;
  readonly known: BookInsight | null;
}
/** A published piece of the story; the speaker is null for the narrator. */
export interface BookPassage { readonly speaker: string | null; readonly text: string; readonly locale: 'en' | 'it' }
export interface BookTurn {
  readonly place: BookLink | null;
  /** An event of the turn before and of the turn after, or null at either end. */
  readonly previous: number | null;
  readonly next: number | null;
  readonly complete: boolean;
  readonly passages: readonly BookPassage[];
}
/** One page. Exactly the part that belongs to its section is there; an ending has only `text`, and `meetings` is empty outside the adversaries. */
export interface BookPage extends BookReply {
  readonly entry: BookEntry;
  /** What the pack tells of it, or null; never null for an ending, whose epilogue it is. */
  readonly text: PanelText | null;
  readonly place: BookPlaceFacts | null;
  readonly person: BookPersonFacts | null;
  readonly thing: BookThingFacts | null;
  readonly recipe: BookRecipeFacts | null;
  readonly quest: PanelQuest | null;
  readonly tale: BookTaleFacts | null;
  readonly faction: BookFactionFacts | null;
  readonly meetings: readonly BookMeeting[];
  readonly turn: BookTurn | null;
  /** The newest first; in a turn the oldest first. */
  readonly events: readonly BookEvent[];
  readonly nextBefore: number | null;
  /** Revision up to which the player had read this page before, or null when they never opened it, and for a turn. */
  readonly seen: number | null;
  /** Null exactly for a turn. */
  readonly mark: BookMark | null;
}

/** Longest note, and longest note the narrator is told. */
export const MAX_NOTE = 2_000;
export const MAX_SHARED_NOTE = 200;
/** Limits of the server: entries and events of one part, events of a turn, ways out of a place, and passages of one narration. */
const MAX_PART = 100;
const MAX_TURN = 600;
const MAX_WAYS = 1_000;
const MAX_PASSAGES = 8;
/** An opponent's reference is two identities of at most 260 characters with a separator. */
const REFERENCE = /^[^\u0000-\u001f]{1,600}$/;

function invalid(field: string): never { throw new CampaignProtocolError('invalid', `Invalid book field: ${field}`); }

/** An object with exactly the named keys, so a field the server adds (or a hidden one) is refused instead of shown. */
function exact(value: unknown, keys: readonly string[], field: string): Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) invalid(field);
  const source = value as Record<string, unknown>;
  return Object.keys(source).sort().join(',') === [...keys].sort().join(',') ? source : invalid(field);
}

function choice<T extends string>(value: unknown, allowed: readonly T[], field: string): T {
  return typeof value === 'string' && (allowed as readonly string[]).includes(value) ? value as T : invalid(field);
}

function flag(value: unknown, field: string): boolean { return typeof value === 'boolean' ? value : invalid(field); }

function count(value: unknown, field: string, minimum = 0): number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= minimum ? value : invalid(field);
}

function words(value: unknown, field: string, maximum: number): string {
  return typeof value === 'string' && value.trim() !== '' && value.length <= maximum ? value : invalid(field);
}

function rows<T>(value: unknown, maximum: number, field: string, read: (row: unknown) => T): readonly T[] {
  return Array.isArray(value) && value.length <= maximum ? value.map(/** The index is no argument of a reader. */ (row) => read(row)) : invalid(field);
}

/** Words that are always there. */
function said(row: Record<string, unknown>, field: string): PanelText { return panelText(row, field) ?? invalid(field); }

/** Read a value that may be null; a missing one was refused with its object. */
function nullable<T>(value: unknown, read: (value: unknown) => T): T | null { return value === null ? null : read(value); }

/** An event's sequence, which is also a cursor; the first event is number 1. */
function sequence(value: unknown): number { return count(value, 'sequence', 1); }

function reference(value: unknown): string { return typeof value === 'string' && value.trim() !== '' && REFERENCE.test(value) ? value : invalid('ref'); }

function clock(value: unknown): PanelClock { return panelClock(value, 'clock'); }

function link(value: unknown): BookLink {
  const row = exact(value, ['ref', 'name'], 'link');
  return { ref: reference(row['ref']), name: panelText(row, 'name') };
}

function entry(section: BookSection): (value: unknown) => BookEntry {
  return (value) => {
    const row = exact(value, ['ref', 'name', 'state', 'clock', 'fresh', 'pinned'], 'entry');
    return { ref: reference(row['ref']), name: panelText(row, 'name'), state: choice<BookState>(row['state'], STATES[section], 'state'), clock: nullable(row['clock'], clock),
      fresh: flag(row['fresh'], 'fresh'), pinned: flag(row['pinned'], 'pinned') };
  };
}

function event(value: unknown): BookEvent {
  const row = exact(value, ['sequence', 'type', 'stateRevision', 'clock', 'place', 'statement'], 'event');
  return { sequence: sequence(row['sequence']), type: words(row['type'], 'type', 128), stateRevision: count(row['stateRevision'], 'stateRevision'),
    clock: clock(row['clock']), place: nullable(row['place'], link), statement: words(row['statement'], 'statement', 2_000) };
}

/** A revision the player has read, or null. */
function seen(value: unknown): number | null { return nullable(value, /** The first state is revision 0. */ (read) => count(read, 'seen')); }

/**
 * Validate what the player keeps on a page.
 *
 * @throws CampaignProtocolError `invalid` for a missing or extra field, an empty or overlong note, or a shared page without a short one
 */
export function parseBookMark(value: unknown): BookMark {
  const row = exact(value, ['pinned', 'note', 'shared', 'version'], 'mark');
  const mark = { pinned: flag(row['pinned'], 'pinned'), note: nullable(row['note'], /** The player's own words. */ (note) => words(note, 'note', MAX_NOTE)),
    shared: flag(row['shared'], 'shared'), version: count(row['version'], 'version') };
  return mark.shared && (mark.note === null || mark.note.length > MAX_SHARED_NOTE) ? invalid('shared') : mark;
}

/** Check what both replies share and that the answer is about what was asked for. */
function reply(source: Record<string, unknown>, adventureId: string, campaignId: string, section: BookSection): BookReply {
  const scope = exact(source['scope'], ['adventureId', 'campaignId', 'contentRevisionId', 'stateRevision'], 'scope');
  if (scope['adventureId'] !== adventureId || scope['campaignId'] !== campaignId) invalid('scope');
  if (source['section'] !== section) invalid('section');
  return { stateRevision: count(scope['stateRevision'], 'stateRevision'), locale: choice(source['locale'], ['en', 'it'], 'locale'),
    contentAvailable: flag(source['contentAvailable'], 'contentAvailable'), section };
}

/**
 * Validate one part of an index against what was asked for.
 *
 * @throws CampaignProtocolError `invalid` for another scope or section, an unknown value, a missing or extra field, entries in the
 *   chronicle or events elsewhere, or more entries than their total
 */
export function parseBookIndex(value: unknown, adventureId: string, campaignId: string, section: BookSection): BookIndex {
  const source = exact(value, ['scope', 'locale', 'contentAvailable', 'section', 'total', 'fresh', 'seen', 'entries', 'events', 'next'], 'index');
  const about = reply(source, adventureId, campaignId, section);
  const past = section === 'chronicle';
  const total = nullable(source['total'], /** Only the chronicle is uncounted. */ (found) => count(found, 'total'));
  const fresh = nullable(source['fresh'], /** Counted with the entries. */ (news) => count(news, 'fresh'));
  const read = seen(source['seen']);
  const entries = rows(source['entries'], past ? 0 : MAX_PART, 'entries', entry(section));
  if ((total === null) !== past || (total !== null && entries.length > total)) invalid('total');
  if ((fresh === null) !== past || (fresh !== null && entries.filter((one) => one.fresh).length > fresh) || (read !== null && !past)) invalid('fresh');
  return { ...about, total, fresh, seen: read, entries, events: rows(source['events'], past ? MAX_PART : 0, 'events', event), next: nullable(source['next'], sequence) };
}

/**
 * Validate one page against what was asked for.
 *
 * @throws CampaignProtocolError `invalid` for another scope, section or reference, an unknown value, a missing or extra field, or a page
 *   without the part of its section or with the part of another one
 */
export function parseBookPage(value: unknown, adventureId: string, campaignId: string, section: BookSection, ref: string): BookPage {
  const source = exact(value, ['scope', 'locale', 'contentAvailable', 'section', 'entry', 'text', 'place', 'person', 'thing',
    'recipe', 'quest', 'tale', 'faction', 'meetings', 'turn', 'events', 'nextBefore', 'seen', 'mark'], 'page');
  const page: BookPage = {
    ...reply(source, adventureId, campaignId, section),
    entry: entry(section)(source['entry']), text: panelText(source, 'text'),
    place: nullable(source['place'], placeFacts), person: nullable(source['person'], personFacts), thing: nullable(source['thing'], thingFacts),
    recipe: nullable(source['recipe'], recipeFacts), quest: nullable(source['quest'], panelQuest), tale: nullable(source['tale'], taleFacts),
    faction: nullable(source['faction'], factionFacts),
    meetings: rows(source['meetings'], section === 'adversaries' ? MAX_PART : 0, 'meetings', meeting), turn: nullable(source['turn'], turn),
    events: rows(source['events'], section === 'chronicle' ? MAX_TURN : MAX_PART, 'events', event), nextBefore: nullable(source['nextBefore'], sequence),
    seen: seen(source['seen']), mark: nullable(source['mark'], parseBookMark),
  };
  if (page.entry.ref !== ref) invalid('ref');
  if ((page.mark === null) !== (section === 'chronicle') || (section === 'chronicle' && page.seen !== null)) invalid('mark');
  if (section === 'endings' && page.text === null) invalid('text');
  // The adversaries have no part of their own but their fights, which were read above, and an ending is told by its text.
  const parts = { places: page.place, people: page.person, things: page.thing, recipes: page.recipe, quests: page.quest, tales: page.tale,
    factions: page.faction, chronicle: page.turn };
  if (Object.entries(parts).some(([owner, part]) => (part !== null) !== (owner === section))) invalid('section');
  return page;
}

function placeFacts(value: unknown): BookPlaceFacts {
  const row = exact(value, ['first', 'last', 'visits', 'ways', 'people', 'tales'], 'place');
  return { first: nullable(row['first'], clock), last: nullable(row['last'], clock), visits: count(row['visits'], 'visits'),
    ways: rows(row['ways'], MAX_WAYS, 'ways', /** A way leads to a place and takes time. */ (way) => {
      const leading = exact(way, ['place', 'seconds'], 'way');
      return { place: link(leading['place']), seconds: count(leading['seconds'], 'seconds') };
    }), people: rows(row['people'], MAX_PART, 'people', entry('people')), tales: rows(row['tales'], MAX_PART, 'tales', entry('tales')) };
}

function personFacts(value: unknown): BookPersonFacts {
  const row = exact(value, ['role', 'first', 'last', 'life', 'bond', 'stages', 'vows', 'facts', 'told'], 'person');
  return { role: panelText(row, 'role'),
    first: nullable(row['first'], /** One event, somewhere. */ (met) => {
      const first = exact(met, ['sequence', 'place', 'clock'], 'first');
      return { sequence: sequence(first['sequence']), place: nullable(first['place'], link), clock: clock(first['clock']) };
    }),
    last: nullable(row['last'], /** Seen, or told by somebody the character may not know. */ (known) => {
      const last = exact(known, ['place', 'clock', 'seen', 'informant', 'missed'], 'last');
      const seen = flag(last['seen'], 'seen');
      if (seen && last['informant'] !== null) invalid('informant');
      return { place: link(last['place']), clock: clock(last['clock']), seen, informant: nullable(last['informant'], link), missed: nullable(last['missed'], clock) };
    }),
    life: nullable(row['life'], /** As far as the character knows. */ (life) => choice(life, BOOK_LIVES, 'life')), bond: nullable(row['bond'], panelBond),
    stages: rows(row['stages'], MAX_PART, 'stages', /** One stage of the bond. */ (one) => {
      const stage = exact(one, ['sequence', 'name', 'clock'], 'stage');
      return { sequence: sequence(stage['sequence']), name: said(stage, 'name'), clock: clock(stage['clock']) };
    }),
    vows: rows(row['vows'], MAX_PART, 'vows', vow), facts: rows(row['facts'], MAX_PART, 'facts', entry('tales')), told: rows(row['told'], MAX_PART, 'told', entry('tales')) };
}

function vow(value: unknown): BookVow {
  const row = exact(value, ['kind', 'owed', 'terms', 'status', 'made', 'due', 'ended'], 'vow');
  const status = choice(row['status'], BOOK_VOWS, 'status');
  if ((status === 'open') !== (row['ended'] === null)) invalid('ended');
  return { kind: choice(row['kind'], PROMISE_KINDS, 'kind'), owed: flag(row['owed'], 'owed'), terms: said(row, 'terms'), status, made: clock(row['made']),
    due: nullable(row['due'], clock), ended: nullable(row['ended'], clock) };
}

function recipeFacts(value: unknown): BookRecipeFacts {
  const row = exact(value, ['version', 'actionPoints', 'focus', 'cooldownRounds'], 'recipe');
  return { version: count(row['version'], 'version', 1), actionPoints: count(row['actionPoints'], 'actionPoints'), focus: count(row['focus'], 'focus'),
    cooldownRounds: count(row['cooldownRounds'], 'cooldownRounds') };
}

function taleFacts(value: unknown): BookTaleFacts {
  const row = exact(value, ['acquisition', 'informant', 'about'], 'tale');
  return { acquisition: nullable(row['acquisition'], /** Nobody learned what everybody knows. */ (how) => choice(how, BOOK_SOURCES, 'acquisition')),
    informant: nullable(row['informant'], link), about: nullable(row['about'], /** A page of another section. */ (found) => {
      const about = exact(found, ['section', 'ref', 'name'], 'about');
      return { section: choice(about['section'], BOOK_SECTIONS, 'section'), ref: reference(about['ref']), name: panelText(about, 'name') };
    }) };
}

function factionFacts(value: unknown): BookFactionFacts {
  const row = exact(value, ['changes'], 'faction');
  return { changes: rows(row['changes'], MAX_PART, 'changes', /** A quest and its effect, never a number. */ (one) => {
    const change = exact(one, ['quest', 'effect', 'clock'], 'change');
    return { quest: link(change['quest']), effect: choice(change['effect'], ['better', 'worse'], 'effect'), clock: clock(change['clock']) };
  }) };
}

function thingFacts(value: unknown): BookThingFacts {
  const row = exact(value, ['held', 'appearance', 'rarity', 'rarityName'], 'thing');
  return { held: count(row['held'], 'held'), appearance: panelText(row, 'appearance'),
    rarity: nullable(row['rarity'], /** A tier of the pack. */ (tier) => words(tier, 'rarity', 200)), rarityName: panelText(row, 'rarityName') };
}

function meeting(value: unknown): BookMeeting {
  const row = exact(value, ['sequence', 'fight', 'place', 'clock', 'round', 'outcome', 'fate', 'known'], 'meeting');
  return { sequence: sequence(row['sequence']), fight: link(row['fight']), place: link(row['place']), clock: clock(row['clock']),
    round: count(row['round'], 'round'), outcome: nullable(row['outcome'], /** The names of the combat panel. */ (name) => choice(name, COMBAT_OUTCOMES, 'outcome')),
    fate: choice(row['fate'], BOOK_FATES, 'fate'), known: nullable(row['known'], /** Four values, or nothing. */ (found) => {
      const insight = exact(found, ['health', 'guard', 'resistance', 'armor'], 'known');
      return { health: count(insight['health'], 'health'), guard: count(insight['guard'], 'guard'), resistance: count(insight['resistance'], 'resistance'),
        armor: count(insight['armor'], 'armor') };
    }) };
}

function turn(value: unknown): BookTurn {
  const row = exact(value, ['place', 'previous', 'next', 'complete', 'passages'], 'turn');
  return { place: nullable(row['place'], link), previous: nullable(row['previous'], sequence), next: nullable(row['next'], sequence),
    complete: flag(row['complete'], 'complete'), passages: rows(row['passages'], MAX_PASSAGES, 'passages', /** One piece of the story. */ (piece) => {
      const passage = exact(piece, ['speaker', 'text', 'locale'], 'passage');
      return { speaker: nullable(passage['speaker'], /** What the story called them. */ (name) => words(name, 'speaker', 256)),
        text: words(passage['text'], 'passage', 65_536), locale: choice(passage['locale'], ['en', 'it'], 'locale') };
    }) };
}
