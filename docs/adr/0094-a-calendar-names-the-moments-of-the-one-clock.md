# ADR 0094: A calendar names the moments of the one clock

- Status: Accepted (26 December 2026). Calendar and start hour implemented in P22.10-A; written, not built and not run
- Builds on [ADR 0026](0026-bounded-world-clock-travel-duration-and-rest.md) (the world clock), whose bounds it keeps

## Context

The world clock counts seconds and shows "Day 2, 02:01". An author can place people by the hour, but cannot say "at dusk" or "on market
day", and every campaign begins at midnight even when its opening says that night is falling. P22.10 adds parts of the day, weekdays,
months and a start hour.

## Decision

1. **The clock stays the only time.** A calendar is a pure reading of `campaign.world_time_seconds`. It stores nothing, so it cannot
   disagree with the clock and a long wait needs no catching up.
2. **A pack declares a calendar as a rule**, `ruleType: calendar`, with four optional parts: `start`, `partsOfDay`, `weekdays` and `months`.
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

## Alternatives

- A second counter for calendar time. Two clocks can drift apart, and every rule would have to say which one it reads.
- Only a display setting. Conditions and the start hour would still not exist.
- An offset added whenever the hour is read. Every present and future reader would have to remember it, and one that forgets is wrong by
  hours without any error.
- The calendar of the root pack overriding those of its dependencies. A dependency's conditions would name days the campaign does not show.

## Consequences

- Campaigns that exist keep midnight as their start; pinned content never changes under them.
- A year has the same length every time and nothing repeats by date. An author who wants a weekly market uses the weekday condition.
- The page and the narrator say the adventure's words for the current moment. Past moments in the journal and in the book are still told as
  "Day 2, 02:01".
