# ADR 0101: A question of a quest has three ways to its answer, and the compiler counts them

- Status: Accepted (26 December 2026). Implemented in P22.12-C; written, not built and not run
- Builds on [ADR 0077](0077-a-question-teaches-facts-the-author-wrote.md) (facts of a pack that somebody tells), on
  [ADR 0095](0095-an-activity-is-what-the-author-offers-at-a-place.md) and
  [ADR 0099](0099-an-attempt-shows-its-chance-and-is-rolled-once.md) (activities, and attempts among them) and on
  [ADR 0086](0086-conditions-read-the-social-world.md) (the condition `knows`)

## Context

Until now a character learned a fact of the story only from a person. Nobody could search a room, and a quest could not ask a question. The
[plan for long campaigns](../37-long-campaigns-and-social-play.md) asks for investigations, and for a check that every required discovery can be
made in three ways: a story must not stop because one person was not asked or one roll failed.

## Decision

1. **An activity can find something out.** Its optional `reveals` names up to four facts of places and people of the pack, as a topic does. With
   a check they are found only when it succeeds. What is found is the public event `FACT_LEARNED` without an informant, in the author's words,
   and the character knows it as something they observed. It is the same record as when somebody tells it, so nothing is learned twice.
2. **The player reads that there is something to find, not what.** The list of actions says for such an activity whether it can still find
   something new. Nobody spends an hour, or a roll, on what the character already knows.
3. **An objective can be a question.** `discovery` names a fact in place of the condition `when`; the description of the objective is the question.
   Knowing the fact meets it while the quest is under way, whoever or whatever led there, also when it was known before the quest began. The
   quest then shows the answer.
4. **The compiler counts the ways.** A discovery the quest needs has at least three, an `optional` one at least one. A way is another person who
   tells the fact or another activity that finds it: two topics of one person are one way. A pack with fewer is refused at the objective, and the
   message names the ways there are.
5. **A way that needs the answer is no way.** What only somebody who already knows the fact can do does not count, also when the circle goes
   through other facts, or through one that is only ever learned together with the answer.
6. **The dice may not close the last way.** At least one way is lasting: a person, an activity without a check, or one that can be tried again
   because its limit is not for the whole campaign. Whatever has to be known before it must be found out in lasting ways too.
7. **A fact that is asked for and never taught is a warning.** When a condition `knows` or a want of a
   [contest](0100-a-person-is-won-over-in-a-short-race.md) reads a fact that no topic tells, no activity finds and no change of a life shows, the
   import report says so once for each fact (`FACT_NOT_TAUGHT`).

## Alternatives

- A graph of clues with nodes of its own. Facts, topics and activities already say who knows what; a second description would drift away from them.
- Counting ways while the game runs, and adding a clue when the player is stuck. The model would write the story's evidence, and a playthrough
  could not be checked before it is played.
- A way for each topic. An author could write the same person three times, and one death would close all three.
- Refusing a pack for a condition that reads an untaught fact. It only leaves a branch closed, and older packs would no longer be importable for
  it.
- Saying what an activity finds. It would answer the question of the quest before anybody looked.

## Consequences

- The check is a floor and no proof. It looks at what must be known first, not at other conditions: three people who all wait for the same event
  count as three ways, and so do people who may die or places nobody can reach. Whether an attempt has any chance is not looked at either.
- A change of a life teaches its fact only to who is there, so it never counts as a way. It can still open one.
- Rumors do not count: hearsay does not meet a discovery, except when somebody tells it as known.
- A fact the world corrected answers nothing any more. The objective stays met, because it was met.
- The answer is read from the playthrough's own record of the fact, like "What you know". It is in the language the playthrough had when the
  fact first came into it, as told, found or going round as a rumor, and stays in it.
- What a change of a life shows is known after the quests of that command were looked at. It meets a discovery with the next command.
- A pack asks for at most 64 discoveries in all its quests. There is no migration: a fact found is stored like a fact told.
- `finds` can be false for something that has not happened yet, and true again later.
- Typed words do not propose an activity, so they do not search either.
