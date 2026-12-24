/**
 * Localized wording of the exploration actions (P08.8-C): the rows of the list, the sentences of the review card and the reasons
 * something cannot be done. Every sentence is a `$localize` message with a stable `campaign.actions.*` ID.
 *
 * Names come from the pack or, for a definition without a public name, are its literal identifier. Durations, amounts and lists
 * follow the compiled locale. Nothing here predicts a result: only costs, times and limits the server listed are stated.
 */
import { ActionAmount, ActionItem, ActionListing, ActionUse } from './campaign-actions-protocol';
import { campaignErrorMessage, displayName } from './campaign-messages';
import { PanelResource } from './campaign-protocol';
import { ActionChoice, ActionRefusal, firstRecipient, firstTargets, rowKey, WAIT_CHOICES } from './exploration-actions';

/** One line of the list: a button when `choice` is present, otherwise something the player has but cannot do now. */
export interface ActionRow {
  readonly key: string;
  readonly label: string;
  /** Costs, time or the reason it is blocked; empty when there is nothing to add. */
  readonly detail: string;
  readonly choice: ActionChoice | null;
}

/** A titled group of rows; `note` says what the player has to do first, or is empty. */
export interface ActionGroup { readonly id: string; readonly title: string; readonly note: string; readonly rows: readonly ActionRow[] }

/** What the wording needs beside the listing. */
export interface ActionWording { readonly locale: string; readonly resources: readonly PanelResource[] }

/** Fixed labels of the section and its review card. */
export function actionLabels() {
  return {
    title: $localize`:@@campaign.actions.title:What you can do here`,
    help: $localize`:@@campaign.actions.help:Choosing an action only shows what it means. Nothing happens until you confirm it.`,
    nothing: $localize`:@@campaign.actions.nothing:Nothing is listed here right now.`,
    listFailed: $localize`:@@campaign.actions.listFailed:The actions cannot be listed right now. Check for updates to try again.`,
    previewTitle: $localize`:@@combat.previewTitle:Review before sending`,
    confirm: $localize`:@@combat.confirm:Confirm and send`,
    cancel: $localize`:@@combat.cancel:Do not send`,
    sending: $localize`:@@combat.sending:Sending…`,
    binds: $localize`:@@campaign.actions.binds:Once confirmed, this cannot be taken back. The game decides every result.`,
    onWhom: $localize`:@@campaign.actions.onWhom:On whom?`,
    toWhom: $localize`:@@campaign.actions.toWhom:To whom?`,
    you: $localize`:@@campaign.actions.you:You`,
  };
}

/** A length of in-world time in words, such as "1 hour, 30 minutes"; zero is a sentence of its own ({@link takesMessage}). */
export function durationMessage(seconds: number, locale: string): string {
  const parts: string[] = [];
  let rest = seconds;
  for (const [unit, size] of [['day', 86_400], ['hour', 3_600], ['minute', 60], ['second', 1]] as const) {
    const count = Math.floor(rest / size);
    rest -= count * size;
    if (count > 0) parts.push(new Intl.NumberFormat(locale, { style: 'unit', unit, unitDisplay: 'long' }).format(count));
  }
  return new Intl.ListFormat(locale, { type: 'unit' }).format(parts);
}

/** How long an action takes; an instantaneous link says so. */
export function takesMessage(seconds: number, locale: string): string {
  if (seconds === 0) return $localize`:@@campaign.actions.noTime:Takes no time.`;
  const duration = durationMessage(seconds, locale);
  return $localize`:@@campaign.actions.takes:Takes ${duration}:duration:.`;
}

/** Amounts of resources as "2 Vigor and 1 Focus", with the public name the panels show. */
function amountsText(amounts: readonly ActionAmount[], wording: ActionWording): string {
  const numbers = new Intl.NumberFormat(wording.locale, { maximumFractionDigits: 0 });
  return new Intl.ListFormat(wording.locale, { type: 'conjunction' }).format(amounts.map((entry) =>
    `${numbers.format(entry.amount)} ${displayName(wording.resources.find((resource) => resource.key === entry.resourceKey)?.name ?? null, entry.resourceKey)}`));
}

function costsMessage(costs: readonly ActionAmount[], wording: ActionWording): string {
  if (costs.length === 0) return '';
  const cost = amountsText(costs, wording);
  return $localize`:@@campaign.actions.costs:Costs ${cost}:cost:.`;
}

/** Why a listed ability or item cannot be used; other codes get one general sentence, because nothing was attempted. */
function blockedMessage(code: string): string {
  return code === 'COMMAND_RESOURCE_INSUFFICIENT' || code === 'COMMAND_PREREQUISITE_UNMET' ? campaignErrorMessage(code)
    : $localize`:@@campaign.actions.blocked:Not possible right now.`;
}

function useLabel(name: string): string { return $localize`:@@campaign.actions.use:Use ${name}:name:`; }
function goLabel(place: string): string { return $localize`:@@campaign.actions.goTo:Go to ${place}:place:`; }
function restLabel(rest: string): string { return $localize`:@@campaign.actions.rest:Rest: ${rest}:rest:`; }
function giveLabel(item: string): string { return $localize`:@@campaign.actions.give:Give ${item}:item:`; }
function wearLabel(item: string, on: boolean): string {
  return on ? $localize`:@@campaign.actions.putOn:Equip ${item}:item:` : $localize`:@@campaign.actions.takeOff:Take off ${item}:item:`;
}
function questLabel(quest: string, step: string): string {
  return step === 'accept' ? $localize`:@@campaign.actions.questAccept:Accept: ${quest}:quest:`
    : step === 'suspend' ? $localize`:@@campaign.actions.questSuspend:Set aside: ${quest}:quest:` : $localize`:@@campaign.actions.questResume:Resume: ${quest}:quest:`;
}
function waitLabel(seconds: number, locale: string): string {
  const duration = durationMessage(seconds, locale);
  return $localize`:@@campaign.actions.waitFor:Wait ${duration}:duration:`;
}

function row(choice: ActionChoice, label: string, detail = '', blocked: string | null = null): ActionRow {
  return { key: rowKey(choice), label, detail: blocked === null ? detail : blockedMessage(blocked), choice: blocked === null ? choice : null };
}

/** The rows of one held stack: its use, the one change of wearing that fits, and giving it away. */
function itemRows(held: ActionItem, listing: ActionListing): ActionRow[] {
  const name = displayName(held.name, held.definitionId);
  const rows: ActionRow[] = [];
  if (held.use !== null) {
    rows.push(row({ kind: 'use', itemId: held.itemId, targetActorIds: firstTargets(held.use, listing) }, useLabel(name), consumesMessage(held.use), held.use.blocked));
  }
  if (held.wear !== null) rows.push(row({ kind: 'wear', itemId: held.itemId, on: !held.worn }, wearLabel(name, !held.worn), '', held.wear.blocked));
  if (held.giveable) rows.push(row({ kind: 'give', itemId: held.itemId, recipientActorId: firstRecipient(listing), quantity: 1 }, giveLabel(name)));
  return rows;
}

function consumesMessage(use: ActionUse & { readonly consumes: boolean }): string {
  return use.consumes ? $localize`:@@campaign.actions.consumes:Uses one up.` : '';
}

/**
 * The groups of the list, in the order the page shows them: talking, places, quests, abilities, items, time. A group without a row
 * is left out, so an empty result means nothing is possible here.
 *
 * @param draft the words in the composer; the talk rows carry them exactly as written and stay unusable while there are none
 */
export function actionGroups(listing: ActionListing, draft: string, wording: ActionWording): ActionGroup[] {
  const spoken = draft.trim() !== '';
  const groups: ActionGroup[] = [
    { id: 'talk', title: $localize`:@@campaign.actions.sayTitle:Talk to someone here`,
      note: spoken ? '' : $localize`:@@campaign.actions.sayNeedsDraft:Write your words in the box above first, then choose who hears them.`,
      rows: listing.people.map((who) => row({ kind: 'say', recipientActorId: who.actorId, text: draft }, sayLabel(who.name))) },
    { id: 'travel', title: $localize`:@@campaign.actions.travelTitle:Go somewhere`, note: '',
      rows: listing.destinations.map((place) => row({ kind: 'travel', destinationId: place.destinationId },
        goLabel(displayName(place.name, place.destinationId)), takesMessage(place.travelSeconds, wording.locale))) },
    { id: 'quests', title: $localize`:@@campaign.actions.questTitle:Quests`, note: '',
      rows: listing.quests.map((quest) => row({ kind: 'quest', questId: quest.questId, step: quest.step },
        questLabel(displayName(quest.name, quest.questId), quest.step))) },
    { id: 'abilities', title: $localize`:@@campaign.actions.abilityTitle:Abilities`, note: '',
      rows: listing.abilities.map((ability) => row({ kind: 'ability', abilityId: ability.abilityId, targetActorIds: firstTargets(ability, listing) },
        useLabel(displayName(ability.name, ability.abilityId)), costsMessage(ability.costs, wording), ability.blocked)) },
    { id: 'items', title: $localize`:@@campaign.actions.itemTitle:Your items`, note: '', rows: listing.items.flatMap((held) => itemRows(held, listing)) },
    { id: 'time', title: $localize`:@@campaign.actions.timeTitle:Let time pass`, note: '',
      rows: [...WAIT_CHOICES.filter((seconds) => seconds <= listing.maxWaitSeconds).map((seconds) => row({ kind: 'wait', seconds }, waitLabel(seconds, wording.locale))),
        ...listing.rests.map((rest) => row({ kind: 'rest', restId: rest.restId }, restLabel(displayName(rest.name, rest.restId)),
          takesMessage(rest.seconds, wording.locale)))] },
  ];
  return groups.filter((group) => group.rows.length > 0);
}

function sayLabel(name: string): string { return $localize`:@@campaign.actions.sayTo:Say it to ${name}:name:`; }

/** One sentence that says exactly what a choice does, as far as it is complete. */
export function choiceMessage(listing: ActionListing, choice: ActionChoice, locale: string): string {
  switch (choice.kind) {
    case 'say': {
      const name = listing.people.find((who) => who.actorId === choice.recipientActorId)?.name ?? '';
      return $localize`:@@campaign.actions.words:You say to ${name}:name::`;
    }
    case 'travel': return goLabel(nameOf(listing.destinations.find((place) => place.destinationId === choice.destinationId), choice.destinationId));
    case 'quest': return questLabel(nameOf(listing.quests.find((quest) => quest.questId === choice.questId), choice.questId), choice.step);
    case 'ability': return aimedMessage(listing, nameOf(listing.abilities.find((known) => known.abilityId === choice.abilityId), choice.abilityId), choice.targetActorIds, locale);
    case 'use': return aimedMessage(listing, itemName(listing, choice.itemId), choice.targetActorIds, locale);
    case 'wear': return wearLabel(itemName(listing, choice.itemId), choice.on);
    case 'give': {
      const item = itemName(listing, choice.itemId);
      const name = listing.people.find((who) => who.actorId === choice.recipientActorId)?.name;
      if (name === undefined || !Number.isInteger(choice.quantity) || choice.quantity < 1) return giveLabel(item);
      const quantity = new Intl.NumberFormat(locale, { maximumFractionDigits: 0 }).format(choice.quantity);
      return $localize`:@@campaign.actions.giveTo:Give ${quantity}:quantity: × ${item}:item: to ${name}:name:`;
    }
    case 'rest': return restLabel(nameOf(listing.rests.find((rest) => rest.restId === choice.restId), choice.restId));
    case 'wait': return waitLabel(choice.seconds, locale);
  }
}

function nameOf(entry: { readonly name: ActionItem['name'] } | undefined, id: string): string { return displayName(entry?.name ?? null, id); }

function itemName(listing: ActionListing, itemId: string): string {
  const held = listing.items.find((known) => known.itemId === itemId);
  return nameOf(held, held?.definitionId ?? itemId);
}

/** A use with whoever it names; the player comes first as "yourself", which Italian needs for its preposition. */
function aimedMessage(listing: ActionListing, name: string, targetIds: readonly string[], locale: string): string {
  if (targetIds.length === 0) return useLabel(name);
  const self = $localize`:@@campaign.actions.yourself:yourself`;
  const targets = new Intl.ListFormat(locale, { type: 'conjunction' }).format([
    ...targetIds.filter((id) => id === listing.self?.actorId).map(() => self),
    ...listing.people.filter((who) => targetIds.includes(who.actorId)).map((who) => who.name)]);
  return $localize`:@@campaign.actions.useOn:Use ${name}:name: on ${targets}:targets:`;
}

/** What a choice costs or takes, one sentence each, only from the listing; empty when it costs nothing that is known. */
export function choiceFacts(listing: ActionListing, choice: ActionChoice, wording: ActionWording): string[] {
  const facts: string[] = [];
  if (choice.kind === 'travel') {
    const place = listing.destinations.find((known) => known.destinationId === choice.destinationId);
    if (place !== undefined) facts.push(takesMessage(place.travelSeconds, wording.locale));
  } else if (choice.kind === 'ability') {
    facts.push(costsMessage(listing.abilities.find((known) => known.abilityId === choice.abilityId)?.costs ?? [], wording));
  } else if (choice.kind === 'use') {
    const use = listing.items.find((held) => held.itemId === choice.itemId)?.use;
    if (use) facts.push(consumesMessage(use));
  } else if (choice.kind === 'rest') {
    const rest = listing.rests.find((known) => known.restId === choice.restId);
    if (rest !== undefined) {
      facts.push(takesMessage(rest.seconds, wording.locale));
      if (rest.restores.length > 0) {
        const amounts = amountsText(rest.restores, wording);
        facts.push($localize`:@@campaign.actions.restores:Restores up to ${amounts}:amounts:.`);
      }
      if (rest.interruptionPercent > 0) {
        const chance = new Intl.NumberFormat(wording.locale, { style: 'percent', maximumFractionDigits: 0 }).format(rest.interruptionPercent / 100);
        facts.push($localize`:@@campaign.actions.interruption:Chance of being interrupted: ${chance}:chance:. An interruption halves the rest.`);
      }
    }
  }
  return facts.filter((fact) => fact !== '');
}

/** What the player still has to choose or change before the choice can be sent, or null for a choice that is no longer offered. */
export function missingMessage(refusal: ActionRefusal, limit: number, locale: string): string | null {
  switch (refusal) {
    case 'NOT_LISTED': return null;
    case 'NEEDS_TARGET': return $localize`:@@campaign.actions.needsTarget:Choose who first.`;
    case 'NEEDS_QUANTITY': return quantityMessage(limit, locale);
    default: return $localize`:@@campaign.actions.badWords:These words cannot be sent. Edit your draft, then choose again.`;
  }
}

/** The range a gift allows; it labels the number field and is repeated when the number does not fit. */
export function quantityMessage(limit: number, locale: string): string {
  const count = new Intl.NumberFormat(locale, { maximumFractionDigits: 0 }).format(limit);
  return $localize`:@@campaign.actions.quantity:How many, from 1 to ${count}:count:`;
}

/** How many people one use can name. */
export function targetLimitMessage(limit: number, locale: string): string {
  const count = new Intl.NumberFormat(locale, { maximumFractionDigits: 0 }).format(limit);
  return $localize`:@@campaign.actions.targetLimit:You can choose up to ${count}:count:.`;
}

/** The sentence for a refused or lost action; an unknown code gets the generic sentence and is never shown. */
export function actionProblemMessage(code: string): string {
  return code === 'LOST'
    ? $localize`:@@campaign.actions.lost:The reply was lost, so the action may or may not have arrived. Confirm it again: the same request is repeated and nothing is counted twice.`
    : campaignErrorMessage(code);
}
