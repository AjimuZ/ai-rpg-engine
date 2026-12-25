/**
 * Localized wording for growth choices and items left behind (P13.6-G).
 *
 * Every sentence is a `$localize` message with a stable ID and named placeholders; numbers arrive already formatted for the compiled
 * locale. Names of skills, abilities, items and opponents never enter a sentence here: the component renders them on their own, so
 * each keeps the language it is written in. Refusal codes come from a closed list and are never shown.
 */
import { campaignErrorMessage } from './campaign-messages';
import { GrowthKind, GrowthRefusal, PanelGrowth, PanelGrowthChoice, PanelNeed } from './campaign-protocol';

/** Fixed labels of the two sections and their shared review. */
export function playerChoiceLabels() {
  return {
    title: $localize`:@@growth.title:Growth`,
    help: $localize`:@@growth.help:Points wait until you spend them. Every choice is yours and cannot be taken back.`,
    none: $localize`:@@growth.none:There is nothing left to improve.`,
    needs: $localize`:@@growth.needs:Requirements`,
    raise: $localize`:@@growth.raise:Raise`,
    learn: $localize`:@@growth.learn:Learn`,
    binds: $localize`:@@growth.binds:This spends the points and cannot be taken back.`,
    locked: $localize`:@@growth.locked:You can do this again when nothing is blocking the story, for example after the fight.`,
    lootTitle: $localize`:@@growth.lootTitle:Items left behind here`,
    lootHelp: $localize`:@@growth.lootHelp:Defeated opponents left these. Nothing is taken until you confirm it.`,
    lootFrom: $localize`:@@growth.lootFrom:Carried by`,
    take: $localize`:@@growth.take:Take`,
    lootBinds: $localize`:@@growth.lootBinds:You take everything in this entry, once.`,
    previewTitle: $localize`:@@combat.previewTitle:Review before sending`,
    confirm: $localize`:@@combat.confirm:Confirm and send`,
    cancel: $localize`:@@combat.cancel:Do not send`,
    sending: $localize`:@@combat.sending:Sending…`,
  };
}

/** Return the heading of one group of growth choices, as the character sheet names it. */
export function growthGroupMessage(kind: GrowthKind): string {
  switch (kind) {
    case 'attribute': return $localize`:@@campaign.panels.attributes:Attributes`;
    case 'skill': return $localize`:@@campaign.panels.skills:Skills`;
    case 'ability': return $localize`:@@campaign.panels.abilities:Abilities`;
  }
}

/** Return how many choices of a group can be bought now. */
export function growthAvailableMessage(count: string): string {
  return $localize`:@@growth.available:available now: ${count}:count:`;
}

/** Return the level. */
export function growthLevelMessage(growth: PanelGrowth, format: (value: number) => string): string {
  const level = format(growth.level);
  return $localize`:@@growth.level:Level ${level}:level:`;
}

/** Return the experience with the total the next level needs, or that no higher level exists. */
export function growthProgressMessage(growth: PanelGrowth, format: (value: number) => string): string {
  const xp = format(growth.experience);
  if (growth.nextLevel === null) return $localize`:@@growth.progressTop:${xp}:xp: experience points; this is the highest level of this adventure`;
  const next = format(growth.level + 1);
  const threshold = format(growth.nextLevel);
  return $localize`:@@growth.progress:${xp}:xp: experience points; level ${next}:next: at ${threshold}:threshold:`;
}

/** Return the points waiting to be spent. */
export function growthPointsMessage(growth: PanelGrowth, format: (value: number) => string): string {
  const training = format(growth.trainingPoints);
  const attribute = format(growth.attributePoints);
  return $localize`:@@growth.points:Points to spend: ${training}:training: training, ${attribute}:attribute: attribute`;
}

/** Return the step and the price of one choice; learning an ability has a price and no step. */
export function growthStepMessage(choice: PanelGrowthChoice, format: (value: number) => string): string {
  const parts: string[] = [];
  if (choice.kind !== 'ability') {
    const before = format(choice.from);
    const after = format(choice.to);
    parts.push($localize`:@@growth.step:from ${before}:before: to ${after}:after:`);
  }
  if (choice.trainingCost > 0) {
    const points = format(choice.trainingCost);
    parts.push($localize`:@@growth.costTraining:training points needed: ${points}:points:`);
  }
  if (choice.attributeCost > 0) {
    const points = format(choice.attributeCost);
    parts.push($localize`:@@growth.costAttribute:attribute points needed: ${points}:points:`);
  }
  return parts.join(' · ');
}

/** Return what one prerequisite asks and whether it is met; its name is rendered beside it. */
export function growthNeedMessage(need: PanelNeed, format: (value: number) => string): string {
  if (need.kind === 'ability') {
    return need.met ? $localize`:@@growth.needLearned:learned` : $localize`:@@growth.needNotLearned:not learned yet`;
  }
  const rank = format(need.rank);
  return need.met ? $localize`:@@growth.needRankMet:rank ${rank}:rank:, reached` : $localize`:@@growth.needRankOpen:rank ${rank}:rank:, not reached yet`;
}

/** Return why a choice cannot be bought now. */
export function growthRefusalMessage(refusal: GrowthRefusal): string {
  switch (refusal) {
    case 'RANK_CAP': return $localize`:@@growth.refusedRank:This skill cannot rise further at your level.`;
    case 'ATTRIBUTE_CAP': return $localize`:@@growth.refusedAttribute:This attribute is at its highest value.`;
    case 'PREREQUISITE_MISSING': return $localize`:@@growth.refusedPrerequisite:You do not meet the requirements yet.`;
    case 'NOT_ENOUGH_TRAINING': return $localize`:@@growth.refusedTraining:You do not have enough training points.`;
    case 'NO_ATTRIBUTE_POINT': return $localize`:@@growth.refusedAttributePoint:You have no attribute point to spend.`;
    default: return $localize`:@@growth.refusedOther:This choice is not available.`;
  }
}

/** Return why the last confirmed decision did not go through; an unknown code gets the generic sentence. */
export function playerChoiceProblemMessage(code: string): string {
  switch (code) {
    case 'LOST': return $localize`:@@combat.sendLost:The reply was lost. If you repeat the action, it is played at most once.`;
    case 'NOT_LISTED': return $localize`:@@combat.refusedUnavailable:That action is not available now. Nothing changed.`;
    default: return campaignErrorMessage(code);
  }
}
