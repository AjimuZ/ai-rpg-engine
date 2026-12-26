/**
 * The exploration actions a player can choose from the server's list (P08.8-C): what one choice names, who it can still be aimed at,
 * and the one command it becomes.
 *
 * Everything here is pure and total. A choice the shown list does not offer, or one that is blocked or incomplete, yields a refusal
 * and no command, so nothing leaves the page for it. The server decides legality and every effect again; this module only keeps the
 * page from sending what the list already rules out.
 */
import { ActionContest, ActionContestStep, ActionListing, ActionMeeting, ActionPerson, ActionPledge, ActionUse, QuestStep } from './campaign-actions-protocol';
import { PromiseCondition, RomanceStep } from './campaign-protocol';
import { ReplyRefusal, speakCommand } from './campaign-story-model';
import { TacticalCommand } from './combat-actions';

/** One action with everything the player has chosen for it so far. */
export type ActionChoice =
  | { readonly kind: 'say'; readonly recipientActorId: string; readonly text: string }
  /** A question of the pack; `text` is the question as it was listed, which the player says. */
  | { readonly kind: 'ask'; readonly recipientActorId: string; readonly topicId: string; readonly text: string }
  /**
   * The player's own words as a promise. `questId` names the quest that keeps it and is null for the other conditions; `seconds` is the
   * time it has to be kept in, or null for a promise without one.
   */
  | { readonly kind: 'promise'; readonly recipientActorId: string; readonly text: string; readonly kept: PromiseCondition; readonly questId: string | null;
    readonly seconds: number | null }
  /** Say that an open promise is kept. */
  | { readonly kind: 'keep'; readonly commitmentId: string }
  /** End an open promise by agreement, whoever owes it. */
  | { readonly kind: 'release'; readonly commitmentId: string }
  /** Ask somebody to meet the player at a place, in one part of one day of the listed times; the person answers by the rules of the pack. */
  | { readonly kind: 'meet'; readonly personActorId: string; readonly locationId: string; readonly day: number; readonly partOfDay: string }
  /** One step to win somebody over; how it goes is rolled, or certain for something the person wants. */
  | { readonly kind: 'contest'; readonly personActorId: string; readonly contestId: string; readonly stepId: string }
  /** Ask somebody for the next step of a romance, or tell them that one is over; the person answers a question by the rules of the pack. */
  | { readonly kind: 'court'; readonly personActorId: string; readonly step: RomanceStep }
  | { readonly kind: 'part'; readonly personActorId: string }
  | { readonly kind: 'travel'; readonly destinationId: string }
  | { readonly kind: 'quest'; readonly questId: string; readonly step: QuestStep }
  | { readonly kind: 'ability'; readonly abilityId: string; readonly targetActorIds: readonly string[] }
  | { readonly kind: 'use'; readonly itemId: string; readonly targetActorIds: readonly string[] }
  /** Put a held item on, or take a worn one off when `on` is false. */
  | { readonly kind: 'wear'; readonly itemId: string; readonly on: boolean }
  /** `recipientActorId` is null while the player has chosen nobody. */
  | { readonly kind: 'give'; readonly itemId: string; readonly recipientActorId: string | null; readonly quantity: number }
  | { readonly kind: 'rest'; readonly restId: string }
  | { readonly kind: 'activity'; readonly activityId: string }
  /** What the player decides in the moment that waits for it. */
  | { readonly kind: 'decide'; readonly momentId: string; readonly choiceId: string }
  | { readonly kind: 'wait'; readonly seconds: number };

/** Waiting times offered, in seconds; only those within the list's limit are shown. */
export const WAIT_CHOICES = [600, 1_800, 3_600, 14_400, 28_800] as const;
/** Times a promise can set, in seconds; only those within the pledge's limit are shown. */
export const PROMISE_TIMES = [3_600, 14_400, 86_400, 259_200, 604_800, 2_592_000] as const;
/** Longest wording of a promise and shortest time it can set (docs/07, "P22.5-C promises"). */
export const MAX_PROMISE_TEXT = 500;
const MIN_PROMISE_SECONDS = 60;
/** Most units one gift can move (docs/07, typed `TRANSFER_ITEM`). */
export const MAX_GIFT = 9_999;

/**
 * Why a choice is not a command: it is not offered (`NOT_LISTED`), the player still has to choose who (`NEEDS_TARGET`) or how many
 * (`NEEDS_QUANTITY`), or the words cannot be sent or are too many for a promise.
 */
export type ActionRefusal = 'NOT_LISTED' | 'NEEDS_TARGET' | 'NEEDS_QUANTITY' | 'PROMISE_TOO_LONG' | ReplyRefusal;
export type ActionResolution =
  | { readonly ok: true; readonly command: TacticalCommand }
  | { readonly ok: false; readonly refusal: ActionRefusal };

/** Who a choice can be aimed at: one person, or up to `maximum` when `many`. */
export interface ActionTargets { readonly many: boolean; readonly maximum: number; readonly candidates: readonly ActionPerson[] }

/** Stable identity of the listed row a choice came from; it does not change while the player completes the choice. */
export function rowKey(choice: ActionChoice): string {
  switch (choice.kind) {
    case 'say': return `say:${choice.recipientActorId}`;
    case 'ask': return `ask:${choice.recipientActorId}:${choice.topicId}`;
    case 'promise': return `promise:${choice.recipientActorId}`;
    case 'keep': return `keep:${choice.commitmentId}`;
    case 'release': return `release:${choice.commitmentId}`;
    case 'meet': return `meet:${choice.personActorId}:${choice.locationId}`;
    case 'contest': return `contest:${choice.personActorId}:${encodeURIComponent(choice.contestId)}:${choice.stepId}`;
    case 'court': return `court:${choice.personActorId}`;
    case 'part': return `part:${choice.personActorId}`;
    case 'travel': return `travel:${choice.destinationId}`;
    case 'quest': return `quest:${choice.questId}`;
    case 'ability': return `ability:${choice.abilityId}`;
    case 'use': return `use:${choice.itemId}`;
    case 'wear': return `wear:${choice.itemId}`;
    case 'give': return `give:${choice.itemId}`;
    case 'rest': return `rest:${choice.restId}`;
    case 'activity': return `activity:${choice.activityId}`;
    // The moment is a content ID and may contain the separator, so it is encoded before the choice follows it.
    case 'decide': return `decide:${encodeURIComponent(choice.momentId)}:${choice.choiceId}`;
    case 'wait': return `wait:${choice.seconds}`;
  }
}

/** Identity of words to one person, the same for the page's Send button and for the list of actions. */
export function speechKey(recipientActorId: string, text: string): string { return `speak:${recipientActorId}:${text}`; }

/**
 * Stable identity of the complete choice, under which a lost request is repeated.
 *
 * Equal keys always give the same command. Speech has the key of the page's Send button ({@link speechKey}), so a lost Send and the
 * same words chosen here share one request and cannot be spoken twice; every other key differs from the keys of the combat panel.
 */
export function requestKey(choice: ActionChoice): string {
  switch (choice.kind) {
    case 'say': return speechKey(choice.recipientActorId, choice.text);
    // A content ID may contain the separator, so it is encoded before the player's words follow it.
    case 'ask': return `ask:${choice.recipientActorId}:${encodeURIComponent(choice.topicId)}:${choice.text}`;
    case 'promise': return `${rowKey(choice)}:${choice.kept}:${choice.seconds ?? ''}:${encodeURIComponent(choice.questId ?? '')}:${choice.text}`;
    // As above: the place is a content ID too.
    case 'meet': return `meet:${choice.personActorId}:${encodeURIComponent(choice.locationId)}:${choice.day}:${choice.partOfDay}`;
    case 'court':
    case 'quest': return `${rowKey(choice)}:${choice.step}`;
    case 'ability': return `use-ability:${choice.abilityId}:${choice.targetActorIds.join(',')}`;
    case 'use': return `${rowKey(choice)}:${choice.targetActorIds.join(',')}`;
    case 'wear': return `${rowKey(choice)}:${choice.on}`;
    case 'give': return `${rowKey(choice)}:${choice.recipientActorId ?? ''}:${choice.quantity}`;
    default: return rowKey(choice);
  }
}

/** The targets a use starts with: the player when nobody else is here, else none, so the player chooses. */
export function firstTargets(use: ActionUse, listing: ActionListing): readonly string[] {
  return use.targetPolicy !== 'self' && listing.people.length === 0 && listing.self !== null ? [listing.self.actorId] : [];
}

/** The recipient a gift starts with: the only person here, or nobody when there is a choice to make. */
export function firstRecipient(listing: ActionListing): string | null {
  return listing.people.length === 1 ? listing.people[0].actorId : null;
}

/** What the person of a choice can be promised, or undefined when the choice is no promise or they can be promised nothing now. */
export function pledgeOf(listing: ActionListing, choice: ActionChoice): ActionPledge | undefined {
  return choice.kind === 'promise' ? listing.pledges.find((pledge) => pledge.actorId === choice.recipientActorId) : undefined;
}

/** The listed place of a meeting, or undefined when the choice is no meeting or it is not offered now. */
export function meetingOf(listing: ActionListing, choice: ActionChoice): ActionMeeting | undefined {
  return choice.kind === 'meet' ? listing.meetings.find((known) => known.actorId === choice.personActorId && known.locationId === choice.locationId) : undefined;
}

/** The listed contest of a step with the step itself, or undefined when the choice is no such step or it is not offered now. */
export function contestOf(listing: ActionListing, choice: ActionChoice): { readonly contest: ActionContest; readonly step: ActionContestStep } | undefined {
  if (choice.kind !== 'contest') return undefined;
  const contest = listing.contests.find((known) => known.actorId === choice.personActorId && known.contestId === choice.contestId);
  const step = contest?.steps.find((known) => known.stepId === choice.stepId);
  return contest === undefined || step === undefined ? undefined : { contest, step };
}

/** Who the choice can be aimed at, or null when it names nobody or its person is already part of the row. */
export function targetsOf(listing: ActionListing | null, choice: ActionChoice): ActionTargets | null {
  if (listing === null || listing.self === null) return null;
  if (choice.kind === 'give') return { many: false, maximum: 1, candidates: listing.people };
  const use = choice.kind === 'ability' ? listing.abilities.find((ability) => ability.abilityId === choice.abilityId)
    : choice.kind === 'use' ? listing.items.find((held) => held.itemId === choice.itemId)?.use : null;
  if (!use || (use.targetPolicy !== 'single' && use.targetPolicy !== 'multiple')) return null;
  const many = use.targetPolicy === 'multiple' && use.maxTargets > 1;
  return { many, maximum: many ? use.maxTargets : 1, candidates: [listing.self, ...listing.people] };
}

/** The choice after the player selects or clears one person; a choice that names nobody is returned unchanged. */
export function aimed(choice: ActionChoice, actorId: string, selected: boolean, many: boolean): ActionChoice {
  if (choice.kind === 'give') return { ...choice, recipientActorId: selected ? actorId : null };
  if (choice.kind !== 'ability' && choice.kind !== 'use') return choice;
  const others = many ? choice.targetActorIds.filter((id) => id !== actorId) : [];
  return { ...choice, targetActorIds: selected ? [...others, actorId] : others };
}

/** Why these targets do not fit the use, or null when they do; the player and everybody listed can be a target. */
function misaimed(use: ActionUse, targets: readonly string[], listing: ActionListing): ActionRefusal | null {
  const known = [listing.self?.actorId, ...listing.people.map((who) => who.actorId)];
  if (use.blocked !== null || use.targetPolicy === 'area' || new Set(targets).size !== targets.length || targets.some((id) => !known.includes(id))) {
    return 'NOT_LISTED';
  }
  if (use.targetPolicy === 'self') return targets.length === 0 ? null : 'NOT_LISTED';
  return targets.length >= 1 && targets.length <= (use.targetPolicy === 'single' ? 1 : use.maxTargets) ? null : 'NEEDS_TARGET';
}

/** Whether the pledge allows this condition and this time. */
function allows(pledge: ActionPledge, choice: ActionChoice & { readonly kind: 'promise' }): boolean {
  const kept = choice.kept === 'quest' ? choice.questId !== null && pledge.quests.includes(choice.questId)
    : choice.questId === null && (choice.kept === 'word' || pledge.comingBack);
  const time = choice.seconds;
  return kept && (time === null || (Number.isInteger(time) && time >= MIN_PROMISE_SECONDS && time <= pledge.maxSeconds));
}

function refused(refusal: ActionRefusal): ActionResolution { return { ok: false, refusal }; }

function command(commandType: string, payload: Readonly<Record<string, unknown>>): ActionResolution {
  return { ok: true, command: { commandType, payload } };
}

/**
 * Validate one choice against the list and build its command.
 *
 * Contract: a command is returned only for something the list offers now, with targets that fit its policy, 1 to all units of a
 * giveable stack, a wait within the limit, a promise under a condition and a time the pledge allows, a meeting at a listed time, or
 * words the server can store.
 * Payloads hold exactly the members of the command type.
 */
export function resolveAction(listing: ActionListing | null, choice: ActionChoice): ActionResolution {
  if (listing === null || !listing.available) return refused('NOT_LISTED');
  switch (choice.kind) {
    case 'say': return listing.people.some((who) => who.actorId === choice.recipientActorId)
      ? speakCommand(choice.recipientActorId, choice.text) : refused('NOT_LISTED');
    case 'ask': {
      if (!listing.topics.some((topic) => topic.actorId === choice.recipientActorId && topic.topicId === choice.topicId && topic.ask.text === choice.text)) return refused('NOT_LISTED');
      const spoken = speakCommand(choice.recipientActorId, choice.text);
      return spoken.ok ? command('SPEAK', { ...spoken.command.payload, topicId: choice.topicId }) : spoken;
    }
    case 'promise': {
      const pledge = pledgeOf(listing, choice);
      if (pledge === undefined || !allows(pledge, choice)) return refused('NOT_LISTED');
      const spoken = speakCommand(choice.recipientActorId, choice.text);
      if (!spoken.ok) return spoken;
      if (choice.text.length > MAX_PROMISE_TEXT) return refused('PROMISE_TOO_LONG');
      const promise = { kept: choice.kept, ...(choice.questId === null ? {} : { questId: choice.questId }), ...(choice.seconds === null ? {} : { dueInSeconds: choice.seconds }) };
      return command('SPEAK', { ...spoken.command.payload, promise });
    }
    case 'keep': return listing.promises.some((open) => open.commitmentId === choice.commitmentId && open.keepable)
      ? command('KEEP_PROMISE', { commitmentId: choice.commitmentId }) : refused('NOT_LISTED');
    case 'release': return listing.promises.some((open) => open.commitmentId === choice.commitmentId && !open.debt)
      ? command('RELEASE_PROMISE', { commitmentId: choice.commitmentId }) : refused('NOT_LISTED');
    case 'meet': return meetingOf(listing, choice)?.slots.some((slot) => slot.day === choice.day && slot.partOfDay === choice.partOfDay)
      ? command('ARRANGE_MEETING', { personActorId: choice.personActorId, locationId: choice.locationId, day: choice.day, partOfDay: choice.partOfDay })
      : refused('NOT_LISTED');
    case 'contest': return contestOf(listing, choice)?.step.blocked === null
      ? command('CONTEST_STEP', { personActorId: choice.personActorId, contestId: choice.contestId, stepId: choice.stepId }) : refused('NOT_LISTED');
    case 'court': return listing.romance?.people.some((who) => who.actorId === choice.personActorId && who.ask === choice.step)
      ? command('ASK_ROMANCE', { personActorId: choice.personActorId, step: choice.step }) : refused('NOT_LISTED');
    case 'part': return listing.romance?.people.some((who) => who.actorId === choice.personActorId && who.endable)
      ? command('END_ROMANCE', { personActorId: choice.personActorId }) : refused('NOT_LISTED');
    case 'travel': return listing.destinations.some((place) => place.destinationId === choice.destinationId)
      ? command('MOVE', { destinationId: choice.destinationId }) : refused('NOT_LISTED');
    case 'quest': {
      if (!listing.quests.some((quest) => quest.questId === choice.questId && quest.step === choice.step)) return refused('NOT_LISTED');
      return command(choice.step === 'accept' ? 'ACCEPT_QUEST' : choice.step === 'suspend' ? 'SUSPEND_QUEST' : 'RESUME_QUEST', { questId: choice.questId });
    }
    case 'ability': {
      const ability = listing.abilities.find((known) => known.abilityId === choice.abilityId);
      const why = ability === undefined ? 'NOT_LISTED' : misaimed(ability, choice.targetActorIds, listing);
      return why === null ? command('USE_ABILITY', { abilityId: choice.abilityId, targetActorIds: choice.targetActorIds }) : refused(why);
    }
    case 'use': {
      const use = listing.items.find((held) => held.itemId === choice.itemId)?.use ?? null;
      const why = use === null ? 'NOT_LISTED' : misaimed(use, choice.targetActorIds, listing);
      return why === null ? command('USE_ITEM', { itemInstanceId: choice.itemId, targetActorIds: choice.targetActorIds }) : refused(why);
    }
    case 'wear': {
      const held = listing.items.find((known) => known.itemId === choice.itemId);
      if (held === undefined || held.wear === null || held.wear.blocked !== null || held.worn === choice.on) return refused('NOT_LISTED');
      return command(choice.on ? 'EQUIP_ITEM' : 'UNEQUIP_ITEM', { itemInstanceId: choice.itemId });
    }
    case 'give': {
      const held = listing.items.find((known) => known.itemId === choice.itemId);
      if (held === undefined || !held.giveable) return refused('NOT_LISTED');
      if (choice.recipientActorId === null) return refused('NEEDS_TARGET');
      if (!listing.people.some((who) => who.actorId === choice.recipientActorId)) return refused('NOT_LISTED');
      if (!Number.isInteger(choice.quantity) || choice.quantity < 1 || choice.quantity > Math.min(held.quantity, MAX_GIFT)) return refused('NEEDS_QUANTITY');
      return command('TRANSFER_ITEM', { itemInstanceId: choice.itemId, recipientActorId: choice.recipientActorId, quantity: choice.quantity });
    }
    case 'rest': return listing.rests.some((rest) => rest.restId === choice.restId) ? command('REST', { restId: choice.restId }) : refused('NOT_LISTED');
    case 'activity': return listing.activities.some((known) => known.activityId === choice.activityId && known.blocked === null)
      ? command('DO_ACTIVITY', { activityId: choice.activityId }) : refused('NOT_LISTED');
    case 'decide': return listing.moment?.momentId === choice.momentId && listing.moment.choices.some((known) => known.choiceId === choice.choiceId && known.blocked === null)
      ? command('CHOOSE_MOMENT', { momentId: choice.momentId, choiceId: choice.choiceId }) : refused('NOT_LISTED');
    case 'wait': return Number.isInteger(choice.seconds) && choice.seconds >= 1 && choice.seconds <= listing.maxWaitSeconds
      ? command('WAIT', { seconds: choice.seconds }) : refused('NOT_LISTED');
  }
}
