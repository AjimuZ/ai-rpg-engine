/**
 * Wire contract of the in-game book (P22.9, docs/13 "P22.9 in-game book"): strict parsing of the index of a section
 * (`GET /api/v1/campaigns/{id}/book/{section}`) and of one page (`…/{section}/page`). A reply with another scope or section, an
 * unknown value, a missing or extra field, or a part that belongs to another section is refused whole, so nothing the server did not
 * promise reaches the screen.
 */
import { CampaignProtocolError, COMBAT_OUTCOMES, PanelClock, panelClock, PanelQuest, panelQuest, PanelText, panelText, QUEST_STATUSES } from './campaign-protocol';

/** The parts of the book, in the order the page shows them. */
export const BOOK_SECTIONS = ['places', 'things', 'quests', 'adversaries', 'chronicle'] as const;
export type BookSection = (typeof BOOK_SECTIONS)[number];
/** How a fight left an opponent. */
export const BOOK_FATES = ['standing', 'defeated', 'surrendered', 'escaped'] as const;
export type BookFate = (typeof BOOK_FATES)[number];
/** What an entry can be, by section. */
const STATES = {
  places: ['here', 'visited', 'reachable', 'heard'],
  things: ['carried', 'past'],
  quests: QUEST_STATUSES,
  adversaries: ['fighting', ...BOOK_FATES],
  chronicle: ['told'],
} as const satisfies Record<BookSection, readonly string[]>;
export type BookState = (typeof STATES)[BookSection][number];

/** A thing with its reference; a name is null when the pack has no public one, and the page then shows the reference. */
export interface BookLink { readonly ref: string; readonly name: PanelText | null }
/** One line of an index; `ref` names its page inside the section. */
export interface BookEntry extends BookLink { readonly state: BookState; readonly clock: PanelClock | null }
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
  readonly entries: readonly BookEntry[];
  readonly events: readonly BookEvent[];
  /** Cursor of the next part, or null after the last; the chronicle can have one after a part in which nothing was found. */
  readonly next: number | null;
}
export interface BookWay { readonly place: BookLink; readonly seconds: number }
export interface BookPlaceFacts { readonly first: PanelClock | null; readonly last: PanelClock | null; readonly visits: number; readonly ways: readonly BookWay[] }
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
/** One page. Exactly the part that belongs to its section is there; `meetings` is empty outside the adversaries. */
export interface BookPage extends BookReply {
  readonly entry: BookEntry;
  /** What the pack tells of it, or null. */
  readonly text: PanelText | null;
  readonly place: BookPlaceFacts | null;
  readonly thing: BookThingFacts | null;
  readonly quest: PanelQuest | null;
  readonly meetings: readonly BookMeeting[];
  readonly turn: BookTurn | null;
  /** The newest first; in a turn the oldest first. */
  readonly events: readonly BookEvent[];
  readonly nextBefore: number | null;
}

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
    const row = exact(value, ['ref', 'name', 'state', 'clock'], 'entry');
    return { ref: reference(row['ref']), name: panelText(row, 'name'), state: choice<BookState>(row['state'], STATES[section], 'state'), clock: nullable(row['clock'], clock) };
  };
}

function event(value: unknown): BookEvent {
  const row = exact(value, ['sequence', 'type', 'stateRevision', 'clock', 'place', 'statement'], 'event');
  return { sequence: sequence(row['sequence']), type: words(row['type'], 'type', 128), stateRevision: count(row['stateRevision'], 'stateRevision'),
    clock: clock(row['clock']), place: nullable(row['place'], link), statement: words(row['statement'], 'statement', 2_000) };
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
  const source = exact(value, ['scope', 'locale', 'contentAvailable', 'section', 'total', 'entries', 'events', 'next'], 'index');
  const about = reply(source, adventureId, campaignId, section);
  const past = section === 'chronicle';
  const total = nullable(source['total'], /** Only the chronicle is uncounted. */ (found) => count(found, 'total'));
  const entries = rows(source['entries'], past ? 0 : MAX_PART, 'entries', entry(section));
  if ((total === null) !== past || (total !== null && entries.length > total)) invalid('total');
  return { ...about, total, entries, events: rows(source['events'], past ? MAX_PART : 0, 'events', event), next: nullable(source['next'], sequence) };
}

/**
 * Validate one page against what was asked for.
 *
 * @throws CampaignProtocolError `invalid` for another scope, section or reference, an unknown value, a missing or extra field, or a page
 *   without the part of its section or with the part of another one
 */
export function parseBookPage(value: unknown, adventureId: string, campaignId: string, section: BookSection, ref: string): BookPage {
  const source = exact(value, ['scope', 'locale', 'contentAvailable', 'section', 'entry', 'text', 'place', 'thing', 'quest', 'meetings',
    'turn', 'events', 'nextBefore'], 'page');
  const page: BookPage = {
    ...reply(source, adventureId, campaignId, section),
    entry: entry(section)(source['entry']), text: panelText(source, 'text'),
    place: nullable(source['place'], placeFacts), thing: nullable(source['thing'], thingFacts), quest: nullable(source['quest'], panelQuest),
    meetings: rows(source['meetings'], section === 'adversaries' ? MAX_PART : 0, 'meetings', meeting), turn: nullable(source['turn'], turn),
    events: rows(source['events'], section === 'chronicle' ? MAX_TURN : MAX_PART, 'events', event), nextBefore: nullable(source['nextBefore'], sequence),
  };
  if (page.entry.ref !== ref) invalid('ref');
  if ((page.place !== null) !== (section === 'places') || (page.thing !== null) !== (section === 'things')
    || (page.quest !== null) !== (section === 'quests') || (page.turn !== null) !== (section === 'chronicle')) invalid('section');
  return page;
}

function placeFacts(value: unknown): BookPlaceFacts {
  const row = exact(value, ['first', 'last', 'visits', 'ways'], 'place');
  return { first: nullable(row['first'], clock), last: nullable(row['last'], clock), visits: count(row['visits'], 'visits'),
    ways: rows(row['ways'], MAX_WAYS, 'ways', /** A way leads to a place and takes time. */ (way) => {
      const leading = exact(way, ['place', 'seconds'], 'way');
      return { place: link(leading['place']), seconds: count(leading['seconds'], 'seconds') };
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
