/**
 * Localized wording of the exploration actions (P08.8-C): the rows of the list, the sentences of the review card and the reasons
 * something cannot be done. Every sentence is a `$localize` message with a stable `campaign.actions.*` ID.
 *
 * Names come from the pack or, for a definition without a public name, are its literal identifier. A sentence with a pack's name is a
 * {@link Phrase}, so the name keeps its own language. Durations, amounts and lists follow the compiled locale. Nothing here predicts a
 * result: only costs, times, limits and chances the server listed are stated.
 */
import { ActionActivity, ActionAmount, ActionAttempt, ActionContest, ActionContestStep, ActionItem, ActionListing, ActionMoment, ActionPromise, ActionSlot, ActionUnits, ActionUse, circumstanceSum, Difficulty } from './campaign-actions-protocol';
import { campaignErrorMessage, displayName, romanceMessage } from './campaign-messages';
import { PanelAttribute, PanelResource, PanelText, PromiseCondition, RomanceStep } from './campaign-protocol';
import { ActionChoice, ActionRefusal, contestOf, firstRecipient, firstTargets, MAX_PROMISE_TEXT, meetingOf, pledgeOf, PROMISE_TIMES, rowKey, WAIT_CHOICES } from './exploration-actions';
import { Phrase, plain, within } from './phrase';

/** One line of the list: a button when `choice` is present, otherwise something the player has but cannot do now. */
export interface ActionRow {
  readonly key: string;
  readonly label: Phrase;
  /** Costs, time or the reason it is blocked; without runs when there is nothing to add. */
  readonly detail: Phrase;
  readonly choice: ActionChoice | null;
}

/**
 * A titled group of rows; `note` says what the player has to do first, or is empty. `intro` is what the player reads before the rows,
 * one paragraph each, and does not keep anything from being chosen.
 */
export interface ActionGroup {
  readonly id: string;
  readonly title: Phrase;
  readonly note: string;
  readonly intro?: readonly Phrase[];
  readonly rows: readonly ActionRow[];
}

/** What the wording needs beside the listing: resources and attributes only for their public names. */
export interface ActionWording {
  readonly locale: string;
  readonly resources: readonly PanelResource[];
  readonly attributes: readonly PanelAttribute[];
}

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
    waiting: $localize`:@@campaign.actions.waiting:This cannot be confirmed yet: the page is checking the playthrough or sending something else.`,
    movedOn: $localize`:@@campaign.actions.movedOn:The playthrough moved on, so the open review was closed. Look at the latest result before you choose again.`,
    binds: $localize`:@@campaign.actions.binds:Once confirmed, this cannot be taken back. The game decides every result.`,
    onWhom: $localize`:@@campaign.actions.onWhom:On whom?`,
    toWhom: $localize`:@@campaign.actions.toWhom:To whom?`,
    you: $localize`:@@campaign.actions.you:You`,
    keptBy: $localize`:@@campaign.actions.keptBy:What keeps it?`,
    byWhen: $localize`:@@campaign.actions.byWhen:By when?`,
    meetWhen: $localize`:@@campaign.actions.meetWhen:When?`,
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

/** A public name in its own language, or the literal identifier of a definition without one. */
function named(name: PanelText | null, id: string): Phrase { return [{ text: displayName(name, id), lang: name?.locale ?? null }]; }

/** Amounts of resources as "2 Vigor and 1 Focus", with the public name the panels show. */
function amountsPhrase(amounts: readonly ActionAmount[], wording: ActionWording): Phrase {
  const numbers = new Intl.NumberFormat(wording.locale, { maximumFractionDigits: 0 });
  return listed(amounts.map((entry): Phrase => [...plain(`${numbers.format(entry.amount)} `),
    ...named(wording.resources.find((resource) => resource.key === entry.resourceKey)?.name ?? null, entry.resourceKey)]), wording.locale);
}

/** Phrases as one list; it is formatted over positions, so the separators follow the locale and no name is searched for in the text. */
function listed(entries: readonly Phrase[], locale: string, type: 'conjunction' | 'disjunction' = 'conjunction'): Phrase {
  return new Intl.ListFormat(locale, { type }).formatToParts(entries.map((_, index) => String(index)))
    .flatMap((part) => part.type === 'element' ? entries[Number(part.value)] : plain(part.value));
}

/** Units of items as "2 × Firewood and 1 × Lamp Oil". */
function unitsPhrase(items: readonly ActionUnits[], locale: string): Phrase {
  const numbers = new Intl.NumberFormat(locale, { maximumFractionDigits: 0 });
  return listed(items.map((item): Phrase => [...plain(`${numbers.format(item.quantity)} × `), ...named(item.name, item.definitionId)]), locale);
}

/** Sentences one after the other; those without a word are left out. */
function sentences(...parts: readonly Phrase[]): Phrase {
  return parts.filter((part) => part.length > 0).flatMap((part, index) => index === 0 ? part : [...plain(' '), ...part]);
}

function costsMessage(costs: readonly ActionAmount[], wording: ActionWording): Phrase {
  return costs.length === 0 ? [] : within((cost) => $localize`:@@campaign.actions.costs:Costs ${cost}:cost:.`, amountsPhrase(costs, wording));
}

/** Why a listed ability or item cannot be used; other codes get one general sentence, because nothing was attempted. */
function blockedMessage(code: string): string {
  return code === 'COMMAND_RESOURCE_INSUFFICIENT' || code === 'COMMAND_PREREQUISITE_UNMET' ? campaignErrorMessage(code)
    : $localize`:@@campaign.actions.blocked:Not possible right now.`;
}

/** What an activity or a decision takes from the player beside time, one sentence each. */
function needs(taken: { readonly costs: readonly ActionAmount[]; readonly items: readonly ActionUnits[] }, wording: ActionWording): Phrase[] {
  return [costsMessage(taken.costs, wording), taken.items.length === 0 ? []
    : within((items) => $localize`:@@campaign.actions.usesUp:Uses up ${items}:items:.`, unitsPhrase(taken.items, wording.locale))];
}

function percentText(percent: number, locale: string): string {
  return new Intl.NumberFormat(locale, { style: 'percent', maximumFractionDigits: 0 }).format(percent / 100);
}

/** How many attempts out of a hundred succeed, in words. */
function chanceMessage(percent: number, locale: string): string {
  if (percent === 100) return $localize`:@@campaign.actions.attemptCertain:This cannot go wrong, so it takes no roll to succeed.`;
  const chance = percentText(percent, locale);
  return $localize`:@@campaign.actions.attemptChance:Chance of success: ${chance}:chance:.`;
}

/** The word for how hard something is. */
function difficultyMessage(difficulty: Difficulty): string {
  switch (difficulty) {
    case 'routine': return $localize`:@@campaign.difficulty.routine:routine`;
    case 'demanding': return $localize`:@@campaign.difficulty.demanding:demanding`;
    case 'difficult': return $localize`:@@campaign.difficulty.difficult:difficult`;
    case 'severe': return $localize`:@@campaign.difficulty.severe:severe`;
    case 'exceptional': return $localize`:@@campaign.difficulty.exceptional:exceptional`;
  }
}

/** What something is rolled with, one sentence each: how hard it is, and what the character adds and why. */
function rollFacts(attempt: ActionAttempt, wording: ActionWording): Phrase[] {
  const signed = new Intl.NumberFormat(wording.locale, { maximumFractionDigits: 0, signDisplay: 'exceptZero' });
  const score = new Intl.NumberFormat(wording.locale, { maximumFractionDigits: 0 }).format(attempt.score);
  const difficulty = difficultyMessage(attempt.difficulty);
  const part = (name: Phrase, amount: number): Phrase => [...name, ...plain(` ${signed.format(amount)}`)];
  const parts = [part(named(wording.attributes.find((known) => known.key === attempt.attributeKey)?.name ?? null, attempt.attributeKey), attempt.attribute),
    ...(attempt.skillId === null ? [] : [part(named(attempt.skill, attempt.skillId), attempt.rank)]),
    ...attempt.circumstances.map((counting) => part([{ text: counting.why.text, lang: counting.why.locale }], counting.amount))];
  const bonus = signed.format(attempt.bonus);
  const capped = circumstanceSum(attempt.circumstances) !== attempt.circumstances.reduce((sum, counting) => sum + counting.amount, 0);
  return [plain($localize`:@@campaign.actions.attemptDifficulty:Difficulty: ${difficulty}:difficulty:. Two ten-sided dice and your bonus have to reach ${score}:score:.`),
    within((reasons) => $localize`:@@campaign.actions.attemptBonus:Your bonus is ${bonus}:bonus:: ${reasons}:reasons:.`, listed(parts, wording.locale)),
    capped ? plain($localize`:@@campaign.actions.attemptCap:What helps or hinders counts for three at most.`) : []];
}

/** Everything that decides an attempt, one sentence each: what it is rolled with, the chance and what is lost. */
function attemptFacts(attempt: ActionAttempt, wording: ActionWording): Phrase[] {
  return [...rollFacts(attempt, wording), plain(chanceMessage(attempt.percent, wording.locale)),
    attempt.percent === 100 ? [] : plain($localize`:@@campaign.actions.attemptSpent:If it does not succeed, the time and everything it takes are spent all the same.`)];
}

function hopelessMessage(): string { return $localize`:@@campaign.actions.attemptHopeless:This is beyond you for now: no roll could succeed.`; }

/** Whether an activity still teaches the character something; what it is stays with the server until then. */
function findsMessage(finds: boolean): string {
  return finds ? $localize`:@@campaign.actions.findsNew:By doing this you can find out something new.`
    : $localize`:@@campaign.actions.findsNothing:There is nothing new to find out by doing this.`;
}

/**
 * The line beside an activity: how long it takes, with the chance of one that can fail and whether it finds something out, or, when it
 * cannot begin now, why. The engine
 * gives one code for another hour and for a limit that is reached, and the listing says which of the two it is.
 */
function activityDetail(activity: ActionActivity, wording: ActionWording): Phrase {
  if (activity.blocked === null) {
    return sentences(plain(takesMessage(activity.seconds, wording.locale)), activity.attempt === null ? [] : plain(chanceMessage(activity.attempt.percent, wording.locale)),
      activity.finds === null ? [] : plain(findsMessage(activity.finds)));
  }
  if (activity.blocked === 'COMMAND_PREREQUISITE_UNMET' && activity.attempt !== null) {
    return plain(hopelessMessage());
  }
  if (activity.blocked !== 'COMMAND_ACTIVITY_CLOSED') return sentences(plain(blockedMessage(activity.blocked)), ...needs(activity, wording));
  if (activity.limit?.left === 0) {
    return plain(activity.limit.every === 'day' ? $localize`:@@campaign.actions.activityDoneToday:You cannot do this again today.`
      : $localize`:@@campaign.actions.activityDone:You cannot do this again.`);
  }
  const names = (texts: readonly PanelText[]) => listed(texts.map((text): Phrase => [{ text: text.text, lang: text.locale }]), wording.locale, 'disjunction');
  return sentences(plain(blockedMessage(activity.blocked)),
    activity.partsOfDay.length === 0 ? [] : within((parts) => $localize`:@@campaign.actions.activityParts:Time of day: ${parts}:parts:.`, names(activity.partsOfDay)),
    activity.weekdays.length === 0 ? [] : within((days) => $localize`:@@campaign.actions.activityDays:Days: ${days}:days:.`, names(activity.weekdays)));
}

function useLabel(ability: Phrase): Phrase { return within((name) => $localize`:@@campaign.actions.use:Use ${name}:name:`, ability); }
function goLabel(location: Phrase): Phrase { return within((place) => $localize`:@@campaign.actions.goTo:Go to ${place}:place:`, location); }
function restLabel(policy: Phrase): Phrase { return within((rest) => $localize`:@@campaign.actions.rest:Rest: ${rest}:rest:`, policy); }
function giveLabel(held: Phrase): Phrase { return within((item) => $localize`:@@campaign.actions.give:Give ${item}:item:`, held); }
function wearLabel(held: Phrase, on: boolean): Phrase {
  return within((item) => on ? $localize`:@@campaign.actions.putOn:Equip ${item}:item:` : $localize`:@@campaign.actions.takeOff:Take off ${item}:item:`, held);
}
function questLabel(known: Phrase, step: string): Phrase {
  return within((quest) => step === 'accept' ? $localize`:@@campaign.actions.questAccept:Accept: ${quest}:quest:`
    : step === 'suspend' ? $localize`:@@campaign.actions.questSuspend:Set aside: ${quest}:quest:` : $localize`:@@campaign.actions.questResume:Resume: ${quest}:quest:`, known);
}
function waitLabel(seconds: number, locale: string): string {
  const duration = durationMessage(seconds, locale);
  return $localize`:@@campaign.actions.waitFor:Wait ${duration}:duration:`;
}

/** Words somebody said, in quotation marks and in their own language. */
function quoted(sentence: (words: string) => string, words: string, lang: string): Phrase { return within(sentence, [{ text: words, lang }]); }

function promiseLabel(name: string): string { return $localize`:@@campaign.actions.promiseTo:Promise it to ${name}:name:`; }
function keepLabel(name: string, open: ActionPromise): Phrase {
  return quoted((words) => open.debt ? $localize`:@@campaign.actions.pay:Give ${name}:name: what you owe: “${words}:words:”`
    : $localize`:@@campaign.actions.keep:Tell ${name}:name: it is kept: “${words}:words:”`, open.words, open.locale);
}
function releaseLabel(name: string, open: ActionPromise): Phrase {
  return quoted((words) => open.owed ? $localize`:@@campaign.actions.askRelease:Ask ${name}:name: to let you off: “${words}:words:”`
    : $localize`:@@campaign.actions.giveRelease:Let ${name}:name: off: “${words}:words:”`, open.words, open.locale);
}

function row(choice: ActionChoice, label: Phrase, detail: Phrase = [], blocked: string | null = null): ActionRow {
  return { key: rowKey(choice), label, detail: blocked === null ? detail : plain(blockedMessage(blocked)), choice: blocked === null ? choice : null };
}

/** The rows of one held stack: its use, the one change of wearing that fits, and giving it away. */
function itemRows(held: ActionItem, listing: ActionListing): ActionRow[] {
  const name = named(held.name, held.definitionId);
  const rows: ActionRow[] = [];
  if (held.use !== null) {
    rows.push(row({ kind: 'use', itemId: held.itemId, targetActorIds: firstTargets(held.use, listing) }, useLabel(name), plain(consumesMessage(held.use)), held.use.blocked));
  }
  if (held.wear !== null) rows.push(row({ kind: 'wear', itemId: held.itemId, on: !held.worn }, wearLabel(name, !held.worn), [], held.wear.blocked));
  if (held.giveable) rows.push(row({ kind: 'give', itemId: held.itemId, recipientActorId: firstRecipient(listing), quantity: 1 }, giveLabel(name)));
  return rows;
}

function consumesMessage(use: ActionUse & { readonly consumes: boolean }): string {
  return use.consumes ? $localize`:@@campaign.actions.consumes:Uses one up.` : '';
}

/** The rows of the questions, either those that deepen a bond or the others. */
function topicRows(listing: ActionListing, deepens: boolean, detail: Phrase = []): ActionRow[] {
  return listing.topics.filter((topic) => topic.deepens === deepens).map((topic) => row(
    { kind: 'ask', recipientActorId: topic.actorId, topicId: topic.topicId, text: topic.ask.text },
    askLabel(personName(listing, topic.actorId), [{ text: topic.ask.text, lang: topic.ask.locale }]), detail));
}

/**
 * The rows of the open promises with people here: saying that one is kept, where only the player can, and ending it by agreement. A debt is
 * only paid.
 */
function promiseRows(listing: ActionListing): ActionRow[] {
  return listing.promises.flatMap((open) => {
    const name = personName(listing, open.actorId);
    return [...(open.keepable ? [row({ kind: 'keep', commitmentId: open.commitmentId }, keepLabel(name, open))] : []),
      ...(open.debt ? [] : [row({ kind: 'release', commitmentId: open.commitmentId }, releaseLabel(name, open))])];
  });
}

/** The question for a meeting; the place comes last, because a pack's name takes no preposition. */
function meetLabel(name: string, place: Phrase): Phrase { return within((where) => $localize`:@@campaign.actions.meet:Ask ${name}:name: to meet you: ${where}:place:`, place); }

/** The rows of the places where somebody here can be met; each starts with the next time it offers. */
function meetingRows(listing: ActionListing): ActionRow[] {
  return listing.meetings.map((meeting) => row(
    { kind: 'meet', personActorId: meeting.actorId, locationId: meeting.locationId, day: meeting.slots[0].day, partOfDay: meeting.slots[0].partOfDay },
    meetLabel(personName(listing, meeting.actorId), [{ text: meeting.place.text, lang: meeting.place.locale }])));
}

/** How a step can go: its chance, or that the person wants it. A step that cannot fail is rolled all the same, because a high roll counts twice. */
function stepChance(step: ActionContestStep, locale: string): string {
  if (step.attempt === null) return $localize`:@@campaign.actions.contestWanted:They want this, so it always helps.`;
  return step.attempt.percent === 100 ? $localize`:@@campaign.actions.contestCertain:This cannot go wrong; the roll decides how much it helps.` : chanceMessage(step.attempt.percent, locale);
}

/** That a step strains the person, with the author's reason, or nothing when it does not. */
function offenceMessage(step: ActionContestStep): Phrase {
  return step.offends === null ? [] : within((why) => $localize`:@@campaign.actions.contestOffends:It also offends: ${why}:why:.`, [{ text: step.offends.text, lang: step.offends.locale }]);
}

/** What one person can be won over for, under a title with both: how they face the player, how far it has come, and what can be tried. */
function contestGroup(listing: ActionListing, contest: ActionContest, wording: ActionWording): ActionGroup {
  const numbers = new Intl.NumberFormat(wording.locale, { maximumFractionDigits: 0 });
  const [goal, goalMax, pressure, pressureMax] = [contest.goal, contest.goalMax, contest.pressure, contest.pressureMax].map((figure) => numbers.format(figure));
  const chance = percentText(contest.percent, wording.locale);
  const name = personName(listing, contest.actorId);
  return { id: `contest-${contest.actorId}-${encodeURIComponent(contest.contestId)}`, note: '',
    title: within((stake) => $localize`:@@campaign.actions.contestTitle:Win over ${name}:name:: ${stake}:stake:`, [{ text: contest.name.text, lang: contest.name.locale }]),
    intro: [[{ text: contest.opening.text, lang: contest.opening.locale }],
      plain($localize`:@@campaign.actions.contestStanding:Progress: ${goal}:goal: of ${goalMax}:goalMax:. Strain: ${pressure}:pressure: of ${pressureMax}:pressureMax:. You win when the progress is complete and lose when the strain is.`),
      plain($localize`:@@campaign.actions.contestChance:Chance to win from here with the best step every time: ${chance}:chance:.`)],
    rows: contest.steps.map((step): ActionRow => {
      const choice: ActionChoice = { kind: 'contest', personActorId: contest.actorId, contestId: contest.contestId, stepId: step.stepId };
      return { key: rowKey(choice), label: [{ text: step.text.text, lang: step.text.locale }],
        detail: sentences(plain(step.blocked === null ? stepChance(step, wording.locale) : hopelessMessage()), offenceMessage(step)), choice: step.blocked === null ? choice : null };
    }) };
}

function courtLabel(name: string, step: RomanceStep): string {
  switch (step) {
    case 'interested': return $localize`:@@campaign.actions.courtInterested:Tell ${name}:name: that you like them`;
    case 'courting': return $localize`:@@campaign.actions.courtCourting:Ask ${name}:name: to start seeing each other`;
    case 'together': return $localize`:@@campaign.actions.courtTogether:Ask ${name}:name: to be a couple`;
    case 'committed': return $localize`:@@campaign.actions.courtCommitted:Ask ${name}:name: to promise each other a life together`;
  }
}
function partLabel(name: string): string { return $localize`:@@campaign.actions.part:End the romance with ${name}:name:`; }

/** What the player calls somebody of the romance rows, who can be elsewhere. */
function courtedName(listing: ActionListing, actorId: string): string { return listing.romance?.people.find((who) => who.actorId === actorId)?.name ?? ''; }

/** The rows of a romance with everybody it concerns: the next step, where it can be asked for, and stepping back. */
function romanceRows(listing: ActionListing): ActionRow[] {
  return (listing.romance?.people ?? []).flatMap((who) => {
    const standing = who.standing === null ? [] : plain(romanceMessage(who.standing));
    return [...(who.ask === null ? [] : [row({ kind: 'court', personActorId: who.actorId, step: who.ask }, plain(courtLabel(who.name, who.ask)), standing)]),
      ...(who.endable ? [row({ kind: 'part', personActorId: who.actorId }, plain(partLabel(who.name)), who.ask === null ? standing : [])] : [])];
  });
}

/** How long a moment waits: the decision has to be one of the player's next actions. */
function leftMessage(left: number, locale: string): string {
  if (left === 1) return $localize`:@@campaign.actions.sceneLast:Decide with your next action, or the moment passes.`;
  const count = new Intl.NumberFormat(locale, { maximumFractionDigits: 0 }).format(left);
  return $localize`:@@campaign.actions.sceneLeft:Decide within your next ${count}:count: actions, or the moment passes. It ends sooner if you leave, let too much time go by or begin a fight.`;
}

/** The scene that waits for a decision, under its own name: what happened, how long it waits, and what the player can do. */
function sceneGroup(moment: ActionMoment, wording: ActionWording): ActionGroup {
  return { id: 'scene', note: '',
    title: within((name) => $localize`:@@campaign.actions.sceneTitle:Your decision: ${name}:name:`, [{ text: moment.name.text, lang: moment.name.locale }]),
    intro: [[{ text: moment.opening.text, lang: moment.opening.locale }], plain(leftMessage(moment.left, wording.locale))],
    rows: moment.choices.map((known): ActionRow => {
      const choice: ActionChoice = { kind: 'decide', momentId: moment.momentId, choiceId: known.choiceId };
      return { key: rowKey(choice), label: [{ text: known.text.text, lang: known.text.locale }],
        detail: sentences(plain(known.blocked === null ? '' : blockedMessage(known.blocked)), ...needs(known, wording)), choice: known.blocked === null ? choice : null };
    }) };
}

/**
 * The groups of the list, in the order the page shows them: a scene that waits for a decision, scenes that deepen a bond, romance,
 * questions, what people can be won over for, talking, promising, meetings, open promises, places, quests, abilities, items, activities,
 * time. A group without a row is left out, so an empty result means nothing is possible here.
 *
 * @param draft the words in the composer; the rows for talking and promising carry them exactly as written and stay unusable while there
 *   are none
 */
export function actionGroups(listing: ActionListing, draft: string, wording: ActionWording): ActionGroup[] {
  const note = draft.trim() !== '' ? '' : $localize`:@@campaign.actions.sayNeedsDraft:Write your words in the box above first, then choose who hears them.`;
  const groups: ActionGroup[] = [
    ...(listing.moment === null ? [] : [sceneGroup(listing.moment, wording)]),
    { id: 'moment', title: plain($localize`:@@campaign.actions.momentTitle:A moment with someone here`), note: '',
      rows: topicRows(listing, true, plain($localize`:@@campaign.actions.moment:This changes what you are to each other. It happens only once.`)) },
    { id: 'romance', title: plain($localize`:@@campaign.actions.romanceTitle:Romance`), note: '', rows: romanceRows(listing) },
    { id: 'ask', title: plain($localize`:@@campaign.actions.askTitle:Ask about something`), note: '', rows: topicRows(listing, false) },
    ...listing.contests.map((contest) => contestGroup(listing, contest, wording)),
    { id: 'talk', title: plain($localize`:@@campaign.actions.sayTitle:Talk to someone here`), note,
      rows: listing.people.map((who) => row({ kind: 'say', recipientActorId: who.actorId, text: draft }, plain(sayLabel(who.name)))) },
    { id: 'promise', title: plain($localize`:@@campaign.actions.promiseTitle:Make a promise`), note,
      rows: listing.pledges.map((pledge) => row({ kind: 'promise', recipientActorId: pledge.actorId, text: draft, kept: 'word', questId: null, seconds: null },
        plain(promiseLabel(personName(listing, pledge.actorId))))) },
    { id: 'meetings', title: plain($localize`:@@campaign.actions.meetTitle:Arrange a meeting`), note: '', rows: meetingRows(listing) },
    { id: 'promises', title: plain($localize`:@@campaign.actions.promisesTitle:Promises with someone here`), note: '', rows: promiseRows(listing) },
    { id: 'travel', title: plain($localize`:@@campaign.actions.travelTitle:Go somewhere`), note: '',
      rows: listing.destinations.map((place) => row({ kind: 'travel', destinationId: place.destinationId },
        goLabel(named(place.name, place.destinationId)), plain(takesMessage(place.travelSeconds, wording.locale)))) },
    { id: 'quests', title: plain($localize`:@@campaign.actions.questTitle:Quests`), note: '',
      rows: listing.quests.map((quest) => row({ kind: 'quest', questId: quest.questId, step: quest.step },
        questLabel(named(quest.name, quest.questId), quest.step))) },
    { id: 'abilities', title: plain($localize`:@@campaign.actions.abilityTitle:Abilities`), note: '',
      rows: listing.abilities.map((ability) => row({ kind: 'ability', abilityId: ability.abilityId, targetActorIds: firstTargets(ability, listing) },
        useLabel(named(ability.name, ability.abilityId)), costsMessage(ability.costs, wording), ability.blocked)) },
    { id: 'items', title: plain($localize`:@@campaign.actions.itemTitle:Your items`), note: '', rows: listing.items.flatMap((held) => itemRows(held, listing)) },
    { id: 'activities', title: plain($localize`:@@campaign.actions.activityTitle:Spend time on something`), note: '',
      rows: listing.activities.map((activity): ActionRow => {
        const choice: ActionChoice = { kind: 'activity', activityId: activity.activityId };
        return { key: rowKey(choice), label: named(activity.name, activity.activityId), detail: activityDetail(activity, wording), choice: activity.blocked === null ? choice : null };
      }) },
    { id: 'time', title: plain($localize`:@@campaign.actions.timeTitle:Let time pass`), note: '',
      rows: [...WAIT_CHOICES.filter((seconds) => seconds <= listing.maxWaitSeconds).map((seconds) => row({ kind: 'wait', seconds }, plain(waitLabel(seconds, wording.locale)))),
        ...listing.rests.map((rest) => row({ kind: 'rest', restId: rest.restId }, restLabel(named(rest.name, rest.restId)),
          plain(takesMessage(rest.seconds, wording.locale))))] },
  ];
  return groups.filter((group) => group.rows.length > 0);
}

/** What the player calls a listed person. */
function personName(listing: ActionListing, actorId: string): string { return listing.people.find((who) => who.actorId === actorId)?.name ?? ''; }

function sayLabel(name: string): string { return $localize`:@@campaign.actions.sayTo:Say it to ${name}:name:`; }

function askLabel(name: string, question: Phrase): Phrase { return within((ask) => $localize`:@@campaign.actions.ask:Ask ${name}:name:: “${ask}:question:”`, question); }

/** One sentence that says exactly what a choice does, as far as it is complete. */
export function choiceMessage(listing: ActionListing, choice: ActionChoice, locale: string): Phrase {
  switch (choice.kind) {
    case 'say':
    case 'ask': {
      const name = personName(listing, choice.recipientActorId);
      return plain($localize`:@@campaign.actions.words:You say to ${name}:name::`);
    }
    case 'promise': {
      const name = personName(listing, choice.recipientActorId);
      return plain($localize`:@@campaign.actions.promising:You promise ${name}:name::`);
    }
    case 'keep':
    case 'release': {
      const open = listing.promises.find((known) => known.commitmentId === choice.commitmentId);
      const name = open === undefined ? '' : personName(listing, open.actorId);
      return plain(choice.kind === 'keep' && open?.debt ? $localize`:@@campaign.actions.paying:You give ${name}:name: what you owe:`
        : choice.kind === 'keep' ? $localize`:@@campaign.actions.keeping:You tell ${name}:name: that this promise is kept:`
        : open?.owed ? $localize`:@@campaign.actions.askingRelease:You ask ${name}:name: to let you off this promise:`
          : $localize`:@@campaign.actions.givingRelease:You let ${name}:name: off this promise:`);
    }
    case 'meet': {
      const place = meetingOf(listing, choice)?.place;
      return meetLabel(personName(listing, choice.personActorId), [{ text: place?.text ?? choice.locationId, lang: place?.locale ?? null }]);
    }
    case 'contest': {
      const name = personName(listing, choice.personActorId);
      return within((step) => $localize`:@@campaign.actions.contestStep:With ${name}:name:: ${step}:step:`, named(contestOf(listing, choice)?.step.text ?? null, choice.stepId));
    }
    case 'court': return plain(courtLabel(courtedName(listing, choice.personActorId), choice.step));
    case 'part': return plain(partLabel(courtedName(listing, choice.personActorId)));
    case 'travel': return goLabel(nameOf(listing.destinations.find((place) => place.destinationId === choice.destinationId), choice.destinationId));
    case 'quest': return questLabel(nameOf(listing.quests.find((quest) => quest.questId === choice.questId), choice.questId), choice.step);
    case 'ability': return aimedMessage(listing, nameOf(listing.abilities.find((known) => known.abilityId === choice.abilityId), choice.abilityId), choice.targetActorIds, locale);
    case 'use': return aimedMessage(listing, itemName(listing, choice.itemId), choice.targetActorIds, locale);
    case 'wear': return wearLabel(itemName(listing, choice.itemId), choice.on);
    case 'give': {
      const held = itemName(listing, choice.itemId);
      const name = listing.people.find((who) => who.actorId === choice.recipientActorId)?.name;
      if (name === undefined || !Number.isInteger(choice.quantity) || choice.quantity < 1) return giveLabel(held);
      const quantity = new Intl.NumberFormat(locale, { maximumFractionDigits: 0 }).format(choice.quantity);
      return within((item) => $localize`:@@campaign.actions.giveTo:Give ${quantity}:quantity: × ${item}:item: to ${name}:name:`, held);
    }
    case 'rest': return restLabel(nameOf(listing.rests.find((rest) => rest.restId === choice.restId), choice.restId));
    case 'activity': return nameOf(listing.activities.find((known) => known.activityId === choice.activityId), choice.activityId);
    case 'decide': {
      const text = listing.moment?.choices.find((known) => known.choiceId === choice.choiceId)?.text ?? null;
      return named(text, choice.choiceId);
    }
    case 'wait': return plain(waitLabel(choice.seconds, locale));
  }
}

function nameOf(entry: { readonly name: PanelText | null } | undefined, id: string): Phrase { return named(entry?.name ?? null, id); }

function itemName(listing: ActionListing, itemId: string): Phrase {
  const held = listing.items.find((known) => known.itemId === itemId);
  return nameOf(held, held?.definitionId ?? itemId);
}

/** A use with whoever it names; the player comes first as "yourself", which Italian needs for its preposition. */
function aimedMessage(listing: ActionListing, used: Phrase, targetIds: readonly string[], locale: string): Phrase {
  if (targetIds.length === 0) return useLabel(used);
  const self = $localize`:@@campaign.actions.yourself:yourself`;
  const targets = new Intl.ListFormat(locale, { type: 'conjunction' }).format([
    ...targetIds.filter((id) => id === listing.self?.actorId).map(() => self),
    ...listing.people.filter((who) => targetIds.includes(who.actorId)).map((who) => who.name)]);
  return within((name) => $localize`:@@campaign.actions.useOn:Use ${name}:name: on ${targets}:targets:`, used);
}

/** What a choice costs or takes, one sentence each, only from the listing; empty when it costs nothing that is known. */
export function choiceFacts(listing: ActionListing, choice: ActionChoice, wording: ActionWording): Phrase[] {
  const facts: Phrase[] = [];
  if (choice.kind === 'travel') {
    const place = listing.destinations.find((known) => known.destinationId === choice.destinationId);
    if (place !== undefined) facts.push(plain(takesMessage(place.travelSeconds, wording.locale)));
  } else if (choice.kind === 'promise') {
    facts.push(...promiseFacts(personName(listing, choice.recipientActorId), choice.kept, choice.seconds, wording.locale));
  } else if (choice.kind === 'keep') {
    facts.push(plain(listing.promises.find((known) => known.commitmentId === choice.commitmentId)?.debt
      ? $localize`:@@campaign.actions.payFact:This pays the whole debt and cannot be taken back.` : $localize`:@@campaign.actions.keepFact:The game takes your word for it.`));
  } else if (choice.kind === 'release') {
    facts.push(plain($localize`:@@campaign.actions.releaseFact:The promise ends without being kept or broken.`));
  } else if (choice.kind === 'meet') {
    facts.push(plain($localize`:@@campaign.actions.meetFact:The answer is yes or no. Asking takes no time.`),
      plain($localize`:@@campaign.actions.meetBinds:A yes is a promise: be there before that time is over, or it is broken.`));
  } else if (choice.kind === 'contest') {
    const step = contestOf(listing, choice)?.step;
    if (step !== undefined) facts.push(...contestFacts(step, wording));
  } else if (choice.kind === 'court') {
    facts.push(plain($localize`:@@campaign.actions.courtFact:The answer is yes, not yet or no. Asking costs nothing.`),
      plain($localize`:@@campaign.actions.courtAgain:After “not yet” you can ask again from the next day. A no is final.`));
  } else if (choice.kind === 'part') {
    const name = courtedName(listing, choice.personActorId);
    if (!listing.people.some((who) => who.actorId === choice.personActorId)) facts.push(plain($localize`:@@campaign.actions.partElsewhere:${name}:name: is not here, but you can end it all the same.`));
    facts.push(plain($localize`:@@campaign.actions.partFact:It is over at once, and the rest of your bond stays as it is. It cannot begin again for at least a week.`));
  } else if (choice.kind === 'ability') {
    facts.push(costsMessage(listing.abilities.find((known) => known.abilityId === choice.abilityId)?.costs ?? [], wording));
  } else if (choice.kind === 'use') {
    const use = listing.items.find((held) => held.itemId === choice.itemId)?.use;
    if (use) facts.push(plain(consumesMessage(use)));
  } else if (choice.kind === 'rest') {
    const rest = listing.rests.find((known) => known.restId === choice.restId);
    if (rest !== undefined) {
      facts.push(plain(takesMessage(rest.seconds, wording.locale)));
      if (rest.restores.length > 0) {
        facts.push(within((amounts) => $localize`:@@campaign.actions.restores:Restores up to ${amounts}:amounts:.`, amountsPhrase(rest.restores, wording)));
      }
      if (rest.interruptionPercent > 0) {
        const chance = new Intl.NumberFormat(wording.locale, { style: 'percent', maximumFractionDigits: 0 }).format(rest.interruptionPercent / 100);
        facts.push(plain($localize`:@@campaign.actions.interruption:Chance of being interrupted: ${chance}:chance:. An interruption halves the rest.`));
      }
    }
  } else if (choice.kind === 'activity') {
    const activity = listing.activities.find((known) => known.activityId === choice.activityId);
    if (activity !== undefined) {
      facts.push(activity.description === null ? [] : [{ text: activity.description.text, lang: activity.description.locale }],
        plain(takesMessage(activity.seconds, wording.locale)), ...needs(activity, wording),
        ...(activity.attempt === null ? [] : attemptFacts(activity.attempt, wording)), activity.finds === null ? [] : plain(findsMessage(activity.finds)));
      if (activity.limit !== null) {
        const count = new Intl.NumberFormat(wording.locale, { maximumFractionDigits: 0 }).format(activity.limit.left);
        facts.push(plain(activity.limit.every === 'day' ? $localize`:@@campaign.actions.activityLeftToday:Times you can still do this today: ${count}:count:.`
          : $localize`:@@campaign.actions.activityLeft:Times you can still do this: ${count}:count:.`));
      }
    }
  } else if (choice.kind === 'decide') {
    const decision = listing.moment?.choices.find((known) => known.choiceId === choice.choiceId);
    if (decision !== undefined) facts.push(plain(takesMessage(0, wording.locale)), ...needs(decision, wording));
  }
  return facts.filter((fact) => fact.length > 0);
}

/** Everything that decides a step to win somebody over, one sentence each: what it is rolled with, what it can bring and that it takes no time. */
function contestFacts(step: ActionContestStep, wording: ActionWording): Phrase[] {
  return [...(step.attempt === null ? [] : rollFacts(step.attempt, wording)), plain(stepChance(step, wording.locale)),
    step.attempt === null ? plain($localize`:@@campaign.actions.contestWantedFact:It takes no roll and is one step of progress.`)
      : plain($localize`:@@campaign.actions.contestFact:A success is one step of progress, or two when you beat the score by six or more.`),
    step.attempt === null || step.attempt.percent === 100 ? [] : plain($localize`:@@campaign.actions.contestStrain:A failure is one step of strain.`),
    ...(step.offends === null ? [] : [offenceMessage(step), plain($localize`:@@campaign.actions.contestOffendsFact:That is one more step of strain, unless this wins it.`)]),
    plain(takesMessage(0, wording.locale))];
}

/** What ends a promise under these terms, one sentence each. */
function promiseFacts(name: string, kept: PromiseCondition, seconds: number | null, locale: string): Phrase[] {
  const facts = [plain(kept === 'word' ? $localize`:@@campaign.actions.keptByWord:It is kept when you tell ${name}:name: so in person.`
    : kept === 'return' ? $localize`:@@campaign.actions.keptByReturn:It is kept when you have travelled and speak with ${name}:name: again.`
      : $localize`:@@campaign.actions.keptByQuest:It is kept when you complete the quest, and broken if the quest fails.`)];
  if (seconds !== null) {
    const duration = durationMessage(seconds, locale);
    facts.push(plain($localize`:@@campaign.actions.promiseLate:If it is not kept within ${duration}:duration:, it is broken.`));
  }
  return facts;
}

/** What keeps a promise: the condition with the quest it names, if any. */
export interface PromiseTerm { readonly kept: PromiseCondition; readonly questId: string | null }
/** One condition the review card offers for a promise. */
export interface PromiseConditionOption { readonly term: PromiseTerm; readonly label: Phrase; readonly chosen: boolean }
/** One time the review card offers for a promise; `seconds` is null for none. The label is plain, because a native option holds only text. */
export interface PromiseTimeOption { readonly seconds: number | null; readonly label: string; readonly chosen: boolean }

/** The conditions a promise can have here, the player's word first; empty for any other choice. */
export function promiseConditions(listing: ActionListing, choice: ActionChoice): PromiseConditionOption[] {
  const pledge = pledgeOf(listing, choice);
  if (pledge === undefined || choice.kind !== 'promise') return [];
  const name = personName(listing, pledge.actorId);
  const option = (kept: PromiseCondition, questId: string | null, label: Phrase) =>
    ({ term: { kept, questId }, label, chosen: choice.kept === kept && choice.questId === questId });
  return [option('word', null, plain($localize`:@@campaign.actions.conditionWord:Only my word`)),
    ...(pledge.comingBack ? [option('return', null, plain($localize`:@@campaign.actions.conditionReturn:Coming back to ${name}:name:`))] : []),
    ...pledge.quests.map((id) => option('quest', id, within((quest) => $localize`:@@campaign.actions.conditionQuest:Completing the quest: ${quest}:quest:`,
      nameOf(listing.quests.find((quest) => quest.questId === id), id))))];
}

/** The times a promise can set here, none first; empty for any other choice. */
export function promiseTimes(listing: ActionListing, choice: ActionChoice, locale: string): PromiseTimeOption[] {
  const pledge = pledgeOf(listing, choice);
  if (pledge === undefined || choice.kind !== 'promise') return [];
  return [{ seconds: null, label: $localize`:@@campaign.actions.noDue:No time limit`, chosen: choice.seconds === null },
    ...PROMISE_TIMES.filter((seconds) => seconds <= pledge.maxSeconds).map((seconds) => {
      const duration = durationMessage(seconds, locale);
      return { seconds, label: $localize`:@@campaign.actions.dueWithin:Within ${duration}:duration:`, chosen: choice.seconds === seconds };
    })];
}

/** One time the review card offers for a meeting; the label is plain, because a native option holds only text. */
export interface MeetingTimeOption { readonly day: number; readonly partOfDay: string; readonly label: string; readonly chosen: boolean }

/** The times of the meeting under review, the next one first; empty for any other choice. */
export function meetingTimes(listing: ActionListing, choice: ActionChoice, locale: string): MeetingTimeOption[] {
  if (choice.kind !== 'meet') return [];
  return (meetingOf(listing, choice)?.slots ?? []).map((slot) => ({ day: slot.day, partOfDay: slot.partOfDay, label: slotMessage(slot, locale),
    chosen: slot.day === choice.day && slot.partOfDay === choice.partOfDay }));
}

/** A time of a meeting as "Day 3 (Market Day), evening, 18:00–22:00"; the end can be on the next day. */
function slotMessage(slot: ActionSlot, locale: string): string {
  const time = (seconds: number) => [Math.floor(seconds / 3_600) % 24, Math.floor(seconds / 60) % 60].map((part) => String(part).padStart(2, '0')).join(':');
  const day = new Intl.NumberFormat(locale, { maximumFractionDigits: 0 }).format(slot.day);
  const part = slot.name.text;
  const hours = `${time(slot.startSeconds)}–${time(slot.endSeconds)}`;
  if (slot.weekday === null) return $localize`:@@campaign.actions.meetSlot:Day ${day}:day:, ${part}:part:, ${hours}:hours:`;
  const weekday = slot.weekday.text;
  return $localize`:@@campaign.actions.meetSlotNamed:Day ${day}:day: (${weekday}:weekday:), ${part}:part:, ${hours}:hours:`;
}

/** What the player still has to choose or change before the choice can be sent, or null for a choice that is no longer offered. */
export function missingMessage(refusal: ActionRefusal, limit: number, locale: string): string | null {
  switch (refusal) {
    case 'NOT_LISTED': return null;
    case 'NEEDS_TARGET': return $localize`:@@campaign.actions.needsTarget:Choose who first.`;
    case 'NEEDS_QUANTITY': return quantityMessage(limit, locale);
    case 'PROMISE_TOO_LONG': {
      const count = new Intl.NumberFormat(locale, { maximumFractionDigits: 0 }).format(MAX_PROMISE_TEXT);
      return $localize`:@@campaign.actions.promiseTooLong:A promise can have at most ${count}:count: characters. Shorten your draft, then choose again.`;
    }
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

/** Words whose request ended without saying them; the draft and the card both keep them. */
export function unsaidMessage(): string {
  return $localize`:@@campaign.reply.unsaid:These words were not said. They are still here, and you can send them again.`;
}

/** The sentence for a refused, lost or unfinished action; an unknown code gets the generic sentence and is never shown. */
export function actionProblemMessage(code: string): string {
  switch (code) {
    case 'LOST': return $localize`:@@campaign.actions.lost:The reply was lost, so the action may or may not have arrived. Confirm it again: the same request is repeated and nothing is counted twice.`;
    case 'UNDECIDED': return $localize`:@@campaign.actions.undecided:Your words have arrived, but the engine has not finished with them. Confirm again in a moment to see whether they were said. They are never said twice.`;
    case 'UNSAID': return unsaidMessage();
    default: return campaignErrorMessage(code);
  }
}
