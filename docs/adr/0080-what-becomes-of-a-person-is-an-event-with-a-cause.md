# ADR 0080: What becomes of a person is an event with a cause

- Status: Accepted (25 December 2026), implemented in P22.6-A
- Builds on the presence rules of [ADR 0049](0049-npc-schedules-witnesses-and-first-hand-reports.md), on facts that can be told
  ([ADR 0077](0077-a-question-teaches-facts-the-author-wrote.md)) and on audience isolation
  ([ADR 0007](0007-audience-isolation.md)).

## Context

Every person of a pack stood in the world for ever. Nobody could be taken away, leave or die, except in the narrator's words, and then
they were standing there again in the next scene. A long story needs people who are lost and found, and the engine has to be the one
that knows it.

## Decision

1. **A person is `ACTIVE`, `AWAY`, `CAPTIVE` or `DEAD`.** The pack's author says how a person starts and lists up to eight changes in
   the optional `life` of the NPC. Without it nothing changes, and existing people and packs stay as they are.
2. **A change is a condition, a new status and a fact.** The condition reads what the player did and the time, like a quest's. The fact
   is one of the person's own and says what happened in the author's words.
3. **A change happens in the player's command**, after its quests, once in a campaign, and at most one to a person at a time. The first
   one in the author's order that is due wins. It never happens in a fight, on a read or by itself.
4. **Its cause is an event of that command**, `LIFE_CHANGED`. An immutable row keeps the change with the event, the revision and the
   time. The database refuses a status without such a row, and any change of somebody who is dead.
5. **Who is there sees it.** When the player perceives the person where the command leaves them, the event is public, the narrator tells
   it, and the player knows the fact as something they saw. Otherwise the event is internal, and nothing the player reads says that
   anything happened.
6. **Everybody else has to be told.** The words are an ordinary fact, so a topic or a rumor can carry them. Until the change has
   happened no topic teaches the fact, a question whose whole answer is still to come is not listed, and no rumor of it starts.
7. **Somebody away or dead is in no place.** Every rule that asks who is present then leaves them out without knowing why: they are
   not seen, listed, addressed, traded with or given to. They keep no routine, send and hear no news and do not travel along.
8. **A captive is held in one place.** The player can find them, talk to them and give them things. They do not trade, keep no routine,
   do not travel along and neither send nor hear news. The narrator is told that they are held.
9. **Nobody speaks after they are gone**: whoever dies or goes away in the narrated command is no speaker of that scene.
10. **`DEAD` is final.** Only an explicit correction by the owner may undo it, and that correction does not exist yet.

The policy label of the narrator becomes `rpgengine.narration.public-policy.v9`, which renews every narrator session.

## Alternatives

- A status the narrator or the planner sets: a sentence of a model would kill somebody, and nothing would say why.
- A flag on the person without a history: nobody could later say when and by what it happened, and a wrong value could not be found.
- Keep the place of the dead and filter by status: each present and future reader of who is present would have to remember the filter.
- Show the status of everybody on the page: the player would learn of a death that nobody told them about.
- Run every change that is due at once: a person could be taken, freed and killed in one wait, with nothing to see in between.
- Free text for what happened, beside the facts: it could not be asked about, translated or known.

## Consequences

- What the player knows about somebody's fate is in "What you know". A page about each person comes with the book (P22.9).
- A change that depends on a faction clock counts from the next command, because clocks advance after the plan is made.
- People of the world who were present do not remember it yet; their memory comes with P22.6-B.
- An open promise to somebody who is gone stays open until its time is over.
- A defeat in a fight kills nobody. What a defeat means is decided with P22.12.
- News that a captive missed reaches them after they are free, dated when it would have arrived.
- The author has to mind the public texts: a question that names somebody's fate gives it away, and the compiler does not check it.
- Existing playthroughs keep the version they started with, in which nothing becomes of anybody.
