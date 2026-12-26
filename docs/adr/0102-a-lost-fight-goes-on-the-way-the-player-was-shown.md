# ADR 0102: A lost fight goes on the way its author wrote, and the player was shown

- Status: Accepted (26 December 2026). Implemented in P22.12-D1; written, not built and not run
- Builds on [ADR 0036](0036-explicit-settlement-and-the-return-to-narrative.md) (the settlement of a fight),
  [ADR 0042](0042-offered-encounters-reveal-only-what-entry-reveals.md) (what the player may know before a fight),
  [ADR 0081](0081-people-remember-what-they-were-part-of-or-saw.md) (what people remember) and
  [ADR 0086](0086-conditions-read-the-social-world.md) (conditions over the social world)

## Context

Whoever lost a fight stayed where it happened, without Health, and nothing followed. The story had no answer to a defeat, so the natural answer
of a player was to load a copy. The [plan for long campaigns](../37-long-campaigns-and-social-play.md) asks for defeats as data of a pack: somebody
wakes up elsewhere, is captured, loses something, is carried out by a companion. It also asks that the player knows what is at stake, and it
warns of a spiral in which one lost fight brings the next.

## Decision

1. **An encounter lists its ways.** Its optional `defeats` holds up to four, each with the words the player reads before the fight (`stakes`)
   and those told after a loss (`outcome`). A way may bring the character to another place, let time pass, leave them with at least some Health
   and take things from them.
2. **The first way that holds when the fight begins counts.** A way can have a condition, or a companion who carries the character out
   while they travel along and are there. Only the last one has neither, so there is always exactly one. The event that starts the fight names it
   and lists what it can take, and the settlement reads both back from there. Nothing that happens during the fight makes the loss worse.
3. **The player reads it before the fight.** The offer of a fight shows the author's words, the place, the time and what could be taken of
   what the character holds now. When the author wrote nothing, the page says that the character stays and loses nothing.
4. **It follows a defeat and a surrender of the player.** Every other end leaves things as they were.
5. **It has no dice and never fails.** It takes at most what was at stake and the character still has, never what they wear, raises Health and never lowers it,
   and passes no more time than the clock still takes. The settlement of a lost fight is therefore never refused because of what follows.
6. **A defeat starts no other fight.** A fight begins only when the player starts one, and a way has nothing that could begin one.
7. **What happened in the fight belongs to its place.** Who stood there remembers it and judges the deeds in it, not who is where the character
   comes to. A companion who carries the character out remembers that.

## Alternatives

- Deciding the way when the fight is lost. The world can change between beginning and end, so the loss could be worse than what was shown.
- Rolling what is lost. The player would read a range instead of an answer, and a second roll after a lost fight adds nothing to decide.
- Letting the narrator invent what follows. It would have to change places and things, which only the engine does.
- A rule for a whole pack. Two fights of one story rarely end the same way; an author can still write the same words twice.
- Refusing to surrender or to lose where nothing is written. Older packs would change; they go on as before.
- Taking worn things too. It would change the numbers of the sheet after a defeat and make the next fight harder, which is the spiral to avoid.

## Consequences

- An encounter without `defeats` ends as before: the character stays, and without Health they cannot begin another fight until they recover.
- The words are the author's. The compiler checks that a place can be left again, is no secret and is another one than the fight's; it does not
  check that `stakes` says what `outcome` tells.
- The companion who counted when the fight began carries the character out also if something changed meanwhile.
- What is used up in the fight is no longer there to be taken. What the character wore when it began is not taken, also when they took it off
  meanwhile.
- Whoever dies or goes away because of the lost fight, in the same command, keeps no memory of it, as with every other event.
- A lost fight counts as a visit of the place the character comes to, and quests are looked at there in the same command.
- A prepared fight has the ways of the encounter it was built from; the page shows them from the listed one.
- Without readable content of the pack nothing follows, and the fight is still settled.
- There is no migration. The way, its words and what was taken are read from the events.
- A way that leaves the character owing something was added in P22.12-D2 ([ADR 0103](0103-what-a-lost-fight-costs-can-be-owed.md)).
