/** Shared simulated campaign server for specs: canned state/operation/stream replies with failure controls. */
import { CAMPAIGN_SYNC_STORAGE } from './campaign-session';

export const ADVENTURE = '00000000-0000-4000-8000-00000000000a';
export const CAMPAIGN = '00000000-0000-4000-8000-0000000000a1';
export const OTHER_CAMPAIGN = '00000000-0000-4000-8000-0000000000a2';
export const OP1 = '00000000-0000-4000-8000-0000000000c1';
export const OP2 = '00000000-0000-4000-8000-0000000000c2';
export const SCOPE = { adventureId: ADVENTURE, campaignId: CAMPAIGN };

/** In-memory storage with configurable denial; mirrors browser failure behavior. */
export class MemoryStore {
  readonly values = new Map<string, string>();
  denied = false;
  getItem(key: string): string | null { if (this.denied) throw new Error('Denied'); return this.values.get(key) ?? null; }
  setItem(key: string, value: string): void { if (this.denied) throw new Error('Denied'); this.values.set(key, value); }
}

export const syncProvider = (store: MemoryStore) => ({ provide: CAMPAIGN_SYNC_STORAGE, useValue: store });

/** JSON response with the server's content type. */
export function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

/** Identities of the shop fixture: the merchant and the stacks on both sides. */
export const MERCHANT = '00000000-0000-4000-8000-0000000000d1';
export const SHOP_POTIONS = '00000000-0000-4000-8000-0000000000d2';
export const SHOP_SHIELD = '00000000-0000-4000-8000-0000000000d3';
export const SHOP_CLOAK = '00000000-0000-4000-8000-0000000000d4';

/**
 * The shops at one revision (P17.1-D.4): a merchant whose money has an Italian name and who sells three potions and a shield the
 * player cannot afford, and a cloak of the player that it would buy.
 */
export function shopsBody(change: { revision?: number; shop?: object; none?: boolean } = {}) {
  const text = (value: string, locale = 'en') => ({ text: value, locale, fallback: locale !== 'en' });
  return { scope: { adventureId: ADVENTURE, campaignId: CAMPAIGN, contentRevisionId: OP2, stateRevision: change.revision ?? 2 }, locale: 'en',
    shops: change.none ? [] : [{ merchantActorId: MERCHANT, name: 'Peddler', currencyId: 'coin', currencyName: text('Moneta', 'it'), purse: 60, wallet: 1_040,
      stock: [{ itemId: SHOP_POTIONS, definitionId: 'potion', name: text('Potion'), rarity: null, rarityName: null, quantity: 3, unitPrice: 12 },
        { itemId: SHOP_SHIELD, definitionId: 'shield', name: null, rarity: 'rare', rarityName: text('Rare'), quantity: 1, unitPrice: 2_400 }], stockTotal: 2,
      purchases: [{ itemId: SHOP_CLOAK, definitionId: 'cloak', name: text('Mantello', 'it'), rarity: 'rare', rarityName: text('Rare'), quantity: 2, unitPrice: 40 }],
      purchasesTotal: 1, ...change.shop }] };
}

/** Help section of the campaign (P15.3-B); by default the built-in help in English with two topics. */
export function guideBody(change: object = {}): object {
  return { scope: { adventureId: ADVENTURE, campaignId: CAMPAIGN, stateRevision: 2 }, locale: 'en', mode: 'help', answers: 'disabled',
    topics: [{ id: 'topic:time', title: 'Time', text: 'Time passes only when you act.' },
      { id: 'topic:quests', title: 'Quests', text: 'The journal lists your open quests.' }], ...change };
}

/** Reply to a question (P15.3-B); by default nothing matches and nothing is written. */
export function guideReply(change: object = {}): object {
  return { scope: { adventureId: ADVENTURE, campaignId: CAMPAIGN, stateRevision: 2 }, outcome: 'help', answer: null, matches: [], ...change };
}

/** Canonical public receipt projection as the backend writes it. */
export function receipt(revision = 2) {
  return { stateRevision: revision, firstEventSequence: 3, lastEventSequence: 4, commandType: 'USE_ABILITY', elapsedSeconds: 1500,
    turnAdvanced: true, resources: [{ resourceKey: 'vigor', before: 12000, after: 11000 }],
    calculations: [{ path: '/effects/0', kind: 'CHECK', value: true, drawOrdinals: [0] }],
    randomDraws: [{ ordinal: 0, sides: 20, value: 17 }] };
}

/** Operation body as the status endpoint publishes it. */
export function operation(id: string, status: string, version: number, withReceipt = false) {
  return { operationId: id, campaignId: CAMPAIGN, commandType: 'USE_ABILITY', status, baseRevision: 1,
    committedRevision: withReceipt ? 2 : null, operationVersion: version, replayed: false, createdAt: '2026-10-28T00:00:00Z',
    updatedAt: '2026-10-28T00:00:01Z', receipt: withReceipt ? receipt() : null, query: '/q', stream: '/s' };
}

/** The actor who speaks in {@link narratedOperation}; the same public identity the portrait lookup uses. */
export const SPEAKER = '00000000-0000-4000-8000-0000000000d1';

/**
 * Operation body with published narration (P08.5 `presentation`): a narrator passage, one passage spoken by {@link SPEAKER}
 * and, unless `suggestions` is false, three quick replies of the three kinds. It is the scripted narration source of the specs.
 */
export function narratedOperation(id: string, options: { version?: number; revision?: number; suggestions?: boolean; speech?: boolean } = {}) {
  const revision = options.revision ?? 2;
  const base = operation(id, 'DELIVERED', options.version ?? 6, true);
  const passages: unknown[] = [{ messageId: `${id}:p1`, kind: 'NARRATION', speaker: null, text: 'The grove is quiet.', locale: 'en' }];
  if (options.speech !== false) passages.push({ messageId: `${id}:p2`, kind: 'CHARACTER_SPEECH', speaker: { actorId: SPEAKER, name: 'Trail keeper' }, text: 'Will you come with me?', locale: 'en' });
  return { ...base, committedRevision: revision, receipt: { ...receipt(revision) },
    presentation: { mode: 'NARRATED', reason: null, retriesRemaining: 0, narration: { locale: 'en', repaired: false, passages,
      suggestions: options.suggestions === false ? [] : [
        { suggestionId: `${id}:s1`, kind: 'REPLY', label: 'Agree', draftText: 'I will come with you.', actionId: null },
        { suggestionId: `${id}:s2`, kind: 'QUESTION', label: 'Ask about the grove', draftText: 'What do you know about the grove?', actionId: null },
        { suggestionId: `${id}:s3`, kind: 'ACTION', label: 'Look from here', draftText: 'I look at the trail from here.', actionId: null }] } } };
}

/** One SSE frame for an operation message. */
export function frame(id: string, type: string, data: Record<string, unknown>): string {
  return `id: ${id}\nevent: ${type}\ndata: ${JSON.stringify({ campaignId: CAMPAIGN, stateRevision: 2, ...data })}\n\n`;
}

/** Campaign state body; `fallback` marks a source-language starting text. */
export function state(options: { fallback?: boolean; locale?: string; situation?: boolean } = {}) {
  return { scope: { adventureId: ADVENTURE, campaignId: CAMPAIGN, contentRevisionId: OP2, stateRevision: 2 },
    campaign: { campaignId: CAMPAIGN, adventureId: ADVENTURE, contentRevisionId: OP2, title: 'Mara', mode: 'EXPLORATION', stateRevision: 2,
      gameTurn: 3, worldTimeSeconds: 0, eventSequence: 4, updatedAt: '2026-10-28T00:00:00Z', pendingDecisionAvailable: true },
    player: {}, resources: [], inventory: [], abilities: [], knownFacts: [], quests: [],
    startingSituation: options.situation === false ? null : { text: 'Una lanterna brilla.', locale: options.locale ?? 'it', fallback: options.fallback ?? true },
    pendingDecision: null };
}

/**
 * Combat projection body (P12.1) as the backend writes it: round 2 of a fight at the player's own decision, two zones and a
 * blocked tower, a hostile sentry whose defenses the player assessed in round 1, an ally, and one candidate of each family
 * including disabled ones. `verdict` shows the fight decided and waiting for settlement; `none` is the body outside a fight, which
 * with `offers` names the two encounters of {@link offeredEncounters} (P13.2-B). A fight's body always has empty offers. `replies` are
 * its generated replies (P12.4-C.2), see {@link combatReply}.
 */
export function encounterBody(options: { verdict?: boolean; none?: boolean; offer?: boolean; offers?: boolean; replies?: readonly object[] } = {}) {
  const scope = { adventureId: ADVENTURE, campaignId: CAMPAIGN, contentRevisionId: OP2, stateRevision: 2 };
  if (options.none) return { scope, mode: 'EXPLORATION', encounter: null, offers: options.offers ? offeredEncounters() : [], replies: [] };
  const decided = options.verdict === true;
  return { scope, mode: 'ENCOUNTER', offers: [], replies: options.replies ?? [], encounter: {
    encounterId: OP2, templateId: 'gate-fight', phase: decided ? 'OUTCOME_PENDING' : 'AWAITING_ACTION', round: 2, roundCap: 8,
    acting: decided ? null : 'player', actionPoints: decided ? null : 2, actionPointsPerActivation: 3, playerDecision: !decided,
    initiative: [{ rank: 0, participantId: 'player', initiative: 14 }, { rank: 1, participantId: 'sentry', initiative: 9 }, { rank: 2, participantId: 'scout', initiative: 7 }],
    zones: [{ id: 'gate', cover: 'none', obscured: false, capacity: 0 }, { id: 'yard', cover: 'partial', obscured: true, capacity: 2 }, { id: 'tower', cover: 'full', obscured: false, capacity: 1 }],
    edges: [{ from: 'gate', to: 'yard', difficult: false, blocked: false, cost: 1 }, { from: 'yard', to: 'gate', difficult: true, blocked: false, cost: 2 },
      { from: 'yard', to: 'tower', difficult: false, blocked: true, cost: null }, { from: 'tower', to: 'yard', difficult: false, blocked: true, cost: null }],
    escapeZones: ['gate'],
    participants: [
      { participantId: 'player', side: 'player', zone: 'gate', status: 'ACTIVE', effects: [], known: null },
      { participantId: 'sentry', side: 'hostile', zone: 'yard', status: 'ACTIVE', effects: [{ effectId: 'dazed', stacks: 1 }],
        known: { health: 6, healthMax: 10, guard: 3, resistance: 1, armor: 2, round: 1, stateRevision: 2 } },
      { participantId: 'scout', side: 'ally', zone: 'gate', status: 'ACTIVE', effects: [], known: null }],
    player: { health: 14, healthMax: 20, focus: 3, focusMax: 5, guard: 4, resistance: 2, armor: 1, guarding: false, reactionsLeft: 1 },
    objectives: [{ objectiveId: 'clear', kind: 'defeatHostiles', zone: null, participantId: null, rounds: null, status: decided ? 'met' : 'pending' },
      { objectiveId: 'hold', kind: 'survive', zone: null, participantId: null, rounds: 8, status: 'pending' },
      { objectiveId: 'cover', kind: 'protect', zone: null, participantId: 'scout', rounds: null, status: 'pending' }],
    options: decided ? {} : {
      moves: [{ zone: 'yard', cost: 1 }], speech: { remaining: 1, recipients: ['sentry'] },
      actions: [{ actionId: 'plead', kind: 'social', cost: 1, targets: ['sentry'], check: { attribute: 'presence', skill: null, rank: 1 },
        terms: { termsId: 'toll', kind: 'pay', cost: 1 } }],
      strikes: [{ attackId: 'blade', cost: 2, targets: ['sentry'], disabled: null }, { attackId: 'bow', cost: 2, targets: [], disabled: 'NO_AMMUNITION' }],
      guard: { cost: 1, available: true }, useItem: { cost: 1, available: false },
      abilities: [{ abilityId: 'rally', cost: 1, focus: 2, targets: ['player'], maxTargets: 1, disabled: null },
        { abilityId: 'surge', cost: 3, focus: 9, targets: [], maxTargets: 1, disabled: 'FOCUS' }],
      reactions: [{ reactionId: 'parry', policy: { mode: 'healthAtMost', value: 50 } }], reactionsLeft: 1,
      ready: { cost: 1, available: true }, assess: { cost: 1, targets: ['sentry'] }, withdraw: [{ zone: 'gate', cost: 1 }], endActivation: true,
      ...(options.offer ? { offer: { offerId: 'offer-1', actionId: 'plead', recipientId: 'sentry', response: 'OFFERED',
        terms: { termsId: 'toll', kind: 'pay', cost: 1 }, canAccept: true } } : {}) },
    outcome: decided ? { outcome: 'VICTORY', objectiveId: null, objectives: [{ objectiveId: 'clear', status: 'met' }] } : null } };
}

/**
 * Offers outside a fight as the backend writes them (P13.2-B): an ambush that may open with an attack on the raider, with an ally,
 * an escape zone and two stakes, and a parley that cannot be opened by an attack and has neither escape zones nor objectives. Only the
 * ambush says what losing it would bring (P22.12-D).
 */
export function offeredEncounters() {
  return [
    { templateId: 'trail-ambush', playerZone: 'entry',
      participants: [{ participantId: 'raider', side: 'hostile', zone: 'yard' }, { participantId: 'keeper', side: 'ally', zone: 'entry' }],
      escapeZones: ['escape-route'],
      objectives: [{ objectiveId: 'drive-off', kind: 'defeatHostiles', zone: null, participantId: null, rounds: null },
        { objectiveId: 'hold', kind: 'survive', zone: null, participantId: null, rounds: 3 }],
      openingPolicy: 'initiative', openingTargets: ['raider'],
      defeat: { text: { text: 'The raiders strip you and leave you by the road.', locale: 'en' }, place: { text: 'Old Mill', locale: 'en' }, seconds: 5_400,
        risks: [{ name: { text: 'Copper Coin', locale: 'en' }, quantity: 1_200 }],
        debt: { person: 'Old miller', name: { text: 'Sacco', locale: 'it' }, quantity: 3, seconds: 864_000 } } },
    { templateId: 'toll-parley', playerZone: 'gate', participants: [{ participantId: 'smuggler', side: 'hostile', zone: 'booth' }],
      escapeZones: [], objectives: [], openingPolicy: 'forbidden', openingTargets: [], defeat: null },
  ];
}

/** Identity of the plan in {@link planBody}. */
export const PLAN = '00000000-0000-4000-8000-0000000000b1';
/** Preparation of a fight (P13.2-C.6) in one state; `ready` prepares the first offered encounter with one opponent moved. */
export function planBody(state: string, change: object = {}): Record<string, any> {
  const offer = { ...offeredEncounters()[0], participants: [{ participantId: 'raider', side: 'hostile', zone: 'gate' }], openingTargets: [], defeat: null };
  return { scope: { adventureId: ADVENTURE, campaignId: CAMPAIGN, stateRevision: 2 }, capability: 'enabled', state,
    planId: state === 'ready' ? PLAN : null, offer: state === 'ready' ? offer : null, ...change };
}

/** One generated reply of the sentry (P12.4-C.2) to the step whose last event is `sequence`; without `change` it is still pending. */
export function combatReply(sequence: number, change: object = {}): object {
  return { sequence, participantId: 'sentry', name: 'sentry', state: 'pending', locale: null, speech: null, narration: null, ...change };
}

/** Resume card body (P09.5); `paused` adds a missing-content diagnosis, `awaiting` one owed narration, `fight` an active encounter. */
export function resumeCard(options: { paused?: boolean; awaiting?: boolean; decision?: string; fight?: boolean } = {}) {
  return { scope: { adventureId: ADVENTURE, campaignId: CAMPAIGN, contentRevisionId: OP2, stateRevision: 2 },
    title: 'Mara', mode: 'EXPLORATION', gameTurn: 3, worldTimeSeconds: 0,
    location: { id: 'trailhead', name: 'Lantern Shelter', nameLocale: 'en', nameFallback: false },
    presentActors: [{ actorId: OP1, name: 'Warden' }],
    resources: [{ key: 'vigor', minimum: 0, current: 11000, maximum: 12000 }],
    encounter: options.fight ? { encounterId: OP2, templateId: 'gate-fight', phase: 'AWAITING_ACTION', round: 2, acting: 'player', actionPoints: 2,
      playerDecision: true, speechRemaining: 1, offer: null, outcome: null } : null,
    pendingDecision: options.decision ?? 'FREE_INPUT',
    awaitingNarrationTotal: options.awaiting ? 1 : 0,
    awaitingNarration: options.awaiting ? [{ operationId: OP1, commandType: 'USE_ABILITY', status: 'COMMITTED_NARRATION_PENDING',
      committedRevision: 2, receipt: receipt(), narration: { mode: 'RECEIPT', reason: 'NARRATION_UNAVAILABLE', retriesRemaining: 3 } }] : [],
    dependencies: options.paused
      ? { status: 'MISSING', mutationPaused: true, issues: [{ code: 'DEPENDENCY_MISSING', packId: 'sample:lanterns', packVersion: '1.0.0' }] }
      : { status: 'AVAILABLE', mutationPaused: false, issues: [] },
    continuity: { checkpoint: 'VALID', publicSummary: 'NONE' } };
}

/**
 * Panels body (P10.5) shaped as the backend writes it: a clock at day 2, one attribute changed by a
 * condition, worn equipment, an active quest with a satisfied and an open objective, a rumor, a promise
 * and two journal events. `contentAvailable: false` removes every pack name. `growth` and `loot` (P13.6-F) add the members only
 * content that declares them has: five choices of which two can be bought, and one lot of an opponent.
 */
export function panelsBody(options: { contentAvailable?: boolean; nextBefore?: number | null; fallback?: boolean; growth?: boolean; loot?: boolean } = {}) {
  const named = options.contentAvailable !== false;
  const text = (value: string, locale = 'en') => (named ? { text: value, locale, fallback: options.fallback ?? false } : null);
  return { scope: { adventureId: ADVENTURE, campaignId: CAMPAIGN, contentRevisionId: OP2, stateRevision: 2 }, locale: 'en',
    contentAvailable: named, clock: { seconds: 90_000 + 3_660, day: 2, hour: 2, minute: 1, second: 0 },
    character: { actorId: OP1, name: 'Mara', role: 'Surveyor', location: { id: 'trailhead', name: text('Lantern Shelter') },
      attributes: [{ key: 'awareness', name: text('Awareness'), base: 3, effective: 1 }, { key: 'might', name: text('Might'), base: 2, effective: 2 }],
      skills: [{ key: 'fieldwork', name: text('Trailcraft'), rank: 2 }], derived: [{ key: 'guard', value: 5 }] },
    resources: [{ key: 'vigor', name: text('Vigor'), minimum: 0, current: 6, maximum: 8 }],
    conditions: [{ id: 'dazed', name: text('Dazed'), stacks: 1, remainingRounds: 3 }],
    abilities: [{ id: 'steady', name: text('Catch Breath'), rank: 1 }],
    inventory: [{ itemId: OP1, definitionId: 'sword', name: text('Sword'), quantity: 1, rarity: 'ordinary', rarityName: text('Ordinary'), wornIn: 'main-hand' },
      { itemId: OP2, definitionId: 'coin', name: text('Coin'), quantity: 10, rarity: null, rarityName: null, wornIn: null }],
    equipment: [{ itemId: OP1, definitionId: 'sword', name: text('Sword'), slot: 'main-hand', hands: 1 }],
    quests: [{ id: 'survey', name: text('Find the Waystone'), summary: text('Visit the grove.'), status: 'active', updatedRevision: 1,
      objectives: [{ id: 'reach', description: text('Reach the grove.'), optional: false, satisfied: true },
        { id: 'provisions', description: text('Carry two potions.'), optional: true, satisfied: false }], outcome: null },
    { id: 'gate', name: text('Light the Gate'), summary: text('Bring oil to the gate lamp.'), status: 'completed', updatedRevision: 2,
      objectives: [], outcome: { id: 'lit', kind: 'success', description: null, rewards: [{ itemId: 'coin', name: text('Coin'), quantity: 5 }] } }],
    knowledge: { discoveriesTotal: 1, discoveries: [{ claimId: OP1, stance: 'RUMORED', acquisition: 'TOLD', informant: 'Warden', statement: 'The warden hides a key.',
      statementLocale: 'en', learnedRevision: 1, learnedWorldTime: 60 }],
      promisesTotal: 1, promises: [{ commitmentId: OP2, kind: 'PROMISE', direction: 'YOU_OWE', debtor: 'Mara', creditor: 'Warden',
        terms: 'Guard the gate.', termsLocale: 'en', dueWorldTime: 100_000, overdue: false, madeRevision: 1, keptBy: 'quest', questId: 'survey' }] },
    bonds: !named ? [] : [{ actorId: NEIGHBOUR, name: 'Ines', companion: true, stage: { text: 'Amici di viaggio', locale: 'it', fallback: true }, strained: true, romance: null,
      reasons: [{ cause: 'promise-broken', effect: 'worse', questId: null, questName: null, clock: { seconds: 90_000, day: 2, hour: 1, minute: 0, second: 0 } },
        { cause: 'quest-ended', effect: 'better', questId: 'gate', questName: text('Light the Gate'), clock: { seconds: 60, day: 1, hour: 0, minute: 1, second: 0 } }],
      tastes: [{ itemId: 'coin', name: text('Coin'), taste: 'disliked' }, { itemId: 'far:pack#pear', name: null, taste: 'loved' }] }],
    journal: { entries: [{ sequence: 4, type: 'ACTOR_MOVED', stateRevision: 2, clock: { seconds: 90_000, day: 2, hour: 1, minute: 0, second: 0 },
      statement: 'Mara moved from Quiet Grove to Lantern Shelter.' },
    { sequence: 3, type: 'TIME_PASSED', stateRevision: 1, clock: { seconds: 60, day: 1, hour: 0, minute: 1, second: 0 },
      statement: 'Waiting: 60 seconds pass.' }], nextBefore: options.nextBefore === undefined ? null : options.nextBefore },
    ...(options.growth ? { advancement: { level: 5, maxLevel: 6, experience: 1_250, levelStart: 1_000, nextLevel: 1_500, trainingPoints: 3, attributePoints: 0,
      choices: [
        { kind: 'attribute', id: 'might', name: text('Might'), from: 2, to: 3, trainingCost: 0, attributeCost: 1, refusal: 'NO_ATTRIBUTE_POINT', needs: [] },
        { kind: 'skill', id: 'fieldwork', name: text('Trailcraft', 'it'), from: 2, to: 3, trainingCost: 3, attributeCost: 0, refusal: null, needs: [] },
        { kind: 'skill', id: 'lore', name: null, from: 4, to: 5, trainingCost: 5, attributeCost: 0, refusal: 'RANK_CAP', needs: [] },
        { kind: 'ability', id: 'rally', name: text('Rally'), from: 0, to: 1, trainingCost: 2, attributeCost: 0, refusal: null,
          needs: [{ kind: 'skill', id: 'fieldwork', name: text('Trailcraft'), rank: 2, met: true }] },
        { kind: 'ability', id: 'surge', name: text('Surge'), from: 0, to: 1, trainingCost: 2, attributeCost: 0, refusal: 'PREREQUISITE_MISSING',
          needs: [{ kind: 'skill', id: 'fieldwork', name: text('Trailcraft'), rank: 4, met: false },
            { kind: 'ability', id: 'rally', name: text('Rally'), rank: 1, met: false }] }] } } : {}),
    ...(options.loot ? { loot: [{ encounterId: OP2, lotId: 'raider-coins', holder: text('Raider'), definitionId: 'coin', name: text('Coin'), quantity: 1_200 }] } : {}) };
}

/** The player in {@link actionListing}. */
export const PLAYER = '00000000-0000-4000-8000-0000000000e1';
/** A second person in {@link actionListing}, beside {@link SPEAKER}. */
export const NEIGHBOUR = '00000000-0000-4000-8000-0000000000d2';
/** Held stacks of {@link actionListing}: three potions, a worn cloak and a blocked lamp. */
export const POTIONS = '00000000-0000-4000-8000-0000000000f1';
export const CLOAK = '00000000-0000-4000-8000-0000000000f2';
export const LAMP = '00000000-0000-4000-8000-0000000000f3';
/** Open promises of {@link actionListing}: one of the player on their word, one to come back, and one of the second person. */
export const VOW = '00000000-0000-4000-8000-0000000000c1';
export const RETURN_VOW = '00000000-0000-4000-8000-0000000000c2';
export const THEIR_VOW = '00000000-0000-4000-8000-0000000000c3';

/**
 * Body of `GET …/actions` (P08.8) as the backend writes it, at the revision of {@link state}: two people with a question each, two places, abilities of
 * each target policy (one from a dependency pack without a public name, one unaffordable), items to use, wear and give, one quest
 * for each step, a rest, and the promises that can be made to each person and ended with them. `overrides` replaces top-level members.
 */
export function actionListing(overrides: Record<string, unknown> = {}, stateRevision = 2) {
  const text = (value: string) => ({ text: value, locale: 'en', fallback: false });
  return { scope: { adventureId: ADVENTURE, campaignId: CAMPAIGN, contentRevisionId: OP2, stateRevision }, locale: 'en', available: true, reason: null,
    interpretation: 'disabled', self: { actorId: PLAYER, name: 'Mara' },
    destinations: [{ destinationId: 'grove', name: text('Quiet Grove'), travelSeconds: 5_400 }, { destinationId: 'far:pack#dock', name: null, travelSeconds: 0 }],
    people: [{ actorId: SPEAKER, name: 'Trail keeper' }, { actorId: NEIGHBOUR, name: 'Ines' }],
    topics: [{ actorId: NEIGHBOUR, topicId: 'other-way', ask: text('Is there another way?'), deepens: false },
      { actorId: SPEAKER, topicId: 'stones', ask: { text: 'Chi ha spostato le pietre?', locale: 'it', fallback: true }, deepens: false }],
    pledges: [{ actorId: SPEAKER, comingBack: false, quests: [], maxSeconds: 7_200 }, { actorId: NEIGHBOUR, comingBack: true, quests: ['survey', 'gate'], maxSeconds: 2_592_000 }],
    promises: [{ commitmentId: VOW, actorId: SPEAKER, owed: true, words: 'Darò da mangiare al cane.', locale: 'it', keepable: true, debt: false },
      { commitmentId: RETURN_VOW, actorId: SPEAKER, owed: true, words: 'I will come back.', locale: 'en', keepable: false, debt: false },
      { commitmentId: THEIR_VOW, actorId: NEIGHBOUR, owed: false, words: 'I will mend the bridge.', locale: 'en', keepable: false, debt: false }],
    abilities: [
      { abilityId: 'steady', name: text('Catch Breath'), targetPolicy: 'self', maxTargets: 1, costs: [{ resourceKey: 'vigor', amount: 2 }], blocked: null },
      { abilityId: 'far:pack#mend', name: null, targetPolicy: 'multiple', maxTargets: 2, costs: [], blocked: null },
      { abilityId: 'surge', name: text('Surge'), targetPolicy: 'single', maxTargets: 1, costs: [{ resourceKey: 'vigor', amount: 9 }], blocked: 'COMMAND_RESOURCE_INSUFFICIENT' }],
    items: [
      { itemId: POTIONS, definitionId: 'potion', name: text('Potion'), quantity: 3, worn: false, use: { targetPolicy: 'single', maxTargets: 1, consumes: true, blocked: null }, wear: null, giveable: true },
      { itemId: CLOAK, definitionId: 'cloak', name: text('Cloak'), quantity: 1, worn: true, use: null, wear: { blocked: null }, giveable: false },
      { itemId: LAMP, definitionId: 'lamp', name: text('Lamp'), quantity: 1, worn: false, use: null, wear: { blocked: 'COMMAND_EQUIPMENT_ILLEGAL' }, giveable: true }],
    quests: [{ questId: 'survey', name: text('Find the Waystone'), step: 'suspend' }, { questId: 'gate', name: text('Light the Gate'), step: 'accept' },
      { questId: 'oil', name: text('Bring Oil'), step: 'resume' }],
    rests: [{ restId: 'camp', name: text('Camp'), seconds: 28_800, interruptionPercent: 25, restores: [{ resourceKey: 'vigor', amount: 4 }] }],
    meetings: [], contests: [], activities: [],
    wait: { maxSeconds: 3_600 }, romance: null, moment: null, ...overrides };
}

/** An interpretation of the player's words (P08.8-E) in one status; `proposed` proposes the journey to the grove unless `change` says otherwise. */
export function interpretation(requestId: string, status: string, change: object = {}): object {
  return { requestId, campaignId: CAMPAIGN, baseRevision: 2, status, reason: null,
    command: status === 'proposed' ? { commandType: 'MOVE', payload: { destinationId: 'grove' } } : null,
    clarification: status === 'clarification' ? { question: 'Where do you go?', readings: [{ readingId: 'go', label: 'To the grove' }, { readingId: 'stay', label: 'Nowhere' }] } : null,
    locale: 'en', ...change };
}

/** The story memory (P22.13-D) as an installation answers that offers it, before the player turned it on. */
export function storyMemoryBody(change: object = {}): object {
  return { scope: { adventureId: ADVENTURE, campaignId: CAMPAIGN }, offered: true, on: false, attempts: { used: 0, limit: 40 }, ...change };
}

/** Scriptable fake server for the campaign endpoints. */
export class CampaignServer {
  readonly calls: string[] = [];
  streams: string[][] = [];
  operations = new Map<string, unknown>();
  stateBody: unknown = state();
  resumeBody: unknown = resumeCard();
  panelsBody: unknown = panelsBody();
  encounterBody: unknown = encounterBody({ none: true });
  /** Artwork listing (P17.1-B); empty by default, as for a campaign without registered images. */
  artworkBody: unknown = { scope: { adventureId: ADVENTURE, campaignId: CAMPAIGN }, artwork: [] };
  /** Music listing (P17.2-D); no policy and no track by default, as for a pack that declares no music. */
  musicBody: unknown = { scope: { adventureId: ADVENTURE, campaignId: CAMPAIGN }, policy: null, tracks: [] };
  /** Journal pages served for `before=` requests, keyed by cursor. */
  olderPages = new Map<number, unknown>();
  failStream = 0;
  statusCode = 200;
  errorCode = '';
  /** Commands received (P12.2-A) with their CSRF header and decoded body, in order. */
  readonly commands: { readonly csrf: string | undefined; readonly body: Record<string, any> }[] = [];
  /** Reply to a command; the default is a committed operation. Throwing a TypeError models a lost reply, a pending promise a slow one. */
  commandReply: () => Response | Promise<Response> = () => json(operation(OP1, 'COMMITTED', 1, true), 202);
  /** While set, state reads wait for it, so a test can render the page between a commit and its re-read. */
  stateHold: Promise<void> | null = null;
  /** While set, resume cards wait for it, so a test can render the page when it knows a new revision but not yet whether a fight is on. */
  resumeHold: Promise<void> | null = null;
  /**
   * Runtime artwork listing (P17.6-C), called on every read so a test can change it between polls; null answers 404, as for a
   * server without the route, which leaves every earlier screen test unchanged.
   */
  imageRequestsBody: (() => unknown) | null = null;
  /**
   * List of possible actions (P08.8), called on every read; null answers 404, as for a server without the route, so screen tests
   * that do not concern it see only the sentence that nothing can be listed.
   */
  actionsBody: (() => unknown) | null = null;
  /**
   * Replies of the in-game book (P22.9) by the address after `/book/`; null answers 404, as for a page of something the character does
   * not know. A thrown TypeError models a lost reply, a pending promise a slow one.
   */
  bookBody: ((address: string) => unknown) | null = null;
  /** What was written about pages of the book (P22.9-C): the address after `/book/` without its scope, the CSRF header and the decoded body, in order. */
  readonly bookWrites: { readonly address: string; readonly csrf: string | undefined; readonly body: Record<string, any> }[] = [];
  /** Reply to such a write; the default stores a mark as it was asked for. Throwing a TypeError models a lost reply. */
  bookReply: (address: string, body: Record<string, any>) => Response | Promise<Response> = (address, body) => json(address.endsWith('/opened') ? { seen: body['revision'] }
    : { pinned: body['pinned'], note: body['note'], shared: body['shared'], version: body['version'] + 1 });
  /** What the player allowed in matters of love (P22.7-D) with the CSRF header and the decoded body, in order. */
  readonly romanceWrites: { readonly csrf: string | undefined; readonly body: Record<string, any> }[] = [];
  /** Reply to such a write; throwing a TypeError models a lost reply. */
  romanceReply: () => Response | Promise<Response> = () => new Response(null, { status: 204 });
  /** Story memory (P22.13-D), called on every read; null answers 404, as for a server without the route, so other screen tests see none. */
  storyMemoryBody: (() => unknown) | null = null;
  /** Choices about it with the CSRF header and the decoded body, in order. */
  readonly storyMemoryWrites: { readonly csrf: string | undefined; readonly body: Record<string, any> }[] = [];
  /** Reply to such a choice; throwing a TypeError models a lost reply, a pending promise a slow one. */
  storyMemoryReply: (body: Record<string, any>) => Response | Promise<Response> = (body) => json(storyMemoryBody({ on: body['on'] }));
  /** Image requests received (P17.6-C) with their CSRF header and decoded body, in order. */
  readonly imageAsks: { readonly csrf: string | undefined; readonly body: Record<string, any> }[] = [];
  /** Reply to an image request; throwing a TypeError models a lost reply. */
  imageReply: () => Response = () => json({ code: 'ARTWORK_SUBJECT_UNAVAILABLE' }, 404);
  /** Help section (P15.3-B); null answers 404, as for a server without the route, so other screen tests see no help. */
  guideBody: unknown = null;
  /** Questions received (P15.3-B) with their CSRF header and decoded body, in order. */
  readonly guideAsks: { readonly csrf: string | undefined; readonly body: Record<string, any> }[] = [];
  /** Reply to a question; throwing a TypeError models a lost reply. */
  guideReply: () => Response | Promise<Response> = () => json({ code: 'CAMPAIGN_SCOPE_UNAVAILABLE' }, 404);
  /** Requests to interpret words (P08.8-F) with their CSRF header and decoded body, in order. */
  readonly interpretations: { readonly csrf: string | undefined; readonly body: Record<string, any> }[] = [];
  /** Reply to such a request; throwing a TypeError models a lost reply. */
  interpretationReply: (body: Record<string, any>) => Response | Promise<Response> = (body) => json(interpretation(body['requestId'], 'pending'), 202);
  /** What a read of an interpretation finds, called on every read; a thrown TypeError models a lost reply. */
  interpretationBody: (requestId: string) => object = (requestId) => interpretation(requestId, 'proposed');
  /** Identities of the interpretations the player stopped. */
  readonly interpretationStops: string[] = [];
  /** Shops (P17.1-D.5), called on every read so a test can change them after a purchase; null answers 404, as without the route. */
  shopsBody: (() => unknown) | null = null;
  /** Preparation of a fight (P13.2-C.7), called on every read; null answers 404, as for a server without the route. */
  planBody: (() => unknown) | null = null;
  /** Asks for a preparation received, as their decoded bodies in order. */
  readonly planAsks: unknown[] = [];
  /** Reply to such an ask; throwing a TypeError models a lost reply. */
  planReply: () => Response = () => json(planBody('preparing'), 202);

  readonly fetch = (input: RequestInfo | URL, init?: RequestInit): Promise<Response> => {
    const url = String(input);
    this.calls.push(url);
    if (url === '/api/v1/session') return Promise.resolve(json({ csrfToken: 'token' }));
    if (init?.method === 'POST' && url.includes('/commands?')) {
      this.commands.push({ csrf: (init.headers as Record<string, string> | undefined)?.['X-CSRF-Token'], body: JSON.parse(String(init.body)) });
      try { return Promise.resolve(this.commandReply()); } catch (error) { return Promise.reject(error); }
    }
    // Saved-library endpoints the surrounding screen needs to select this playthrough.
    if (url === `/api/v1/adventures/${ADVENTURE}`) {
      return Promise.resolve(json({ adventureId: ADVENTURE, title: 'The Lantern', genre: 'Fantasy', sourceLocale: 'it', metadataRevision: 0,
        createdAt: '2026-10-28T00:00:00Z', updatedAt: '2026-10-28T00:00:00Z' }));
    }
    if (url.startsWith('/api/v1/campaigns?')) return Promise.resolve(json({ campaigns: [(state() as { campaign: unknown }).campaign], nextAfter: null }));
    if (this.errorCode) return Promise.resolve(json({ code: this.errorCode }, this.statusCode));
    if (url.includes('/state?')) return (this.stateHold ?? Promise.resolve()).then(() => json(this.stateBody));
    if (url.includes('/resume?')) return (this.resumeHold ?? Promise.resolve()).then(() => json(this.resumeBody));
    if (url.includes('/actions?')) {
      return Promise.resolve(this.actionsBody === null ? json({ code: 'CAMPAIGN_SCOPE_UNAVAILABLE' }, 404) : json(this.actionsBody()));
    }
    if (url.includes('/romance?')) {
      this.romanceWrites.push({ csrf: (init?.headers as Record<string, string> | undefined)?.['X-CSRF-Token'], body: JSON.parse(String(init?.body)) });
      return Promise.resolve().then(() => this.romanceReply());
    }
    if (url.includes('/story-memory?')) {
      if (init?.method === 'POST') {
        const body = JSON.parse(String(init.body));
        this.storyMemoryWrites.push({ csrf: (init.headers as Record<string, string> | undefined)?.['X-CSRF-Token'], body });
        return Promise.resolve().then(() => this.storyMemoryReply(body));
      }
      return Promise.resolve(this.storyMemoryBody === null ? json({ code: 'CAMPAIGN_SCOPE_UNAVAILABLE' }, 404) : json(this.storyMemoryBody()));
    }
    if (url.includes('/book/')) {
      if (init?.method === 'POST') {
        const address = url.slice(url.indexOf('/book/') + 6, url.indexOf('?'));
        const body = JSON.parse(String(init.body));
        this.bookWrites.push({ address, csrf: (init.headers as Record<string, string> | undefined)?.['X-CSRF-Token'], body });
        return Promise.resolve().then(() => this.bookReply(address, body));
      }
      return Promise.resolve().then(async () => {
        const body = await this.bookBody?.(url.slice(url.indexOf('/book/') + 6)) ?? null;
        return body === null ? json({ code: 'BOOK_PAGE_UNAVAILABLE' }, 404) : json(body);
      });
    }
    if (url.includes('/encounter/plan?')) {
      if (init?.method === 'POST') {
        this.planAsks.push(JSON.parse(String(init.body)));
        try { return Promise.resolve(this.planReply()); } catch (error) { return Promise.reject(error); }
      }
      return Promise.resolve(this.planBody === null ? json({ code: 'CAMPAIGN_SCOPE_UNAVAILABLE' }, 404) : json(this.planBody()));
    }
    const interpreted = /\/interpretations(?:\/([0-9a-f-]{36})(\/cancel)?)?\?/.exec(url);
    if (interpreted) {
      try {
        if (interpreted[2] !== undefined) {
          this.interpretationStops.push(interpreted[1]);
          return Promise.resolve(json(interpretation(interpreted[1], 'cancelled')));
        }
        if (interpreted[1] !== undefined) return Promise.resolve(json(this.interpretationBody(interpreted[1])));
        const body = JSON.parse(String(init?.body));
        this.interpretations.push({ csrf: (init?.headers as Record<string, string> | undefined)?.['X-CSRF-Token'], body });
        return Promise.resolve(this.interpretationReply(body));
      } catch (error) { return Promise.reject(error); }
    }
    if (url.includes('/shops?')) {
      return Promise.resolve(this.shopsBody === null ? json({ code: 'CAMPAIGN_SCOPE_UNAVAILABLE' }, 404) : json(this.shopsBody()));
    }
    if (url.includes('/encounter?')) return Promise.resolve(json(this.encounterBody));
    if (url.includes('/panels?')) {
      const before = /[?&]before=(\d+)/.exec(url);
      return Promise.resolve(json(before ? this.olderPages.get(Number(before[1])) ?? { code: 'CAMPAIGN_SCOPE_UNAVAILABLE' } : this.panelsBody));
    }
    if (url.includes('/artwork/requests?')) {
      if (init?.method === 'POST') {
        this.imageAsks.push({ csrf: (init.headers as Record<string, string> | undefined)?.['X-CSRF-Token'], body: JSON.parse(String(init.body)) });
        try { return Promise.resolve(this.imageReply()); } catch (error) { return Promise.reject(error); }
      }
      return Promise.resolve(this.imageRequestsBody === null ? json({ code: 'ARTWORK_SUBJECT_UNAVAILABLE' }, 404) : json(this.imageRequestsBody()));
    }
    if (url.includes('/guide?')) {
      if (init?.method === 'POST') {
        this.guideAsks.push({ csrf: (init.headers as Record<string, string> | undefined)?.['X-CSRF-Token'], body: JSON.parse(String(init.body)) });
        try { return Promise.resolve(this.guideReply()); } catch (error) { return Promise.reject(error); }
      }
      return Promise.resolve(this.guideBody === null ? json({ code: 'CAMPAIGN_SCOPE_UNAVAILABLE' }, 404) : json(this.guideBody));
    }
    if (url.includes('/artwork?')) return Promise.resolve(json(this.artworkBody));
    if (url.includes('/music?')) return Promise.resolve(json(this.musicBody));
    const op = /\/operations\/([0-9a-f-]{36})\?/.exec(url);
    if (op) {
      const view = this.operations.get(op[1]);
      return Promise.resolve(view ? json(view) : json({ code: 'COMMAND_SCOPE_UNAVAILABLE' }, 404));
    }
    if (url.includes('/stream?')) {
      if (this.failStream > 0) { this.failStream--; return Promise.reject(new TypeError('network')); }
      const frames = this.streams.shift();
      // An exhausted script behaves like a held long poll that ended without messages.
      const encoder = new TextEncoder();
      const body = new ReadableStream<Uint8Array>({ start(controller) { for (const chunk of frames ?? []) controller.enqueue(encoder.encode(chunk)); controller.close(); } });
      return Promise.resolve(new Response(body, { status: 200, headers: { 'Content-Type': 'text/event-stream;charset=UTF-8' } }));
    }
    return Promise.resolve(json({ code: 'COMMAND_SCOPE_UNAVAILABLE' }, 404));
  };
}
