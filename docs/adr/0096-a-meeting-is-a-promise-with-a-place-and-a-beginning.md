# ADR 0096: A meeting is a promise with a place and a beginning

- Status: Accepted (26 December 2026). Implemented in P22.10-D; written, not built and not run
- Builds on [ADR 0079](0079-a-promise-ends-by-what-the-engine-sees.md) (promises and what ends them),
  [ADR 0094](0094-a-calendar-names-the-moments-of-the-one-clock.md) (the parts of a day) and
  [ADR 0049](0049-npc-schedules-witnesses-and-first-hand-reports.md) (where people are at which hour)

## Context

A player can say "let us meet at the grove tomorrow evening", and a person can answer that they will come. Nothing in the world follows: the
person stays where the schedule puts them, and nobody notices when the player does not come. P22.10 asks for appointments that the person
accepts or declines by rule, that they keep, and whose missing is explained.

## Decision

1. **A meeting is a promise of the player's character.** It is one row of `actor_commitment`, whose subject is the place and whose time is the
   end of the meeting. Only its beginning is new: one column, `from_world_time`. The book, the bonds, the memories, the list of what is coming
   and the condition about promises work on it without a second concept.
2. **The author says where, when and whether.** A person's definition may list one to four `meetings`: a place, the parts of the day, the
   weekdays and a condition. The player chooses one part of one day. The answer is the condition and nothing else: no model and no dice.
   Asking again is allowed, and a no is said and changes nothing.
3. **Only somebody with a schedule can come to a meeting**, because the schedule is what they go back to. While the meeting lasts it takes the
   place of the schedule, also after the player has come. Nothing else moves the person.
4. **The offered moments are bounded**: parts of the day that begin later than now and within seven days, at most 28. The character has at most
   three meetings ahead and one with each person, within the limits of all promises.
5. **Being there keeps it.** Whoever is at the place at any moment of the meeting keeps the promise, by arriving in time or by waiting there,
   also with one long wait. When it is over without that, the promise is broken with the cause `missed`, and the event says so with the place
   and the time.
6. **A person who cannot come releases the player.** When the player is there and the person is captive, gone or dead, the promise ends without
   blame. When the player is not there it is missed all the same, in the same words, so that the text gives nothing away about the person.
7. **Who travels along misses nobody.** A person can become a companion after they agreed. When the time then passes elsewhere, the promise
   ends without blame, with the cause `together`. Being at the place still keeps it, and a companion who was elsewhere comes there. The same
   holds for somebody whom the kept meeting itself makes a companion.
8. **One refusal for everything but perception.** A place, a day or a part that is not offered, a second meeting or no room is
   `MEETING_UNAVAILABLE`. The list names the places also when the person would say no, because only asking tells.
9. **The words are the engine's.** Nobody said them, so the promise is not marked as quoted. They hold the place and the hours in the language
   of the campaign and are never rewritten.

## Alternatives

- A table of appointments with its own states. Each reader of promises would need a second source, and a missed one would have to break a
  promise anyway.
- The model decides whether the person comes. The same question could be answered differently each time, and nothing could check it.
- An answer from the bond alone. The author can already write a condition on the bond, and can also write one on a quest, a talk or a day.
- Free hours. The player would have to compute them, and the calendar already has names for the times people use.
- The person waits for ever, or comes to wherever the player is. The first empties the place where they live; the second makes it no meeting.
- Keeping it only by speaking with the person there. A player who waits together with them would have missed the meeting they were at.
- Telling the player why the person says no. The condition can be a secret of the story.

## Consequences

- Migration V52 adds the column, a check, a unique index for one open meeting between two people, and an index for who is expected where. The
  backup tool expects V52.
- A wait that passes over the whole meeting keeps it, but the person is already home when the command ends. Their memory of it is then stored as
  something they were told and not as something they saw.
- A meeting whose place belongs to another pack and is secret is left out when the rules are compiled, without a message to the author.
- Meetings between two other people do not exist, and a person never proposes one. A topic or a moment (P22.11) can say that they would like to.
- The interpretation of typed words does not propose a meeting yet; the list does.
