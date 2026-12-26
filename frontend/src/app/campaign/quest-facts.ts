/**
 * What a quest asks for and how it ended (P10.5): its objectives with their state in words and what the character found out (P22.12-C),
 * its outcome and the reward. The panels and
 * the book (P22.9) show the same facts, so both use this part.
 */
import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import { displayName, objectiveStateMessage, outcomeKindMessage } from './campaign-messages';
import { PanelQuest, PanelText } from './campaign-protocol';

/** The source language of the first text that has no reviewed translation, or null when none fell back. */
export function fallbackLocale(texts: readonly (PanelText | null)[]): 'en' | 'it' | null {
  return texts.find((text) => text?.fallback)?.locale ?? null;
}

/** Every text of a quest that can fall back to the source language. */
export function questTexts(quest: PanelQuest): readonly (PanelText | null)[] {
  return [quest.name, quest.summary, quest.outcome?.description ?? null, ...quest.objectives.flatMap((objective) => [objective.description, objective.answer])];
}

/** Show the objectives and the outcome; a quest without either shows nothing. */
@Component({
  selector: 'app-quest-facts', changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (quest().objectives.length > 0) {
      <ul class="objectives">
        @for (objective of quest().objectives; track objective.id) {
          <li [attr.data-objective]="objective.id" [attr.data-satisfied]="objective.satisfied">
            <span class="objective-state">{{ objectiveText(objective.satisfied, objective.optional) }}</span> ·
            <span [attr.lang]="objective.description?.locale ?? null">{{ name(objective.description, objective.id) }}</span>
            @if (objective.answer; as answer) {
              <p class="muted" data-answer><ng-container i18n="@@campaign.panels.answer">You found out:</ng-container>&ngsp;<span [attr.lang]="answer.locale">{{ answer.text }}</span></p>
            }
          </li>
        }
      </ul>
    }
    @if (quest().outcome; as outcome) {
      <p data-outcome>{{ outcomeText(outcome.kind) }}@if (outcome.description; as description) { · <span [attr.lang]="description.locale">{{ description.text }}</span> }</p>
      @if (outcome.rewards.length > 0) {
        <ul class="rewards" [attr.aria-label]="rewardsLabel">
          @for (reward of outcome.rewards; track reward.itemId) { <li><span [attr.lang]="reward.name?.locale ?? null">{{ name(reward.name, reward.itemId) }}</span> × {{ reward.quantity }}</li> }
        </ul>
      }
    }
  `,
})
export class QuestFacts {
  readonly quest = input.required<PanelQuest>();
  readonly rewardsLabel = $localize`:@@campaign.panels.rewards:Reward`;
  readonly name = displayName;
  readonly objectiveText = objectiveStateMessage;
  readonly outcomeText = outcomeKindMessage;
}
