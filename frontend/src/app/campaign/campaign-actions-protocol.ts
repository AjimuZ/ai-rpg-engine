/**
 * Wire contract of `GET /api/v1/campaigns/{id}/actions` (P08.8, docs/13 "P08.8 exploration actions"): strict parsing of the list of
 * what the player can do now outside a fight. A reply with another scope, an unknown value, a missing or extra field or an
 * inconsistent combination is refused whole, so nothing the server did not promise reaches the screen.
 */
import { CampaignProtocolError, PanelText, ROMANCE_STANDINGS, ROMANCE_STEPS, RomanceStanding, RomanceStep } from './campaign-protocol';

/** Whether a draft can be interpreted (P08.8-F); only `enabled` shows the button, and the list itself never depends on it. */
export const INTERPRETATION_CAPABILITIES = ['enabled', 'disabled', 'unavailable'] as const;
export type InterpretationCapability = (typeof INTERPRETATION_CAPABILITIES)[number];
/** Who a use can be aimed at; `area` exists only in a fight, so the server always blocks it here. */
export const TARGET_POLICIES = ['self', 'single', 'multiple', 'area'] as const;
export type TargetPolicy = (typeof TARGET_POLICIES)[number];
/** The one step a known quest allows now. */
export const QUEST_STEPS = ['accept', 'suspend', 'resume'] as const;
export type QuestStep = (typeof QUEST_STEPS)[number];

export interface ActionPerson { readonly actorId: string; readonly name: string }
/** A question the pack lets the player ask a listed person, shown only while the answer is new. */
export interface ActionTopic {
  readonly actorId: string;
  readonly topicId: string;
  readonly ask: PanelText;
  /** Whether it is a scene that begins a new stage of the bond with the person; it can be played once (P22.7-C). */
  readonly deepens: boolean;
}
/**
 * That a listed person can be promised something now: on the player's word always, to come back when `comingBack`, or to complete one of
 * the listed `quests`. `maxSeconds` is the longest time the promise may set, 0 when it can have none.
 */
export interface ActionPledge { readonly actorId: string; readonly comingBack: boolean; readonly quests: readonly string[]; readonly maxSeconds: number }
/**
 * An open promise with a listed person that the two can end by agreement; `keepable` when the player can say that it is kept. A `debt`
 * (P22.12-D2) is listed only while the player can pay it, and paying is all that ends it.
 */
export interface ActionPromise {
  readonly commitmentId: string;
  readonly actorId: string;
  /** Whether the player owes it; otherwise the person does. */
  readonly owed: boolean;
  readonly words: string;
  readonly locale: 'en' | 'it';
  readonly keepable: boolean;
  readonly debt: boolean;
}
/** One part of one day a meeting can be proposed for; `day` and `partOfDay` name it in the command. */
export interface ActionSlot {
  readonly day: number;
  readonly partOfDay: string;
  readonly name: PanelText;
  /** What the adventure calls the day, or null when its days have no names. */
  readonly weekday: PanelText | null;
  readonly startSeconds: number;
  readonly endSeconds: number;
}
/** A place where a listed person can be asked to meet the player, with at least one time; whether they agree is not said (P22.10-D). */
export interface ActionMeeting { readonly actorId: string; readonly locationId: string; readonly place: PanelText; readonly slots: readonly ActionSlot[] }
/** One thing the player can do now to win somebody over: something that is rolled, or something the person wants, which always helps. */
export interface ActionContestStep {
  readonly stepId: string;
  readonly text: PanelText;
  /** What it would be rolled with, or null for something the person wants. */
  readonly attempt: ActionAttempt | null;
  /** Why it strains the person whether it helps or not, or null when it does not. */
  readonly offends: PanelText | null;
  /** The server's code when no dice could bring it off. */
  readonly blocked: string | null;
}
/**
 * What a listed person can be won over for (P22.12-B). It is won when `goal` reaches `goalMax` and lost when `pressure` reaches
 * `pressureMax`, so both stay below here.
 */
export interface ActionContest {
  readonly actorId: string;
  readonly contestId: string;
  readonly name: PanelText;
  /** How the person faces the player. */
  readonly opening: PanelText;
  readonly goal: number;
  readonly goalMax: number;
  readonly pressure: number;
  readonly pressureMax: number;
  /** How many contests out of a hundred are won from here with the best step every time, as things are now. */
  readonly percent: number;
  /** What can be tried now; never empty. */
  readonly steps: readonly ActionContestStep[];
}
export interface ActionDestination { readonly destinationId: string; readonly name: PanelText | null; readonly travelSeconds: number }
/** An amount of one resource, which an ability charges or a rest restores. */
export interface ActionAmount { readonly resourceKey: string; readonly amount: number }
/** Who a use may name; `blocked` is the server's code when it would be refused whoever is present, else null. */
export interface ActionUse { readonly targetPolicy: TargetPolicy; readonly maxTargets: number; readonly blocked: string | null }
export interface ActionAbility extends ActionUse {
  readonly abilityId: string;
  readonly name: PanelText | null;
  readonly costs: readonly ActionAmount[];
}
export interface ActionItem {
  /** The held stack, not its definition. */
  readonly itemId: string;
  readonly definitionId: string;
  readonly name: PanelText | null;
  readonly quantity: number;
  readonly worn: boolean;
  readonly use: (ActionUse & { readonly consumes: boolean }) | null;
  /** Null when no slot takes the item; `blocked` refuses the change opposite to {@link worn}. */
  readonly wear: { readonly blocked: string | null } | null;
  /** Whether units of the stack can be given to anyone in `people`. */
  readonly giveable: boolean;
}
export interface ActionQuest { readonly questId: string; readonly name: PanelText | null; readonly step: QuestStep }
export interface ActionRest {
  readonly restId: string;
  readonly name: PanelText | null;
  readonly seconds: number;
  readonly interruptionPercent: number;
  readonly restores: readonly ActionAmount[];
}
/** Units of one item, named by its definition. */
export interface ActionUnits { readonly definitionId: string; readonly name: PanelText | null; readonly quantity: number }
/** How often an activity can be done, for each day or in the whole playthrough; `left` is how often it still can be for now. */
export interface ActionLimit { readonly times: number; readonly every: 'day' | 'campaign'; readonly left: number }
/** How hard an attempt can be, from the easiest. */
export const DIFFICULTIES = ['routine', 'demanding', 'difficult', 'severe', 'exceptional'] as const;
export type Difficulty = (typeof DIFFICULTIES)[number];
/** Most that everything that helps or hinders an attempt adds or takes away together. */
export const CIRCUMSTANCE_CAP = 3;
/** Something that helps an attempt now, or hinders it with a negative amount. */
export interface ActionCircumstance { readonly why: PanelText; readonly amount: number }
/**
 * What an activity that can fail would be rolled with now (P22.12-A): two ten-sided dice and `bonus` have to reach `score`. The bonus is
 * the attribute, the rank of the skill and the circumstances, the last held within {@link CIRCUMSTANCE_CAP}.
 */
export interface ActionAttempt {
  readonly attributeKey: string;
  readonly attribute: number;
  /** The skill that counts with its public name, both null when none does. */
  readonly skillId: string | null;
  readonly skill: PanelText | null;
  readonly rank: number;
  readonly circumstances: readonly ActionCircumstance[];
  readonly difficulty: Difficulty;
  readonly score: number;
  readonly bonus: number;
  /** How many attempts out of a hundred succeed; at 100 an activity takes no roll to succeed, and a step of a contest is rolled all the same. */
  readonly percent: number;
}
/** Something the player can spend time on here (P22.10-C), with the author's name for it. */
export interface ActionActivity {
  readonly activityId: string;
  readonly name: PanelText;
  readonly description: PanelText | null;
  readonly seconds: number;
  readonly costs: readonly ActionAmount[];
  /** What it uses up. */
  readonly items: readonly ActionUnits[];
  /** The parts of the day it can begin in, none when it always can; {@link weekdays} are the days, in the same way. */
  readonly partsOfDay: readonly PanelText[];
  readonly weekdays: readonly PanelText[];
  readonly limit: ActionLimit | null;
  /** What it would be rolled with, or null when it cannot fail. */
  readonly attempt: ActionAttempt | null;
  /** Whether there is something new to find out by it; null when it is not about finding anything out. */
  readonly finds: boolean | null;
  /** The server's code when it would be refused now: at another hour, done as often as it can be, out of reach, or without what it takes. */
  readonly blocked: string | null;
}
/** One thing the player can decide in an open moment, with what it costs and uses up. */
export interface ActionMomentChoice {
  readonly choiceId: string;
  readonly text: PanelText;
  readonly costs: readonly ActionAmount[];
  readonly items: readonly ActionUnits[];
  /** The server's code when the player cannot pay for it now. */
  readonly blocked: string | null;
}
/**
 * The scene of the pack that waits for the player's decision (P22.11-B). `left` is how many actions the player has for it, the decision
 * itself included; what follows from a choice is not said.
 */
export interface ActionMoment {
  readonly momentId: string;
  readonly name: PanelText;
  /** What the player read when it began. */
  readonly opening: PanelText;
  readonly left: number;
  readonly choices: readonly ActionMomentChoice[];
}
/**
 * What the player can ask or end with one person in matters of love (P22.7-D). `ask` is the step after `standing` while it can be asked
 * for now, else null; `endable` says that the player can step back. One of the two always holds, and only an ending is possible with
 * somebody who is elsewhere.
 */
export interface ActionCourtship {
  readonly actorId: string;
  readonly name: string;
  readonly standing: RomanceStanding | null;
  readonly ask: RomanceStep | null;
  readonly endable: boolean;
}
/** What the player allows in matters of love, and with whom something can be asked or ended now; nobody while it is off. */
export interface ActionRomance {
  readonly on: boolean;
  /** The last step the player wants to be offered. */
  readonly farthest: RomanceStep;
  /** Whether it is told with words and small gestures only. */
  readonly reserved: boolean;
  readonly people: readonly ActionCourtship[];
}
/** Body of `POST …/romance`. `adult` is the player's word that the character is an adult, without which `on` is refused. */
export interface RomanceSettings { readonly on: boolean; readonly adult: boolean; readonly farthest: RomanceStep; readonly reserved: boolean }

/** What the player can do at one committed revision. When `available` is false every list is empty and `reason` says why. */
export interface ActionListing {
  readonly stateRevision: number;
  readonly locale: 'en' | 'it';
  readonly available: boolean;
  readonly reason: string | null;
  readonly interpretation: InterpretationCapability;
  readonly self: ActionPerson | null;
  readonly destinations: readonly ActionDestination[];
  readonly people: readonly ActionPerson[];
  readonly topics: readonly ActionTopic[];
  readonly pledges: readonly ActionPledge[];
  readonly promises: readonly ActionPromise[];
  readonly meetings: readonly ActionMeeting[];
  readonly contests: readonly ActionContest[];
  readonly abilities: readonly ActionAbility[];
  readonly items: readonly ActionItem[];
  readonly quests: readonly ActionQuest[];
  readonly rests: readonly ActionRest[];
  readonly activities: readonly ActionActivity[];
  /** Longest wait in seconds; 0 when no more time can pass. */
  readonly maxWaitSeconds: number;
  /** Null when nobody in the adventure can be interested, and while nothing is available. */
  readonly romance: ActionRomance | null;
  /** Null when no decision is waiting. */
  readonly moment: ActionMoment | null;
}

/** Most rows of each list: the limits of `ExplorationOptions` on the server, and the links one place can declare in the pack format. */
const MAX_ROWS = { destinations: 64, people: 64, topics: 64, pledges: 64, promises: 64, meetings: 64, slots: 28, contests: 32, steps: 9, abilities: 64,
  items: 256, quests: 64, rests: 64, activities: 64, circumstances: 4, courtships: 256, choices: 4 } as const;
const MAX_AMOUNTS = 64;
/** Longest wording of a stored promise in UTF-16 units: 2,000 characters of at most two units each. */
const MAX_TERMS = 4_000;
/** Longest description of an activity and longest opening of a contest in UTF-16 units: 400 characters of at most two units each. */
const MAX_DESCRIPTION = 800;
/** Longest opening of a moment in UTF-16 units: 600 characters of at most two units each. */
const MAX_OPENING = 1_200;
/** Largest figure of an attempt this page reads; attributes and ranks stay far below it. */
const MAX_FIGURE = 1_000;
/** Most steps this page reads for winning a contest or losing it. */
const MAX_RACE = 20;
/** Most actions a moment can wait for its decision. */
const MAX_EXCHANGES = 12;
const DAY_SECONDS = 86_400;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
/** Canonical content IDs, `pack#id` for a dependency's definition. */
const DEFINITION = /^[^\s\u0000-\u001f]{1,256}$/;
const REFUSAL = /^COMMAND_[A-Z_]{2,55}$/;

function invalid(field: string): never { throw new CampaignProtocolError('invalid', `Invalid action listing field: ${field}`); }

/** An object with exactly the named keys, so a field the server adds (or a hidden one) is refused instead of shown. */
function exact(value: unknown, keys: readonly string[], field: string): Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) invalid(field);
  const source = value as Record<string, unknown>;
  return Object.keys(source).sort().join(',') === [...keys].sort().join(',') ? source : invalid(field);
}

function choice<T extends string>(value: unknown, allowed: readonly T[], field: string): T {
  return typeof value === 'string' && (allowed as readonly string[]).includes(value) ? value as T : invalid(field);
}

function match(value: unknown, form: RegExp, field: string): string {
  return typeof value === 'string' && form.test(value) ? value : invalid(field);
}

function flag(value: unknown, field: string): boolean { return typeof value === 'boolean' ? value : invalid(field); }

function integer(value: unknown, minimum: number, maximum: number, field: string): number {
  return typeof value === 'number' && Number.isInteger(value) && value >= minimum && value <= maximum ? value : invalid(field);
}

function rows<T>(value: unknown, maximum: number, field: string, read: (row: unknown) => T): readonly T[] {
  return Array.isArray(value) && value.length <= maximum ? value.map(read) : invalid(field);
}

function words(value: unknown, field: string, maximum = 500): string {
  return typeof value === 'string' && value.trim() !== '' && value.length <= maximum ? value : invalid(field);
}

/** A public name with its language, or null when the pack has none. */
function named(value: unknown, maximum?: number): PanelText | null {
  if (value === null) return null;
  const source = exact(value, ['text', 'locale', 'fallback'], 'name');
  return { text: words(source['text'], 'name', maximum), locale: choice(source['locale'], ['en', 'it'], 'locale'), fallback: flag(source['fallback'], 'fallback') };
}

function refusal(value: unknown, field: string): string | null { return value === null ? null : match(value, REFUSAL, field); }

function person(value: unknown): ActionPerson {
  const row = exact(value, ['actorId', 'name'], 'person');
  return { actorId: match(row['actorId'], UUID, 'actorId'), name: words(row['name'], 'name') };
}

function amounts(value: unknown, field: string): readonly ActionAmount[] {
  return rows(value, MAX_AMOUNTS, field, (entry) => {
    const row = exact(entry, ['resourceKey', 'amount'], field);
    return { resourceKey: match(row['resourceKey'], DEFINITION, field), amount: integer(row['amount'], 1, Number.MAX_SAFE_INTEGER, field) };
  });
}

/** What something uses up. */
function units(value: unknown): readonly ActionUnits[] {
  return rows(value, MAX_AMOUNTS, 'items', (entry) => {
    const used = exact(entry, ['definitionId', 'name', 'quantity'], 'items');
    return { definitionId: match(used['definitionId'], DEFINITION, 'definitionId'), name: named(used['name']), quantity: integer(used['quantity'], 1, 1_000_000, 'quantity') };
  });
}

function aim(row: Record<string, unknown>): ActionUse {
  return { targetPolicy: choice(row['targetPolicy'], TARGET_POLICIES, 'targetPolicy'), maxTargets: integer(row['maxTargets'], 1, 64, 'maxTargets'),
    blocked: refusal(row['blocked'], 'blocked') };
}

function item(value: unknown): ActionItem {
  const row = exact(value, ['itemId', 'definitionId', 'name', 'quantity', 'worn', 'use', 'wear', 'giveable'], 'item');
  const use = row['use'] === null ? null : exact(row['use'], ['targetPolicy', 'maxTargets', 'consumes', 'blocked'], 'use');
  const wear = row['wear'] === null ? null : exact(row['wear'], ['blocked'], 'wear');
  return { itemId: match(row['itemId'], UUID, 'itemId'), definitionId: match(row['definitionId'], DEFINITION, 'definitionId'), name: named(row['name']),
    quantity: integer(row['quantity'], 1, 1_000_000, 'quantity'), worn: flag(row['worn'], 'worn'),
    use: use === null ? null : { ...aim(use), consumes: flag(use['consumes'], 'consumes') },
    wear: wear === null ? null : { blocked: refusal(wear['blocked'], 'blocked') }, giveable: flag(row['giveable'], 'giveable') };
}

/** Read what an attempt would be rolled with; a bonus that is not the sum of what is listed for it is refused. */
function attempt(value: unknown): ActionAttempt {
  const row = exact(value, ['attributeKey', 'attribute', 'skillId', 'skill', 'rank', 'circumstances', 'difficulty', 'score', 'bonus', 'percent'], 'attempt');
  const attribute = integer(row['attribute'], -MAX_FIGURE, MAX_FIGURE, 'attribute');
  const rank = integer(row['rank'], 0, MAX_FIGURE, 'rank');
  const circumstances = rows(row['circumstances'], MAX_ROWS.circumstances, 'circumstances', (entry): ActionCircumstance => {
    const counting = exact(entry, ['why', 'amount'], 'circumstances');
    const amount = integer(counting['amount'], -CIRCUMSTANCE_CAP, CIRCUMSTANCE_CAP, 'amount');
    return { why: named(counting['why']) ?? invalid('why'), amount: amount === 0 ? invalid('amount') : amount };
  });
  const bonus = attribute + rank + circumstanceSum(circumstances);
  const skillId = row['skillId'] === null ? null : match(row['skillId'], DEFINITION, 'skillId');
  const skill = named(row['skill']);
  if (skillId === null && (skill !== null || rank !== 0)) invalid('skillId');
  return { attributeKey: match(row['attributeKey'], DEFINITION, 'attributeKey'), attribute, skillId, skill, rank, circumstances,
    difficulty: choice(row['difficulty'], DIFFICULTIES, 'difficulty'), score: integer(row['score'], 1, MAX_FIGURE, 'score'),
    bonus: integer(row['bonus'], bonus, bonus, 'bonus'), percent: integer(row['percent'], 0, 100, 'percent') };
}

/** What helps and hinders together, within the cap. */
export function circumstanceSum(circumstances: readonly ActionCircumstance[]): number {
  return Math.max(-CIRCUMSTANCE_CAP, Math.min(CIRCUMSTANCE_CAP, circumstances.reduce((sum, counting) => sum + counting.amount, 0)));
}

/**
 * Read one activity; a limit without a place in it, or a row that is open although nothing is left of its limit or no dice could bring
 * it off, is refused.
 */
function activity(value: unknown): ActionActivity {
  const row = exact(value, ['activityId', 'name', 'description', 'seconds', 'costs', 'items', 'partsOfDay', 'weekdays', 'limit', 'attempt', 'finds', 'blocked'], 'activity');
  const texts = (field: 'partsOfDay' | 'weekdays') => rows(row[field], MAX_AMOUNTS, field, (entry) => named(entry) ?? invalid(field));
  const bounds = row['limit'] === null ? null : exact(row['limit'], ['times', 'every', 'left'], 'limit');
  const times = bounds === null ? 0 : integer(bounds['times'], 1, Number.MAX_SAFE_INTEGER, 'times');
  const limit = bounds === null ? null : { times, every: choice(bounds['every'], ['day', 'campaign'], 'every'), left: integer(bounds['left'], 0, times, 'left') };
  const blocked = refusal(row['blocked'], 'blocked');
  if (limit?.left === 0 && blocked === null) invalid('limit');
  const odds = row['attempt'] === null ? null : attempt(row['attempt']);
  if (odds?.percent === 0 && blocked === null) invalid('attempt');
  return { activityId: match(row['activityId'], DEFINITION, 'activityId'), name: named(row['name']) ?? invalid('name'), description: named(row['description'], MAX_DESCRIPTION),
    seconds: integer(row['seconds'], 1, Number.MAX_SAFE_INTEGER, 'seconds'), costs: amounts(row['costs'], 'costs'),
    items: units(row['items']), partsOfDay: texts('partsOfDay'), weekdays: texts('weekdays'), limit, attempt: odds,
    finds: row['finds'] === null ? null : flag(row['finds'], 'finds'), blocked };
}

/** Read one place for a meeting; without a time, or with a time that does not begin on the day it names, it is refused. */
function meeting(value: unknown): ActionMeeting {
  const row = exact(value, ['actorId', 'locationId', 'place', 'slots'], 'meeting');
  const slots = rows(row['slots'], MAX_ROWS.slots, 'slots', (entry): ActionSlot => {
    const slot = exact(entry, ['day', 'partOfDay', 'name', 'weekday', 'startSeconds', 'endSeconds'], 'slots');
    const startSeconds = integer(slot['startSeconds'], 0, Number.MAX_SAFE_INTEGER, 'startSeconds');
    const day = Math.floor(startSeconds / DAY_SECONDS) + 1;
    return { day: integer(slot['day'], day, day, 'day'), partOfDay: match(slot['partOfDay'], DEFINITION, 'partOfDay'), name: named(slot['name']) ?? invalid('name'),
      weekday: named(slot['weekday']), startSeconds, endSeconds: integer(slot['endSeconds'], startSeconds + 1, Number.MAX_SAFE_INTEGER, 'endSeconds') };
  });
  return slots.length === 0 ? invalid('slots') : { actorId: match(row['actorId'], UUID, 'actorId'), locationId: match(row['locationId'], DEFINITION, 'locationId'),
    place: named(row['place']) ?? invalid('place'), slots };
}

/**
 * Read what one person can be won over for. One that is already decided or offers nothing, something the person wants that offends, and an
 * open step that no dice could bring off are refused.
 */
function contest(value: unknown): ActionContest {
  const row = exact(value, ['actorId', 'contestId', 'name', 'opening', 'goal', 'goalMax', 'pressure', 'pressureMax', 'percent', 'steps'], 'contest');
  const goalMax = integer(row['goalMax'], 1, MAX_RACE, 'goalMax');
  const pressureMax = integer(row['pressureMax'], 1, MAX_RACE, 'pressureMax');
  const steps = rows(row['steps'], MAX_ROWS.steps, 'steps', (entry): ActionContestStep => {
    const step = exact(entry, ['stepId', 'text', 'attempt', 'offends', 'blocked'], 'steps');
    const odds = step['attempt'] === null ? null : attempt(step['attempt']);
    const offends = named(step['offends']);
    const blocked = refusal(step['blocked'], 'blocked');
    if (odds === null ? offends !== null || blocked !== null : odds.percent === 0 && blocked === null) invalid('steps');
    return { stepId: match(step['stepId'], DEFINITION, 'stepId'), text: named(step['text']) ?? invalid('text'), attempt: odds, offends, blocked };
  });
  return steps.length === 0 ? invalid('steps') : { actorId: match(row['actorId'], UUID, 'actorId'), contestId: match(row['contestId'], DEFINITION, 'contestId'),
    name: named(row['name']) ?? invalid('name'), opening: named(row['opening'], MAX_DESCRIPTION) ?? invalid('opening'),
    goal: integer(row['goal'], 0, goalMax - 1, 'goal'), goalMax, pressure: integer(row['pressure'], 0, pressureMax - 1, 'pressure'), pressureMax,
    percent: integer(row['percent'], 0, 100, 'percent'), steps };
}

/** Read what can be asked and ended in matters of love; a row that contradicts itself or the player's own limits is refused. */
function romance(value: unknown): ActionRomance {
  const source = exact(value, ['on', 'farthest', 'reserved', 'people'], 'romance');
  const on = flag(source['on'], 'on');
  const farthest = choice(source['farthest'], ROMANCE_STEPS, 'farthest');
  const people = rows(source['people'], MAX_ROWS.courtships, 'romance', (entry): ActionCourtship => {
    const row = exact(entry, ['actorId', 'name', 'standing', 'ask', 'endable'], 'romance');
    const standing = row['standing'] === null ? null : choice(row['standing'], ROMANCE_STANDINGS, 'standing');
    const ask = row['ask'] === null ? null : choice(row['ask'], ROMANCE_STEPS, 'ask');
    const endable = flag(row['endable'], 'endable');
    // A romance that did not begin or is over has no step, so the first one follows it.
    const step = ROMANCE_STEPS.findIndex((known) => known === standing);
    const next = ask === null ? endable : ROMANCE_STEPS.indexOf(ask) === step + 1 && step + 1 <= ROMANCE_STEPS.indexOf(farthest);
    if (!next || (endable && step < 0)) invalid('romance');
    return { ...person({ actorId: row['actorId'], name: row['name'] }), standing, ask, endable };
  });
  return on || people.length === 0 ? { on, farthest, reserved: flag(source['reserved'], 'reserved'), people } : invalid('romance');
}

/** Read the moment that waits for a decision; without a choice, or with two of the same ID, it is refused. */
function moment(value: unknown): ActionMoment {
  const source = exact(value, ['momentId', 'name', 'opening', 'left', 'choices'], 'moment');
  const choices = rows(source['choices'], MAX_ROWS.choices, 'choices', (entry): ActionMomentChoice => {
    const row = exact(entry, ['choiceId', 'text', 'costs', 'items', 'blocked'], 'choices');
    return { choiceId: match(row['choiceId'], DEFINITION, 'choiceId'), text: named(row['text']) ?? invalid('text'), costs: amounts(row['costs'], 'costs'),
      items: units(row['items']), blocked: refusal(row['blocked'], 'blocked') };
  });
  if (choices.length === 0 || new Set(choices.map((known) => known.choiceId)).size !== choices.length) invalid('choices');
  return { momentId: match(source['momentId'], DEFINITION, 'momentId'), name: named(source['name']) ?? invalid('name'),
    opening: named(source['opening'], MAX_OPENING) ?? invalid('opening'), left: integer(source['left'], 1, MAX_EXCHANGES, 'left'), choices };
}

/**
 * Validate a listing against the route's scope.
 *
 * @throws CampaignProtocolError `invalid` for another scope, an unknown value, a missing or extra field, too many rows, or a
 *   listing that is available without an acting player, unavailable with something to do, or that has a question, a pledge, a promise, a
 *   meeting or a contest for somebody not listed, a pledge about a quest not listed, or a step of a romance to ask somebody not listed
 */
export function parseActionListing(value: unknown, adventureId: string, campaignId: string): ActionListing {
  const source = exact(value, ['scope', 'locale', 'available', 'reason', 'interpretation', 'self', 'destinations', 'people', 'topics', 'pledges', 'promises',
    'meetings', 'contests', 'abilities', 'items', 'quests', 'rests', 'activities', 'wait', 'romance', 'moment'], 'listing');
  const scope = exact(source['scope'], ['adventureId', 'campaignId', 'contentRevisionId', 'stateRevision'], 'scope');
  if (scope['adventureId'] !== adventureId || scope['campaignId'] !== campaignId) invalid('scope');
  match(scope['contentRevisionId'], UUID, 'contentRevisionId');
  const wait = source['wait'] === null ? null : exact(source['wait'], ['maxSeconds'], 'wait');
  const listing: ActionListing = {
    stateRevision: integer(scope['stateRevision'], 0, Number.MAX_SAFE_INTEGER, 'stateRevision'),
    locale: choice(source['locale'], ['en', 'it'], 'locale'),
    available: flag(source['available'], 'available'),
    reason: refusal(source['reason'], 'reason'),
    interpretation: choice(source['interpretation'], INTERPRETATION_CAPABILITIES, 'interpretation'),
    self: source['self'] === null ? null : person(source['self']),
    destinations: rows(source['destinations'], MAX_ROWS.destinations, 'destinations', (entry) => {
      const row = exact(entry, ['destinationId', 'name', 'travelSeconds'], 'destination');
      return { destinationId: match(row['destinationId'], DEFINITION, 'destinationId'), name: named(row['name']),
        travelSeconds: integer(row['travelSeconds'], 0, Number.MAX_SAFE_INTEGER, 'travelSeconds') };
    }),
    people: rows(source['people'], MAX_ROWS.people, 'people', person),
    topics: rows(source['topics'], MAX_ROWS.topics, 'topics', (entry) => {
      const row = exact(entry, ['actorId', 'topicId', 'ask', 'deepens'], 'topic');
      return { actorId: match(row['actorId'], UUID, 'actorId'), topicId: match(row['topicId'], DEFINITION, 'topicId'), ask: named(row['ask']) ?? invalid('ask'),
        deepens: flag(row['deepens'], 'deepens') };
    }),
    pledges: rows(source['pledges'], MAX_ROWS.pledges, 'pledges', (entry) => {
      const row = exact(entry, ['actorId', 'comingBack', 'quests', 'maxSeconds'], 'pledge');
      return { actorId: match(row['actorId'], UUID, 'actorId'), comingBack: flag(row['comingBack'], 'comingBack'),
        quests: rows(row['quests'], MAX_ROWS.quests, 'quests', (quest) => match(quest, DEFINITION, 'questId')),
        maxSeconds: integer(row['maxSeconds'], 0, Number.MAX_SAFE_INTEGER, 'maxSeconds') };
    }),
    promises: rows(source['promises'], MAX_ROWS.promises, 'promises', (entry) => {
      const row = exact(entry, ['commitmentId', 'actorId', 'owed', 'words', 'locale', 'keepable', 'debt'], 'promise');
      const debt = flag(row['debt'], 'debt');
      if (debt && !(row['owed'] === true && row['keepable'] === true)) invalid('debt');
      return { commitmentId: match(row['commitmentId'], UUID, 'commitmentId'), actorId: match(row['actorId'], UUID, 'actorId'), owed: flag(row['owed'], 'owed'),
        words: words(row['words'], 'words', MAX_TERMS), locale: choice(row['locale'], ['en', 'it'], 'locale'), keepable: flag(row['keepable'], 'keepable'), debt };
    }),
    meetings: rows(source['meetings'], MAX_ROWS.meetings, 'meetings', meeting),
    contests: rows(source['contests'], MAX_ROWS.contests, 'contests', contest),
    abilities: rows(source['abilities'], MAX_ROWS.abilities, 'abilities', (entry) => {
      const row = exact(entry, ['abilityId', 'name', 'targetPolicy', 'maxTargets', 'costs', 'blocked'], 'ability');
      return { ...aim(row), abilityId: match(row['abilityId'], DEFINITION, 'abilityId'), name: named(row['name']), costs: amounts(row['costs'], 'costs') };
    }),
    items: rows(source['items'], MAX_ROWS.items, 'items', item),
    quests: rows(source['quests'], MAX_ROWS.quests, 'quests', (entry) => {
      const row = exact(entry, ['questId', 'name', 'step'], 'quest');
      return { questId: match(row['questId'], DEFINITION, 'questId'), name: named(row['name']), step: choice(row['step'], QUEST_STEPS, 'step') };
    }),
    rests: rows(source['rests'], MAX_ROWS.rests, 'rests', (entry) => {
      const row = exact(entry, ['restId', 'name', 'seconds', 'interruptionPercent', 'restores'], 'rest');
      return { restId: match(row['restId'], DEFINITION, 'restId'), name: named(row['name']), seconds: integer(row['seconds'], 0, Number.MAX_SAFE_INTEGER, 'seconds'),
        interruptionPercent: integer(row['interruptionPercent'], 0, 100, 'interruptionPercent'), restores: amounts(row['restores'], 'restores') };
    }),
    activities: rows(source['activities'], MAX_ROWS.activities, 'activities', activity),
    maxWaitSeconds: wait === null ? 0 : integer(wait['maxSeconds'], 1, Number.MAX_SAFE_INTEGER, 'maxSeconds'),
    romance: source['romance'] === null ? null : romance(source['romance']),
    moment: source['moment'] === null ? null : moment(source['moment']),
  };
  if (listing.available !== (listing.reason === null) || listing.available !== (listing.self !== null)) invalid('available');
  const stranger = (row: { readonly actorId: string }): boolean => !listing.people.some((who) => who.actorId === row.actorId);
  if (listing.topics.some(stranger)) invalid('topics');
  if (listing.pledges.some((pledge) => stranger(pledge) || pledge.quests.some((id) => !listing.quests.some((quest) => quest.questId === id)))) invalid('pledges');
  if (listing.promises.some(stranger)) invalid('promises');
  if (listing.meetings.some(stranger)) invalid('meetings');
  if (listing.contests.some(stranger)) invalid('contests');
  if (listing.romance?.people.some((who) => who.ask !== null && stranger(who))) invalid('romance');
  const offered = listing.destinations.length + listing.people.length + listing.abilities.length + listing.items.length + listing.quests.length
    + listing.rests.length + listing.activities.length + listing.maxWaitSeconds;
  if (!listing.available && (offered > 0 || listing.romance !== null || listing.moment !== null)) invalid('available');
  return listing;
}
