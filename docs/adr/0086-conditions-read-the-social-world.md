# ADR 0086: Conditions read the social world, and words and settled fights are looked at too

- Status: Accepted (25 December 2026), implemented in P22.8
- Extends [ADR 0025](0025-quest-lifecycle-objective-predicates-and-one-time-rewards.md): nine new conditions, and quests are also looked at
  after plain words. Amends [ADR 0036](0036-explicit-settlement-and-the-return-to-narrative.md) point 7 and
  [ADR 0052](0052-faction-clocks-record-each-caused-change-with-bounded-catch-up.md): what a fight changed is looked at when it is settled,
  and not by the command after it. Amends [ADR 0082](0082-whoever-is-spoken-to-answers-for-themselves.md): a quest that opens or moves on
  with a line no longer takes the answer away from the person spoken to.

## Context

The engine keeps whom the player met, what was said and promised, what the bonds have become, what the player heard and how fights ended.
No condition could ask for any of it. A quest, a topic, a rumor or the change of a life could wait for a visited place, a belonging, another
quest, a standing or the time. In a campaign without fights that leaves almost nothing to build a story from.

Plain words and the end of a fight were not even looked at, because no condition could depend on them. A quest that waits for a talk would
have opened with whatever the player did next.

## Decision

1. **Nine conditions** in the closed world grammar, readable wherever a condition is: `met`, `spokenWith`, `companion`, `bond`, `bondStage`,
   `promise`, `knows`, `heard` and `encounterEnded`. `bond` is a number to compare; the others are so or not. Their exact meaning is in
   [the pack format](../09-adventure-packs.md#7-bounded-expressions-and-effects).
2. **They read the records that already exist**: sightings, events, bond changes, commitments and claims. Nothing new is stored, so they also
   hold for campaigns that began before.
3. **What a command itself says or settles counts with that command.** After words to somebody: that they were met and spoken with, what
   they told, the promise made and the stage begun. After a settlement: the verdict.
4. **What a commit works out afterwards counts from the next command**: the value of a bond, who travels along, who is seen on arrival, how a
   promise ended, and the clocks of factions as before. These follow from the events of a command, and the events are fixed before the
   rules of the world run.
5. **A condition reads the bond as it is**, not as the player last saw it (ADR 0085). The condition belongs to the author. What the player
   sees is only that something became possible.
6. **A promise kept only on the character's word is not `kept`** (ADR 0079), or a quest could be opened by saying so.
7. **Plain words and the settlement of a fight run the quests, the lives and the promises.** Steps of a fight that goes on still do not. Both
   commands stay legal when the pinned pack cannot be read; then nothing waits for them, as with waiting.
8. **What can never be so is refused when the pack is compiled**: a person, stage, dimension, fact or fight that nobody declares, company from
   somebody who never travels along, and knowledge of a rumor that is not true. Bonds, stages, company and facts can be asked only of this
   pack's own people and places; meetings, talks, promises and fights also of a dependency's.
9. **The journal is not part of a talk.** A quest that becomes available or an objective that is reached with a line is left out of what the
   person hears, and they still answer for themselves. A line that ends a quest stays with the narrator, because an ending has consequences
   in the world.

## Alternatives

- One condition that searches the events: it would tie packs to the names and fields of events, and a wrong name would never be found.
- Read bonds as the player last saw them: a story would wait for a meeting to notice what it has already caused.
- Look at the quests once more after the rules of the world, so that a bond counts at once: the number of events is fixed before, and each
  round could cause the next.
- Let the author mark a talk as important: every talk already has an event, and a topic can be asked for through what it teaches.
- Moments seen, choices made, and the part of the day: they need things that do not exist yet (P22.10, P22.11).

## Consequences

- No migration, and no new event, command or refusal. A receipt of `SPEAK` or `SETTLE_ENCOUNTER` can now carry `quests`.
- Only what the conditions of the pinned pack name is read, so a pack that uses none of this pays nothing.
- A quest, a rumor or a life that has begun stays begun when a bond falls again. A topic is offered only while its condition holds.
- Nothing finds a circle in the social world, such as a stage whose scene waits for that stage. Such a condition never holds.
- Talks and fights are looked up in the events of the campaign. How long that takes in a very long campaign has not been measured.

## Verification

`QuestPredicateTest`, `PackCompilerTest`, `CombatPackTest`, `LocalActionResolverTest` and `SocialConditionsTest` cover the rules above, the
last one on a real campaign with one quest for each condition. They were written and not executed. A static analysis of the backend sources
reports no error; it builds nothing and does not read SQL.
