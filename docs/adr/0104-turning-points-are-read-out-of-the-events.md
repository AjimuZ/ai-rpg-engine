# ADR 0104: Turning points are read out of the events, and no model chooses them

- Status: Accepted (26 December 2026). Implemented in P22.13-A; written, not built and not run
- Builds on [ADR 0007](0007-audience-isolation.md) (every context has one audience), [ADR 0081](0081-people-remember-what-they-were-part-of-or-saw.md)
  (what people remember) and [ADR 0087](0087-the-book-is-read-from-what-play-has-stored.md) (the book is read from what play has stored)

## Context

After some hundred turns two readers need the story in a few lines. The player opens the book and finds a chronicle in which "Mara waits ten
minutes" stands beside "Mara breaks her promise". A model that has lost its conversation gets the newest events that fit and, if summaries
are on, one summary of a part of the story. The day somebody died can be in neither.

[Section 11 of the plan](../37-long-campaigns-and-social-play.md#11-memory-for-hundreds-of-turns) asks for milestones: computed from typed
events, with one scale of importance, a list the model cannot lose. The chapters that follow in P22.13 will be written from summaries plus
this list, so it must not depend on either.

## Decision

1. **A turning point is a stored event of a certain kind.** `panels.Milestones.Kind` lists the kinds, each with the event types and a condition
   on the stored values. An event has the first kind that fits. Nobody writes them down: there is no table, no job and no model call, so
   playthroughs that exist already have theirs, except what point 3 takes from people's memories, and none can be out of step with the events.
2. **One scale of three weights.** 3 is what cannot be undone: an ending, a death, a quest that ended, a broken promise, two who became a couple
   or parted. 2 is what changes how things stand: somebody captured, freed, gone or back, a bond that became more, a yes on the way to a
   romance, somebody who joins or leaves, a fact that answers a quest, a contest decided, a choice in a moment, a lost fight, a promise kept.
   1 is what begins something or is worth a line: a first meeting, a promise made or released, a quest accepted, any other end of a fight, a
   new level. Walking, waiting, talk, trade, rumors and activities are none.
3. **Three kinds come from what people remember**, because no event says them: the first thing that happened between the character and somebody,
   and who began or stopped travelling along. They count only if the character noticed them. Somebody who only leaves, returns or loses their
   freedom before the character's eyes is not met by that. People remember since migration V46. What was before is missing, and somebody the
   character had already talked with then is not said to be met at the next talk.
4. **Only what the player may know, in the words of the present.** `PUBLIC` events alone are read. A death nobody told the player about is none;
   the day they are told, the news is. People are called what the player calls them now. A fact that was corrected since is left out, because
   its event still has the old words. A death or a departure the character saw stays, without those words. While the player has romance turned
   off, nothing of it is told ([ADR 0091](0091-a-romance-is-a-question-with-an-answer-and-is-off-by-default.md)). That the other person stepped back is no event: it is added to the
   line in which the two became a couple, once the player can know it.
5. **The book filters its chronicle by them.** It is a view of the chronicle and no section of its own: it has no pages, marks or counts,
   its lines lead to the same turns, and reading it marks nothing as read.
6. **A context for the public or the privileged audience has them as one item**, with the standing `milestone`, above the summary. At most 24 with 2,400
   bytes of text are chosen, the heaviest first and among equals the newest. They are told oldest first, each with its moment and its
   `event:` reference, and `leftOut` counts the rest. A character's own context has none, because it has no history at all. The summarizer has
   none either: a summary is written from events, not from a choice of them.

## Alternatives

- **Write them down when they happen.** It would make the read cheaper, but it needs a migration, a way to fill in old playthroughs, and a
  repair whenever the scale changes or a fact is corrected.
- **Let a model choose.** It costs, it can forget, and it could make a turning point of something that was only said.
- **Weigh every event and sort the whole history by it.** The ranking of a context does that already with recency; what was missing is the
  short list that stays when nothing else does.

## Consequences

- A new event type is no turning point until somebody adds it to `Kind`. Nothing reminds them.
- Every read goes through the public events of those types and the memories of the playthrough. The time this takes after 500 turns is not
  measured ([checks still to run](../38-checks-still-to-run.md)).
- The block a renewed AI session starts with may be larger: 6,400 estimated tokens instead of 4,000, because the list stands beside the newest events
  and the summary, and about 1,000 of them are the fixed parts of the block.
- A line for a model has at most 240 characters. What makes it a turning point often stands at its end, so its quotations are cut first.
- If a couple finds together again after the other person stepped back, the older line no longer says that it had ended.
- Whether a model tells a better story with the list is not known. The probes of P22.3 will compare.
