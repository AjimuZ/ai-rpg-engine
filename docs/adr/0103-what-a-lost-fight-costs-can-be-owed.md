# ADR 0103: What a lost fight costs can be owed, and a debt is a promise that is paid in person

- Status: Accepted (26 December 2026). Implemented in P22.12-D2; written, not built and not run
- Builds on [ADR 0102](0102-a-lost-fight-goes-on-the-way-the-player-was-shown.md) (how a lost fight goes on) and
  [ADR 0079](0079-a-promise-ends-by-what-the-engine-sees.md) (promises that end by what the engine sees)

## Context

The [plan for long campaigns](../37-long-campaigns-and-social-play.md) lists a debt among the ways a lost fight can go on. ADR 0102 left it out. A
debt is the one consequence that lasts: it gives the next days of the story something to do, and it can be answered by play. The engine
already had promises with a time, an end that moves a bond and a place in the panels. What it did not have was a promise the player did not
say, or one that is kept by handing something over.

## Decision

1. **A way of `defeats` may leave a debt.** Its `owes` names one person, one item, how many units and how many days there are to pay.
2. **A debt is a promise of the player's character**, made by the settlement of the lost fight instead of by words. Its terms say what has to be
   done, in the language of the playthrough. It stands with the other promises, has their events, and its end moves the bond like theirs.
3. **It is shown before the fight**: who would be owed, how much and how long there would be to pay.
4. **Such a way counts only while it is possible.** The person is alive, not away and nobody's captive, the clock has time left, and there is
   room for one more promise to them. Otherwise the next way counts, so the last one never leaves a debt. If the person is no longer free when
   the fight is settled, nothing is owed.
5. **One person is never owed the same thing twice at once.** While the debt is open, the way that leaves it does not count. A second loss
   goes on another way instead of growing the debt, which is the spiral ADR 0102 avoids.
6. **It is paid in person, whole and at once**, with units the character does not wear, by the command that says a promise is kept. The units
   change hands. Without enough of them the command is refused and nothing is given.
7. **Nobody lets the character off.** Asking to be released is refused, because what a lost fight costs would otherwise be nothing.
8. **The time decides as for every promise.** A debt that is not paid in time is a broken promise. If the person can no longer be paid when the
   time is over, it ends without blame.

## Alternatives

- A table and commands of its own. A debt would then need its own panel, memory, deadline, copy and restore, all of which promises have.
- Paying part of it. It needs a rest that changes, and a character who has too little can still earn the rest in time.
- Letting a debt grow or bear interest. The player could not read beforehand what a loss costs.
- Sending somebody to collect. A fight begins only when the player starts one (ADR 0102); an author can write what a broken debt brings with
  the condition `promise` and a moment or a quest.
- Owing a favour. The engine cannot see when a favour is done; an author writes a quest for that.
- Owing people of another pack. The author of this pack cannot know whether they are secret or can be met.

## Consequences

- An author gives the person somewhere to be found. The compiler does not check that they can be reached, nor that the item can be earned.
- The person need not have been in the fight or at its place. Whoever was elsewhere has been told of the debt and remembers that.
- Every bond rule of the author for `promise-kept` and `promise-broken` counts for a debt too.
- A person who dies or goes away leaves the debt open until its time is over. Somebody who comes back before that can still be paid.
- The time to pay starts when the loss is over, after the time the way passes. It is shorter than shown only when the clock ends earlier.
- No debt is larger than one payment can hold, which are sixteen stacks of the item. The compiler refuses more for an item of the same pack; for
  one of a dependency, whose stacks it does not see, the debt is cut when the playthrough reads the pack, so what is shown is what is owed.
- There is no migration. What a debt asks for is read from the event that made it, so a copy and a restored playthrough keep it.
