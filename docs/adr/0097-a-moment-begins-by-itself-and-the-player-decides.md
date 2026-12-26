# ADR 0097: A moment begins by itself, and the player decides

- Status: Accepted (26 December 2026). Implemented in P22.11-A; written, not built and not run
- Builds on [ADR 0086](0086-conditions-read-the-social-world.md) (conditions), [ADR 0095](0095-an-activity-is-what-the-author-offers-at-a-place.md)
  (what something costs and brings outside a fight) and [ADR 0083](0083-bonds-follow-what-the-player-does-not-how-often.md) (what moves a bond)

## Context

Everything in the world waits for the player. A person answers when spoken to, a quest opens when its condition holds, and a dated event is
only told. An author cannot write "the first time the two are at the bridge at night, she asks whether you will tell the others", and cannot
let the story remember the answer. A narrator that invents such a scene gives it no consequences, and often answers for the player.

## Decision

1. **A moment is a definition of its own.** It uses the kind `anchor`, which the pack format has had from the start without a schema. The author
   writes a name, what the player reads when it begins, who has to be there, where, when and under which condition, and up to four choices.
   Each choice has its words, what follows in words, and optionally a condition, a price and effects from the vocabulary of activities.
2. **Code selects it, after the command and never instead of it.** When everything a command does is settled, at most one moment begins: the
   one with the highest priority, and of equals the one whose ID comes first. No dice and no model take part, so the same facts always give
   the same moment.
3. **One moment is open at a time, and none in a fight.** A fight that begins ends the open moment, and none begins before it is settled.
4. **Only the player decides.** A choice is the command `CHOOSE_MOMENT`. Whoever is asked can always answer, because one choice at least needs
   no condition, price or item. A choice takes no time.
5. **A moment does not wait for ever, and nobody is punished for not seeing it.** It passes after the author's number of commands (four by
   default), or as soon as the player leaves, its hours end or somebody it needs is gone. While it can still be offered nothing is decided, and
   it can begin again on a later day. After the last of at most three offers the default way out holds. That one has words and can be asked
   for in conditions, but it has no effects: silence costs nothing by itself.
6. **Two public events are the only record.** `MOMENT_BEGAN` holds the offer, the turn and the day, `MOMENT_ENDED` the choice. What is open and
   what is over is read from them. Unique indexes keep a repeated command from telling an offer twice or ending a moment twice.
7. **The world can ask how it ended.** `momentOver` and `chose` are conditions like any other, and `moment-chosen` moves a bond, wherever the
   person is. A choice counts for the quests and lives of its own command.
8. **The texts of a moment are secret until it happens**, its name included. They are not in the glossary of public names, and a refusal does
   not tell whether a moment exists.

## Alternatives

- The narrator decides when something happens. It would be a different story after each retry, and nothing could be tested.
- Choices as topics of a conversation. A topic waits for the player to ask; here the other side, or the world, begins.
- Effects for the default way out. A player who did not notice the question would lose something without having decided anything.
- A table with the state of each moment. It would repeat what the events say, and the two could disagree.
- More than one open moment. The page and the narrator would have to say which question an answer belongs to.
- A moment that blocks every other command until it is answered. A story should not take away the way out of the room.
- Several weighted candidates and a draw. The author can order moments by priority, and a draw would make a missing moment hard to explain.

## Consequences

- Migration V53 adds three unique indexes on `campaign_event` and the cause `MOMENT_CHOSEN`. The backup tool expects V53.
- An author writes only what the player's character can see. The engine does not check that a name in the text is already known.
- A choice does not teach a fact by itself. A quest or a change of a life that waits for the choice can.
- `ADVANCE_CHARACTER` and the steps of a fight do not count towards the number of commands, because they evaluate nothing.
- How far a command moves a bond is reckoned at commit. A moment that needs a companion whom the command may send home waits for the next one.
- When the pinned content no longer has a moment, its events stay in the chronicle and count for nothing.
- The page has no control for a choice yet, the narrator is not yet told to leave the answer to the player, and nobody remembers it (P22.11-B).
  Named endings follow with P22.11-C.
