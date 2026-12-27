/**
 * Localized wording for campaign errors, operation statuses, receipts, stream notices,
 * source-language fallback disclosure (docs/29 sections 3 and 6), the resume card (P09.5,
 * docs/08 section 10) and the panels and journal (P10.5, docs/13, "P10.5 panels and journal").
 *
 * Every sentence is a `$localize` message with a stable `campaign.*` ID and named
 * placeholders, so the English source and the reviewed Italian target are checked for exact
 * ID/placeholder parity by `npm run check:i18n`. Server codes are matched against closed
 * allowlists: an unknown code never becomes display text and falls back to a generic
 * sentence. Numeric effects come from the server unchanged and are only formatted for the
 * compiled locale; identifiers such as resource keys and destinations stay literal.
 */
import {
  AwaitingNarration, DecisionKind, DependencyIssue, OperationStatus, PanelAttribute, PanelBondReason, PanelCalendar, PanelClock, PanelCondition, PanelDeadline, PanelDiscovery,
  PanelPromise, PanelQuest, PanelTaste, PanelText, PublicReceipt, ReceiptAttempt, ReceiptContest, QuestStatusName, ReceiptAdvancement, ReceiptCalculation, ReceiptItem, ResumeCard, RomanceStanding,
  TacticNotice,
} from './campaign-protocol';
import { Phrase, plain, within } from './phrase';

/** Closed set of public error codes the backend can answer for campaign reads, commands and streams. */
const ERRORS: Readonly<Record<string, () => string>> = {
  LOCAL_ADMISSION_DENIED: () => $localize`:@@campaign.error.admissionDenied:This browser session was not admitted. Reload the page to try again.`,
  LOCAL_OWNER_UNCONFIGURED: () => $localize`:@@campaign.error.ownerUnconfigured:The local owner is not configured, so this playthrough cannot be read.`,
  COMMAND_INPUT_MALFORMED: () => $localize`:@@campaign.error.inputMalformed:The request was not understood. Nothing was changed.`,
  COMMAND_BODY_TOO_LARGE: () => $localize`:@@campaign.error.bodyTooLarge:The request was too large. Nothing was changed.`,
  COMMAND_SCOPE_UNAVAILABLE: () => $localize`:@@campaign.error.scopeUnavailable:This playthrough is unavailable.`,
  CAMPAIGN_SCOPE_UNAVAILABLE: () => $localize`:@@campaign.error.scopeUnavailable:This playthrough is unavailable.`,
  CAMPAIGN_READ_INPUT_INVALID: () => $localize`:@@campaign.error.inputMalformed:The request was not understood. Nothing was changed.`,
  COMMAND_REQUEST_CONFLICT: () => $localize`:@@campaign.error.requestConflict:This request identity was already used for a different action. Nothing was changed.`,
  COMMAND_STALE_REVISION: () => $localize`:@@campaign.error.staleRevision:The world has changed since this action was prepared. Refresh the current context before trying again.`,
  COMMAND_CAMPAIGN_BUSY: () => $localize`:@@campaign.error.busy:The playthrough is busy with another action. Wait a moment and check its status before retrying.`,
  COMMAND_ADMISSION_LIMIT: () => $localize`:@@campaign.error.admissionLimit:Too many actions are waiting. Wait for one to finish before sending another.`,
  COMMAND_INTERPRETATION_UNKNOWN: () => $localize`:@@campaign.error.interpretationUnknown:That interpretation is no longer available. Nothing was changed.`,
  COMMAND_INVALID: () => $localize`:@@campaign.error.invalid:This action is not valid. Nothing was changed.`,
  COMMAND_MODE_ILLEGAL: () => $localize`:@@campaign.error.modeIllegal:This action is not available in the current situation.`,
  COMMAND_DECISION_UNAVAILABLE: () => $localize`:@@campaign.error.decisionUnavailable:There is no matching decision to answer right now.`,
  COMMAND_ACTOR_UNAVAILABLE: () => $localize`:@@campaign.error.actorUnavailable:The acting character is unavailable.`,
  COMMAND_DESTINATION_UNAVAILABLE: () => $localize`:@@campaign.error.destinationUnavailable:That destination cannot be reached from here.`,
  COMMAND_ABILITY_UNAVAILABLE: () => $localize`:@@campaign.error.abilityUnavailable:That ability is unavailable.`,
  COMMAND_PREREQUISITE_UNMET: () => $localize`:@@campaign.error.prerequisiteUnmet:A requirement for this action is not met.`,
  COMMAND_TARGET_ILLEGAL: () => $localize`:@@campaign.error.targetIllegal:That target is not allowed for this action.`,
  COMMAND_RESOURCE_INSUFFICIENT: () => $localize`:@@campaign.error.resourceInsufficient:There are not enough resources for this action.`,
  COMMAND_CONTENT_UNAVAILABLE: () => $localize`:@@campaign.error.contentUnavailable:The adventure content needed for this action is unavailable.`,
  COMMAND_EFFECT_UNSUPPORTED: () => $localize`:@@campaign.error.effectUnsupported:This kind of effect is not supported yet. Nothing was changed.`,
  COMMAND_ITEM_UNAVAILABLE: () => $localize`:@@campaign.error.itemUnavailable:That item is not available for this action. Nothing was changed.`,
  COMMAND_EQUIPMENT_ILLEGAL: () => $localize`:@@campaign.error.equipmentIllegal:That item cannot be worn or taken off right now. Nothing was changed.`,
  COMMAND_QUANTITY_ILLEGAL: () => $localize`:@@campaign.error.quantityIllegal:That is more than the available quantity. Nothing was changed.`,
  COMMAND_TRADE_REFUSED: () => $localize`:@@campaign.error.tradeRefused:The other party does not accept this exchange. Nothing was changed.`,
  COMMAND_QUEST_UNAVAILABLE: () => $localize`:@@campaign.error.questUnavailable:That quest is not available for this action. Nothing was changed.`,
  COMMAND_TIME_ILLEGAL: () => $localize`:@@campaign.error.timeIllegal:That much time cannot pass at once. Nothing was changed.`,
  COMMAND_REST_UNAVAILABLE: () => $localize`:@@campaign.error.restUnavailable:You cannot rest like that here. Nothing was changed.`,
  COMMAND_ACTIVITY_UNAVAILABLE: () => $localize`:@@campaign.error.activityUnavailable:You cannot do that activity here. Nothing was changed.`,
  COMMAND_ACTIVITY_CLOSED: () => $localize`:@@campaign.error.activityClosed:That activity cannot begin now. Nothing was changed.`,
  COMMAND_MEETING_UNAVAILABLE: () => $localize`:@@campaign.error.meetingUnavailable:That meeting cannot be arranged. Nothing was changed.`,
  COMMAND_CONTEST_UNAVAILABLE: () => $localize`:@@campaign.error.contestUnavailable:You cannot try that with them now. Nothing was changed.`,
  COMMAND_MOMENT_UNAVAILABLE: () => $localize`:@@campaign.error.momentUnavailable:That choice is not open now. Nothing was changed.`,
  COMMAND_ENCOUNTER_UNAVAILABLE: () => $localize`:@@campaign.error.encounterUnavailable:That encounter cannot begin here and now. Nothing was changed.`,
  COMMAND_TURN_UNAVAILABLE: () => $localize`:@@campaign.error.turnUnavailable:It is not your turn to act. Nothing was changed.`,
  COMMAND_ACTION_POINTS_INSUFFICIENT: () => $localize`:@@campaign.error.actionPointsInsufficient:You do not have enough action points left. Nothing was changed.`,
  COMMAND_ZONE_UNAVAILABLE: () => $localize`:@@campaign.error.zoneUnavailable:You cannot move to that zone from here. Nothing was changed.`,
  COMMAND_SPEECH_LIMIT_REACHED: () => $localize`:@@campaign.error.speechLimitReached:You have already spoken during this turn. Nothing was changed.`,
  COMMAND_INTERACTION_UNAVAILABLE: () => $localize`:@@campaign.error.interactionUnavailable:That action is not possible here and now. Nothing was changed.`,
  COMMAND_ATTACK_UNAVAILABLE: () => $localize`:@@campaign.error.attackUnavailable:You cannot make that attack: the weapon is not ready or has no ammunition left. Nothing was changed.`,
  COMMAND_GUARD_UNAVAILABLE: () => $localize`:@@campaign.error.guardUnavailable:You have already taken a guarded stance during this turn. Nothing was changed.`,
  COMMAND_REACTION_UNAVAILABLE: () => $localize`:@@campaign.error.reactionUnavailable:You do not have that reaction. Nothing was changed.`,
  COMMAND_ACTION_PREVENTED: () => $localize`:@@campaign.error.actionPrevented:An effect on you prevents that right now. Nothing was changed.`,
  COMMAND_OFFER_UNAVAILABLE: () => $localize`:@@campaign.error.offerUnavailable:That offer is no longer on the table. Nothing was changed.`,
  COMMAND_ADVANCEMENT_UNAVAILABLE: () => $localize`:@@campaign.error.advancementUnavailable:That growth choice is not available now. Nothing was changed.`,
  COMMAND_LOOT_UNAVAILABLE: () => $localize`:@@campaign.error.lootUnavailable:Those items cannot be taken now. Nothing was changed.`,
  COMMAND_DEPENDENCIES_MISSING: () => $localize`:@@campaign.error.dependenciesMissing:This playthrough is paused because adventure content it depends on is missing or damaged. Nothing was changed.`,
  COMMAND_STORAGE_UNAVAILABLE: () => $localize`:@@campaign.error.storageUnavailable:Storage is unavailable right now. Check the action status before retrying.`,
  CAMPAIGN_READ_STORAGE_UNAVAILABLE: () => $localize`:@@campaign.error.storageUnavailable:Storage is unavailable right now. Check the action status before retrying.`,
  CAMPAIGN_READ_CONTENT_UNAVAILABLE: () => $localize`:@@campaign.error.contentUnavailable:The adventure content needed for this action is unavailable.`,
  BOOK_PAGE_UNAVAILABLE: () => $localize`:@@campaign.error.bookPage:Your character knows of nothing like that, so the book has no such page.`,
  BOOK_MARK_CHANGED: () => $localize`:@@campaign.error.bookMark:This page was changed in another window, and your change was not saved. Look at what is saved now, then save again.`,
  BOOK_NOTES_FULL: () => $localize`:@@campaign.error.bookNotes:Five notes are already shared with the narrator. Stop sharing one of them first. Nothing was saved.`,
  ROMANCE_NOT_OFFERED: () => $localize`:@@campaign.error.romance:Nobody in this adventure can be interested in a romance, so there is nothing to turn on. Nothing was saved.`,
  STORY_MEMORY_NOT_OFFERED: () => $localize`:@@campaign.error.storyMemory:The story memory is not available in this installation. Nothing was saved.`,
  STREAM_CAPACITY_EXCEEDED: () => $localize`:@@campaign.error.streamCapacity:Too many live updates are open. Close another tab and try again.`,
};

/**
 * Return the localized explanation for a server error code.
 *
 * @param code stable server code, or null when the reply carried none
 * @returns a specific sentence for known codes, otherwise a safe generic sentence; never the raw code
 */
export function campaignErrorMessage(code: string | null): string {
  const known = code !== null && Object.hasOwn(ERRORS, code) ? ERRORS[code] : undefined;
  return known ? known() : $localize`:@@campaign.error.generic:Something went wrong. Nothing was lost; check the playthrough status and try again.`;
}

/** Return the localized one-line state of an operation. */
export function operationStatusMessage(status: OperationStatus): string {
  switch (status) {
    case 'ACCEPTED': return $localize`:@@campaign.status.accepted:Received`;
    case 'PLANNING': return $localize`:@@campaign.status.planning:Being prepared`;
    case 'NEEDS_CLARIFICATION': return $localize`:@@campaign.status.clarification:Waiting for your clarification`;
    case 'VALIDATING': return $localize`:@@campaign.status.validating:Being checked`;
    case 'REJECTED': return $localize`:@@campaign.status.rejected:Not allowed; nothing changed`;
    case 'COMMITTING': return $localize`:@@campaign.status.committing:Being saved`;
    case 'COMMITTED': return $localize`:@@campaign.status.committed:Saved`;
    case 'NARRATING': return $localize`:@@campaign.status.narrating:Saved; narration in progress`;
    case 'DELIVERED': return $localize`:@@campaign.status.delivered:Saved and narrated`;
    case 'COMMITTED_NARRATION_PENDING': return $localize`:@@campaign.status.narrationPending:Saved; narration is pending`;
    case 'CANCELLED': return $localize`:@@campaign.status.cancelled:Cancelled before saving; nothing changed`;
    case 'FAILED_BEFORE_COMMIT': return $localize`:@@campaign.status.failed:Failed before saving; nothing changed`;
  }
}

/** Return the localized reason narration is pending; unknown reasons are rejected by the parser upstream. */
export function narrationReasonMessage(reason: string | null): string {
  switch (reason) {
    case 'NARRATION_UNAVAILABLE': return $localize`:@@campaign.narration.unavailable:Narration is not available yet. The saved result below is complete.`;
    case 'NARRATION_CANCELLED': return $localize`:@@campaign.narration.cancelled:Narration was stopped. The saved result below is complete.`;
    case 'NARRATION_FAILED': return $localize`:@@campaign.narration.failed:Narration could not be produced. The saved result below is complete.`;
    case 'GENERATION_RETIRED': return $localize`:@@campaign.narration.retired:Narration was discarded because the language or settings changed. The saved result below is complete.`;
    default: return $localize`:@@campaign.narration.interrupted:Narration was interrupted. The saved result below is complete.`;
  }
}

/** Return the localized explanation of a stream reset; the client then re-reads operation status. */
export function streamResetMessage(reason: string | null): string {
  switch (reason) {
    case 'CURSOR_EXPIRED': return $localize`:@@campaign.reset.expired:Some live updates were missed while this page was closed. Operation status was checked again.`;
    case 'GENERATION_CHANGED': return $localize`:@@campaign.reset.generation:The playthrough was restored from a backup. Operation status was checked again.`;
    default: return $localize`:@@campaign.reset.unknown:The saved update position was not recognised. Operation status was checked again.`;
  }
}

/** Notice for text shown in a different language than the interface's narrative language. */
export function fallbackNotice(locale: 'en' | 'it'): string {
  return locale === 'it'
    ? $localize`:@@campaign.fallback.italian:This text is shown in the adventure's original Italian because no reviewed translation exists for your language.`
    : $localize`:@@campaign.fallback.english:This text is shown in the adventure's original English because no reviewed translation exists for your language.`;
}

/** Name of the language of a displayed text, for its `lang` attribute label. */
export function languageName(locale: 'en' | 'it'): string {
  return locale === 'it' ? $localize`:@@campaign.language.italian:Italian` : $localize`:@@campaign.language.english:English`;
}

/** Localized label of a known command type; unknown types stay literal identifiers. */
export function commandTypeLabel(commandType: string): string {
  switch (commandType) {
    case 'MOVE': return $localize`:@@campaign.command.move:Move`;
    case 'WAIT': return $localize`:@@campaign.command.wait:Wait`;
    case 'SPEAK': return $localize`:@@campaign.command.speak:Speak`;
    case 'USE_ABILITY': return $localize`:@@campaign.command.useAbility:Use an ability`;
    case 'USE_ITEM': return $localize`:@@campaign.command.useItem:Use an item`;
    case 'EQUIP_ITEM': return $localize`:@@campaign.command.equipItem:Equip an item`;
    case 'UNEQUIP_ITEM': return $localize`:@@campaign.command.unequipItem:Take off an item`;
    case 'TRANSFER_ITEM': return $localize`:@@campaign.command.transferItem:Give an item`;
    case 'TRADE_ITEMS': return $localize`:@@campaign.command.tradeItems:Trade items`;
    case 'BUY_ITEMS': return $localize`:@@campaign.command.buyItems:Buy items`;
    case 'SELL_ITEMS': return $localize`:@@campaign.command.sellItems:Sell items`;
    case 'ACCEPT_QUEST': return $localize`:@@campaign.command.acceptQuest:Accept a quest`;
    case 'SUSPEND_QUEST': return $localize`:@@campaign.command.suspendQuest:Set a quest aside`;
    case 'RESUME_QUEST': return $localize`:@@campaign.command.resumeQuest:Resume a quest`;
    case 'REST': return $localize`:@@campaign.command.rest:Rest`;
    case 'DO_ACTIVITY': return $localize`:@@campaign.command.doActivity:Spend time on something`;
    case 'CHOOSE_MOMENT': return $localize`:@@campaign.command.chooseMoment:Make a decision`;
    case 'ARRANGE_MEETING': return $localize`:@@campaign.command.arrangeMeeting:Ask someone to meet you`;
    case 'CONTEST_STEP': return $localize`:@@campaign.command.contestStep:Win someone over`;
    case 'KEEP_PROMISE': return $localize`:@@campaign.command.keepPromise:Keep a promise`;
    case 'RELEASE_PROMISE': return $localize`:@@campaign.command.releasePromise:End a promise by agreement`;
    case 'ASK_ROMANCE': return $localize`:@@campaign.command.askRomance:Ask about a romance`;
    case 'END_ROMANCE': return $localize`:@@campaign.command.endRomance:End a romance`;
    case 'ADVANCE_CHARACTER': return $localize`:@@campaign.command.advanceCharacter:Improve your character`;
    case 'CLAIM_LOOT': return $localize`:@@campaign.command.claimLoot:Take items left behind`;
    default: return commandType;
  }
}

/** Describe one calculation value; boolean outcomes become words and totals use locale digits. */
function calculationLine(entry: ReceiptCalculation, format: (value: number) => string): string {
  const path = entry.path;
  const kind = entry.kind;
  if (typeof entry.value === 'boolean') {
    const outcome = entry.value ? $localize`:@@campaign.receipt.succeeded:succeeded` : $localize`:@@campaign.receipt.failed:failed`;
    return $localize`:@@campaign.receipt.check:Check ${path}:path: (${kind}:kind:): ${outcome}:outcome:`;
  }
  const total = format(entry.value);
  return $localize`:@@campaign.receipt.total:Calculation ${path}:path: (${kind}:kind:): ${total}:total:`;
}

/** Return the sentence for a step in which a tactic choice could not be used; it names neither the participant nor the choice. */
function tacticNoticeMessage(notice: TacticNotice): string {
  switch (notice) {
    case 'tactic-fallback.invalid': return $localize`:@@campaign.receipt.tacticInvalid:The tactic chosen for an opponent or companion could not be used, so the standard tactic was played.`;
    case 'tactic-fallback.unavailable': return $localize`:@@campaign.receipt.tacticUnavailable:Tactic assistance was unavailable, so the standard tactic was played.`;
    case 'tactic-fallback.interrupted': return $localize`:@@campaign.receipt.tacticInterrupted:Tactic assistance was interrupted, so the standard tactic was played.`;
  }
}

/** Return the sentences on the player's growth; the points left are told only when a level or a purchase changed them. */
function advancementLines(advancement: ReceiptAdvancement, format: (value: number) => string): string[] {
  const lines: string[] = [];
  if (advancement.gained > 0) {
    const amount = format(advancement.gained);
    const total = format(advancement.experience);
    lines.push($localize`:@@campaign.receipt.experience:Experience gained: ${amount}:amount: (total ${total}:total:).`);
  }
  if (advancement.level > advancement.fromLevel) {
    const level = format(advancement.level);
    lines.push($localize`:@@campaign.receipt.level:You reached level ${level}:level:.`);
  }
  for (const change of advancement.changes) {
    const name = change.id;
    const before = format(change.from);
    const after = format(change.to);
    lines.push(change.kind === 'ability' ? $localize`:@@campaign.receipt.learned:Learned: ${name}:name:.`
      : $localize`:@@campaign.receipt.improved:Improved ${name}:name:: ${before}:before: → ${after}:after:.`);
  }
  if (advancement.level > advancement.fromLevel || advancement.changes.length > 0) {
    const training = format(advancement.trainingPoints);
    const attribute = format(advancement.attributePoints);
    lines.push($localize`:@@campaign.receipt.points:Points to spend: ${training}:training: training, ${attribute}:attribute: attribute.`);
  }
  return lines;
}

/** Return one sentence about the player's items; the item is named by its identifier, as the receipt does. */
function itemLine(line: ReceiptItem, format: (value: number) => string): string {
  const quantity = format(line.quantity);
  const item = line.definitionId;
  switch (line.kind) {
    case 'CREATED': return $localize`:@@campaign.receipt.obtained:Obtained: ${quantity}:quantity: × ${item}:item:.`;
    case 'RECEIVED': return $localize`:@@campaign.receipt.received:Received: ${quantity}:quantity: × ${item}:item:.`;
    case 'GIVEN': return $localize`:@@campaign.receipt.given:Given: ${quantity}:quantity: × ${item}:item:.`;
    case 'CONSUMED': return $localize`:@@campaign.receipt.consumed:Used up: ${quantity}:quantity: × ${item}:item:.`;
    case 'LOST': return $localize`:@@campaign.receipt.lost:Taken from you: ${quantity}:quantity: × ${item}:item:.`;
    case 'EQUIPPED': return $localize`:@@campaign.receipt.equipped:Equipped: ${item}:item:.`;
    case 'UNEQUIPPED': return $localize`:@@campaign.receipt.unequipped:Taken off: ${item}:item:.`;
  }
}

/** How an attempt went, with the dice and the bonus that decided it. */
function attemptLine(attempt: ReceiptAttempt, locale: string): string {
  if (attempt.dice.length === 0) return $localize`:@@campaign.receipt.attemptCertain:The attempt could not go wrong, so it took no roll to succeed.`;
  const numbers = new Intl.NumberFormat(locale, { maximumFractionDigits: 0 });
  const dice = attempt.dice.map((die) => numbers.format(die)).join(' + ');
  const bonus = new Intl.NumberFormat(locale, { maximumFractionDigits: 0, signDisplay: 'exceptZero' }).format(attempt.bonus);
  const total = numbers.format(attempt.dice.reduce((sum, die) => sum + die, attempt.bonus));
  const score = numbers.format(attempt.score);
  return attempt.success ? $localize`:@@campaign.receipt.attemptSucceeded:The attempt succeeded: dice ${dice}:dice:, bonus ${bonus}:bonus:, total ${total}:total: against ${score}:score:.`
    : $localize`:@@campaign.receipt.attemptFailed:The attempt did not succeed: dice ${dice}:dice:, bonus ${bonus}:bonus:, total ${total}:total: against ${score}:score:.`;
}

/** How far a contest came with a step, and how it ended when that decided it. */
function contestLines(contest: ReceiptContest, locale: string): string[] {
  const numbers = new Intl.NumberFormat(locale, { maximumFractionDigits: 0 });
  const [goal, goalMax, pressure, pressureMax] = [contest.goal, contest.goalMax, contest.pressure, contest.pressureMax].map((figure) => numbers.format(figure));
  const standing = $localize`:@@campaign.receipt.contestStanding:Progress: ${goal}:goal: of ${goalMax}:goalMax:. Strain: ${pressure}:pressure: of ${pressureMax}:pressureMax:.`;
  if (contest.result === null) return [standing];
  if (contest.result === 'won') return [standing, $localize`:@@campaign.receipt.contestWon:You won them over.`];
  if (contest.againAfterDays === 1) return [standing, $localize`:@@campaign.receipt.contestLostTomorrow:You did not win them over. You can try again tomorrow.`];
  const days = numbers.format(contest.againAfterDays ?? 0);
  return [standing, $localize`:@@campaign.receipt.contestLost:You did not win them over. You can try again in ${days}:days: days.`];
}

/**
 * Describe a public receipt as an ordered list of localized sentences.
 *
 * Numeric values (revisions, resource before/after, draws, elapsed seconds) are exactly those
 * the server committed; only digit grouping follows the compiled locale. The same receipt
 * therefore carries the same mechanics in English and Italian.
 *
 * @param receipt validated receipt
 * @param locale compiled locale used for number formatting
 */
export function receiptLines(receipt: PublicReceipt, locale: string): string[] {
  const numbers = new Intl.NumberFormat(locale, { maximumFractionDigits: 0 });
  const format = (value: number): string => numbers.format(value);
  const lines: string[] = [];
  const revision = format(receipt.stateRevision);
  lines.push($localize`:@@campaign.receipt.revision:Saved as world revision ${revision}:revision:.`);
  if (receipt.destinationId !== null) {
    const destination = receipt.destinationId;
    lines.push($localize`:@@campaign.receipt.moved:Moved to ${destination}:destination:.`);
  }
  if (receipt.elapsedSeconds !== null) {
    const seconds = format(receipt.elapsedSeconds);
    lines.push($localize`:@@campaign.receipt.elapsed:World time passed: ${seconds}:seconds: s.`);
  }
  if (receipt.turnAdvanced !== null) {
    lines.push(receipt.turnAdvanced ? $localize`:@@campaign.receipt.turnAdvanced:The game turn advanced.` : $localize`:@@campaign.receipt.turnHeld:The game turn did not advance.`);
  }
  if (receipt.tacticNotice !== undefined) lines.push(tacticNoticeMessage(receipt.tacticNotice));
  if (receipt.attempt !== undefined) lines.push(attemptLine(receipt.attempt, locale));
  if (receipt.contest !== undefined) lines.push(...contestLines(receipt.contest, locale));
  for (const resource of receipt.resources) {
    const key = resource.resourceKey;
    const before = format(resource.before);
    const after = format(resource.after);
    lines.push($localize`:@@campaign.receipt.resource:${key}:resource:: ${before}:before: → ${after}:after:`);
  }
  if (receipt.advancement !== undefined) lines.push(...advancementLines(receipt.advancement, format));
  for (const line of receipt.items ?? []) lines.push(itemLine(line, format));
  for (const calculation of receipt.calculations) lines.push(calculationLine(calculation, format));
  for (const draw of receipt.randomDraws) {
    const ordinal = format(draw.ordinal);
    const value = format(draw.value);
    const sides = format(draw.sides);
    lines.push($localize`:@@campaign.receipt.draw:Draw ${ordinal}:ordinal:: ${value}:value: on a ${sides}:sides:-sided die`);
  }
  return lines;
}

/** Return the localized description of the pending decision shown on the resume card. */
export function decisionMessage(kind: DecisionKind): string {
  switch (kind) {
    case 'STARTING_SITUATION': return $localize`:@@campaign.resume.decisionStart:Decide how to begin, as described in the starting situation.`;
    case 'FREE_INPUT': return $localize`:@@campaign.resume.decisionFree:Say or do what you want next.`;
    default: return $localize`:@@campaign.resume.decisionOther:A decision is waiting for you.`;
  }
}

/** Return the localized state of a saved action whose narration is owed. */
export function awaitingMessage(entry: AwaitingNarration): string {
  return entry.mode === 'IN_PROGRESS'
    ? $localize`:@@campaign.resume.narrationResumes:Saved; its narration resumes by itself.`
    : narrationReasonMessage(entry.reason);
}

/** Return one localized dependency issue; pack coordinates stay literal identifiers. */
export function dependencyIssueMessage(issue: DependencyIssue): string {
  const pack = issue.packId ?? '?';
  const version = issue.packVersion ?? '?';
  switch (issue.code) {
    case 'RULESET_UNAVAILABLE': return $localize`:@@campaign.resume.issueRuleset:${pack}:pack: ${version}:version: was made for rules that this engine version does not provide.`;
    case 'CONTENT_CORRUPT': return $localize`:@@campaign.resume.issueCorrupt:The stored files of ${pack}:pack: ${version}:version: are damaged.`;
    case 'DEPENDENCY_MISSING': return $localize`:@@campaign.resume.issueMissing:${pack}:pack: ${version}:version: is not installed in this adventure.`;
    case 'CLOSURE_INVALID': return $localize`:@@campaign.resume.issueInvalid:${pack}:pack: ${version}:version: cannot be loaded by this engine version.`;
    default: return $localize`:@@campaign.resume.issueRevision:The adventure content of this playthrough is missing.`;
  }
}

/** Return the location line: the localized name when the pack has one, otherwise the literal identifier. */
export function locationMessage(card: ResumeCard): string {
  if (card.location === null) return $localize`:@@campaign.resume.noLocation:Unknown`;
  return card.location.name ?? card.location.id;
}

/** Return the names of the actors the player last saw here, or a localized "nobody" sentence. */
export function presentMessage(card: ResumeCard): string {
  return card.presentActors.length === 0
    ? $localize`:@@campaign.resume.nobody:Nobody you have seen here.`
    : card.presentActors.map((actor) => actor.name).join(', ');
}

/** Return each resource as "key current/maximum" with locale digits; keys stay literal identifiers. */
export function resourceMessages(card: ResumeCard, locale: string): string[] {
  const numbers = new Intl.NumberFormat(locale, { maximumFractionDigits: 0 });
  return card.resources.map((resource) => {
    const key = resource.key;
    const current = numbers.format(resource.current);
    const maximum = numbers.format(resource.maximum);
    return $localize`:@@campaign.resume.resource:${key}:resource: ${current}:current: of ${maximum}:maximum:`;
  });
}

/** Return a pack name when the server sent a public one, otherwise the literal identifier. */
export function displayName(name: PanelText | null, id: string): string {
  return name?.text ?? id;
}

/** Return the clock as "Day N, HH:MM"; the server numbers days from 1 and digits follow the compiled locale. */
export function clockMessage(clock: PanelClock, locale: string): string {
  const numbers = new Intl.NumberFormat(locale, { maximumFractionDigits: 0 });
  const day = numbers.format(clock.day);
  const time = `${String(clock.hour).padStart(2, '0')}:${String(clock.minute).padStart(2, '0')}`;
  return $localize`:@@campaign.panels.clock:Day ${day}:day:, ${time}:time:`;
}

/** Return a moment in the words of the adventure's calendar, each in the language it is written in: "Market Day, dusk, 3 Harvestmoon 412". */
export function calendarPhrase(calendar: PanelCalendar): Phrase {
  const run = (name: PanelText) => ({ text: name.text, lang: name.locale });
  const { part, weekday, date } = calendar;
  return [...(weekday === null ? [] : [run(weekday), ...plain(', ')]), run(part),
    ...(date === null ? [] : [...plain(`, ${date.day} `), run(date.month), ...(date.year === null ? [] : plain(` ${date.year}`))])];
}

/**
 * Return how far away a coming moment is, then the clock and, when the adventure has a calendar, its own words: "In 3 days · Day 6, 18:00 ·
 * Market Day, dusk". Days are counted from midnight to midnight, as the server numbers them; a meeting that began before the last midnight
 * and still goes on has already begun.
 */
export function comingPhrase(now: PanelClock, moment: PanelClock, calendar: PanelCalendar | null, locale: string): Phrase {
  const days = moment.day - now.day;
  const when = days < 0 ? $localize`:@@campaign.panels.comingBegun:Already begun`
    : days === 0 ? $localize`:@@campaign.panels.comingToday:Today`
      : days === 1 ? $localize`:@@campaign.panels.comingTomorrow:Tomorrow`
        : $localize`:@@campaign.panels.comingInDays:In ${new Intl.NumberFormat(locale).format(days)}:days: days`;
  const clock = plain(`${when} · ${clockMessage(moment, locale)}`);
  return calendar === null ? clock : [...clock, ...plain(' · '), ...calendarPhrase(calendar)];
}

/** Say what happens to a promise once its time has passed; a meeting also says until when the player can still arrive. */
export function deadlineMessage(deadline: PanelDeadline, locale: string): string {
  const creditor = deadline.creditor;
  if (deadline.starts !== null) {
    const end = clockMessage(deadline.clock, locale);
    return creditor === null ? $localize`:@@campaign.panels.deadlineMeetingUnnamed:You can arrive until ${end}:end:. After that, you have missed the meeting.`
      : $localize`:@@campaign.panels.deadlineMeeting:You can arrive until ${end}:end:. After that, you have missed the meeting with ${creditor}:creditor:.`;
  }
  return creditor === null ? $localize`:@@campaign.panels.deadlineUnnamed:After that, this promise can no longer be kept.`
    : $localize`:@@campaign.panels.deadline:After that, you can no longer keep your promise to ${creditor}:creditor:.`;
}

/** Return the localized status of a discovered quest. */
export function questStatusMessage(status: QuestStatusName): string {
  switch (status) {
    case 'available': return $localize`:@@campaign.panels.questAvailable:Available`;
    case 'active': return $localize`:@@campaign.panels.questActive:In progress`;
    case 'suspended': return $localize`:@@campaign.panels.questSuspended:Set aside`;
    case 'completed': return $localize`:@@campaign.panels.questCompleted:Completed`;
    case 'failed': return $localize`:@@campaign.panels.questFailed:Failed`;
  }
}

/** Return the localized kind of an ended quest's outcome. */
export function outcomeKindMessage(kind: 'success' | 'failure' | 'alternative'): string {
  switch (kind) {
    case 'success': return $localize`:@@campaign.panels.outcomeSuccess:Success`;
    case 'failure': return $localize`:@@campaign.panels.outcomeFailure:Failure`;
    case 'alternative': return $localize`:@@campaign.panels.outcomeAlternative:Alternative ending`;
  }
}

/** Return whether an objective is done, still open or optional, for text that does not rely on colour. */
export function objectiveStateMessage(satisfied: boolean, optional: boolean): string {
  if (satisfied) return $localize`:@@campaign.panels.objectiveDone:Done`;
  return optional ? $localize`:@@campaign.panels.objectiveOptional:Optional` : $localize`:@@campaign.panels.objectiveOpen:Open`;
}

/** Return the effective value of an attribute and, when conditions changed it, the stored base value. */
export function attributeMessage(attribute: PanelAttribute, locale: string): string {
  const numbers = new Intl.NumberFormat(locale, { maximumFractionDigits: 0 });
  const effective = numbers.format(attribute.effective);
  if (attribute.effective === attribute.base) return effective;
  const base = numbers.format(attribute.base);
  return $localize`:@@campaign.panels.attributeChanged:${effective}:effective: (base ${base}:base:)`;
}

/** Return one active condition with its stacks and the rounds it still lasts. */
export function conditionMessage(condition: PanelCondition, locale: string): string {
  const numbers = new Intl.NumberFormat(locale, { maximumFractionDigits: 0 });
  const name = displayName(condition.name, condition.id);
  const stacks = numbers.format(condition.stacks);
  const rounds = numbers.format(condition.remainingRounds);
  return $localize`:@@campaign.panels.condition:${name}:name: ×${stacks}:stacks:, ${rounds}:rounds: rounds left`;
}

/** Return the stance a known statement is held with; this is never a claim that it is true. */
export function stanceMessage(stance: PanelDiscovery['stance']): string {
  switch (stance) {
    case 'KNOWS': return $localize`:@@campaign.panels.stanceKnows:You know this`;
    case 'BELIEVES': return $localize`:@@campaign.panels.stanceBelieves:You believe this`;
    case 'RUMORED': return $localize`:@@campaign.panels.stanceRumored:A rumor you heard`;
    case 'SUSPECTS': return $localize`:@@campaign.panels.stanceSuspects:You suspect this`;
    case 'DOUBTS': return $localize`:@@campaign.panels.stanceDoubts:You doubt this`;
    case 'COMMON': return $localize`:@@campaign.panels.stanceCommon:Common knowledge`;
  }
}

/** Return who told the player a statement and when, or null when nobody did. Hearsay is marked as such; nothing says if it is true. */
export function informantMessage(discovery: PanelDiscovery, locale: string): string | null {
  const informant = discovery.informant;
  if (informant === null) return null;
  const clock = clockMessage(readClock(discovery.learnedWorldTime), locale);
  return discovery.stance === 'RUMORED'
    ? $localize`:@@campaign.panels.heardFrom:Heard from ${informant}:informant:, ${clock}:clock:. Not verified.`
    : $localize`:@@campaign.panels.toldBy:Told by ${informant}:informant:, ${clock}:clock:`;
}

/** Return the name of a kind of commitment. */
export function promiseKindMessage(kind: PanelPromise['kind']): string {
  switch (kind) {
    case 'PROMISE': return $localize`:@@campaign.panels.kindPromise:Promise`;
    case 'OBLIGATION': return $localize`:@@campaign.panels.kindObligation:Obligation`;
    case 'AGREEMENT': return $localize`:@@campaign.panels.kindAgreement:Agreement`;
  }
}

/** Return who owes what to whom for a promise, with the kind of commitment. */
export function promiseMessage(promise: PanelPromise): string {
  const debtor = promise.debtor ?? '?';
  const creditor = promise.creditor ?? '?';
  const kind = promiseKindMessage(promise.kind);
  switch (promise.direction) {
    case 'YOU_OWE': return $localize`:@@campaign.panels.youOwe:${kind}:kind: · you owe ${creditor}:creditor:`;
    case 'OWED_TO_YOU': return $localize`:@@campaign.panels.owedToYou:${kind}:kind: · ${debtor}:debtor: owes you`;
    default: return $localize`:@@campaign.panels.betweenOthers:${kind}:kind: · ${debtor}:debtor: owes ${creditor}:creditor:`;
  }
}

/**
 * Return what keeps a promise the player owes, or an empty phrase for every other entry. The quest keeps the language of its name and
 * falls back to its identifier.
 */
export function promiseConditionMessage(promise: PanelPromise, quests: readonly PanelQuest[]): Phrase {
  const creditor = promise.creditor ?? '?';
  switch (promise.keptBy) {
    case null: return [];
    case 'word': return plain($localize`:@@campaign.panels.keptByWord:Kept when you tell ${creditor}:creditor: so in person`);
    case 'return': return plain($localize`:@@campaign.panels.keptByReturn:Kept when you speak with ${creditor}:creditor: again after a journey`);
    case 'meeting': return plain($localize`:@@campaign.panels.keptByMeeting:Kept when you are there at the agreed time`);
    case 'debt': return plain($localize`:@@campaign.panels.keptByDebt:Kept when you give ${creditor}:creditor: what you owe in person`);
    case 'quest': {
      const id = promise.questId ?? '?';
      const name = quests.find((quest) => quest.id === id)?.name ?? null;
      return within((quest) => $localize`:@@campaign.panels.keptByQuest:Kept when you complete the quest: ${quest}:quest:`, [{ text: displayName(name, id), lang: name?.locale ?? null }]);
    }
  }
}

/** Return the due time of a promise as a clock reading, or null when it has none. */
export function promiseDueMessage(promise: PanelPromise, locale: string): string | null {
  if (promise.dueWorldTime === null) return null;
  const clock = clockMessage(readClock(promise.dueWorldTime), locale);
  return promise.overdue ? $localize`:@@campaign.panels.overdue:Overdue since ${clock}:due:` : $localize`:@@campaign.panels.due:Due ${clock}:due:`;
}

/** Return what changed a bond and whether it did it good; a quest keeps the language of its name and falls back to its identifier. */
export function bondReasonMessage(reason: PanelBondReason): Phrase {
  const cause = bondCauseMessage(reason);
  switch (reason.effect) {
    case 'better': return within((what) => $localize`:@@campaign.panels.bondBetter:Brought you closer: ${what}:what:`, cause);
    case 'worse': return within((what) => $localize`:@@campaign.panels.bondWorse:Drove you apart: ${what}:what:`, cause);
    case 'mixed': return within((what) => $localize`:@@campaign.panels.bondMixed:Did both good and harm: ${what}:what:`, cause);
  }
}

function bondCauseMessage(reason: PanelBondReason): Phrase {
  switch (reason.cause) {
    case 'spoken-to': return plain($localize`:@@campaign.panels.bondTalk:talking together`);
    case 'gift': return plain($localize`:@@campaign.panels.bondGift:something you gave`);
    case 'trade': return plain($localize`:@@campaign.panels.bondTrade:a trade`);
    case 'promise-kept': return plain($localize`:@@campaign.panels.bondPromiseKept:a promise you kept`);
    case 'promise-broken': return plain($localize`:@@campaign.panels.bondPromiseBroken:a promise you broke`);
    case 'encounter-ended': return plain($localize`:@@campaign.panels.bondFight:how a fight ended`);
    case 'deed': return plain($localize`:@@campaign.panels.bondDeed:what they saw you do`);
    case 'moment-chosen': return plain($localize`:@@campaign.panels.bondMoment:how you handled a moment that asked for a choice`);
    case 'contest-ended': return plain($localize`:@@campaign.panels.bondContest:how it ended when you tried to win them over`);
    case 'quest-ended': return within((quest) => $localize`:@@campaign.panels.bondQuest:how the quest “${quest}:quest:” ended`,
      [{ text: displayName(reason.questName, reason.questId ?? '?'), lang: reason.questName?.locale ?? null }]);
  }
}

/** Say where a romance with somebody stands (P22.7-D), as the player's character knows it. */
export function romanceMessage(standing: RomanceStanding): string {
  switch (standing) {
    case 'interested': return $localize`:@@campaign.romance.interested:You like each other, and you have said so.`;
    case 'courting': return $localize`:@@campaign.romance.courting:You are seeing each other.`;
    case 'together': return $localize`:@@campaign.romance.together:You are a couple.`;
    case 'committed': return $localize`:@@campaign.romance.committed:You have promised each other a life together.`;
    case 'ended': return $localize`:@@campaign.romance.ended:Your romance is over, as you chose.`;
    case 'left': return $localize`:@@campaign.romance.left:Your romance is over: the other person stepped back.`;
  }
}

/** Return the label before the items somebody takes in one way. */
export function tasteMessage(taste: PanelTaste['taste']): string {
  switch (taste) {
    case 'loved': return $localize`:@@campaign.panels.tasteLoved:Loves`;
    case 'liked': return $localize`:@@campaign.panels.tasteLiked:Likes`;
    case 'disliked': return $localize`:@@campaign.panels.tasteDisliked:Dislikes`;
    case 'refuses': return $localize`:@@campaign.panels.tasteRefuses:Does not accept`;
  }
}

/** Split world seconds into the calendar reading the server uses (86,400 seconds a day). */
function readClock(seconds: number): PanelClock {
  const elapsedDays = Math.floor(seconds / 86_400);
  const rest = seconds - elapsedDays * 86_400;
  return { seconds, day: elapsedDays + 1, hour: Math.floor(rest / 3_600), minute: Math.floor((rest % 3_600) / 60), second: rest % 60 };
}
