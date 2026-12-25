# ADR 0079: A promise ends by what the engine sees

- Status: Accepted (25 December 2026), implemented in P22.5-C.1 and, on the page, in P22.5-C.2
- Builds on the commitments of the knowledge ledger (P09.1), on the bond causes of
  [ADR 0050](0050-relationship-changes-cite-their-cause-and-companions-follow-the-player.md) and on speech with an effect
  ([ADR 0077](0077-a-question-teaches-facts-the-author-wrote.md)).

## Context

The ledger could store a promise, the page had a list for it, the narrator was told the open ones and a pack could make a bond depend
on a kept or a broken one. Nothing in play ever made, kept or broke a promise, so all of it stayed empty. A deadline that passed was
only shown as overdue, and nothing followed from it.

## Decision

1. **A promise is made by the player's choice, not by words.** `SPEAK` has an optional closed member `promise` beside the words. The
   words are kept exactly, at most 500 characters. No text, typed or generated, is ever read as a promise.
2. **It says what keeps it**: `return`, speaking with that person again after a journey; `quest`, completing one quest the player
   knows; or `word`, which only the character can say is kept. The condition is the subject of the stored commitment, so a restored
   copy keeps it and no migration is needed.
3. **It may have a time**, one minute to thirty days from now. The last second still counts.
4. **The engine ends what it can see**, in the command where it happens: after the quests and the time of that command, promises are
   settled in the order they were made, and the time decides first. Out of time or with a failed quest a promise is broken; with the
   journey made or the quest completed it is kept.
5. **What rests on the character's word needs a command**, `KEEP_PROMISE`, face to face with the person and in time.
6. **Two people can end a promise by agreement**, `RELEASE_PROMISE`, face to face: the person lets the character off while there is
   time, or the character lets the person off.
7. **Every step is a public event**: `PROMISE_MADE`, `PROMISE_KEPT` with how, `PROMISE_BROKEN` with why, `PROMISE_RELEASED`. The last
   three carry the exact words, because they were spoken long before. The narrator is told that only an event or a fact makes, keeps or
   breaks a promise.
8. **Only a promise the engine saw kept moves a bond.** One kept on the character's word does not, or repeating "I did it" would win
   anybody over. A broken one always counts, and a released one never does.
9. **The engine settles only what the player's character owes.** Whether somebody else did what they promised is not something it can
   see yet, so such a promise stays open and overdue.
10. **It is bounded**: three open promises to one person, eight in all, and one open promise to a person about the same thing. A
    companion who travels along cannot be promised a return.

A fight settles nothing. The next exploration command does, like the quests. The policy label of the narrator becomes
`rpgengine.narration.public-policy.v8`, which renews every narrator session.

## Alternatives

- Let a model find promises in what the player types and confirm them: a wrong reading would bind the character, and the confirmation
  asks for the same choice as the command.
- End overdue promises when they are read: reading must never change the world, and the end would have no event to cite.
- Let the player say that any promise is kept: the page would then disagree with what happened.
- Let the character's word move a bond by a smaller amount: it can still be repeated without limit.
- Let the person refuse to release the character: that needs a bond to decide it, which comes with P22.7 and P22.8.

## Consequences

- "Promises and agreements" lists the open ones, with what keeps those the player owes. How one ended is in the journal and in what the narrator remembers.
- Bringing somebody an item is not a condition yet. It can be promised on the character's word.
- Nobody promises the character anything in play until the people of the world act on their own (P22.11).
- Somebody who becomes a companion after the promise was made keeps it with the first journey made together.
- Coming back can be promised again and again. How often a bond may move is decided in P22.7.
- Existing playthroughs can use promises at once: no pack content is involved.
