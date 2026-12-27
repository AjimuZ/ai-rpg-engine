# ADR 0109: A fight keeps the combat rules it began with

- Status: Accepted (27 December 2026). Written with P22.16-B; not built and not run
- Builds on [ADR 0030](0030-attacks-defense-damage-and-healing-with-recorded-draws.md) for the fixed tactic and on
  [ADR 0040](0040-capability-snapshot-and-a-versioned-threat-heuristic.md) for what a frozen profile cannot take on

## Context

P22.16 changes several combat rules, one after the other: whom an opponent strikes, whether companions fight on, morale and more
([docs/37, section 13](../37-long-campaigns-and-social-play.md#13-combat-what-was-measured-and-what-to-change)). A fight can be in progress when
the engine is updated. Its values are frozen at entry, but what the scheduler does by itself was not recorded anywhere, so an update would have changed the
rules in the middle of the fight.

The frozen profile cannot say it: a stored profile must hold exactly the parameters the engine knows, so a new one would make every fight in progress
unreadable (ADR 0040). The hash of the ruleset cannot either: a playthrough is pinned to it, and a new hash would refuse every existing one.

## Decision

1. **The rules of the engine have a revision** (`CombatRevision`), a number that grows by one whenever the scheduler plays the same state differently. Each
   revision keeps what the one before brought.
2. **It is frozen at entry** in the encounter's definition, as `combatRevision`. A definition without it has the first revision. That is every fight entered before.
3. **A fight entered now has the newest revision**, also in a playthrough that began before. Nobody chooses it: neither the pack nor the player.
4. **An engine refuses a revision it does not know.** It never plays a fight by other rules than its own.
5. **Revision 2: the opponents share their strikes out.** An opponent strikes at the nearest target. Among those equally near it takes the one struck least in
   this round, then the first in the roster. Before, everybody aimed at the first, which is the player.
6. **The count is stored with the fight** (`encounter_participant.struck`, V59), because one round spans several commands. Every strike counts, hit or miss, counters
   and the opening strike included. A new round begins from zero.
7. **Companions go on as before.** They strike the first opponent in the roster among the nearest and so bring one down after the other.
8. **A model that chooses the tactics gets its targets in the same order.** It may still choose another one.

## Alternatives

- **A parameter of the profile.** It would break the fights in progress, and a pack could switch a repair of the engine off.
- **A new kernel identity.** The kernel says which scheduler plays: initiative, rounds and zones are the same.
- **Pin the revision to the playthrough.** Old playthroughs would keep the fault for ever, or need a migration for a rule nobody chose.
- **Companions share their strikes out too.** Calculated with the reference fights of [docs/15](../15-quality-and-acceptance.md#reference-fights), it wins 58 percent instead of 73
  for three against five, because damage spread over many opponents brings none of them down.
- **Choose the target by lot.** It would cost a draw for every strike and make the fights harder to follow.
- **Read the count from the events of the round.** The scheduler would need the journal, which it never reads.

## Consequences

- For four against four standard opponents the calculated share of fights won goes from 64 to 99 percent, and the size of the party no longer makes a
  fight harder. Without companions nothing changes: there is only one target.
- With companions, the difficulty bands are now too easy: four against five standard opponents, a "hard" fight of 125 percent, is won 96 times in 100. The next
  steps of P22.16 set the bands and the bodies.
- A fight prepared before the update is refused at entry, as after any change of what entry freezes. A preparation belongs to one revision of the playthrough, so the
  page goes on showing it as ready until the next command that changes something. The fight as its author wrote it can be entered meanwhile.
- The operational checkpoint does not list the count. It lists the row version, which changes with it.
