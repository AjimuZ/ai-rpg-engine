# ADR 0099: An attempt shows its chance before it is made, and is rolled once

- Status: Accepted (26 December 2026). Implemented in P22.12-A; written, not built and not run
- Builds on [ADR 0095](0095-an-activity-is-what-the-author-offers-at-a-place.md) (activities) and on the check of
  [gameplay modules](../10-gameplay-modules.md#2-exploration-and-action-resolution)

## Context

Outside a fight nothing can fail. An activity always gives what its author wrote, so the attributes and skills of a character matter only in
combat. The formula for an uncertain action has been in the design from the beginning: two ten-sided dice, the attribute, the skill and what
helps or hinders, against a difficulty that the player knows before they commit themselves. Nothing used it.

## Decision

1. **An attempt is an activity with a `check`.** The place, the hours, the price, the limit, the list and the command are those of activities.
   The check adds one attribute, at most one skill, a difficulty, up to four circumstances and what is told either way.
2. **The formula is the one of docs/10.** `2d10 + attribute + skill + circumstances` has to reach 8, 12, 16, 20 or 24: routine, demanding,
   difficult, severe, exceptional. The attribute is the one the character has now, with its conditions. All circumstances together count for
   three at most, in both directions. No value of a die succeeds or fails by itself.
3. **The player sees everything that decides it, before.** The list names the difficulty with its number, every part of the bonus with its
   reason, and the chance, counted exactly over the hundred pairs of dice. One function works out these figures for the list, for the rules
   and for the result. A circumstance that does not count now is not mentioned.
4. **No dice where nothing is uncertain.** An attempt that every pair of dice would bring off succeeds without a roll. One that no pair could
   bring off is listed with that reason and refused, and costs nothing.
5. **What it takes is gone either way.** Time, costs and items are spent, and the attempt counts for the limit. The effects of the activity
   come only with a success. After a failure an optional `setback` happens, with the same closed effects.
6. **It is rolled once.** The dice are drawn and recorded in the commit of the command, like every draw. The same request sent again answers
   from its receipt. Trying again is a new command, which takes the time and the price again.
7. **The event says how it went, in the author's words, and the narrator tells that.** The instruction forbids telling the opposite, half a
   success or a second try, and adding a wound or a loss that no event names. The dice are for the player, not for the narrator.
8. **A condition can ask for a success**: `succeeded` is true once the attempt was brought off, from the same command on.

## Alternatives

- Letting a model choose the attribute and the difficulty of anything the player types. The model would then decide the rules, and the player
  could not know the chance before. An author's list is smaller and can be checked when the pack is compiled.
- Hiding the difficulty until the roll. It is what many tables do; here nobody could be asked what they are getting into.
- Degrees of success. docs/10 allows a benefit for a margin of six or more. It would need a third text and a third list of effects for every
  attempt, and none of the included adventures needs it yet.
- A second roll for a price. It makes the first one meaningless when the price is low, and is a rule of its own when it is not.
- A definition kind of its own. It would repeat everything an activity already has.

## Consequences

- There is no migration. The result is part of the event `ACTIVITY_DONE`, and `succeeded` reads that event.
- A failure without a `setback` and without a `limit` only costs time. An author who wants it to matter sets one of the two.
- A circumstance is shown with its reason while it counts. An author must not write a secret into it.
- A character made for another pack is not offered an attempt, because an attribute is a word of its own pack, like the resource of a cost.
- The instructions of the narrator change, so their policy label becomes `rpgengine.narration.public-policy.v17`, which renews the sessions.
- Contests with another person and investigations build on this check in the next parts of P22.12.
