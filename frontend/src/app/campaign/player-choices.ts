/**
 * What the player may decide between fights (P13.6-G): spend growth points and take items a defeated opponent left. Lists the
 * decisions the panels offer, validates one against them and builds the closed `ADVANCE_CHARACTER` or `CLAIM_LOOT` command.
 *
 * Everything here is pure and total. A growth choice the engine refuses is never a decision, however it is named, and nothing is
 * priced or judged here: the page repeats what the engine listed at one revision, and the engine checks the command again.
 */
import { TacticalCommand } from './combat-actions';
import { GrowthKind, PlayPanels } from './campaign-protocol';

/** One decision: a single growth step, or one lot taken whole. */
export type PlayerChoice =
  | { readonly kind: 'advance'; readonly part: GrowthKind; readonly id: string }
  | { readonly kind: 'loot'; readonly encounterId: string; readonly lotId: string };

/** A listed decision with its stable key. */
export interface PlayerChoiceEntry { readonly key: string; readonly choice: PlayerChoice }

/** Result of validating one decision: the command, or the refusal and nothing to send. */
export type PlayerChoiceResolution =
  | { readonly ok: true; readonly command: TacticalCommand }
  | { readonly ok: false; readonly refusal: 'NOT_LISTED' };

/**
 * Stable identity of a decision. It never collides with the key of a tactical choice or of a fight entry, so a lost reply to one
 * never lends its request identity to another.
 */
export function playerChoiceKey(choice: PlayerChoice): string {
  return choice.kind === 'advance' ? `advance:${choice.part}:${choice.id}` : `loot:${choice.encounterId}:${choice.lotId}`;
}

/**
 * List every decision the panels offer now: the growth choices without a refusal in the engine's order, then the lots.
 *
 * @returns an empty list without panels or when the content declares neither growth nor carried items
 */
export function playerChoices(panels: PlayPanels | null): PlayerChoiceEntry[] {
  if (panels === null) return [];
  const choices: PlayerChoice[] = [
    ...(panels.advancement?.choices ?? []).filter((offer) => offer.refusal === null)
      .map((offer): PlayerChoice => ({ kind: 'advance', part: offer.kind, id: offer.id })),
    ...panels.loot.map((lot): PlayerChoice => ({ kind: 'loot', encounterId: lot.encounterId, lotId: lot.lotId })),
  ];
  return choices.map((choice) => ({ key: playerChoiceKey(choice), choice }));
}

/**
 * Validate one decision against the panels and build its command.
 *
 * Contract: returns a command only for a decision {@link playerChoices} lists for the same panels. The payload names the decision
 * alone, never a price, a value, an item or a quantity, because the engine decides those.
 */
export function resolvePlayerChoice(panels: PlayPanels | null, choice: PlayerChoice): PlayerChoiceResolution {
  const key = playerChoiceKey(choice);
  if (!playerChoices(panels).some((entry) => entry.key === key)) return { ok: false, refusal: 'NOT_LISTED' };
  return { ok: true, command: choice.kind === 'advance'
    ? { commandType: 'ADVANCE_CHARACTER', payload: { kind: choice.part, id: choice.id } }
    : { commandType: 'CLAIM_LOOT', payload: { encounterId: choice.encounterId, lotId: choice.lotId } } };
}
