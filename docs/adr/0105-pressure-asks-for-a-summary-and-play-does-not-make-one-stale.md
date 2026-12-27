# ADR 0105: Pressure asks for a summary, and play that goes on does not make one stale

- Status: Accepted (27 December 2026). Implemented in P22.13-B; written, not built and not run
- Refines [ADR 0005](0005-renewable-memory.md) (summaries are derived and have a freshness)
- Prepares the chapters of P22.13, which will be written from summaries and need them to last

## Context

Since P09.3 a summary was due after five actions or as soon as the character walked to another place. Walking is the most common action, so a
summary of two or three events was common, and it told in 80 words what the recent events beside it told in 40. When a session was renewed,
one more was asked for whatever there was to tell. Over 500 actions that is a few hundred paid calls.

Those summaries did not last either. One became stale when a promise it named was kept, a belief it was given changed, or the story went on in
another language. All of that is ordinary play. Its events then counted as untold and were summarized again. Reading the code also showed
that only the eight newest summaries were looked at when a usable one was searched: after a change of language the retold early events were never
found behind the stale later ones, and would have been told again for as long as the playthrough was played.

[Section 11 of the plan](../37-long-campaigns-and-social-play.md#11-memory-for-hundreds-of-turns) asks for pressure instead of a count, at most two jobs a
turn and a daily ceiling.

## Decision

1. **Pressure is the number of public events no summary tells.** At 16 (`engine.memory.summary-pressure`, at most 32) a summary is due. One summary may
   tell 32 events, but what decides is a renewed session: it knows only what its first block holds, and beside the turning points and a summary
   there is room for about 15 short events, now that its history may take 3,800 estimated tokens instead of 2,600.
2. **The end of a scene asks earlier, from half of that on**, and the summary then stops at that end. A scene ends when the player's character
   walks to another place, a fight is settled, a quest ends or the story does. What one command did is told together, unless it goes on
   beyond what a summary may tell and too little comes before it. When long speeches do not fit into the task, the summary tells the first half of the
   stretch, or less, and the next one goes on from there.
3. **A summary is stale only when what it tells no longer holds**: after a restore, when the playthrough was put back behind it, or when a correction
   names something in it. A promise kept later does not change that it was made. The summary's own note about that promise is left out of
   the context, because it says that the promise is still open. A story that changes its language keeps its summaries, each labelled with its own.
4. **The oldest untold stretch comes first, also when it lies between two summaries.** Such a hole is what a correction leaves. No event can join it,
   so it does not wait for pressure. Whether a summary is stale is decided in the query, for all of them.
5. **Ceilings.** Two jobs between two events of a playthrough, 40 attempts per playthrough in 24 hours (`engine.memory.daily-attempts`), an hour of rest after
   a failed job. A job may use no more attempts than the day has left. When no runtime answered a job's last attempt, that one is given back; what
   happened to earlier attempts of the job is not stored. An attempt may ask the model a second time to repair its answer.
6. **One unlucky stretch cannot hold back the rest.** A stretch whose text was refused in two jobs is left out for good. One on which the runtime failed in
   two jobs is left out for a day, because the fault may be the runtime's. A job that was cut off when the game was closed neither counts nor asks
   for a rest.
7. **Only the background pass asks**, and not while a narration of that playthrough is still to be written. The check after a restart asks for the same audience,
   the public one, when all its summaries are stale. A renewed session uses the summary there is. The parameter that forced a summary is gone.

## Alternatives

- **Estimate tokens instead of counting events.** It would be nearer to what a context holds. But events are short and alike, their number is
  known without assembling anything, and the limit of a summary is a number of events.
- **Keep summaries stale after every change of a source and write them again.** It costs the most exactly where a playthrough is rich in promises, and
  chapters above such summaries would never be finished.
- **Correct the note about a kept promise.** That would be a new text by a model. The current state stands in the same context and wins.
- **Ask when a session is renewed.** The answer comes too late for that session. A lower pressure keeps what no summary tells few enough to stand in its block.
- **Wait for 32 events**, as this decision first said. It halves the calls, but a session renewed shortly before would not have been told of up to half of them.

## Consequences

- A summary may tell that somebody promised something that has been kept since. The rules of the context say that current state and events win
  over it. Whether a model follows that is for the probes of P22.3 to show.
- Nothing asks for summaries of the privileged audience any more. Privileged contexts have the recent events and the
  [turning points](0104-turning-points-are-read-out-of-the-events.md).
- Long speeches among the events no summary tells can still push the oldest of them out of a renewed session's block. The block says how many were left out.
- A long playthrough that turns summaries on is told from its beginning, at most two stretches per turn and within the day's ceiling. Until then
  its newest summary tells old events.
- A runtime that fails all day costs at most the day's attempts, and what it failed on is asked for again the next day.
- A stretch that was left out leaves a hole in the summaries. Its events stay in the chronicle, in search and among the turning points.
- The setting `engine.memory.summary-interval` no longer exists. A leftover value is ignored.
- Estimated for 500 actions: 40 to 110 calls. It is not measured, and summaries stay off by default.
