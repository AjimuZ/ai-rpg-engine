/**
 * Localized wording of the in-game book (P22.9): the names of its sections, what an entry is to the player's character, and the facts
 * of a page. Every sentence is a `$localize` message with a stable `campaign.book.*` ID; words the panels or the fight already have for
 * the same thing are theirs. Nothing here says more than the server listed, so a missing fact has no sentence.
 */
import {
  BookChange, BookFate, BookInsight, BookLife, BookRecipeFacts, BookSection, BookSource, BookState, BookVow, BookVowStatus, MAX_SHARED_NOTE,
} from './campaign-book-protocol';
import { clockMessage, promiseKindMessage, questStatusMessage, stanceMessage } from './campaign-messages';
import { PanelClock } from './campaign-protocol';

/** Return the name of a section. */
export function sectionMessage(section: BookSection): string {
  switch (section) {
    case 'places': return $localize`:@@campaign.book.places:Places`;
    case 'people': return $localize`:@@campaign.book.people:People`;
    case 'things': return $localize`:@@campaign.book.things:Things`;
    case 'recipes': return $localize`:@@campaign.book.recipes:Recipes`;
    case 'quests': return $localize`:@@campaign.panels.quests:Quests`;
    case 'tales': return $localize`:@@campaign.book.tales:Facts and rumors`;
    case 'factions': return $localize`:@@campaign.book.factions:Factions`;
    case 'adversaries': return $localize`:@@campaign.book.adversaries:Adversaries`;
    case 'endings': return $localize`:@@campaign.book.endings:Endings`;
    case 'chronicle': return $localize`:@@campaign.book.chronicle:Chronicle`;
  }
}

/**
 * Return what an entry of a section is to the character; a turn of the chronicle needs no words, so its text is empty. A person and a
 * place share two states, which are not said alike.
 */
export function stateMessage(state: BookState, section: BookSection): string {
  const person = section === 'people';
  switch (state) {
    case 'here': return person ? $localize`:@@campaign.book.personHere:Here with you` : $localize`:@@campaign.book.here:You are here`;
    case 'visited': return $localize`:@@campaign.book.visited:You have been here`;
    case 'reachable': return $localize`:@@campaign.book.reachable:You know a way there`;
    case 'heard': return person ? $localize`:@@campaign.book.personHeard:You only heard about this person` : $localize`:@@campaign.book.heard:You only heard of it`;
    case 'seen': return $localize`:@@campaign.book.personSeen:You have met`;
    case 'learned': return $localize`:@@campaign.book.learned:You can do this`;
    case 'knows': return stanceMessage('KNOWS');
    case 'believes': return stanceMessage('BELIEVES');
    case 'rumored': return stanceMessage('RUMORED');
    case 'suspects': return stanceMessage('SUSPECTS');
    case 'doubts': return stanceMessage('DOUBTS');
    case 'common': return stanceMessage('COMMON');
    case 'hostile': return $localize`:@@campaign.book.factionHostile:Hostile to you`;
    case 'wary': return $localize`:@@campaign.book.factionWary:Wary of you`;
    case 'neutral': return $localize`:@@campaign.book.factionNeutral:Neutral towards you`;
    case 'friendly': return $localize`:@@campaign.book.factionFriendly:Friendly to you`;
    case 'trusted': return $localize`:@@campaign.book.factionTrusted:Trusts you`;
    case 'carried': return $localize`:@@campaign.book.carried:You have it`;
    case 'past': return $localize`:@@campaign.book.past:You do not have it now`;
    case 'fighting': return $localize`:@@campaign.book.fighting:Fight in progress`;
    case 'standing': case 'defeated': case 'surrendered': case 'escaped': return fateMessage(state);
    case 'reached': return $localize`:@@campaign.book.reached:An ending of your story`;
    case 'told': return '';
    default: return questStatusMessage(state);
  }
}

/** Return how a fight left an opponent. */
export function fateMessage(fate: BookFate): string {
  switch (fate) {
    case 'standing': return $localize`:@@campaign.book.standing:Not beaten`;
    case 'defeated': return $localize`:@@combat.standingDefeated:Defeated`;
    case 'surrendered': return $localize`:@@combat.standingSurrendered:Surrendered`;
    case 'escaped': return $localize`:@@combat.standingEscaped:Escaped`;
  }
}

/** Return the moment an entry of the index carries, with what it is the moment of. */
export function entryClockMessage(section: BookSection, clock: PanelClock, locale: string): string {
  const when = clockMessage(clock, locale);
  switch (section) {
    case 'places': return lastArrivalMessage(clock, locale);
    case 'people': return $localize`:@@campaign.book.lastNews:Last news: ${when}:clock:`;
    case 'things': return $localize`:@@campaign.book.firstNoted:First noted: ${when}:clock:`;
    case 'recipes': case 'tales': return $localize`:@@campaign.book.learnedAt:Learned: ${when}:clock:`;
    case 'factions': return $localize`:@@campaign.book.lastChange:Last change: ${when}:clock:`;
    case 'adversaries': return $localize`:@@campaign.book.lastFight:Last fight: ${when}:clock:`;
    default: return when;
  }
}

/** Return when the character first came to a place. */
export function firstArrivalMessage(clock: PanelClock, locale: string): string {
  const when = clockMessage(clock, locale);
  return $localize`:@@campaign.book.firstArrival:First arrival: ${when}:clock:`;
}

/** Return when the character last came to a place. */
export function lastArrivalMessage(clock: PanelClock, locale: string): string {
  const when = clockMessage(clock, locale);
  return $localize`:@@campaign.book.lastArrival:Last arrival: ${when}:clock:`;
}

/** Return how often the character came to a place. */
export function visitsMessage(visits: number, locale: string): string {
  const times = number(visits, locale);
  return $localize`:@@campaign.book.visits:Arrivals: ${times}:times:`;
}

/** Return how many of an item the character has. */
export function heldMessage(held: number, locale: string): string {
  const quantity = number(held, locale);
  return $localize`:@@campaign.book.held:You have: ${quantity}:quantity:`;
}

/** Return how many rounds a fight lasted. */
export function roundsMessage(rounds: number, locale: string): string {
  const count = number(rounds, locale);
  return $localize`:@@campaign.book.rounds:Rounds: ${count}:rounds:`;
}

/** Return what an assessment made known of an opponent; these are values of the rules, never what is left of them. */
export function insightMessage(known: BookInsight, locale: string): string {
  const [health, guard, resistance, armor] = [known.health, known.guard, known.resistance, known.armor].map((value) => number(value, locale));
  return $localize`:@@campaign.book.insight:What you found out: full Health ${health}:health:, Guard ${guard}:guard:, Resistance ${resistance}:resistance:, armor ${armor}:armor:`;
}

/** Return when the character and a person first had to do with each other. */
export function firstMeetingMessage(clock: PanelClock, locale: string): string {
  const when = clockMessage(clock, locale);
  return $localize`:@@campaign.book.firstMeeting:First met: ${when}:clock:`;
}

/** Return when the character last knew where a person was, and whether they saw it. */
export function sightingMessage(seen: boolean, clock: PanelClock, locale: string): string {
  const when = clockMessage(clock, locale);
  return seen ? $localize`:@@campaign.book.lastSeen:Last seen: ${when}:clock:` : $localize`:@@campaign.book.lastTold:You were told where, ${when}:clock:`;
}

/** Return when a person was looked for in vain where they had been. */
export function missedMessage(clock: PanelClock, locale: string): string {
  const when = clockMessage(clock, locale);
  return $localize`:@@campaign.book.missed:No longer there when you came back: ${when}:clock:`;
}

/** Return what has become of a person as far as the character knows, or an empty text for somebody who goes about their life. */
export function lifeMessage(life: BookLife): string {
  switch (life) {
    case 'active': return '';
    case 'away': return $localize`:@@campaign.book.lifeAway:Gone away, as far as you know`;
    case 'captive': return $localize`:@@campaign.book.lifeCaptive:Held captive, as far as you know`;
    case 'dead': return $localize`:@@campaign.book.lifeDead:Dead, as far as you know`;
  }
}

/** Return what kind of promise it is and who owes it. */
export function vowMessage(vow: BookVow): string {
  const kind = promiseKindMessage(vow.kind);
  return vow.owed ? $localize`:@@campaign.book.vowYours:${kind}:kind: · you owe it` : $localize`:@@campaign.book.vowTheirs:${kind}:kind: · owed to you`;
}

/** Return how a promise stands, with the moment it was made while it is open and the moment it ended afterwards. */
export function vowStatusMessage(vow: BookVow, locale: string): string {
  const status = vowStatus(vow.status);
  const when = clockMessage(vow.ended ?? vow.made, locale);
  return vow.ended === null ? $localize`:@@campaign.book.vowMade:${status}:status:, made ${when}:clock:` : $localize`:@@campaign.book.vowEnded:${status}:status:, ${when}:clock:`;
}

function vowStatus(status: BookVowStatus): string {
  switch (status) {
    case 'open': return $localize`:@@campaign.book.vowOpen:Open`;
    case 'fulfilled': return $localize`:@@campaign.book.vowKept:Kept`;
    case 'broken': return $localize`:@@campaign.book.vowBroken:Broken`;
    case 'released': return $localize`:@@campaign.book.vowReleased:Released`;
  }
}

/** Return by when an open promise has to be kept. */
export function vowDueMessage(due: PanelClock, locale: string): string {
  const clock = clockMessage(due, locale);
  return $localize`:@@campaign.panels.due:Due ${clock}:due:`;
}

/** Return the values of a recipe in its latest version. */
export function recipeMessage(recipe: BookRecipeFacts, locale: string): string {
  const [version, points, focus, cooldown] = [recipe.version, recipe.actionPoints, recipe.focus, recipe.cooldownRounds].map((value) => number(value, locale));
  return $localize`:@@campaign.book.recipeFacts:Version ${version}:version:: Action Points ${points}:points:, Focus ${focus}:focus:, rounds of cooldown ${cooldown}:cooldown:`;
}

/** Return how the character came to know a statement; the person who told it is named beside it. */
export function sourceMessage(source: BookSource | null): string {
  switch (source) {
    case 'observed': return $localize`:@@campaign.book.sourceObserved:You saw it yourself.`;
    case 'told': return $localize`:@@campaign.book.sourceTold:Somebody told you.`;
    case 'read': return $localize`:@@campaign.book.sourceRead:You read it.`;
    case 'inferred': return $localize`:@@campaign.book.sourceInferred:You worked it out.`;
    case null: return $localize`:@@campaign.book.sourceCommon:Everybody here knows it.`;
  }
}

/** Return what a quest did to how a faction sees the character. */
export function changeMessage(effect: BookChange['effect']): string {
  return effect === 'better' ? $localize`:@@campaign.book.changeBetter:They think better of you` : $localize`:@@campaign.book.changeWorse:They think worse of you`;
}

/** Return how many entries were found. */
export function totalMessage(total: number, locale: string): string {
  const count = number(total, locale);
  return $localize`:@@campaign.book.total:Entries: ${count}:total:`;
}

/** Return how many entries of a section are new. */
export function freshMessage(fresh: number, locale: string): string {
  const count = number(fresh, locale);
  return $localize`:@@campaign.book.freshTotal:New: ${count}:count:`;
}

/** Return why a note cannot be told to the narrator as it is. */
export function shareTooLongMessage(length: number): string {
  return $localize`:@@campaign.book.shareLong:Too long to share: ${length}:length: characters, at most ${MAX_SHARED_NOTE}:limit:.`;
}

/** Return the accessible name of the button that opens a whole turn; it starts with the visible text, so speech control finds it. */
export function turnLabel(clock: PanelClock, locale: string): string {
  const when = clockMessage(clock, locale);
  return $localize`:@@campaign.book.turnLabel:Whole turn, ${when}:clock:`;
}

function number(value: number, locale: string): string {
  return new Intl.NumberFormat(locale, { maximumFractionDigits: 0 }).format(value);
}
