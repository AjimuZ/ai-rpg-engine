# ADR 0107: The player turns the story memory on, for each playthrough

- Status: Accepted (27 December 2026). Implemented in P22.13-D; written, not built and not run
- Builds on [ADR 0105](0105-pressure-asks-for-a-summary-and-play-does-not-make-one-stale.md) (when a summary is written, and the ceilings) and
  [ADR 0106](0106-chapters-retell-summaries-and-books-retell-chapters.md) (chapters and books)

## Context

Summaries, chapters and books are written by a model in the background. That costs requests, so they were off, behind the property
`engine.memory.summaries.enabled`. Only whoever installs the engine could turn them on, by editing a configuration file, and then for every
playthrough at once. The player could neither see that they exist nor what they cost.

[Section 11 of the plan](../37-long-campaigns-and-social-play.md#11-memory-for-hundreds-of-turns) asks for a setting in the interface. It also says that turning them on by
default waits for live measurements.

## Decision

1. **The player decides for each playthrough**, on its page. The section is called "Story memory". It says what it is for, that it makes extra
   requests to the configured AI service, and the most there can be in 24 hours.
2. **It is off until the player turns it on.** One row in `campaign_story_memory` (V58) holds the decision; without a row it is off.
3. **The property now says whether it is offered**, and its default is `true`. It alone starts nothing. With `false` nobody can turn it on, nothing is
   written even where it was on, and the page does not show the section.
4. **It applies wherever a text can begin**: the request, the claim of a waiting job, the background sweep and the pass after a restart. Both audiences
   obey it, although nothing asks for the privileged one today.
5. **Turning it off cancels what waits** (`CANCELLED`, `TURNED_OFF`). A text being written at that moment may be finished; if that attempt fails, no
   other follows. The decision takes the lock under which jobs are asked for, so no request that read the old one can queue work after it.
6. **What is written goes on being used** after it is turned off. It is true, and reading it costs nothing more.
7. **The page tells the attempts of the last 24 hours** beside the ceiling. An attempt that nothing answered is not counted, as ADR 0105 decided.
8. **It belongs to the player and not to the world.** It changes no revision, writes no event and takes no time in the story.
9. **A copy of a playthrough starts with it off.** Whoever restores an export has not asked for its cost. Its texts stay in use. A backup of the whole
   database keeps the decision.

## Alternatives

- **On by default for new playthroughs.** A long story would be told better without the player doing anything. But nobody has measured the cost or the benefit yet.
- **One switch for the installation in the page.** It would hide which playthrough spends the requests, and a short one gains nothing.
- **Offer it when a story grows long.** A good moment to ask, but an offer nobody expects about a cost nobody measured is worse than a section
  that is always there. It can be added when the probes of P22.3 tell where it helps.
- **Let the player choose the ceiling.** One more number to understand. The installation has it as `engine.memory.daily-attempts`.
- **Delete the texts when it is turned off.** It would save nothing, and turning it on again would pay for them twice.

## Consequences

- An installation that had set the property to `true` writes no summary after this step until the player turns the story memory on. One that had set
  it to `false` does not offer it.
- The page counts attempts and not money or tokens. An attempt is one request, or two when the first answer cannot be used, and how much one request
  costs depends on the service and on how much happened.
- The number on the page is read when something is committed. What is written in the background afterwards shows after the next action.
- Turned on in the middle of a long story, it tells the oldest events first, at two texts a turn. Until it has caught up, what it tells ends some
  way before the present.
- After a database backup is restored, every older text is only a record, because the restore starts a new recovery generation. Where the story memory
  was on, the whole story is told again without a new question to the player, at most as fast as the daily ceiling allows.
- A copy made from an export counts the attempts its source made in the last 24 hours, because their jobs are restored with the texts.
- The player still cannot read the texts.
- The setting does not lift the gap named in ADR 0106: a romance turned off later is still told by texts written before.
  ([ADR 0108](0108-a-romance-that-is-turned-off-is-left-out-wherever-the-past-is-told.md) does.)
