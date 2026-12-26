/**
 * Exploration actions of the playthrough screen (P08.8-C): strict parsing of the server's list, the one command each choice becomes,
 * and the screen, where choosing only reviews, confirming sends once, a lost reply is repeated under the same identity and focus is
 * never dropped. The server is simulated; no model is involved, because none of these actions needs one.
 */
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { routes } from '../app.routes';
import { LIBRARY_FETCH } from '../library/saved-library-client';
import { STORY_DRAFT_STORAGE } from '../preview/story-input-state';
import { ActionListing, parseActionListing } from './campaign-actions-protocol';
import { CampaignProtocolError } from './campaign-protocol';
import { ActionChoice, aimed, requestKey, resolveAction, targetsOf } from './exploration-actions';
import { durationMessage } from './exploration-messages';
import { plain, within } from './phrase';
import {
  actionListing, ADVENTURE, CAMPAIGN, CampaignServer, CLOAK, encounterBody, frame, json, LAMP, MemoryStore, narratedOperation, NEIGHBOUR, OP1, OP2, operation,
  OTHER_CAMPAIGN, PLAYER, POTIONS, receipt, resumeCard, RETURN_VOW, SPEAKER, state, syncProvider, THEIR_VOW, VOW,
} from './fixtures';

const parsed = (overrides: Record<string, unknown> = {}): ActionListing => parseActionListing(actionListing(overrides), ADVENTURE, CAMPAIGN);
/** The listing's rows of one list, with the first row changed. */
const changed = (list: 'items' | 'abilities' | 'rests' | 'quests' | 'destinations' | 'people' | 'topics' | 'pledges' | 'promises', change: Record<string, unknown>) => {
  const [first, ...others] = actionListing()[list] as Record<string, unknown>[];
  return actionListing({ [list]: [{ ...first, ...change }, ...others] });
};
const nothing = { available: false, reason: 'COMMAND_MODE_ILLEGAL', self: null, destinations: [], people: [], topics: [], pledges: [], promises: [], meetings: [], contests: [], abilities: [], items: [],
  quests: [], rests: [], activities: [], wait: null, moment: null };
/** Nobody is here, so nobody can be asked, promised something or told that a promise is kept. */
const alone = { people: [], topics: [], pledges: [], promises: [], meetings: [], contests: [] };

/** Somebody who is elsewhere, whom only a romance row names. */
const ABSENT = '00000000-0000-4000-8000-0000000000d3';
/** A romance the player allows: one person to ask first, one to ask further, and one elsewhere with whom it can only end. */
const COURTSHIPS = [{ actorId: SPEAKER, name: 'Trail keeper', standing: 'left', ask: 'interested', endable: false },
  { actorId: NEIGHBOUR, name: 'Ines', standing: 'courting', ask: 'together', endable: true },
  { actorId: ABSENT, name: 'Bruno', standing: 'interested', ask: null, endable: true }];
const romance = (change: Record<string, unknown> = {}) => ({ on: true, farthest: 'together', reserved: false, people: COURTSHIPS, ...change });
/** The romance with the second person's row changed. */
const courted = (change: Record<string, unknown>) => actionListing({ romance: romance({ people: [COURTSHIPS[0], { ...COURTSHIPS[1], ...change }] }) });
/** What an adventure offers before the player has turned romance on. */
const OFF = { on: false, farthest: 'committed', reserved: false, people: [] };

/** A text of the pack; the listing is in English, so one in another language is a fallback. */
const word = (text: string, locale = 'en') => ({ text, locale, fallback: locale !== 'en' });
/** An open activity with everything one can have. */
const SWEEP = { activityId: 'sweep', name: word('Sweep the Yard'), description: word('Spazzi il cortile.', 'it'), seconds: 3_600, costs: [{ resourceKey: 'vigor', amount: 2 }],
  items: [{ definitionId: 'potion', name: word('Potion'), quantity: 1 }, { definitionId: 'far:pack#oil', name: null, quantity: 2 }],
  partsOfDay: [word('evening')], weekdays: [], limit: { times: 2, every: 'day', left: 1 }, attempt: null, finds: null, blocked: null };
/** An activity that takes nothing but its time. */
const FREE = { ...SWEEP, description: null, costs: [], items: [], partsOfDay: [], limit: null };
/** What a climb would be rolled with, and the climb itself. */
const ODDS = { attributeKey: 'might', attribute: 2, skillId: 'bladework', skill: word('Bladework'), rank: 2, circumstances: [{ why: word('Il cortile è pulito', 'it'), amount: 1 }],
  difficulty: 'demanding', score: 12, bonus: 5, percent: 85 };
const CLIMB = { ...FREE, activityId: 'climb', name: word('Climb the Roof'), attempt: ODDS };
/** What a place lets the player spend time on: open, begun at other hours only, done for good, done for today, and too expensive. */
const ACTIVITIES = [SWEEP,
  { ...FREE, activityId: 'fish', name: word('Fish'), partsOfDay: [word('morning'), word('sera', 'it')], weekdays: [word('Market Day')], blocked: 'COMMAND_ACTIVITY_CLOSED' },
  { ...FREE, activityId: 'read', name: word('Read'), limit: { times: 1, every: 'campaign', left: 0 }, blocked: 'COMMAND_ACTIVITY_CLOSED' },
  { ...FREE, activityId: 'rush', name: word('Rush'), limit: { times: 3, every: 'day', left: 0 }, blocked: 'COMMAND_ACTIVITY_CLOSED' },
  { ...FREE, activityId: 'toil', name: word('Toil'), costs: [{ resourceKey: 'vigor', amount: 9 }], blocked: 'COMMAND_RESOURCE_INSUFFICIENT' }];
/** The listing with one attempt, its figures changed. */
const daring = (change: Record<string, unknown>) => actionListing({ activities: [{ ...CLIMB, attempt: { ...ODDS, ...change } }] });
/** The listing with the open activity changed. */
const busy = (change: Record<string, unknown>) => actionListing({ activities: [{ ...SWEEP, ...change }] });

/** Two times of one place: this evening, and the night of a named day, which ends on the next one. */
const EVENING = { day: 1, partOfDay: 'evening', name: word('evening'), weekday: null, startSeconds: 64_800, endSeconds: 79_200 };
const NIGHT = { day: 3, partOfDay: 'night', name: word('notte', 'it'), weekday: word('Market Day'), startSeconds: 252_000, endSeconds: 277_200 };
/** Where two people here can be met. */
const MEETINGS = [{ actorId: SPEAKER, locationId: 'grove', place: word('Quiet Grove'), slots: [EVENING, NIGHT] },
  { actorId: NEIGHBOUR, locationId: 'far:pack#dock', place: word('Molo', 'it'), slots: [NIGHT] }];
/** The listing with the first place changed, and with its first time changed. */
const placed = (change: Record<string, unknown>) => actionListing({ meetings: [{ ...MEETINGS[0], ...change }] });
const timed = (change: Record<string, unknown>) => placed({ slots: [{ ...EVENING, ...change }] });

/** What can be tried to win somebody over: with a chance, without a risk but offending, without a chance, and something they want. */
const STEPS = [{ stepId: 'ask', text: word('Ask for it'), attempt: ODDS, offends: null, blocked: null },
  { stepId: 'flatter', text: word('Loda la lanterna', 'it'), attempt: { ...ODDS, difficulty: 'routine', score: 7, percent: 100 }, offends: word('Non ama le lodi', 'it'), blocked: null },
  { stepId: 'stare', text: word('Stare'), attempt: { ...ODDS, difficulty: 'exceptional', score: 26, percent: 0 }, offends: null, blocked: 'COMMAND_PREREQUISITE_UNMET' },
  { stepId: 'mend', text: word('Offer help'), attempt: null, offends: null, blocked: null }];
const RACE = { actorId: SPEAKER, contestId: 'key', name: word('The Tower Key'), opening: word('Chi custodisce la torre tace.', 'it'), goal: 1, goalMax: 4, pressure: 2, pressureMax: 3,
  percent: 64, steps: STEPS };
/** The listing with that contest changed, and with only one step in it. */
const raced = (change: Record<string, unknown> = {}) => actionListing({ contests: [{ ...RACE, ...change }] });
const stepped = (index: number, change: Record<string, unknown>) => raced({ steps: [{ ...STEPS[index], ...change }] });

/** A decision that waits: one choice that is free, one that takes something, and one the player cannot pay for. */
const LIGHT = { choiceId: 'light', text: word('Light it'), costs: [{ resourceKey: 'vigor', amount: 2 }], items: [{ definitionId: 'oil', name: word('Olio', 'it'), quantity: 1 }], blocked: null };
const MOMENT = { momentId: 'far:pack#dark-lamp', name: word('The Dark Lamp'), opening: word('La lampada è spenta.', 'it'), left: 3, choices: [LIGHT,
  { choiceId: 'climb', text: word('Climb the post'), costs: [{ resourceKey: 'vigor', amount: 9 }], items: [], blocked: 'COMMAND_RESOURCE_INSUFFICIENT' },
  { choiceId: 'refuse', text: word('Scuoti la testa', 'it'), costs: [], items: [], blocked: null }] };
/** The listing with that moment changed, and with its first choice changed. */
const waiting = (change: Record<string, unknown> = {}) => actionListing({ moment: { ...MOMENT, ...change } });
const decided = (change: Record<string, unknown>) => waiting({ choices: [{ ...LIGHT, ...change }] });

/** Copies of the listed rest under identities of their own, as several rules and dependency packs can declare. */
const manyRests = (count: number) => Array.from({ length: count }, (_, index) => ({ ...actionListing().rests[0], restId: `far:pack#camp-${index}` }));

describe('Action listing replies', /** Everything the server sends is checked before the screen uses it. */ () => {
  it('reads a complete listing and one that offers nothing', /** Values are carried exactly as sent. */ () => {
    const listing = parsed();
    expect(listing).toMatchObject({ stateRevision: 2, available: true, reason: null, maxWaitSeconds: 3_600 });
    expect(listing.destinations.map((place) => [place.destinationId, place.name?.text ?? null])).toEqual([['grove', 'Quiet Grove'], ['far:pack#dock', null]]);
    expect(listing.items.map((held) => [held.use?.consumes ?? null, held.wear?.blocked ?? null, held.giveable])).toEqual([[true, null, true], [null, null, false],
      [null, 'COMMAND_EQUIPMENT_ILLEGAL', true]]);
    expect(parsed(nothing)).toMatchObject({ available: false, reason: 'COMMAND_MODE_ILLEGAL', self: null, maxWaitSeconds: 0 });
    // One rule holds at most 16 rests, but several rules and packs add up to the server's own limit.
    expect(parsed({ rests: manyRests(64) }).rests).toHaveLength(64);
  });

  it('reads what the player can spend time on', /** Every part but the name and the time can be missing. */ () => {
    expect(parsed().activities).toEqual([]);
    expect(parsed({ activities: ACTIVITIES }).activities).toEqual(ACTIVITIES);
    // A description may be as long as the pack format allows.
    expect(parsed({ activities: [{ ...SWEEP, description: word('d'.repeat(800)) }] }).activities).toHaveLength(1);
  });

  it('reads where and when somebody can be met', /** Whether they agree is not in it. */ () => {
    expect(parsed().meetings).toEqual([]);
    expect(parsed({ meetings: MEETINGS }).meetings).toEqual(MEETINGS);
  });

  it('reads the moment that waits for a decision', /** What follows from a choice is not in it. */ () => {
    expect(parsed().moment).toBeNull();
    expect(parsed({ moment: MOMENT }).moment).toEqual(MOMENT);
    // An opening may be as long as the pack format allows.
    expect(parseActionListing(waiting({ opening: word('o'.repeat(1_200)) }), ADVENTURE, CAMPAIGN).moment!.opening.text).toHaveLength(1_200);
  });

  it('reads what the player allows in matters of love and whom it concerns', /** Most adventures have none. */ () => {
    expect(parsed().romance).toBeNull();
    expect(parsed({ romance: OFF }).romance).toEqual(OFF);
    expect(parsed({ romance: romance() }).romance).toEqual(romance());
  });

  it.each<[string, unknown]>([
    ['a foreign scope', { ...actionListing(), scope: { ...actionListing().scope, campaignId: OTHER_CAMPAIGN } }],
    ['an extra top-level field', actionListing({ hidden: [] })],
    ['a hidden field of a person', changed('people', { attitude: 'hostile' })],
    ['a question without words', changed('topics', { ask: null })],
    ['a question that says what it teaches', changed('topics', { statement: 'The stones were moved.' })],
    ['a question for somebody who is not listed', changed('topics', { actorId: OP1 })],
    ['a question that does not say whether it deepens the bond', changed('topics', { deepens: undefined })],
    ['a pledge to somebody who is not listed', changed('pledges', { actorId: OP1 })],
    ['a pledge about a quest that is not listed', changed('pledges', { quests: ['shadow'] })],
    ['a pledge that says what the person thinks', changed('pledges', { trust: 5 })],
    ['a promise with somebody who is not listed', changed('promises', { actorId: OP1 })],
    ['a promise without words', changed('promises', { words: ' ' })],
    ['a debt the player cannot pay', changed('promises', { debt: true, keepable: false })],
    ['a promise that does not say whether it is a debt', changed('promises', { debt: undefined })],
    ['a listing without the member for romance', actionListing({ romance: undefined })],
    ['somebody to court while romance is off', actionListing({ romance: romance({ on: false }) })],
    ['a romance while nothing is available', actionListing({ ...nothing, romance: OFF })],
    ['a value of the bond beside a romance', courted({ affection: 30 })],
    ['a person with nothing to ask or to end', courted({ ask: null, endable: false })],
    ['a question to somebody who is elsewhere', courted({ actorId: ABSENT })],
    ['a step that does not follow', courted({ ask: 'committed' })],
    ['a step further than the player allows', actionListing({ romance: romance({ farthest: 'courting' }) })],
    ['the end of something that did not begin', courted({ standing: null, ask: 'interested' })],
    ['an unknown standing', courted({ standing: 'married' })],
    ['an unknown target policy', changed('abilities', { targetPolicy: 'everyone' })],
    ['a refusal that is not a command code', changed('abilities', { blocked: 'The raider is watching' })],
    ['a stack of nothing', changed('items', { quantity: 0 })],
    ['an unknown quest step', changed('quests', { step: 'complete' })],
    ['a chance above one', changed('rests', { interruptionPercent: 101 })],
    ['an activity without a name', busy({ name: null })],
    ['an activity that takes no time', busy({ seconds: 0 })],
    ['an activity that says what comes of it', busy({ effects: [] })],
    ['a description longer than a pack can hold', busy({ description: word('d'.repeat(801)) })],
    ['an activity that uses up nothing of something', busy({ items: [{ definitionId: 'potion', name: null, quantity: 0 }] })],
    ['more times left than a limit allows', busy({ limit: { times: 2, every: 'day', left: 3 } })],
    ['a limit over an unknown span', busy({ limit: { times: 2, every: 'week', left: 1 } })],
    ['an open activity with no time left of its limit', busy({ limit: { times: 2, every: 'day', left: 0 } })],
    ['a part of the day without a name', busy({ partsOfDay: [null] })],
    ['an activity that does not say whether it can fail', busy({ attempt: undefined })],
    ['a bonus that is not the sum of its parts', daring({ bonus: 4 })],
    ['circumstances beyond what they may add', daring({ circumstances: [{ why: word('a'), amount: 3 }, { why: word('b'), amount: 2 }], bonus: 9 })],
    ['a circumstance that changes nothing', daring({ circumstances: [{ why: word('a'), amount: 0 }], bonus: 4 })],
    ['a circumstance without a reason', daring({ circumstances: [{ why: null, amount: 1 }] })],
    ['a rank of no skill', daring({ skillId: null, skill: null })],
    ['an unknown difficulty', daring({ difficulty: 'easy' })],
    ['a chance above certainty', daring({ percent: 101 })],
    ['an open attempt without any chance', daring({ percent: 0 })],
    ['an attempt that names its dice beforehand', daring({ dice: [7, 5] })],
    ['an activity that gives away what it finds', busy({ finds: 'The smith did it.' })],
    ['an activity that does not say whether it finds something', busy({ finds: undefined })],
    ['a listing without the member for activities', actionListing({ activities: undefined })],
    ['an activity while nothing is available', actionListing({ ...nothing, activities: [SWEEP] })],
    ['more activities than the server lists', actionListing({ activities: Array.from({ length: 65 }, () => SWEEP) })],
    ['a listing without the member for meetings', actionListing({ meetings: undefined })],
    ['a meeting while nothing is available', actionListing({ ...nothing, meetings: MEETINGS })],
    ['a meeting with somebody who is not listed', placed({ actorId: OP1 })],
    ['a meeting that says what the person thinks', placed({ agrees: true })],
    ['a meeting nowhere', placed({ place: null })],
    ['a meeting at no time', placed({ slots: [] })],
    ['more times than the server lists', placed({ slots: Array.from({ length: 29 }, () => EVENING) })],
    ['a time on another day than it names', timed({ day: 2 })],
    ['a time that ends as it begins', timed({ endSeconds: 64_800 })],
    ['a time without a name', timed({ name: null })],
    ['a listing without the member for contests', actionListing({ contests: undefined })],
    ['a contest while nothing is available', actionListing({ ...nothing, contests: [RACE] })],
    ['a contest with somebody who is not listed', raced({ actorId: OP1 })],
    ['more contests than the server lists', actionListing({ contests: Array.from({ length: 33 }, () => RACE) })],
    ['a contest that is won already', raced({ goal: 4 })],
    ['a contest that is lost already', raced({ pressure: 3 })],
    ['a contest that cannot be won', raced({ goal: 0, goalMax: 0 })],
    ['a contest that says how it ends', raced({ result: 'won' })],
    ['a contest without an opening', raced({ opening: null })],
    ['a contest with a chance above certainty', raced({ percent: 101 })],
    ['a contest with nothing to try', raced({ steps: [] })],
    ['more steps than a contest can have', raced({ steps: Array.from({ length: 10 }, () => STEPS[0]) })],
    ['an open step without any chance', stepped(2, { blocked: null })],
    ['a step that names its dice beforehand', stepped(0, { attempt: { ...ODDS, dice: [7, 5] } })],
    ['something they want that offends', stepped(3, { offends: word('No') })],
    ['something they want that is blocked', stepped(3, { blocked: 'COMMAND_PREREQUISITE_UNMET' })],
    ['a step without words', stepped(0, { text: null })],
    ['a listing without the member for a moment', actionListing({ moment: undefined })],
    ['a moment while nothing is available', actionListing({ ...nothing, moment: MOMENT })],
    ['a moment without a name', waiting({ name: null })],
    ['a moment without its opening', waiting({ opening: null })],
    ['an opening longer than a pack can hold', waiting({ opening: word('o'.repeat(1_201)) })],
    ['a moment that waits for no action', waiting({ left: 0 })],
    ['a moment that waits longer than a pack can say', waiting({ left: 13 })],
    ['a moment without a choice', waiting({ choices: [] })],
    ['more choices than a moment can have', waiting({ choices: Array.from({ length: 5 }, (_, index) => ({ ...LIGHT, choiceId: `light-${index}` })) })],
    ['the same choice twice', waiting({ choices: [LIGHT, LIGHT] })],
    ['a moment that tells the narrator\'s brief', waiting({ brief: 'Slowly.' })],
    ['a choice without words', decided({ text: null })],
    ['a choice that says what comes of it', decided({ outcome: 'The lamp burns.' })],
    ['a choice that uses up nothing of something', decided({ items: [{ definitionId: 'oil', name: null, quantity: 0 }] })],
    ['a choice refused in words', decided({ blocked: 'No condition holds' })],
    ['a negative journey', changed('destinations', { travelSeconds: -1 })],
    ['a wait of nothing', actionListing({ wait: { maxSeconds: 0 } })],
    ['an available listing with a reason', actionListing({ reason: 'COMMAND_MODE_ILLEGAL' })],
    ['an available listing without the player', actionListing({ self: null })],
    ['an unavailable listing with a place', actionListing({ ...nothing, destinations: actionListing().destinations })],
    ['more people than one place shows', actionListing({ people: Array.from({ length: 65 }, () => ({ actorId: SPEAKER, name: 'Trail keeper' })) })],
    ['more rests than the server lists', actionListing({ rests: manyRests(65) })],
  ])('refuses %s', /** One broken field rejects the whole reply. */ (_name, body) => {
    expect(() => parseActionListing(body, ADVENTURE, CAMPAIGN)).toThrow(CampaignProtocolError);
  });
});

describe('Exploration choices', /** Only what the list offers becomes a command. */ () => {
  it.each<[ActionChoice, string, Record<string, unknown>]>([
    [{ kind: 'say', recipientActorId: SPEAKER, text: ' Good evening. ' }, 'SPEAK', { recipientActorId: SPEAKER, text: ' Good evening. ' }],
    [{ kind: 'ask', recipientActorId: NEIGHBOUR, topicId: 'other-way', text: 'Is there another way?' }, 'SPEAK',
      { recipientActorId: NEIGHBOUR, text: 'Is there another way?', topicId: 'other-way' }],
    [{ kind: 'promise', recipientActorId: SPEAKER, text: ' I will. ', kept: 'word', questId: null, seconds: null }, 'SPEAK',
      { recipientActorId: SPEAKER, text: ' I will. ', promise: { kept: 'word' } }],
    [{ kind: 'promise', recipientActorId: NEIGHBOUR, text: 'I will come back.', kept: 'return', questId: null, seconds: 86_400 }, 'SPEAK',
      { recipientActorId: NEIGHBOUR, text: 'I will come back.', promise: { kept: 'return', dueInSeconds: 86_400 } }],
    [{ kind: 'promise', recipientActorId: NEIGHBOUR, text: 'I will light it.', kept: 'quest', questId: 'gate', seconds: null }, 'SPEAK',
      { recipientActorId: NEIGHBOUR, text: 'I will light it.', promise: { kept: 'quest', questId: 'gate' } }],
    [{ kind: 'keep', commitmentId: VOW }, 'KEEP_PROMISE', { commitmentId: VOW }],
    [{ kind: 'release', commitmentId: RETURN_VOW }, 'RELEASE_PROMISE', { commitmentId: RETURN_VOW }],
    [{ kind: 'release', commitmentId: THEIR_VOW }, 'RELEASE_PROMISE', { commitmentId: THEIR_VOW }],
    [{ kind: 'travel', destinationId: 'far:pack#dock' }, 'MOVE', { destinationId: 'far:pack#dock' }],
    [{ kind: 'quest', questId: 'gate', step: 'accept' }, 'ACCEPT_QUEST', { questId: 'gate' }],
    [{ kind: 'quest', questId: 'survey', step: 'suspend' }, 'SUSPEND_QUEST', { questId: 'survey' }],
    [{ kind: 'quest', questId: 'oil', step: 'resume' }, 'RESUME_QUEST', { questId: 'oil' }],
    [{ kind: 'ability', abilityId: 'steady', targetActorIds: [] }, 'USE_ABILITY', { abilityId: 'steady', targetActorIds: [] }],
    [{ kind: 'ability', abilityId: 'far:pack#mend', targetActorIds: [NEIGHBOUR, PLAYER] }, 'USE_ABILITY', { abilityId: 'far:pack#mend', targetActorIds: [NEIGHBOUR, PLAYER] }],
    [{ kind: 'use', itemId: POTIONS, targetActorIds: [PLAYER] }, 'USE_ITEM', { itemInstanceId: POTIONS, targetActorIds: [PLAYER] }],
    [{ kind: 'wear', itemId: CLOAK, on: false }, 'UNEQUIP_ITEM', { itemInstanceId: CLOAK }],
    [{ kind: 'give', itemId: POTIONS, recipientActorId: SPEAKER, quantity: 3 }, 'TRANSFER_ITEM', { itemInstanceId: POTIONS, recipientActorId: SPEAKER, quantity: 3 }],
    [{ kind: 'rest', restId: 'camp' }, 'REST', { restId: 'camp' }],
    [{ kind: 'wait', seconds: 3_600 }, 'WAIT', { seconds: 3_600 }],
  ])('turns %o into %s', /** Payloads hold exactly the members of the command. */ (choice, commandType, payload) => {
    expect(resolveAction(parsed(), choice)).toEqual({ ok: true, command: { commandType, payload } });
  });

  it('asks for the listed step of a romance and ends only what has begun', /** The person answers; the page never does. */ () => {
    const listing = parsed({ romance: romance() });
    expect(resolveAction(listing, { kind: 'court', personActorId: NEIGHBOUR, step: 'together' }))
      .toEqual({ ok: true, command: { commandType: 'ASK_ROMANCE', payload: { personActorId: NEIGHBOUR, step: 'together' } } });
    expect(resolveAction(listing, { kind: 'part', personActorId: ABSENT })).toEqual({ ok: true, command: { commandType: 'END_ROMANCE', payload: { personActorId: ABSENT } } });
    const refused: ActionChoice[] = [{ kind: 'court', personActorId: NEIGHBOUR, step: 'committed' }, { kind: 'court', personActorId: ABSENT, step: 'courting' },
      { kind: 'part', personActorId: SPEAKER }, { kind: 'part', personActorId: OP1 }];
    for (const choice of refused) expect(resolveAction(listing, choice)).toEqual({ ok: false, refusal: 'NOT_LISTED' });
    // Turned off, or in an adventure without any, there is nothing to ask and nothing to end.
    for (const other of [parsed(), parsed({ romance: OFF })]) {
      expect(resolveAction(other, { kind: 'court', personActorId: NEIGHBOUR, step: 'together' })).toEqual({ ok: false, refusal: 'NOT_LISTED' });
      expect(resolveAction(other, { kind: 'part', personActorId: NEIGHBOUR })).toEqual({ ok: false, refusal: 'NOT_LISTED' });
    }
  });

  it('puts an unworn item on', /** The change is the opposite of the present state. */ () => {
    const listing = parsed({ items: [{ ...actionListing().items[1], worn: false }] });
    expect(resolveAction(listing, { kind: 'wear', itemId: CLOAK, on: true })).toEqual({ ok: true, command: { commandType: 'EQUIP_ITEM', payload: { itemInstanceId: CLOAK } } });
    expect(resolveAction(listing, { kind: 'wear', itemId: CLOAK, on: false })).toEqual({ ok: false, refusal: 'NOT_LISTED' });
  });

  it.each<[string, ActionChoice, string]>([
    ['a place that is not listed', { kind: 'travel', destinationId: 'vault' }, 'NOT_LISTED'],
    ['somebody who is not here', { kind: 'say', recipientActorId: OP1, text: 'Hello' }, 'NOT_LISTED'],
    ['silence', { kind: 'say', recipientActorId: SPEAKER, text: '  ' }, 'EMPTY_TEXT'],
    ['words no text can hold', { kind: 'say', recipientActorId: SPEAKER, text: '\ud800' }, 'TEXT_INVALID'],
    ['a question of somebody else', { kind: 'ask', recipientActorId: SPEAKER, topicId: 'other-way', text: 'Is there another way?' }, 'NOT_LISTED'],
    ['a question in other words', { kind: 'ask', recipientActorId: NEIGHBOUR, topicId: 'other-way', text: 'Where is the gold?' }, 'NOT_LISTED'],
    ['a promise to come back to somebody who travels along', { kind: 'promise', recipientActorId: SPEAKER, text: 'Soon', kept: 'return', questId: null, seconds: null }, 'NOT_LISTED'],
    ['a promise about a quest that is not offered', { kind: 'promise', recipientActorId: NEIGHBOUR, text: 'I will', kept: 'quest', questId: 'oil', seconds: null }, 'NOT_LISTED'],
    ['a promise about no quest', { kind: 'promise', recipientActorId: NEIGHBOUR, text: 'I will', kept: 'quest', questId: null, seconds: null }, 'NOT_LISTED'],
    ['a promise with a longer time than allowed', { kind: 'promise', recipientActorId: SPEAKER, text: 'I will', kept: 'word', questId: null, seconds: 7_201 }, 'NOT_LISTED'],
    ['a silent promise', { kind: 'promise', recipientActorId: SPEAKER, text: ' ', kept: 'word', questId: null, seconds: null }, 'EMPTY_TEXT'],
    ['too many words for a promise', { kind: 'promise', recipientActorId: SPEAKER, text: 'a'.repeat(501), kept: 'word', questId: null, seconds: null }, 'PROMISE_TOO_LONG'],
    ['saying that they came back', { kind: 'keep', commitmentId: RETURN_VOW }, 'NOT_LISTED'],
    ['ending a promise that is not listed', { kind: 'release', commitmentId: SPEAKER }, 'NOT_LISTED'],
    ['another step than the quest allows', { kind: 'quest', questId: 'gate', step: 'suspend' }, 'NOT_LISTED'],
    ['a blocked ability', { kind: 'ability', abilityId: 'surge', targetActorIds: [SPEAKER] }, 'NOT_LISTED'],
    ['a target for a use on oneself', { kind: 'ability', abilityId: 'steady', targetActorIds: [PLAYER] }, 'NOT_LISTED'],
    ['nobody for a use on others', { kind: 'ability', abilityId: 'far:pack#mend', targetActorIds: [] }, 'NEEDS_TARGET'],
    ['more people than the use reaches', { kind: 'ability', abilityId: 'far:pack#mend', targetActorIds: [PLAYER, SPEAKER, NEIGHBOUR] }, 'NEEDS_TARGET'],
    ['the same person twice', { kind: 'ability', abilityId: 'far:pack#mend', targetActorIds: [PLAYER, PLAYER] }, 'NOT_LISTED'],
    ['a stranger', { kind: 'use', itemId: POTIONS, targetActorIds: [OP1] }, 'NOT_LISTED'],
    ['an item without a use', { kind: 'use', itemId: CLOAK, targetActorIds: [] }, 'NOT_LISTED'],
    ['an item no slot takes now', { kind: 'wear', itemId: LAMP, on: true }, 'NOT_LISTED'],
    ['a worn item as a gift', { kind: 'give', itemId: CLOAK, recipientActorId: SPEAKER, quantity: 1 }, 'NOT_LISTED'],
    ['a gift to nobody', { kind: 'give', itemId: POTIONS, recipientActorId: null, quantity: 1 }, 'NEEDS_TARGET'],
    ['a gift to oneself', { kind: 'give', itemId: POTIONS, recipientActorId: PLAYER, quantity: 1 }, 'NOT_LISTED'],
    ['more units than held', { kind: 'give', itemId: POTIONS, recipientActorId: SPEAKER, quantity: 4 }, 'NEEDS_QUANTITY'],
    ['half a unit', { kind: 'give', itemId: POTIONS, recipientActorId: SPEAKER, quantity: 0.5 }, 'NEEDS_QUANTITY'],
    ['an empty number', { kind: 'give', itemId: POTIONS, recipientActorId: SPEAKER, quantity: Number.NaN }, 'NEEDS_QUANTITY'],
    ['a longer wait than allowed', { kind: 'wait', seconds: 3_601 }, 'NOT_LISTED'],
    ['an unknown rest', { kind: 'rest', restId: 'inn' }, 'NOT_LISTED'],
  ])('builds no command for %s', /** The server would refuse it, so it is never sent. */ (_name, choice, refusal) => {
    expect(resolveAction(parsed(), choice)).toEqual({ ok: false, refusal });
  });

  it('reads what an attempt would be rolled with', /** The circumstances count for three at most, and a skill is optional. */ () => {
    expect(parsed({ activities: [CLIMB] }).activities).toEqual([CLIMB]);
    const odds = [{ ...ODDS, circumstances: [{ why: word('a'), amount: 3 }, { why: word('b'), amount: 2 }], bonus: 7, percent: 94 },
      { ...ODDS, circumstances: [{ why: word('a'), amount: -3 }, { why: word('b'), amount: -1 }], bonus: 1, percent: 55 },
      { ...ODDS, skillId: null, skill: null, rank: 0, bonus: 3, percent: 72 }, { ...ODDS, skill: null }];
    for (const attempt of odds) expect(parsed({ activities: [{ ...CLIMB, attempt }] }).activities[0].attempt).toEqual(attempt);
    const beyond = { ...CLIMB, attempt: { ...ODDS, difficulty: 'exceptional', score: 26, percent: 0 }, blocked: 'COMMAND_PREREQUISITE_UNMET' };
    expect(parsed({ activities: [beyond] }).activities).toEqual([beyond]);
  });

  it('spends time only on an activity that is open now', /** What it takes and gives is decided by the server. */ () => {
    const listing = parsed({ activities: ACTIVITIES });
    expect(resolveAction(listing, { kind: 'activity', activityId: 'sweep' })).toEqual({ ok: true, command: { commandType: 'DO_ACTIVITY', payload: { activityId: 'sweep' } } });
    for (const activityId of ['fish', 'read', 'rush', 'toil', 'nothing']) {
      expect(resolveAction(listing, { kind: 'activity', activityId })).toEqual({ ok: false, refusal: 'NOT_LISTED' });
    }
  });

  it('asks for a meeting only at a listed place and time', /** The day and the part of the day name the time together. */ () => {
    const listing = parsed({ meetings: MEETINGS });
    const night: ActionChoice = { kind: 'meet', personActorId: NEIGHBOUR, locationId: 'far:pack#dock', day: 3, partOfDay: 'night' };
    expect(resolveAction(listing, night)).toEqual({ ok: true, command: { commandType: 'ARRANGE_MEETING',
      payload: { personActorId: NEIGHBOUR, locationId: 'far:pack#dock', day: 3, partOfDay: 'night' } } });
    for (const other of [{ personActorId: SPEAKER }, { locationId: 'grove' }, { day: 1 }, { partOfDay: 'evening' }]) {
      expect(resolveAction(listing, { ...night, ...other })).toEqual({ ok: false, refusal: 'NOT_LISTED' });
    }
    expect(resolveAction(parsed(), night)).toEqual({ ok: false, refusal: 'NOT_LISTED' });
  });

  it('reads what somebody can be won over for', /** A step has figures or is something they want; the server decides what is offered. */ () => {
    expect(parsed().contests).toEqual([]);
    expect(parsed({ contests: [RACE] }).contests).toEqual([RACE]);
    expect(parsed({ contests: [{ ...RACE, opening: word('d'.repeat(800)) }] }).contests).toHaveLength(1);
  });

  it('takes only an offered step of a contest', /** A step belongs to its contest, and a contest to its person. */ () => {
    const listing = parsed({ contests: [RACE] });
    const ask: ActionChoice = { kind: 'contest', personActorId: SPEAKER, contestId: 'key', stepId: 'ask' };
    expect(resolveAction(listing, ask)).toEqual({ ok: true, command: { commandType: 'CONTEST_STEP', payload: { personActorId: SPEAKER, contestId: 'key', stepId: 'ask' } } });
    expect(resolveAction(listing, { ...ask, stepId: 'mend' }).ok).toBe(true);
    for (const other of [{ personActorId: NEIGHBOUR }, { contestId: 'door' }, { stepId: 'stare' }, { stepId: 'swim' }]) {
      expect(resolveAction(listing, { ...ask, ...other })).toEqual({ ok: false, refusal: 'NOT_LISTED' });
    }
    expect(resolveAction(parsed(), ask)).toEqual({ ok: false, refusal: 'NOT_LISTED' });
  });

  it('decides only in the moment that waits, and only what is open in it', /** A choice belongs to its moment. */ () => {
    const listing = parsed({ moment: MOMENT });
    const light: ActionChoice = { kind: 'decide', momentId: MOMENT.momentId, choiceId: 'light' };
    expect(resolveAction(listing, light)).toEqual({ ok: true, command: { commandType: 'CHOOSE_MOMENT', payload: { momentId: MOMENT.momentId, choiceId: 'light' } } });
    for (const other of [{ momentId: 'dark-lamp' }, { choiceId: 'climb' }, { choiceId: 'otherwise' }]) {
      expect(resolveAction(listing, { ...light, ...other })).toEqual({ ok: false, refusal: 'NOT_LISTED' });
    }
    expect(resolveAction(parsed(), light)).toEqual({ ok: false, refusal: 'NOT_LISTED' });
  });

  it('offers nothing without a listing or while the player may not act', /** Fails closed. */ () => {
    expect(resolveAction(null, { kind: 'wait', seconds: 60 })).toEqual({ ok: false, refusal: 'NOT_LISTED' });
    expect(resolveAction(parsed(nothing), { kind: 'wait', seconds: 60 })).toEqual({ ok: false, refusal: 'NOT_LISTED' });
  });

  it('names the people a choice can be aimed at and keeps one or several of them', /** A use can name the player, a gift cannot. */ () => {
    const listing = parsed();
    const mend: ActionChoice = { kind: 'ability', abilityId: 'far:pack#mend', targetActorIds: [] };
    expect(targetsOf(listing, mend)).toMatchObject({ many: true, maximum: 2 });
    expect(targetsOf(listing, { kind: 'use', itemId: POTIONS, targetActorIds: [] })!.candidates.map((who) => who.actorId)).toEqual([PLAYER, SPEAKER, NEIGHBOUR]);
    expect(targetsOf(listing, { kind: 'give', itemId: POTIONS, recipientActorId: null, quantity: 1 })!.candidates.map((who) => who.actorId)).toEqual([SPEAKER, NEIGHBOUR]);
    expect(targetsOf(listing, { kind: 'ability', abilityId: 'steady', targetActorIds: [] })).toBeNull();
    const both = aimed(aimed(mend, PLAYER, true, true), SPEAKER, true, true);
    expect(both).toMatchObject({ targetActorIds: [PLAYER, SPEAKER] });
    expect(aimed(both, PLAYER, false, true)).toMatchObject({ targetActorIds: [SPEAKER] });
    expect(aimed(aimed(mend, PLAYER, true, false), SPEAKER, true, false)).toMatchObject({ targetActorIds: [SPEAKER] });
  });

  it('gives speech the identity of the Send button and every other command its own', /** Equal keys must mean equal commands. */ () => {
    expect(requestKey({ kind: 'say', recipientActorId: SPEAKER, text: 'Hello' })).toBe(`speak:${SPEAKER}:Hello`);
    const keys = [requestKey({ kind: 'say', recipientActorId: SPEAKER, text: 'Hello' }), requestKey({ kind: 'ask', recipientActorId: SPEAKER, topicId: 'stones', text: 'Hello' }),
      requestKey({ kind: 'give', itemId: POTIONS, recipientActorId: SPEAKER, quantity: 1 }), requestKey({ kind: 'give', itemId: POTIONS, recipientActorId: SPEAKER, quantity: 2 }),
      requestKey({ kind: 'give', itemId: POTIONS, recipientActorId: NEIGHBOUR, quantity: 1 }), requestKey({ kind: 'use', itemId: POTIONS, targetActorIds: [SPEAKER] }),
      requestKey({ kind: 'wear', itemId: POTIONS, on: true }), requestKey({ kind: 'wear', itemId: POTIONS, on: false }),
      ...([['word', null, null], ['word', null, 3_600], ['return', null, null], ['quest', 'gate', null], ['quest', 'survey', null]] as const).map(([kept, questId, seconds]) =>
        requestKey({ kind: 'promise', recipientActorId: SPEAKER, text: 'Hello', kept, questId, seconds })),
      requestKey({ kind: 'keep', commitmentId: VOW }), requestKey({ kind: 'release', commitmentId: VOW }),
      requestKey({ kind: 'court', personActorId: SPEAKER, step: 'interested' }), requestKey({ kind: 'court', personActorId: SPEAKER, step: 'courting' }),
      requestKey({ kind: 'part', personActorId: SPEAKER }), requestKey({ kind: 'rest', restId: 'camp' }), requestKey({ kind: 'activity', activityId: 'camp' }),
      ...([['lamp', 'light'], ['lamp', 'refuse'], ['gate', 'light'], ['lamp:gate', 'light'], ['lamp', 'gate:light']] as const).map(([momentId, choiceId]) =>
        requestKey({ kind: 'decide', momentId, choiceId })),
      ...([['grove', 1, 'evening'], ['grove', 1, 'night'], ['grove', 2, 'evening'], ['dock', 1, 'evening']] as const).map(([locationId, day, partOfDay]) =>
        requestKey({ kind: 'meet', personActorId: SPEAKER, locationId, day, partOfDay }))];
    expect(new Set(keys).size).toBe(keys.length);
    // An ID that contains the separator does not run into the words.
    const vow = { kind: 'promise', recipientActorId: SPEAKER, kept: 'quest', seconds: null } as const;
    expect(requestKey({ ...vow, questId: 'gate', text: 'b:Hello' })).not.toBe(requestKey({ ...vow, questId: 'gate:b', text: 'Hello' }));
    const ask = { kind: 'ask', recipientActorId: SPEAKER } as const;
    expect(requestKey({ ...ask, topicId: 'stones', text: 'b:Hello' })).not.toBe(requestKey({ ...ask, topicId: 'stones:b', text: 'Hello' }));
  });

  it('writes lengths of time in words of the locale', /** Zero units are left out. */ () => {
    expect(durationMessage(5_400, 'en')).toBe('1 hour, 30 minutes');
    expect(durationMessage(86_401, 'en')).toBe('1 day, 1 second');
    expect(durationMessage(600, 'it')).toBe('10 minuti');
  });

  it('puts a name where the sentence asks for it and keeps its language', /** The translation decides the place. */ () => {
    const name = [{ text: 'Radura', lang: 'it' }];
    expect(within((slot) => `Go to ${slot} now`, name)).toEqual([{ text: 'Go to ', lang: null }, ...name, { text: ' now', lang: null }]);
    expect(within((slot) => `${slot}: go`, name)).toEqual([...name, { text: ': go', lang: null }]);
    expect(within(() => 'Go', name)).toEqual(plain('Go'));
    expect(plain('')).toEqual([]);
  });
});

describe('What you can do here', /** The player chooses, reviews and confirms; nothing else sends. */ () => {
  let server: CampaignServer;
  let harness: RouterTestingHarness;
  let root: HTMLElement;
  let drafts: MemoryStore;
  let sync: MemoryStore;
  /** Start the application over the same server and device storage, as a page load does. */
  const load = () => TestBed.configureTestingModule({ providers: [provideRouter(routes), { provide: LIBRARY_FETCH, useValue: server.fetch },
    { provide: STORY_DRAFT_STORAGE, useValue: drafts }, syncProvider(sync)] });
  beforeEach(/** Fresh server, router and storages; the narrator spoke last, so Send has nobody to answer. */ () => {
    sessionStorage.clear();
    server = new CampaignServer();
    server.actionsBody = () => actionListing();
    server.operations.set(OP1, narratedOperation(OP1, { speech: false, suggestions: false }));
    drafts = new MemoryStore();
    sync = new MemoryStore();
    sync.setItem(`engine.campaign-sync.v1:["${ADVENTURE}","${CAMPAIGN}"]`, JSON.stringify({ version: 1, cursor: '0:1',
      operations: [{ operationId: OP1, commandType: 'WAIT', status: 'DELIVERED', operationVersion: 6 }] }));
    load();
  });
  afterEach(/** Destroying the fixture aborts the follower and the list read. */ () => TestBed.resetTestingModule());

  /** Wait until the routed screen satisfies a predicate. */
  async function until(ready: () => boolean, attempts = 200): Promise<void> {
    for (let attempt = 0; attempt < attempts && !ready(); attempt++) {
      await new Promise((accept) => setTimeout(accept, 2));
      await harness.fixture.whenStable();
    }
    expect(ready()).toBe(true);
  }
  async function open(ready: () => boolean = () => root.querySelector('[data-action]') !== null): Promise<void> {
    harness = await RouterTestingHarness.create();
    await harness.navigateByUrl(`/saved/${ADVENTURE}?playthrough=${CAMPAIGN}`);
    root = harness.routeNativeElement as HTMLElement;
    await until(ready);
  }
  const find = <T extends HTMLElement = HTMLElement>(selector: string): T | null => root.querySelector<T>(selector);
  const action = (key: string) => [...root.querySelectorAll<HTMLButtonElement>('[data-action]')].find((button) => button.dataset['action'] === key) ?? null;
  const confirm = () => find<HTMLButtonElement>('[data-action-confirm]')!;
  /** The confirm button is never natively disabled, because that would drop the focus: it says that it is unavailable and does nothing. */
  const unavailable = () => { expect(confirm().disabled).toBe(false); return confirm().getAttribute('aria-disabled') === 'true'; };
  const note = () => find('[data-send-note]')?.textContent ?? '';
  /** The section of these actions; the combat panel marks its own list with the same attribute. */
  const section = () => find('app-campaign-actions [data-actions]');
  /** How many rows a group has; none when it is absent. */
  const rowsOf = (group: string) => root.querySelectorAll(`[data-action-group="${group}"] li`).length;
  const lost = () => { throw new TypeError('network'); };
  const committed = () => json(operation(OP2, 'COMMITTED', 1, true), 202);
  const listed = () => server.calls.filter((url) => url.includes('/actions?')).length;
  const send = () => find<HTMLButtonElement>('[data-send]')!;
  /** Open a story whose last speaker can be answered, and send words whose reply is lost. */
  async function loseWords(text: string): Promise<void> {
    server.operations.set(OP1, narratedOperation(OP1, { suggestions: false }));
    await open();
    await write(text);
    await until(() => !send().disabled);
    server.commandReply = lost;
    send().click();
    await until(() => note().includes('Press Send again'));
  }
  /** Press "Check for updates" as soon as the page allows it. */
  async function refresh(): Promise<void> {
    const button = [...root.querySelectorAll('button')].find((candidate) => candidate.textContent!.includes('Check for updates'))!;
    await until(() => !button.disabled);
    button.click();
  }
  /** Choose a row and wait for its card. */
  async function review(key: string): Promise<void> {
    action(key)!.click();
    await until(() => find('[data-action-review]') !== null && action(key)!.getAttribute('aria-pressed') === 'true');
  }
  /** Type into the composer like a player. */
  async function write(text: string): Promise<void> {
    const field = find<HTMLTextAreaElement>('#campaign-input')!;
    field.value = text;
    field.dispatchEvent(new Event('input'));
    await harness.fixture.whenStable();
  }
  /** Let the world reach another revision; the page does not know it yet. */
  function advance(revision: number): void {
    const body = state() as { scope: object; campaign: object };
    server.stateBody = { ...body, scope: { ...body.scope, stateRevision: revision }, campaign: { ...body.campaign, stateRevision: revision } };
    server.actionsBody = () => actionListing({}, revision);
  }
  /** Let the world reach another revision and have the page read it. */
  async function moveOn(revision: number): Promise<void> {
    advance(revision);
    const before = listed();
    await refresh();
    await until(() => listed() > before && action('wait:600')?.getAttribute('aria-disabled') === null);
  }

  it('groups what the server lists, with costs, times and reasons, and sends nothing by itself', /** The list is read once per revision. */ async () => {
    await open();
    expect([...root.querySelectorAll('[data-action-group]')].map((group) => group.getAttribute('data-action-group'))).toEqual(['ask', 'talk', 'promise', 'promises', 'travel', 'quests', 'abilities',
      'items', 'time']);
    const text = (key: string) => action(key)!.closest('li')!.textContent!.replace(/\s+/g, ' ').trim();
    expect(text('travel:grove')).toBe('Go to Quiet Grove · Takes 1 hour, 30 minutes.');
    expect(text('travel:far:pack#dock')).toBe('Go to far:pack#dock · Takes no time.');
    expect(text('ability:steady')).toBe('Use Catch Breath · Costs 2 Vigor.');
    expect(text(`use:${POTIONS}`)).toBe('Use Potion · Uses one up.');
    expect(text(`wear:${CLOAK}`)).toBe('Take off Cloak');
    expect(text('quest:gate')).toBe('Accept: Light the Gate');
    // Only the waits within the limit are offered.
    expect([...root.querySelectorAll('[data-action^="wait:"]')].map((button) => button.textContent!.trim())).toEqual(['Wait 10 minutes', 'Wait 30 minutes', 'Wait 1 hour']);
    // Something the player has but cannot use is named with the reason and has no button.
    expect(action('ability:surge')).toBeNull();
    expect(find('[data-blocked="ability:surge"]')!.closest('li')!.textContent).toContain('There are not enough resources for this action.');
    expect(find(`[data-blocked="wear:${LAMP}"]`)!.closest('li')!.textContent).toContain('Not possible right now.');
    // Without words there is nothing to say yet.
    expect(action(`say:${SPEAKER}`)!.disabled).toBe(true);
    expect(action(`promise:${SPEAKER}`)!.disabled).toBe(true);
    // Only a promise on the player's word can be said to be kept; every open one can end by agreement.
    expect([...root.querySelectorAll('[data-action-group="promises"] button')].map((button) => button.textContent!.trim())).toEqual([
      'Tell Trail keeper it is kept: “Darò da mangiare al cane.”', 'Ask Trail keeper to let you off: “Darò da mangiare al cane.”',
      'Ask Trail keeper to let you off: “I will come back.”', 'Let Ines off: “I will mend the bridge.”']);
    expect(listed()).toBe(1);
    expect(server.commands).toEqual([]);
  });

  it('sets a scene that deepens a bond apart from the questions', /** It can be played once, so the player should notice it. */ async () => {
    server.actionsBody = () => changed('topics', { deepens: true });
    await open();
    const rows = (group: string) => [...root.querySelectorAll(`[data-action-group="${group}"] li`)].map((entry) => entry.textContent!.replace(/\s+/g, ' ').trim());
    expect(rows('moment')).toEqual(['Ask Ines: “Is there another way?” · This changes what you are to each other. It happens only once.']);
    expect(rows('ask')).toEqual(['Ask Trail keeper: “Chi ha spostato le pietre?”']);
    expect(root.querySelector('[data-action-group]')!.getAttribute('data-action-group')).toBe('moment');
  });

  it('reviews a journey first and sends it only when it is confirmed', /** Choosing is not acting. */ async () => {
    await open();
    await review('travel:grove');
    expect(find('[data-action-sentence]')!.textContent).toBe('Go to Quiet Grove');
    expect(find('[data-action-fact]')!.textContent).toBe('Takes 1 hour, 30 minutes.');
    expect(document.activeElement?.id).toBe('action-review-title');
    expect(server.commands).toEqual([]);
    find('[data-action-cancel]')!.click();
    await until(() => find('[data-action-review]') === null);
    expect(document.activeElement?.getAttribute('data-action')).toBe('travel:grove');
    expect(server.commands).toEqual([]);

    await review('travel:grove');
    confirm().click();
    await until(() => server.commands.length === 1 && find('[data-action-review]') === null);
    expect(server.commands[0]).toMatchObject({ csrf: 'token', body: { expectedRevision: 2, commandType: 'MOVE', payload: { destinationId: 'grove' } } });
  });

  it('lets the player speak first to somebody the narrator never quoted', /** Send needs a speaker to answer; the list does not. */ async () => {
    await open();
    await write('Good evening.');
    expect(find<HTMLButtonElement>('[data-send]')!.disabled).toBe(true);
    await until(() => !action(`say:${NEIGHBOUR}`)!.disabled);
    await review(`say:${NEIGHBOUR}`);
    expect(find('[data-action-sentence]')!.textContent).toBe('You say to Ines:');
    expect(find('[data-action-words]')!.textContent).toBe('Good evening.');
    confirm().click();
    await until(() => server.commands.length === 1);
    expect(server.commands[0].body).toMatchObject({ commandType: 'SPEAK', payload: { recipientActorId: NEIGHBOUR, text: 'Good evening.' } });
    await until(() => find<HTMLTextAreaElement>('#campaign-input')!.value === '');
  });

  it('asks a question of the pack in its own language and keeps the draft', /** The words are the author's; the draft is the player's. */ async () => {
    await open();
    await write('Something else entirely.');
    expect(action(`ask:${NEIGHBOUR}:other-way`)!.textContent!.trim()).toBe('Ask Ines: “Is there another way?”');
    await review(`ask:${SPEAKER}:stones`);
    expect(find('[data-action-sentence]')!.textContent).toBe('You say to Trail keeper:');
    expect([find('[data-action-words]')!.textContent, find('[data-action-words]')!.getAttribute('lang')]).toEqual(['Chi ha spostato le pietre?', 'it']);
    confirm().click();
    await until(() => server.commands.length === 1 && find('[data-action-review]') === null);
    expect(server.commands[0].body).toMatchObject({ commandType: 'SPEAK', payload: { recipientActorId: SPEAKER, text: 'Chi ha spostato le pietre?', topicId: 'stones' } });
    expect(find<HTMLTextAreaElement>('#campaign-input')!.value).toBe('Something else entirely.');
  });

  it('makes a promise of the draft, with what keeps it and by when', /** The player binds the character; the words alone never do. */ async () => {
    await open();
    await write('I will light the gate.');
    await until(() => !action(`promise:${NEIGHBOUR}`)!.disabled);
    await review(`promise:${NEIGHBOUR}`);
    const conditions = () => [...root.querySelectorAll<HTMLInputElement>('[data-promise-conditions] input')];
    const due = () => find<HTMLSelectElement>('[data-promise-due]')!;
    const facts = () => [...root.querySelectorAll('[data-action-fact]')].map((fact) => fact.textContent);
    expect([find('[data-action-sentence]')!.textContent, find('[data-action-words]')!.textContent]).toEqual(['You promise Ines:', 'I will light the gate.']);
    expect(conditions().map((box) => box.closest('label')!.textContent!.trim())).toEqual(['Only my word', 'Coming back to Ines', 'Completing the quest: Find the Waystone',
      'Completing the quest: Light the Gate']);
    expect(conditions().map((box) => box.checked)).toEqual([true, false, false, false]);
    expect([...due().options].map((option) => option.text)).toEqual(['No time limit', 'Within 1 hour', 'Within 4 hours', 'Within 1 day', 'Within 3 days', 'Within 7 days',
      'Within 30 days']);
    expect(facts()).toEqual(['It is kept when you tell Ines so in person.']);
    conditions()[3].click();
    due().selectedIndex = 3;
    due().dispatchEvent(new Event('change'));
    await until(() => facts().length === 2);
    expect(facts()).toEqual(['It is kept when you complete the quest, and broken if the quest fails.', 'If it is not kept within 1 day, it is broken.']);
    expect([conditions()[3].checked, due().selectedIndex, unavailable()]).toEqual([true, 3, false]);
    confirm().click();
    await until(() => server.commands.length === 1);
    expect(server.commands[0].body).toMatchObject({ commandType: 'SPEAK',
      payload: { recipientActorId: NEIGHBOUR, text: 'I will light the gate.', promise: { kept: 'quest', questId: 'gate', dueInSeconds: 86_400 } } });
    await until(() => find<HTMLTextAreaElement>('#campaign-input')!.value === '');
  });

  it('asks only what is open for the person who is promised something', /** One condition is no question, and the times end at the limit. */ async () => {
    await open();
    await write('a'.repeat(501));
    await until(() => !action(`promise:${SPEAKER}`)!.disabled);
    await review(`promise:${SPEAKER}`);
    expect(find('[data-promise-conditions]')).toBeNull();
    expect([...find<HTMLSelectElement>('[data-promise-due]')!.options].map((option) => option.text)).toEqual(['No time limit', 'Within 1 hour']);
    expect(unavailable()).toBe(true);
    expect(find('[data-action-missing]')!.textContent).toBe('A promise can have at most 500 characters. Shorten your draft, then choose again.');
  });

  it('repeats a lost promise with the same identity, and promises nothing twice', /** Its words are kept like words that are only said. */ async () => {
    await open();
    await write('I will feed the dog.');
    await until(() => !action(`promise:${SPEAKER}`)!.disabled);
    await review(`promise:${SPEAKER}`);
    server.commandReply = lost;
    confirm().click();
    await until(() => (find('[data-action-problem]')?.textContent ?? '').includes('The reply was lost'));
    expect(find<HTMLTextAreaElement>('#campaign-input')!.value).toBe('I will feed the dog.');
    await moveOn(3);
    server.commandReply = committed;
    await until(() => !action(`promise:${SPEAKER}`)!.disabled);
    await review(`promise:${SPEAKER}`);
    confirm().click();
    await until(() => server.commands.length === 2);
    expect(server.commands[1].body).toEqual(server.commands[0].body);
    // The draft goes when the reply has arrived; new words written before that would go with it.
    await until(() => find<HTMLTextAreaElement>('#campaign-input')!.value === '' && find('[data-action-review]') === null
      && action('wait:600')?.getAttribute('aria-disabled') === null);
    // The same words under other terms are another promise.
    await write('I will feed the dog.');
    await until(() => !action(`promise:${SPEAKER}`)!.disabled);
    await review(`promise:${SPEAKER}`);
    const due = find<HTMLSelectElement>('[data-promise-due]')!;
    due.selectedIndex = 1;
    due.dispatchEvent(new Event('change'));
    await until(() => find('[data-action-review]')!.textContent!.includes('within 1 hour'));
    confirm().click();
    await until(() => server.commands.length === 3);
    expect(server.commands[2].body['requestId']).not.toBe(server.commands[0].body['requestId']);
    expect(server.commands[2].body).toMatchObject({ expectedRevision: 3, payload: { promise: { kept: 'word', dueInSeconds: 3_600 } } });
  });

  it('ends a promise from the card that repeats its words', /** The words keep their language; the draft is not touched. */ async () => {
    await open();
    await write('Something else entirely.');
    await review(`keep:${VOW}`);
    expect(find('[data-action-sentence]')!.textContent).toBe('You tell Trail keeper that this promise is kept:');
    expect([find('[data-action-words]')!.textContent, find('[data-action-words]')!.getAttribute('lang')]).toEqual(['Darò da mangiare al cane.', 'it']);
    expect(find('[data-action-fact]')!.textContent).toBe('The game takes your word for it.');
    await review(`release:${THEIR_VOW}`);
    expect(find('[data-action-sentence]')!.textContent).toBe('You let Ines off this promise:');
    await review(`release:${RETURN_VOW}`);
    expect(find('[data-action-sentence]')!.textContent).toBe('You ask Trail keeper to let you off this promise:');
    expect(find('[data-action-fact]')!.textContent).toBe('The promise ends without being kept or broken.');
    confirm().click();
    await until(() => server.commands.length === 1 && find('[data-action-review]') === null);
    expect(server.commands[0].body).toMatchObject({ commandType: 'RELEASE_PROMISE', payload: { commitmentId: RETURN_VOW } });
    expect(find<HTMLTextAreaElement>('#campaign-input')!.value).toBe('Something else entirely.');
  });

  it('pays a debt and offers no way out of it', /** Asking somebody to forget a debt is not offered, and paying says what it means (P22.12-D2). */ async () => {
    const debt = { commitmentId: VOW, actorId: SPEAKER, owed: true, words: 'Hand over 20 × Coin.', locale: 'en', keepable: true, debt: true };
    server.actionsBody = () => actionListing({ promises: [debt] });
    await open();
    expect([...root.querySelectorAll('[data-action-group="promises"] button')].map((button) => button.textContent!.trim())).toEqual([
      'Give Trail keeper what you owe: “Hand over 20 × Coin.”']);
    await review(`keep:${VOW}`);
    expect(find('[data-action-sentence]')!.textContent).toBe('You give Trail keeper what you owe:');
    expect(find('[data-action-fact]')!.textContent).toBe('This pays the whole debt and cannot be taken back.');
    confirm().click();
    await until(() => server.commands.length === 1 && find('[data-action-review]') === null);
    expect(server.commands[0].body).toMatchObject({ commandType: 'KEEP_PROMISE', payload: { commitmentId: VOW } });
  });

  it('asks for a step of a romance or ends one from a card that says what it means', /** A no costs nothing, and nobody is asked by accident. */ async () => {
    server.actionsBody = () => actionListing({ romance: romance() });
    await open();
    const rows = () => [...root.querySelectorAll('[data-action-group="romance"] li')].map((entry) => entry.textContent!.replace(/\s+/g, ' ').trim());
    const facts = () => [...root.querySelectorAll('[data-action-fact]')].map((fact) => fact.textContent);
    expect(rows()).toEqual(['Tell Trail keeper that you like them · Your romance is over: the other person stepped back.',
      'Ask Ines to be a couple · You are seeing each other.', 'End the romance with Ines', 'End the romance with Bruno · You like each other, and you have said so.']);
    await review(`part:${ABSENT}`);
    expect(facts()).toEqual(['Bruno is not here, but you can end it all the same.',
      'It is over at once, and the rest of your bond stays as it is. It cannot begin again for at least a week.']);
    await review(`court:${NEIGHBOUR}`);
    expect(find('[data-action-sentence]')!.textContent).toBe('Ask Ines to be a couple');
    expect(facts()).toEqual(['The answer is yes, not yet or no. Asking costs nothing.', 'After “not yet” you can ask again from the next day. A no is final.']);
    expect(server.commands).toEqual([]);
    confirm().click();
    await until(() => server.commands.length === 1 && find('[data-action-review]') === null);
    expect(server.commands[0].body).toMatchObject({ commandType: 'ASK_ROMANCE', payload: { personActorId: NEIGHBOUR, step: 'together' } });
  });

  /** The form with what the player allows, and its parts. */
  const allowed = {
    form: () => find<HTMLDetailsElement>('[data-romance-settings]'),
    box: (name: string) => find<HTMLInputElement>(`[data-romance-${name}]`)!,
    save: () => find<HTMLButtonElement>('[data-romance-save]')!,
    status: () => find('#romance-status')!.textContent!.trim(),
  };

  it('turns romance on only for a character confirmed as an adult, and reads everything again', /** It starts turned off; the world does not change. */ async () => {
    let settings: Record<string, unknown> = OFF;
    server.actionsBody = () => actionListing({ romance: settings });
    await open();
    expect([allowed.form()!.open, allowed.form()!.querySelector('summary')!.textContent!.trim()]).toEqual([false, 'Romance is turned off']);
    expect(find('[data-action-group="romance"]')).toBeNull();
    expect(allowed.save().getAttribute('aria-disabled')).toBe('true');
    allowed.box('on').click();
    await until(() => allowed.status() === 'To turn it on, confirm that your character is an adult.');
    allowed.save().click();
    expect(server.romanceWrites).toEqual([]);
    allowed.box('adult').click();
    allowed.box('reserved').click();
    const farthest = find<HTMLSelectElement>('[data-romance-farthest]')!;
    expect([...farthest.options].map((option) => option.text)).toEqual(['Liking each other', 'Seeing each other', 'Being a couple', 'Promising a life together']);
    expect(farthest.selectedIndex).toBe(3);
    farthest.selectedIndex = 2;
    farthest.dispatchEvent(new Event('change'));
    await until(() => allowed.save().getAttribute('aria-disabled') === null);
    const before = [listed(), server.calls.filter((url) => url.includes('/panels?')).length];
    settings = romance({ reserved: true });
    allowed.save().click();
    await until(() => rowsOf('romance') === 4 && allowed.status() === 'Saved.');
    expect(server.romanceWrites).toEqual([{ csrf: 'token', body: { on: true, adult: true, farthest: 'together', reserved: true } }]);
    expect(allowed.form()!.querySelector('summary')!.textContent!.trim()).toBe('Romance is turned on');
    // The bonds of the panels say where a romance stands, so they are read again like the list.
    expect(listed()).toBeGreaterThan(before[0]);
    expect(server.calls.filter((url) => url.includes('/panels?')).length).toBeGreaterThan(before[1]);
    expect(server.commands).toEqual([]);
  });

  it('keeps the choices when they could not be saved, and turns it off again', /** Repeating the same request is safe. */ async () => {
    let settings: Record<string, unknown> = romance();
    server.actionsBody = () => actionListing({ romance: settings });
    await open();
    await until(() => action('wait:600')?.getAttribute('aria-disabled') === null);
    server.romanceReply = lost;
    allowed.box('on').click();
    await until(() => allowed.save().getAttribute('aria-disabled') === null);
    allowed.save().click();
    await until(() => allowed.status() === 'This could not be saved. Saving again is safe.');
    expect(allowed.box('on').checked).toBe(false);
    server.romanceReply = () => json({ code: 'ROMANCE_NOT_OFFERED' }, 409);
    allowed.save().click();
    await until(() => allowed.status().startsWith('Nobody in this adventure can be interested in a romance'));
    server.romanceReply = () => new Response(null, { status: 204 });
    settings = { ...OFF, farthest: 'together' };
    allowed.save().click();
    await until(() => rowsOf('romance') === 0 && allowed.status() === 'Saved.');
    expect(server.romanceWrites.map((write) => write.body['on'])).toEqual([false, false, false]);
    // Turning it on another time needs the player's word again.
    expect(allowed.box('adult').checked).toBe(false);
  });

  it('has no form for romance where nobody can be interested', /** Most adventures declare nobody. */ async () => {
    await open();
    expect(allowed.form()).toBeNull();
  });

  it('sends the words that were reviewed and keeps a draft changed meanwhile', /** The card is what the player confirmed. */ async () => {
    await open();
    await write('Good evening.');
    await until(() => !action(`say:${SPEAKER}`)!.disabled);
    await review(`say:${SPEAKER}`);
    await write('Good evening, and a question.');
    expect(find('[data-action-words]')!.textContent).toBe('Good evening.');
    confirm().click();
    await until(() => server.commands.length === 1 && find('[data-action-review]') === null);
    expect(server.commands[0].body['payload']).toEqual({ recipientActorId: SPEAKER, text: 'Good evening.' });
    expect(find<HTMLTextAreaElement>('#campaign-input')!.value).toBe('Good evening, and a question.');
  });

  it('asks whom and how many before a use or a gift can be confirmed', /** An incomplete choice cannot be sent. */ async () => {
    await open();
    await review('ability:far:pack#mend');
    const boxes = () => [...root.querySelectorAll<HTMLInputElement>('[data-action-targets] input')];
    expect(boxes().map((box) => [box.type, box.closest('label')!.textContent!.trim()])).toEqual([['checkbox', 'You'], ['checkbox', 'Trail keeper'], ['checkbox', 'Ines']]);
    expect(unavailable()).toBe(true);
    // The reason stands in one live region that exists before its text changes, and it describes the button.
    expect(find('[data-action-missing]')!.textContent).toBe('Choose who first.');
    expect(find('[data-action-missing]')!.closest('[role="status"]')!.id).toBe(confirm().getAttribute('aria-describedby'));
    confirm().click();
    expect(server.commands).toEqual([]);
    boxes()[2].click();
    boxes()[0].click();
    await until(() => !unavailable());
    expect(find('[data-action-sentence]')!.textContent).toBe('Use far:pack#mend on yourself and Ines');
    // The third person does not fit, so it cannot be ticked.
    expect(boxes().map((box) => box.disabled)).toEqual([false, true, false]);

    await review(`give:${POTIONS}`);
    expect(boxes().map((box) => [box.type, box.checked])).toEqual([['radio', false], ['radio', false]]);
    boxes()[0].click();
    const quantity = find<HTMLInputElement>('[data-action-quantity]')!;
    quantity.value = '4';
    quantity.dispatchEvent(new Event('input'));
    await until(() => find('[data-action-missing]')?.textContent === 'How many, from 1 to 3');
    expect(unavailable()).toBe(true);
    expect([quantity.getAttribute('aria-invalid'), quantity.getAttribute('aria-describedby')]).toEqual(['true', 'action-status']);
    quantity.value = '2';
    quantity.dispatchEvent(new Event('input'));
    await until(() => !unavailable());
    expect([quantity.getAttribute('aria-invalid'), quantity.getAttribute('aria-describedby')]).toEqual([null, null]);
    expect(find('[data-action-sentence]')!.textContent).toBe('Give 2 × Potion to Trail keeper');
    confirm().click();
    await until(() => server.commands.length === 1);
    expect(server.commands[0].body).toMatchObject({ commandType: 'TRANSFER_ITEM', payload: { itemInstanceId: POTIONS, recipientActorId: SPEAKER, quantity: 2 } });
  });

  it('chooses the only possible target when nobody else is here', /** The player still confirms it. */ async () => {
    server.actionsBody = () => actionListing(alone);
    await open();
    expect(action(`say:${SPEAKER}`)).toBeNull();
    await review(`use:${POTIONS}`);
    expect(find('[data-action-sentence]')!.textContent).toBe('Use Potion on yourself');
    expect(unavailable()).toBe(false);
  });

  it('states what a rest takes, restores and risks', /** Only listed numbers; no result is predicted. */ async () => {
    await open();
    await review('rest:camp');
    expect([...root.querySelectorAll('[data-action-fact]')].map((fact) => fact.textContent)).toEqual(['Takes 8 hours.', 'Restores up to 4 Vigor.',
      'Chance of being interrupted: 25%. An interruption halves the rest.']);
  });

  it('lists what one can spend time on, and says why something cannot begin now', /** The names keep their own language. */ async () => {
    server.actionsBody = () => actionListing({ activities: ACTIVITIES });
    await open();
    const text = (key: string) => (action(key) ?? find(`[data-blocked="${key}"]`))!.closest('li')!.textContent!.replace(/\s+/g, ' ').trim();
    expect(rowsOf('activities')).toBe(5);
    expect(text('activity:sweep')).toBe('Sweep the Yard · Takes 1 hour.');
    expect(text('activity:fish')).toContain('Not possible right now. Time of day: morning or sera. Days: Market Day.');
    expect(find('[data-blocked="activity:fish"]')!.closest('li')!.querySelector('[lang="it"]')!.textContent).toBe('sera');
    expect(text('activity:read')).toContain('You cannot do this again.');
    expect(text('activity:rush')).toContain('You cannot do this again today.');
    expect(text('activity:toil')).toContain('There are not enough resources for this action. Costs 9 Vigor.');
    expect(['fish', 'read', 'rush', 'toil'].map((id) => action(`activity:${id}`))).toEqual([null, null, null, null]);

    await review('activity:sweep');
    expect([...root.querySelectorAll('[data-action-fact]')].map((fact) => fact.textContent)).toEqual(['Spazzi il cortile.', 'Takes 1 hour.', 'Costs 2 Vigor.',
      'Uses up 1 × Potion and 2 × far:pack#oil.', 'Times you can still do this today: 1.']);
    server.commandReply = committed;
    confirm().click();
    await until(() => server.commands.length === 1);
    expect(server.commands[0].body).toMatchObject({ commandType: 'DO_ACTIVITY', payload: { activityId: 'sweep' } });
  });

  it('says whether an activity still finds something out', /** What it is stays with the server. */ async () => {
    server.actionsBody = () => actionListing({ activities: [{ ...CLIMB, finds: true }, { ...FREE, activityId: 'search', name: word('Search the Shed'), finds: false },
      { ...FREE, activityId: 'walk', name: word('Walk') }, { ...FREE, activityId: 'dig', name: word('Dig'), finds: true, blocked: 'COMMAND_ACTIVITY_CLOSED' }] });
    await open();
    const text = (key: string) => (action(key) ?? find(`[data-blocked="${key}"]`))!.closest('li')!.textContent!.replace(/\s+/g, ' ').trim();
    expect(text('activity:climb')).toBe('Climb the Roof · Takes 1 hour. Chance of success: 85%. By doing this you can find out something new.');
    expect(text('activity:search')).toBe('Search the Shed · Takes 1 hour. There is nothing new to find out by doing this.');
    expect(text('activity:walk')).toBe('Walk · Takes 1 hour.');
    expect(text('activity:dig')).not.toContain('find out');
    await review('activity:climb');
    expect([...root.querySelectorAll('[data-action-fact]')].map((fact) => fact.textContent).slice(-1)).toEqual(['By doing this you can find out something new.']);
  });

  it('shows the difficulty, the bonus and the chance before an attempt', /** Every number comes from the server; the reasons keep their language. */ async () => {
    const sure = { ...ODDS, difficulty: 'routine', score: 7, percent: 100 };
    server.actionsBody = () => actionListing({ activities: [CLIMB, { ...CLIMB, activityId: 'step', name: word('Climb the Step'), attempt: sure },
      { ...CLIMB, activityId: 'lift', name: word('Lift the Stone'), attempt: { ...ODDS, difficulty: 'exceptional', score: 26, percent: 0 }, blocked: 'COMMAND_PREREQUISITE_UNMET' }] });
    await open();
    const text = (key: string) => (action(key) ?? find(`[data-blocked="${key}"]`))!.closest('li')!.textContent!.replace(/\s+/g, ' ').trim();
    const facts = () => [...root.querySelectorAll('[data-action-fact]')].map((fact) => fact.textContent);
    expect(text('activity:climb')).toBe('Climb the Roof · Takes 1 hour. Chance of success: 85%.');
    expect(text('activity:step')).toContain('This cannot go wrong, so it takes no roll to succeed.');
    expect(text('activity:lift')).toContain('This is beyond you for now: no roll could succeed.');
    expect(action('activity:lift')).toBeNull();

    await review('activity:climb');
    expect(facts()).toEqual(['Takes 1 hour.', 'Difficulty: demanding. Two ten-sided dice and your bonus have to reach 12.',
      'Your bonus is +5: Might +2, Bladework +2, and Il cortile è pulito +1.', 'Chance of success: 85%.',
      'If it does not succeed, the time and everything it takes are spent all the same.']);
    expect(find('[data-action-fact] [lang="it"]')!.textContent).toBe('Il cortile è pulito');
    await review('activity:step');
    expect(facts().slice(-1)).toEqual(['This cannot go wrong, so it takes no roll to succeed.']);
  });

  it('asks somebody to meet at a chosen time', /** The card says that a yes binds, and starts with the next time. */ async () => {
    server.actionsBody = () => actionListing({ meetings: MEETINGS });
    await open();
    expect(rowsOf('meetings')).toBe(2);
    await review(`meet:${NEIGHBOUR}:far:pack#dock`);
    expect(find('[data-action-sentence]')!.textContent).toBe('Ask Ines to meet you: Molo');
    expect(find('[data-action-sentence] [lang="it"]')!.textContent).toBe('Molo');
    await review(`meet:${SPEAKER}:grove`);
    const when = find<HTMLSelectElement>('[data-meeting-when]')!;
    expect([...when.options].map((option) => option.text)).toEqual(['Day 1, evening, 18:00–22:00', 'Day 3 (Market Day), notte, 22:00–05:00']);
    expect([when.selectedIndex, unavailable()]).toEqual([0, false]);
    expect([...root.querySelectorAll('[data-action-fact]')].map((fact) => fact.textContent)).toEqual(['The answer is yes or no. Asking takes no time.',
      'A yes is a promise: be there before that time is over, or it is broken.']);
    when.selectedIndex = 1;
    when.dispatchEvent(new Event('change'));
    await until(() => find<HTMLSelectElement>('[data-meeting-when]')!.selectedIndex === 1);
    server.commandReply = committed;
    confirm().click();
    await until(() => server.commands.length === 1);
    expect(server.commands[0].body).toMatchObject({ commandType: 'ARRANGE_MEETING',
      payload: { personActorId: SPEAKER, locationId: 'grove', day: 3, partOfDay: 'night' } });
  });

  it('shows how a contest stands and what every step can do', /** The figures come first, and the author's words keep their language. */ async () => {
    server.actionsBody = () => raced();
    await open();
    const group = find(`[data-action-group="contest-${SPEAKER}-key"]`)!;
    expect(group.querySelector('h5')!.textContent).toBe('Win over Trail keeper: The Tower Key');
    expect([...group.querySelectorAll('[data-action-intro]')].map((line) => line.textContent)).toEqual(['Chi custodisce la torre tace.',
      'Progress: 1 of 4. Strain: 2 of 3. You win when the progress is complete and lose when the strain is.',
      'Chance to win from here with the best step every time: 64%.']);
    expect(group.querySelector('[data-action-intro] [lang="it"]')!.textContent).toBe('Chi custodisce la torre tace.');
    expect([...group.querySelectorAll('li')].map((entry) => entry.textContent!.replace(/\s+/g, ' ').trim())).toEqual(['Ask for it · Chance of success: 85%.',
      'Loda la lanterna · This cannot go wrong; the roll decides how much it helps. It also offends: Non ama le lodi.',
      'Stare · This is beyond you for now: no roll could succeed.', 'Offer help · They want this, so it always helps.']);
    const key = (stepId: string) => `contest:${SPEAKER}:key:${stepId}`;
    const facts = () => [...root.querySelectorAll('[data-action-fact]')].map((fact) => fact.textContent);
    expect(action(key('stare'))).toBeNull();

    await review(key('mend'));
    expect(facts()).toEqual(['They want this, so it always helps.', 'It takes no roll and is one step of progress.', 'Takes no time.']);
    await review(key('flatter'));
    expect(facts().slice(2)).toEqual(['This cannot go wrong; the roll decides how much it helps.',
      'A success is one step of progress, or two when you beat the score by six or more.', 'It also offends: Non ama le lodi.',
      'That is one more step of strain, unless this wins it.', 'Takes no time.']);
    await review(key('ask'));
    expect(find('[data-action-sentence]')!.textContent).toBe('With Trail keeper: Ask for it');
    expect(facts()).toEqual(['Difficulty: demanding. Two ten-sided dice and your bonus have to reach 12.',
      'Your bonus is +5: Might +2, Bladework +2, and Il cortile è pulito +1.', 'Chance of success: 85%.',
      'A success is one step of progress, or two when you beat the score by six or more.', 'A failure is one step of strain.', 'Takes no time.']);
    server.commandReply = committed;
    confirm().click();
    await until(() => server.commands.length === 1);
    expect(server.commands[0].body).toMatchObject({ commandType: 'CONTEST_STEP', payload: { personActorId: SPEAKER, contestId: 'key', stepId: 'ask' } });
  });

  it('puts a waiting decision first, with what happened and how long it waits', /** The author's words keep their own language. */ async () => {
    server.actionsBody = () => waiting();
    await open();
    const scene = () => find('[data-action-group="scene"]')!;
    expect(root.querySelector('[data-action-group]')!.getAttribute('data-action-group')).toBe('scene');
    expect(scene().querySelector('h5')!.textContent).toBe('Your decision: The Dark Lamp');
    expect([...scene().querySelectorAll('[data-action-intro]')].map((line) => line.textContent)).toEqual(['La lampada è spenta.',
      'Decide within your next 3 actions, or the moment passes. It ends sooner if you leave, let too much time go by or begin a fight.']);
    expect(scene().querySelector('[data-action-intro] [lang="it"]')!.textContent).toBe('La lampada è spenta.');
    expect([...scene().querySelectorAll('li')].map((entry) => entry.textContent!.replace(/\s+/g, ' ').trim())).toEqual(['Light it · Costs 2 Vigor. Uses up 1 × Olio.',
      'Climb the post · There are not enough resources for this action. Costs 9 Vigor.', 'Scuoti la testa']);
    const key = (choiceId: string) => `decide:${encodeURIComponent(MOMENT.momentId)}:${choiceId}`;
    expect([action(key('climb')), action(key('light'))!.disabled]).toEqual([null, false]);

    await review(key('refuse'));
    expect(find('[data-action-sentence] [lang="it"]')!.textContent).toBe('Scuoti la testa');
    expect([...root.querySelectorAll('[data-action-fact]')].map((fact) => fact.textContent)).toEqual(['Takes no time.']);
    await review(key('light'));
    expect(find('[data-action-sentence]')!.textContent).toBe('Light it');
    expect([...root.querySelectorAll('[data-action-fact]')].map((fact) => fact.textContent)).toEqual(['Takes no time.', 'Costs 2 Vigor.', 'Uses up 1 × Olio.']);
    server.commandReply = committed;
    confirm().click();
    await until(() => server.commands.length === 1);
    expect(server.commands[0].body).toMatchObject({ commandType: 'CHOOSE_MOMENT', payload: { momentId: MOMENT.momentId, choiceId: 'light' } });
  });

  it('says when a decision can wait no longer', /** Anything else the player does lets the moment pass. */ async () => {
    server.actionsBody = () => waiting({ left: 1 });
    await open();
    expect([...root.querySelectorAll('[data-action-intro]')].at(-1)!.textContent).toBe('Decide with your next action, or the moment passes.');
  });

  it('repeats a lost action with the same identity while the playthrough stands still', /** Idempotent retry. */ async () => {
    await open();
    await review('wait:600');
    server.commandReply = lost;
    confirm().click();
    await until(() => (find('[data-action-problem]')?.textContent ?? '').includes('The reply was lost') && !unavailable());
    server.commandReply = committed;
    confirm().click();
    await until(() => server.commands.length === 2);
    expect(server.commands[1].body).toEqual(server.commands[0].body);
    await until(() => find('[data-action-review]') === null && find('[data-action-problem]') === null);
  });

  it('treats a repeated wait as new once the playthrough moved on, but never says lost words twice', /** Only words keep their first identity. */ async () => {
    await open();
    await review('wait:600');
    server.commandReply = lost;
    confirm().click();
    await until(() => find('[data-action-problem]') !== null);
    await moveOn(3);
    // The card belonged to the earlier revision, and its explanation goes with it.
    expect(find('[data-action-review]')).toBeNull();
    expect(find('[data-action-problem]')).toBeNull();
    await review('wait:600');
    confirm().click();
    await until(() => server.commands.length === 2);
    expect(server.commands[1].body['requestId']).not.toBe(server.commands[0].body['requestId']);
    expect(server.commands[1].body['expectedRevision']).toBe(3);

    await write('Are you there?');
    await until(() => !action(`say:${SPEAKER}`)!.disabled);
    await review(`say:${SPEAKER}`);
    confirm().click();
    await until(() => server.commands.length === 3);
    await until(() => find('[data-action-problem]') !== null);
    await moveOn(4);
    await until(() => !action(`say:${SPEAKER}`)!.disabled);
    await review(`say:${SPEAKER}`);
    confirm().click();
    await until(() => server.commands.length === 4);
    expect(server.commands[3].body).toEqual(server.commands[2].body);
    expect(server.commands[3].body['expectedRevision']).toBe(3);
  });

  it.each([['the card'], ['Send']])('repeats lost words from %s after another action, and never says them twice', /** Nothing in between costs them their identity. */ async (from) => {
    await loseWords('Are you there?');
    server.commandReply = committed;
    await review('wait:600');
    confirm().click();
    await until(() => server.commands.length === 2 && find('[data-action-review]') === null);
    await moveOn(4);
    if (from === 'Send') {
      await until(() => !send().disabled);
      send().click();
    } else {
      await until(() => !action(`say:${SPEAKER}`)!.disabled);
      await review(`say:${SPEAKER}`);
      confirm().click();
    }
    await until(() => server.commands.length === 3);
    expect(server.commands[1].body['commandType']).toBe('WAIT');
    expect(server.commands[2].body).toEqual(server.commands[0].body);
    // The draft goes with them, and the player learns that they had been said before, in case they were meant as new.
    await until(() => note().includes('These words had already arrived') && find<HTMLTextAreaElement>('#campaign-input')!.value === '');
    await write('Are you there?');
    await until(() => !send().disabled);
    send().click();
    await until(() => server.commands.length === 4);
    expect(server.commands[3].body['requestId']).not.toBe(server.commands[0].body['requestId']);
    expect(server.commands[3].body['expectedRevision']).toBe(4);
  });

  it.each<[string, number]>([['COMMAND_STORAGE_UNAVAILABLE', 503], ['LOCAL_CAPACITY_EXCEEDED', 429], ['COMMAND_CAMPAIGN_BUSY', 409],
  ])('keeps the identity of lost words when their repeat is stopped by %s', /** Only a refusal by the rules proves that nothing was stored. */ async (code, status) => {
    await loseWords('Are you there?');
    server.commandReply = () => json({ code }, status);
    send().click();
    await until(() => server.commands.length === 2 && !note().includes('The reply was lost') && !send().disabled);
    server.commandReply = committed;
    send().click();
    await until(() => server.commands.length === 3);
    expect(server.commands.map((sent) => sent.body)).toEqual([server.commands[0].body, server.commands[0].body, server.commands[0].body]);
  });

  it.each([['a reload'], ['a visit to the library']])('repeats lost words with the same identity after %s', /** The identity lives as long as the draft. */ async (between) => {
    await loseWords('Are you there?');
    if (between === 'a reload') {
      TestBed.resetTestingModule();
      load();
      harness = await RouterTestingHarness.create();
    } else await harness.navigateByUrl('/library');
    await harness.navigateByUrl(`/saved/${ADVENTURE}?playthrough=${CAMPAIGN}`);
    root = harness.routeNativeElement as HTMLElement;
    await until(() => find('[data-action]') !== null && !send().disabled);
    expect(find<HTMLTextAreaElement>('#campaign-input')!.value).toBe('Are you there?');
    expect(note()).toContain('Press Send again');
    server.commandReply = committed;
    send().click();
    await until(() => server.commands.length === 2);
    expect(server.commands[1].body).toEqual(server.commands[0].body);
  });

  it('says words that never arrived once, at the present revision, with one press', /** A stale refusal of a repeat proves that nothing was said. */ async () => {
    await loseWords('Are you there?');
    await moveOn(3);
    server.commandReply = () => server.commands.at(-1)!.body['expectedRevision'] === 3 ? committed() : json({ code: 'COMMAND_STALE_REVISION' }, 409);
    await until(() => !send().disabled);
    send().click();
    await until(() => server.commands.length === 3 && find<HTMLTextAreaElement>('#campaign-input')!.value === '');
    expect(server.commands.map((sent) => sent.body['expectedRevision'])).toEqual([2, 2, 3]);
    expect(server.commands[1].body['requestId']).toBe(server.commands[0].body['requestId']);
    expect(server.commands[2].body['requestId']).not.toBe(server.commands[0].body['requestId']);
    expect(server.commands[2].body['payload']).toEqual(server.commands[0].body['payload']);
    expect(note()).toBe('');
  });

  /** Send words whose first try gets this refusal, let the playthrough move on and send them again. */
  async function sendRefused(code: string, status: number): Promise<void> {
    server.operations.set(OP1, narratedOperation(OP1, { suggestions: false }));
    await open();
    await write('Are you there?');
    await until(() => !send().disabled);
    server.commandReply = () => json({ code }, status);
    send().click();
    await until(() => server.commands.length === 1 && note() !== '' && !note().includes('Sending'));
    await moveOn(3);
    server.commandReply = committed;
    await until(() => !send().disabled);
    send().click();
    await until(() => server.commands.length === 2);
  }

  it('sends refused words anew when their first try was refused', /** Without a lost reply there is nothing to repeat. */ async () => {
    await sendRefused('COMMAND_TARGET_ILLEGAL', 422);
    expect(server.commands[1].body['expectedRevision']).toBe(3);
    expect(server.commands[1].body['requestId']).not.toBe(server.commands[0].body['requestId']);
  });

  it.each<[string, number]>([['COMMAND_CAMPAIGN_BUSY', 409], ['COMMAND_STORAGE_UNAVAILABLE', 503],
  ])('repeats words whose first try was answered with %s', /** The outcome of a commit that could not be read in time looks the same. */ async (code, status) => {
    await sendRefused(code, status);
    expect(server.commands[1].body).toEqual(server.commands[0].body);
  });

  it('keeps words that the engine has not finished with, and says them again only after they ended unsaid', /** An unfinished operation can still fail. */ async () => {
    await loseWords('Are you there?');
    const field = () => find<HTMLTextAreaElement>('#campaign-input')!.value;
    const answer = (status: string, version: number, done = false) => {
      server.operations.set(OP2, operation(OP2, status, version, done));
      server.commandReply = () => json(operation(OP2, status, version, done));
    };
    answer('VALIDATING', 1);
    send().click();
    await until(() => note().includes('has not finished with them') && !send().disabled);
    expect(field()).toBe('Are you there?');
    send().click();
    await until(() => server.commands.length === 3 && note().includes('has not finished with them') && !send().disabled);
    expect(server.commands[2].body).toEqual(server.commands[0].body);
    answer('FAILED_BEFORE_COMMIT', 2);
    send().click();
    await until(() => server.commands.length === 4 && note().includes('These words were not said') && !send().disabled);
    expect(server.commands[3].body).toEqual(server.commands[0].body);
    expect(field()).toBe('Are you there?');
    server.commandReply = committed;
    send().click();
    await until(() => server.commands.length === 5 && field() === '');
    expect(server.commands[4].body['requestId']).not.toBe(server.commands[0].body['requestId']);
    expect(note()).toBe('');
  });

  it.each([['REJECTED'], ['FAILED_BEFORE_COMMIT'], ['CANCELLED']])('keeps the card of words that ended unsaid as %s, and explains it once', /** Closing it would look like success. */ async (status) => {
    server.operations.set(OP1, narratedOperation(OP1, { suggestions: false }));
    server.operations.set(OP2, operation(OP2, status, 2));
    await open();
    await write('Good evening.');
    await until(() => !action(`say:${SPEAKER}`)!.disabled);
    await review(`say:${SPEAKER}`);
    server.commandReply = () => json(operation(OP2, status, 2));
    confirm().click();
    await until(() => (find('[data-action-problem]')?.textContent ?? '').includes('These words were not said') && !unavailable());
    expect(note()).toBe('');
    expect(find<HTMLTextAreaElement>('#campaign-input')!.value).toBe('Good evening.');
    server.commandReply = committed;
    confirm().click();
    await until(() => server.commands.length === 2 && find('[data-action-review]') === null);
    expect(server.commands[1].body['requestId']).not.toBe(server.commands[0].body['requestId']);
    await until(() => find<HTMLTextAreaElement>('#campaign-input')!.value === '');
  });

  it('keeps the card of words that the engine has not finished with', /** Send may answer somebody else, so the card has to repeat them. */ async () => {
    await open();
    await write('Good evening.');
    await until(() => !action(`say:${NEIGHBOUR}`)!.disabled);
    await review(`say:${NEIGHBOUR}`);
    server.operations.set(OP2, operation(OP2, 'VALIDATING', 1));
    server.commandReply = () => json(operation(OP2, 'VALIDATING', 1));
    confirm().click();
    await until(() => (find('[data-action-problem]')?.textContent ?? '').includes('has not finished with them') && !unavailable());
    expect(note()).toBe('');
    expect(find<HTMLTextAreaElement>('#campaign-input')!.value).toBe('Good evening.');
    server.operations.set(OP2, operation(OP2, 'COMMITTED', 2, true));
    server.commandReply = () => json(operation(OP2, 'COMMITTED', 2, true));
    confirm().click();
    await until(() => server.commands.length === 2 && find('[data-action-review]') === null);
    expect(server.commands[1].body).toEqual(server.commands[0].body);
    await until(() => find<HTMLTextAreaElement>('#campaign-input')!.value === '');
  });

  it('keeps the promise to repeat lost words when another tab gets their answer first', /** Its record is gone from the device, not from this page. */ async () => {
    await loseWords('Are you there?');
    const place = `engine.unanswered-words.v1:${JSON.stringify([ADVENTURE, CAMPAIGN])}`;
    expect(drafts.getItem(place)).toContain('Are you there?');
    drafts.setItem(place, JSON.stringify({ version: 1, lines: [] }));
    // Other words and back, so that the note is worked out again without the device's record.
    await write('Good evening.');
    await until(() => note().includes('What you send now is a new message'));
    await write('Are you there?');
    await until(() => note().includes('Press Send again'));
    server.commandReply = committed;
    send().click();
    await until(() => server.commands.length === 2 && note().includes('These words had already arrived'));
    expect(server.commands[1].body).toEqual(server.commands[0].body);
  });

  it('repeats what another tab has said instead of saying it again', /** The other tab had to give the words a new identity. */ async () => {
    await loseWords('Are you there?');
    const place = `engine.unanswered-words.v1:${JSON.stringify([ADVENTURE, CAMPAIGN])}`;
    const [line] = JSON.parse(drafts.getItem(place)!).lines;
    drafts.setItem(place, JSON.stringify({ version: 1, lines: [{ ...line, revision: 3, requestId: OP2, settled: true, order: line.order + 1 }] }));
    await moveOn(4);
    await until(() => !send().disabled);
    expect(note()).toContain('Press Send again');
    server.commandReply = committed;
    send().click();
    await until(() => server.commands.length === 2 && note().includes('These words had already arrived'));
    expect(server.commands[1].body).toEqual({ ...server.commands[0].body, requestId: OP2, expectedRevision: 3 });
  });

  it('keeps that promise while another action is sent, and makes none for words on their way', /** The note is a live region, so it may not flicker. */ async () => {
    await loseWords('Are you there?');
    await review('wait:600');
    let answer: (reply: Response) => void = () => {};
    server.commandReply = () => new Promise<Response>((done) => { answer = done; });
    confirm().click();
    await until(() => find('[data-action-sending]') !== null);
    expect(note()).toContain('Press Send again');
    answer(json({ code: 'COMMAND_MODE_ILLEGAL' }, 422));
    await until(() => find('[data-action-problem]') !== null && !unavailable());
    expect(note()).toContain('Press Send again');
    await review(`say:${SPEAKER}`);
    confirm().click();
    await until(() => find('[data-action-sending]') !== null);
    expect(note()).toBe('');
    answer(committed());
    await until(() => find('[data-action-review]') === null);
  });

  it('promises a repeat only for the words that Send would repeat', /** Other words are a new message. */ async () => {
    await loseWords('Are you there?');
    await write('Good evening.');
    await until(() => note().includes('What you send now is a new message'));
    expect(note()).not.toContain('Press Send again');
    await write('Are you there?');
    await until(() => note().includes('Press Send again'));
  });

  it('keeps what the player types while the words of Send are on their way', /** Only the sent words leave the draft. */ async () => {
    server.operations.set(OP1, narratedOperation(OP1, { suggestions: false }));
    await open();
    await write('Good evening.');
    await until(() => !send().disabled);
    let answer: (reply: Response) => void = () => {};
    server.commandReply = () => new Promise<Response>((done) => { answer = done; });
    send().click();
    await until(() => note() === 'Sending your words…');
    await write('Good evening, and a question.');
    answer(committed());
    await until(() => note() === '');
    expect(find<HTMLTextAreaElement>('#campaign-input')!.value).toBe('Good evening, and a question.');
  });

  it('does not say that a card is being sent while other words are', /** The status belongs to the confirmed action only. */ async () => {
    server.operations.set(OP1, narratedOperation(OP1, { suggestions: false }));
    await open();
    await write('Wait for me.');
    await review('wait:600');
    let answer: (reply: Response) => void = () => {};
    server.commandReply = () => new Promise<Response>((done) => { answer = done; });
    find('[data-send]')!.click();
    await until(() => note() === 'Sending your words…');
    expect(find('[data-action-sending]')).toBeNull();
    expect(unavailable()).toBe(true);
    // The button says why it cannot be used.
    expect(find('[data-action-waiting]')!.closest('[role="status"]')!.id).toBe(confirm().getAttribute('aria-describedby'));
    answer(json({ code: 'COMMAND_CAMPAIGN_BUSY' }, 409));
    await until(() => !unavailable());
    expect(find('[data-action-waiting]')).toBeNull();
    expect(confirm().getAttribute('aria-describedby')).toBeNull();
    confirm().focus();
    confirm().click();
    await until(() => find('[data-action-sending]') !== null);
    expect(note()).not.toContain('Sending');
    expect(document.activeElement).toBe(confirm());
    answer(committed());
    await until(() => find('[data-action-review]') === null);
    expect(server.commands.map((sent) => sent.body['commandType'])).toEqual(['SPEAK', 'WAIT']);
  });

  it('keeps an open card, its numbers and the focus through a refresh that changes nothing', /** Re-reading is not moving on. */ async () => {
    await open();
    await review(`give:${POTIONS}`);
    root.querySelector<HTMLInputElement>('[data-action-targets] input')!.click();
    const quantity = find<HTMLInputElement>('[data-action-quantity]')!;
    quantity.focus();
    quantity.value = '2';
    quantity.dispatchEvent(new Event('input'));
    await until(() => !unavailable() && find('[data-action-sentence]')!.textContent === 'Give 2 × Potion to Trail keeper');
    let release = () => {};
    server.stateHold = new Promise<void>((done) => { release = done; });
    const before = listed();
    await refresh();
    // Until the page knows the revision again, the card stays and cannot be confirmed.
    await until(() => action('wait:600')!.getAttribute('aria-disabled') === 'true');
    expect(unavailable()).toBe(true);
    expect(find('[data-action-waiting]')).not.toBeNull();
    server.stateHold = null;
    release();
    await until(() => listed() === before + 1 && !unavailable());
    expect(document.activeElement).toBe(quantity);
    expect(quantity.value).toBe('2');
    expect(find('[data-actions-moved]')!.textContent).toBe('');
  });

  it('says so and keeps the focus when the playthrough moves on under an open card', /** A discarded card never drops the keyboard position. */ async () => {
    await open();
    await review(`give:${POTIONS}`);
    find('[data-action-quantity]')!.focus();
    await moveOn(3);
    await until(() => document.activeElement?.id === 'actions-title');
    expect(find('[data-action-review]')).toBeNull();
    expect(find('[data-actions-moved]')!.getAttribute('role')).toBe('status');
    expect(find('[data-actions-moved]')!.textContent).toContain('The playthrough moved on');
    await review('wait:600');
    expect(find('[data-actions-moved]')!.textContent).toBe('');
    // A focus outside the card stays where the player put it.
    find('#campaign-input')!.focus();
    await moveOn(4);
    await until(() => find('[data-action-review]') === null);
    expect(document.activeElement?.id).toBe('campaign-input');
    expect(server.commands).toEqual([]);
  });

  it('explains a review that a fight closes and moves the focus to the composer', /** The whole section goes, so its title cannot take the focus. */ async () => {
    await open();
    await review(`give:${POTIONS}`);
    find('[data-action-quantity]')!.focus();
    server.resumeBody = resumeCard({ fight: true });
    server.encounterBody = encounterBody();
    await refresh();
    await until(() => find('[data-combat]') !== null && document.activeElement?.id === 'campaign-input');
    expect(section()).toBeNull();
    expect(note()).toBe('The open review was closed because a fight is on or the playthrough is paused.');
    // It explains the present situation only.
    server.resumeBody = resumeCard();
    server.encounterBody = encounterBody({ none: true });
    await refresh();
    await until(() => section() !== null);
    expect(note()).toBe('');
    expect(server.commands).toEqual([]);
  });

  it('reads the list once after a change seen in the stream, and not at all when that change is a fight', /** Nothing is read before the page knows. */ async () => {
    await open();
    expect(listed()).toBe(1);
    const cards = () => server.calls.filter((url) => url.includes('/resume?')).length;
    /** Announce a revision and hold its resume card, so the page renders it without knowing whether a fight is on. */
    const seen = async (cursor: string, revision: number): Promise<() => void> => {
      let release = () => {};
      server.resumeHold = new Promise<void>((done) => { release = done; });
      const before = cards();
      server.streams.push([frame(cursor, 'state.committed', { stateRevision: revision, operationId: OP2, status: 'COMMITTED', operationVersion: 1, commandType: 'WAIT', receipt: receipt(revision) })]);
      // An empty poll is followed by a real pause of one second.
      await until(() => cards() > before, 2_000);
      // A render, and with it the read of the list, needs a later turn than the replies.
      for (let turn = 0; turn < 3; turn++) {
        await new Promise((accept) => setTimeout(accept, 2));
        await harness.fixture.whenStable();
      }
      server.resumeHold = null;
      return release;
    };
    advance(3);
    const quiet = await seen('0:2', 3);
    expect(listed()).toBe(1);
    quiet();
    await until(() => listed() > 1 && action('wait:600')?.getAttribute('aria-disabled') === null);
    expect(listed()).toBe(2);
    advance(4);
    server.resumeBody = resumeCard({ fight: true });
    server.encounterBody = encounterBody();
    const fight = await seen('0:3', 4);
    expect(listed()).toBe(2);
    fight();
    await until(() => find('[data-combat]') !== null);
    expect(listed()).toBe(2);
  }, 15_000);

  it('moves the focus to the title when the row of a cancelled card cannot take it', /** A disabled button cannot be focused. */ async () => {
    await open();
    await write('Good evening.');
    await until(() => !action(`say:${NEIGHBOUR}`)!.disabled);
    await review(`say:${NEIGHBOUR}`);
    await write('');
    await until(() => action(`say:${NEIGHBOUR}`)!.disabled);
    find('[data-action-cancel]')!.click();
    await until(() => find('[data-action-review]') === null);
    expect(document.activeElement?.id).toBe('actions-title');
  });

  it('marks the language of a name from the pack inside the sentence', /** Only the name is in the other language. */ async () => {
    const grove = { destinationId: 'grove', name: { text: 'Radura Quieta', locale: 'it', fallback: true }, travelSeconds: 0 };
    server.actionsBody = () => actionListing({ destinations: [grove] });
    await open();
    const marked = (element: Element) => [...element.querySelectorAll('[lang]')].map((run) => [run.getAttribute('lang'), run.textContent]);
    expect(action('travel:grove')!.textContent!.trim()).toBe('Go to Radura Quieta');
    expect(marked(action('travel:grove')!)).toEqual([['it', 'Radura Quieta']]);
    expect(marked(action('wait:600')!)).toEqual([]);
    await review('travel:grove');
    expect(marked(find('[data-action-sentence]')!)).toEqual([['it', 'Radura Quieta']]);
  });

  it('explains a refusal in words, keeps the card and asks again under a new identity', /** A refusal stores nothing. */ async () => {
    await open();
    await review('travel:grove');
    server.commandReply = () => json({ code: 'COMMAND_DESTINATION_UNAVAILABLE' }, 409);
    confirm().focus();
    confirm().click();
    await until(() => (find('[data-action-problem]')?.textContent ?? '').includes('That destination cannot be reached from here.'));
    expect(root.textContent).not.toContain('COMMAND_DESTINATION_UNAVAILABLE');
    await until(() => !unavailable());
    expect(document.activeElement).toBe(confirm());
    confirm().click();
    await until(() => server.commands.length === 2);
    expect(server.commands[1].body['requestId']).not.toBe(server.commands[0].body['requestId']);
    // Another choice forgets the old problem.
    await until(() => find('[data-action-problem]') !== null && !action('wait:600')!.disabled);
    await review('wait:600');
    expect(find('[data-action-problem]')).toBeNull();
  });

  it('reads and shows no list during a fight or while the playthrough is paused', /** The combat panel applies then. */ async () => {
    server.resumeBody = resumeCard({ fight: true });
    server.encounterBody = encounterBody();
    await open(() => find('[data-combat]') !== null);
    expect(section()).toBeNull();
    expect(listed()).toBe(0);
    server.resumeBody = resumeCard({ paused: true });
    await refresh();
    await until(() => find('[data-paused]') !== null && find('[data-combat]') === null);
    expect(section()).toBeNull();
    expect(listed()).toBe(0);
  });

  it('says why nothing is possible, and that a failed list can be tried again', /** Never an empty section; every refresh reads the list again. */ async () => {
    server.actionsBody = () => actionListing(nothing);
    await open(() => find('[data-actions-unavailable]') !== null);
    expect(find('[data-actions-unavailable]')!.textContent).toBe('This action is not available in the current situation.');
    server.actionsBody = null;
    await refresh();
    await until(() => find('[data-actions-failed]') !== null);
    expect(find('[data-action]')).toBeNull();
    server.actionsBody = () => actionListing({ ...alone, destinations: [], abilities: [], items: [], quests: [], rests: [], activities: [], wait: null });
    await refresh();
    await until(() => find('[data-actions-nothing]') !== null);
    expect(find('[data-actions-failed]')).toBeNull();
    expect(server.commands).toEqual([]);
  });
});
