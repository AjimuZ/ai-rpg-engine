/**
 * Localized wording of the in-game book (P22.9): the names of its sections, what an entry is to the player's character, and the facts
 * of a page. Every sentence is a `$localize` message with a stable `campaign.book.*` ID; words the panels or the fight already have for
 * the same thing are theirs. Nothing here says more than the server listed, so a missing fact has no sentence.
 */
import { BookFate, BookInsight, BookSection, BookState } from './campaign-book-protocol';
import { clockMessage, questStatusMessage } from './campaign-messages';
import { PanelClock } from './campaign-protocol';

/** Return the name of a section. */
export function sectionMessage(section: BookSection): string {
  switch (section) {
    case 'places': return $localize`:@@campaign.book.places:Places`;
    case 'things': return $localize`:@@campaign.book.things:Things`;
    case 'quests': return $localize`:@@campaign.panels.quests:Quests`;
    case 'adversaries': return $localize`:@@campaign.book.adversaries:Adversaries`;
    case 'chronicle': return $localize`:@@campaign.book.chronicle:Chronicle`;
  }
}

/** Return what an entry is to the character; a turn of the chronicle needs no words, so its text is empty. */
export function stateMessage(state: BookState): string {
  switch (state) {
    case 'here': return $localize`:@@campaign.book.here:You are here`;
    case 'visited': return $localize`:@@campaign.book.visited:You have been here`;
    case 'reachable': return $localize`:@@campaign.book.reachable:You know a way there`;
    case 'heard': return $localize`:@@campaign.book.heard:You only heard of it`;
    case 'carried': return $localize`:@@campaign.book.carried:You have it`;
    case 'past': return $localize`:@@campaign.book.past:You do not have it now`;
    case 'fighting': return $localize`:@@campaign.book.fighting:Fight in progress`;
    case 'standing': case 'defeated': case 'surrendered': case 'escaped': return fateMessage(state);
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
    case 'things': return $localize`:@@campaign.book.firstNoted:First noted: ${when}:clock:`;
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

/** Return how many entries were found. */
export function totalMessage(total: number, locale: string): string {
  const count = number(total, locale);
  return $localize`:@@campaign.book.total:Entries: ${count}:total:`;
}

/** Return the accessible name of the button that opens a whole turn; it starts with the visible text, so speech control finds it. */
export function turnLabel(clock: PanelClock, locale: string): string {
  const when = clockMessage(clock, locale);
  return $localize`:@@campaign.book.turnLabel:Whole turn, ${when}:clock:`;
}

function number(value: number, locale: string): string {
  return new Intl.NumberFormat(locale, { maximumFractionDigits: 0 }).format(value);
}
