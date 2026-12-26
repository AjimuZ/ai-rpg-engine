# ADR 0095: An activity is what the author offers at a place, and its event is its only count

- Status: Accepted (26 December 2026). Implemented in P22.10-C; written, not built and not run
- Builds on [ADR 0094](0094-a-calendar-names-the-moments-of-the-one-clock.md) (the hours of a day), [ADR 0026](0026-bounded-world-clock-travel-duration-and-rest.md)
  (rest and the clock) and [ADR 0024](0024-atomic-item-commands-and-source-linked-creation.md) (items used up and created)

## Context

Outside fights and quests a player can walk, wait, rest and talk. Helping at a stall for an evening or studying by a lamp can be written in
the composer, but nothing in the world answers: no time passes, nothing is used up and nothing comes of it. P22.10 adds activities: something
to do at a place, at certain hours, with a duration, a cost and a result.

## Decision

1. **The author declares activities as a rule**, `ruleType: activities`: a name, a description, minutes, and optionally one place or a tag of
   places, parts of the day, weekdays, a condition, costs, items used up, effects and a limit. The player names one and chooses nothing else.
   Typed words never create an activity.
2. **What comes of it uses the effects of items**: recover, change a resource, create an item, and a condition among them. Effects of a fight
   and effects on others are refused when the pack is compiled. A deeper bond, a fact or a quest comes from a scene, a topic or a condition,
   which already exist.
3. **It always takes time**, 1 minute to one day. The clock moves by exactly that, so everything that waits for time follows in the same commit.
   Only the moment it begins is checked against its hours: an activity that begins in the evening may end at night.
4. **Everything it takes is there before it begins.** Resources and items are checked at admission and taken in the commit, items from the
   largest stacks and never one that is worn. There is no half activity and no interruption.
5. **How often it was done is counted from its event.** Each time writes one public `ACTIVITY_DONE` with the day it began on. The limit, by
   day or for the whole campaign, and the condition `timesDone` both count these rows. There is no counter that could disagree with them.
6. **The command counts itself.** A quest or a life that waits for the third time sees it in the commit of the third time.
7. **The player sees what exists and why it is closed.** The list names an activity of this place that has other hours, was done as often as
   it can be or asks for more than the player has. One whose condition is not met, or that belongs elsewhere, is not listed, and its refusal
   says no more than that of an unknown one.

## Alternatives

- Activities invented by the model from typed words. Their price and result would have to be invented too, and could not be checked.
- A rest with a cost. A rest restores by policy and can be interrupted; giving it items, limits and results would make two things of one.
- An item with a use, held by the place. The player would have to hold it, and an item has no hours and no duration.
- A table with one counter for each activity. It repeats what the event history says and would need a migration, a backup entry and a rule for
  corrections.
- An activity closed at its last minute too. The player would have to compute when to begin, and a day would have hours in which nothing fits.
- Hiding what is closed. The player would not know that the stall opens in the evening.

## Consequences

- No migration. The event rows are read by campaign, actor and type; only a pack with a limit or with `timesDone` causes the read.
- Units used up are recorded by `ITEM_USED` and, for activities, by `ITEM_SPENT`. The comment in migration V19 names only the first.
- Nobody in the world remembers an activity, and doing one together with somebody is not possible. A meeting (P22.10-D) is the way to spend
  time with a person.
- The interpretation of typed words does not propose activities yet; the list does.
- An author can write an activity that earns more than it costs. The limit is the tool against repeating it, and nothing checks the balance.
