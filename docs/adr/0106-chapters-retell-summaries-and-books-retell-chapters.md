# ADR 0106: Chapters retell summaries, and books retell chapters

- Status: Accepted (27 December 2026). Implemented in P22.13-C; written, not built and not run
- Builds on [ADR 0105](0105-pressure-asks-for-a-summary-and-play-does-not-make-one-stale.md) (summaries that last) and
  [ADR 0104](0104-turning-points-are-read-out-of-the-events.md) (turning points)

## Context

A context has one summary, the newest. It tells at most 32 events. What came before it is told by the turning points alone: at most 24 lines such as
"promised", "died", "joined", without what led to them. The older summaries are kept, but nothing reads them. After 500 actions there are
an estimated 40 to 110 of them, far more than a context can hold.

[Section 11 of the plan](../37-long-campaigns-and-social-play.md#11-memory-for-hundreds-of-turns) asks for chapters above the summaries and books above
the chapters, with the newest told in full and older ones in one sentence. It also names the danger: a summary of summaries silently loses what matters.

## Decision

1. **A chapter retells three to six consecutive summaries.** It closes when a quest or the story ended in the last of them, otherwise at six. A
   hole between two chapters, which a correction leaves, is retold with as many summaries as lie in it, even one.
2. **A book retells ten chapters** in the same way. The plan says about twenty. In the room a context has for all of this, the newest
   chapter leaves space for about eight others in one line each. With twenty, the first half of a story would be told by nothing for a long time.
3. **They are rows of `memory_summary` with another kind.** Each takes over the events, the sources and the entities of all its parts, at their newest
   version. So the one rule that says when a summary is stale also says it of a chapter: a correction takes away the chapter that tells what was
   corrected and the book above it, and leaves the others.
4. **The model gets the parts and the turning points of the same events**, not the events. It must name every part as told, may use only numbers and
   quotations it was given, and is told that turning points win over the parts. It writes a title, a text of at most 1,200 characters and one
   line of at most 200 that would do if only it remained.
5. **The turning points stay beside the chapters** in every context. They are computed from the events, so no chapter can lose them.
6. **A chapter is asked for only when no summary is due**, and a book only when no chapter is. They share the queue and every ceiling of ADR 0105: two
   jobs a turn, 40 attempts a day, an hour of rest after a failure.
7. **Only the public audience has them.** Nothing writes summaries for the privileged one any more, and a character never had any, so nobody is
   told of an event they did not witness. The database refuses other rows.
8. **A context tells them as one item**, oldest first: every book, the chapters no book tells, the newest chapter in any case, and the summaries
   no chapter tells yet, except the newest, which stands beside it as before. When they do not fit into 4,000 bytes, the newest chapter comes
   first, then lines in half of what is left, then untold summaries, then more lines, and at last whole texts in place of the newest lines. What
   had no room is counted. If the item does not fit beside the turning points and the summary, it is made shorter, with 2,000 or 1,000 bytes. The history of a renewed session may take 5,800 estimated tokens instead of 3,800, and all of it 9,600 instead of 7,600.

## Alternatives

- **Write a chapter from its events.** It would lose less. But a chapter tells 50 to 200 events, which do not fit into a task.
- **One summary that is rewritten again and again.** Every rewriting loses something, and one correction would take the whole story away.
- **A table of their own.** Staleness, provenance, restores and corrections would need the same rules twice.
- **Close a chapter only where the author says so.** Packs have no such mark, and a playthrough can go on for long without ending a quest.
- **Let a chapter close at every fight, move or day.** Those end scenes; summaries stop there already.

## Consequences

- A correction that names a person makes every summary, chapter and book stale that names them. For somebody who is always there that can be the
  whole story. It is told again from the oldest hole on, at two texts a turn and within the day's ceiling; until then the turning points and what
  is left of the texts stand in for it.
- A stretch the runtime failed on is left out for a day, and a chapter may be written over it meanwhile, with its turning points and no more. When its
  summary is written later, the chapter is not written again; the summary is told beside it. So are the summaries of a chapter that was
  refused twice, also when a book is written across them.
- A chapter says what was open when it was written. A promise kept later is still open in it. The turning points and the state beside it say what became
  of it, and the context says that they win.
- **A romance the player turned off later is still told to a model** by the summaries and chapters written while it was on, and, as before this
  step, by the recent events, although [ADR 0091](0091-a-romance-is-a-question-with-an-answer-and-is-off-by-default.md) says that nothing of it is
  told then. The turning points do respect it. This needs a correction of its own. ([ADR 0108](0108-a-romance-that-is-turned-off-is-left-out-wherever-the-past-is-told.md)
  is that correction.)
- A chapter that lost a part to a correction before it was written ends its job without a rest: the hole is told first.
- A chapter keeps the language it was written in and is labelled with it. A story that changed its language has both.
- Long summaries can take the room of older lines. The item says how many texts are left out.
- Search covers the events, as before, and never the chapters.
- The player does not see the chapters yet.
- Estimated for 500 actions: 7 to 20 calls more, or nearly 40 when quests end all the time, and up to three for books. It is not measured, and
  summaries stay off by default.
- No check can tell whether a chapter leaves out what matters. That is for the probes of P22.3 to show.
