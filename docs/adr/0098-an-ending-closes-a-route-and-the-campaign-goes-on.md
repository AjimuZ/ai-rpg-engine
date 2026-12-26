# ADR 0098: An ending closes a route of the story, and the campaign goes on

- Status: Accepted (26 December 2026). Implemented in P22.11-C; written, not built and not run
- Builds on [ADR 0097](0097-a-moment-begins-by-itself-and-the-player-decides.md) (moments) and
  [ADR 0087](0087-the-book-is-read-from-what-play-has-stored.md) (the book)

## Context

A campaign has no end that anybody can point at. The last quest is completed, a fight is settled, and the page looks as it did the turn
before. An author cannot say that this was how the story came out, and a player cannot look it up later. The game has no state for a finished
campaign either, and none is wanted: people, places and promises are still there the next morning.

## Decision

1. **An ending is a moment that only tells.** A moment without choices may have an `ending`: an epilogue of up to 800 characters and the
   `route` it closes. When and where it comes is decided like for every other moment, by its condition, its place, its hours and its people.
2. **The decision comes before the ending, in a moment of its own.** An ending with choices is refused when the pack is compiled. The ending
   waits for what was chosen (`chose`), so the player decides without an epilogue in view, and one decision can lead to several endings.
3. **A route ends once.** Endings of the same route are alternatives, and the first one that comes closes it. An ending that names no route
   belongs to `main`. A route belongs to its pack: two packs can both have a `main`, and each can end.
4. **The campaign goes on.** Nothing is locked, no quest is ended and no command is refused. The page says that the player can go on, and the
   narrator is told never to say that the game is over.
5. **One public event is the only record.** `ENDING_REACHED` follows the beginning of its moment in the same commit, with the name, the epilogue
   and the route. A unique index refuses a second ending of one route.
6. **A closed route stays closed.** That is read from the event, also when a later version of the pack no longer has that ending.
7. **The book keeps the endings that were reached, and is silent about the others.** It has a section for them, with the epilogue as it was told.
   Neither the page nor the interface says how many endings or routes a pack has, because that would tell that a story can still turn.

## Alternatives

- An ending with choices of its own. The epilogue would have to wait for the answer, so there would be two kinds of words that follow a choice.
- Closing the campaign. The player would lose a world over a line of text, and a wrong condition in a pack could not be made good.
- An outcome of a quest as the ending. A quest can end without anybody there and without a scene, and one story can have many quests.
- A table of endings. It would repeat the event, and the two could disagree.
- The epilogue inside `MOMENT_BEGAN`. The opening and the epilogue have different tasks for the narrator, and the index of routes would need
  a condition on a part of a payload.
- A count such as "ending 2 of 5". It is what many games show; here it would be the only place that tells what the player has not found.

## Consequences

- Migration V55 adds the unique index on the route and the section `endings` of the book. The backup tool expects it.
- The commit of an ending needs room for two events. When there is none, the ending waits for the next command, as every moment does.
- When two endings of one route could begin, their priority decides, then the ID that comes first. An author who wants another order says so.
- After an ending the other moments, quests and people go on as before. A pack that wants the world to look different afterwards asks
  `momentOver` about the ending.
- A renamed route is a new one. A campaign that was played to an ending of the old one can then come to one of the new.
- The instructions of the narrator change, so their policy label becomes `rpgengine.narration.public-policy.v16`, which renews the sessions.
  Whether a model repeats an epilogue whole can only be seen by playing. The epilogue itself is in the book word for word.
