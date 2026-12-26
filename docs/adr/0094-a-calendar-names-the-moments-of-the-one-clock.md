# ADR 0094: A calendar names the moments of the one clock

- Status: Accepted (26 December 2026). Calendar and start hour implemented in P22.10-A, dated events in P22.10-B; written, not built and
  not run
- Builds on [ADR 0026](0026-bounded-world-clock-travel-duration-and-rest.md) (the world clock), whose bounds it keeps

## Context

The world clock counts seconds and shows "Day 2, 02:01". An author can place people by the hour, but cannot say "at dusk" or "on market
day", and every campaign begins at midnight even when its opening says that night is falling. P22.10 adds parts of the day, weekdays,
months, a start hour, and events that happen on a date whatever the player does.

## Decision

1. **The clock stays the only time.** A calendar is a pure reading of `campaign.world_time_seconds`. It stores nothing, so it cannot
   disagree with the clock and a long wait needs no catching up.
2. **A pack declares a calendar as a rule**, `ruleType: calendar`, with five optional parts: `start`, `partsOfDay`, `weekdays`, `months` and
   `events`.
   What it leaves out keeps the engine's reading: morning, afternoon, evening and night, and numbered days.
3. **A campaign lives by one calendar.** Two packs that both name the days would disagree about what day it is, so a closure with two
   calendars starts no campaign (`CREATION_CONTENT_UNSUPPORTED`). A pack that is meant to be used by others should not declare one.
4. **The start is where the clock begins**, not an advance. A new campaign stores the start hour, 0 up to one day, as its first world time.
   Every reader of the hour is then right without knowing about calendars: schedules, the narrator, the journal. People with a schedule
   are placed where it puts them at that hour.
5. **Elapsed time is counted from the start.** The condition `worldTime` and the faction clocks that tick `from: start` mean "since the
   campaign began", as their documents always said, so a later start hour does not make them come early.
6. **A condition reads the calendar of its own pack.** `partOfDay` and `weekday` name entries of the declaring pack, checked when it is
   compiled. A pack without a calendar can use the engine's four parts of the day and no weekday.
7. **A day begins at midnight.** The last part of a day lasts past midnight, but the weekday and the date change at 00:00.
8. **Whether a dated event has happened follows from the clock alone.** The condition `happened` compares two numbers. It is right after any
   leap and does not wait for the player to be told.
9. **Telling it is an event, once.** The first command that ends at or after the moment writes the public event `DATED_EVENT`, before anything
   that waits for a condition is looked at. That row is the only record that it was told, and a unique index (V51) refuses a second one.
   There is no table and no job.
10. **The author says who knows.** `before` lists the event among what is coming and tells it when it happens, `then` only tells it, and
    `never` tells nothing and leaves it to conditions. An event the player is told of cannot name a secret place of its pack; a secret place
    of another pack is left out when the campaign reads the calendar.
11. **One command tells at most eight events**, the oldest first, and the next one goes on. A turn with more events could not be narrated.
    What came due during a fight is told by the command that settles it.

## Alternatives

- A second counter for calendar time. Two clocks can drift apart, and every rule would have to say which one it reads.
- Only a display setting. Conditions and the start hour would still not exist.
- An offset added whenever the hour is read. Every present and future reader would have to remember it, and one that forgets is wrong by
  hours without any error.
- The calendar of the root pack overriding those of its dependencies. A dependency's conditions would name days the campaign does not show.
- A table of dated events with a status. It would repeat what the clock and the event history already say, and could disagree with both.
- A job that fires at the moment. Time passes only when a command commits, so there is no moment at which it could run.
- Events that change the world by themselves. Quests, lives and faction clocks already do that, with a condition; `happened` lets them wait
  for a date.

## Consequences

- Campaigns that exist keep midnight as their start; pinned content never changes under them.
- A year has the same length every time and nothing repeats by date. An author who wants a weekly market uses the weekday condition.
- An event is told even when the player is far from its place, with the moment it happened, which a long wait may have left behind.
- A command that cannot read the pinned pack tells nothing; the next one that can catches up.
- The page and the narrator say the adventure's words for the current moment. Past moments in the journal and in the book are still told as
  "Day 2, 02:01".
