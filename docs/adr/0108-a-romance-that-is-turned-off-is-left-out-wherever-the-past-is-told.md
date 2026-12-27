# ADR 0108: A romance that is turned off is left out wherever the past is told

- Status: Accepted (27 December 2026). Implemented as a correction of P22.7-D; written, not built and not run
- Carries out decision 8 of [ADR 0091](0091-a-romance-is-a-question-with-an-answer-and-is-off-by-default.md) and closes the gap named in
  [ADR 0106](0106-chapters-retell-summaries-and-books-retell-chapters.md) and [ADR 0107](0107-the-player-turns-the-story-memory-on.md)

## Context

ADR 0091 says that a romance the player has turned off is absent: nothing is offered, asked or told, on the page or to a model, and what was recorded
shows again when it is turned on. The offers, the bonds and the turning points did so. The past did not. The journal still listed the questions
and answers. A model was still told them by the recent events, the earlier scenes, the memories of a person, the summaries and the chapters. And a conversation
with a model that was open when the player turned romance off went on with everything it had been told.

## Decision

1. **One rule says what may be told** (`Romances.MAY_BE_TOLD`): an event `ROMANCE_ANSWERED` or `ROMANCE_ENDED` only while the player allows romance in
   that playthrough. Everything that tells the past again asks it. It is read each time and stored nowhere.
2. **A narration follows its command.** One that told a command with such an event is not given to a model again. The page goes on showing it
   where the player read it.
3. **A text is left out whole.** A summary, chapter or book written from such an event is not told while romance is off. It is not written again: the
   texts below it come up by themselves, and only the summary that tells the event is missing.
4. **What is written meanwhile leaves the events out**, so that it can be told now and later.
5. **A conversation belongs to what it may hold.** A conversation with a model is bound to the hash of its audience policy. That hash is another one when
   the context of a task may tell of a romance (`Romances.policy`): the player allows romance, or the command being told is itself a step of one. So the
   first task after the switch begins a new conversation, which is told the story by the rules above, and one that may know of the romance is never gone on
   with by a task that may not.
6. **Turned on again, what was written is told again** at once, and nothing is written a second time.

## Alternatives

- **Write the summaries again without it.** It would cost requests, and as many again when it is turned on.
- **Cut sentences out of a text.** Nothing says which sentence comes from which event.
- **Delete the events or the texts.** The player may want it back, and events are never deleted.
- **Hide the narrations on the page too.** They are what the player read, and a story with holes is harder to follow than one with a scene from before.
- **Only tell the models not to mention it.** What a model is not told, it cannot repeat.
- **End the open conversations when the switch is turned.** This was written first. A task that had read its context before, or that narrates an earlier step
  afterwards, would have opened a new conversation with the romance in it, and that one would have gone on.

## Consequences

- Only what the engine recorded as a step can be left out. Words of the player or of a narration that speak of love without such an event stay, because
  nothing marks them.
- While it is off, a model does not know what else happened in the stretch of such a summary, unless a turning point says it. That is up to 32 events
  for each.
- A command that was committed before is still narrated as it happened, also when it is narrated again. So is a task whose context was read before. The next
  one begins a new conversation.
- An event of a romance inside a stretch that was summarized while it was off is told by no summary, chapter or book, also when it is turned on again, because
  that stretch counts as told. A model then has it from the recent events, a search, the scenes, the memories of a person and, for a yes or an ending, the
  turning points. At the edge of such a stretch it can still get a summary of its own.
- A summary left out while a chapter was written across it is not part of that chapter. When romance is on again it is told beside it.
- Turning it off or on costs what a renewal costs: the next task of each conversation carries the continuity block.
- The page of a turn is still reached by going from one turn to the next. It shows the passages of such a command and no line under what happened.
- A person with memories that are left out is said to have others that are not listed, which is also said of those that find no room. Saying that there is none
  would be false.
- The resume card calls the summary `STALE` while every one is left out.
