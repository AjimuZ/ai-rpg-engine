# ADR 0084: A bond grows by scenes and is never taken back

- Status: Accepted (25 December 2026), implemented in P22.7-B
- Extends [ADR 0050](0050-relationship-changes-cite-their-cause-and-companions-follow-the-player.md) and
  [ADR 0083](0083-bonds-follow-what-the-player-does-not-how-often.md): a bond may have stages and tastes beside its values. Their rules
  stay as they are.
- Later: romance is built as a module of its own ([ADR 0091](0091-a-romance-is-a-question-with-an-answer-and-is-off-by-default.md)). It is still
  no kind of a bond.

## Context

A bond was a number. Nothing happened when it passed a value, except that somebody began to travel along, and a bad day could undo what
two people had been to each other for weeks. A story about people needs the opposite: moments that the player chooses, that stay, and
that a quarrel can hurt but not erase. A gift was a number too: any item did the same to anybody.

A commit's event count is fixed before the rules of the world run, so a bond rule cannot add an event. Whatever begins a stage must be
part of the player's own command.

## Decision

1. **A bond may have up to ten stages**, in order, over one of its dimensions. Each has a name the author chooses, a value that rises
   from stage to stage, and a number of world days since the stage before it. Without a number these are 1, 2, 3 and 5 days, then 7 for
   every later one; the first stage waits for nothing. They are first values to calibrate.
2. **The value opens a scene; the scene begins the stage.** A scene is a topic of that person with `deepens`. The player is offered it
   once the value is there and the days have passed, and nothing begins until they choose it. Every stage has exactly one scene, and the
   compiler refuses a stage without one, because the bond would end there.
3. **A scene that is not ready does not exist** for the player: it is not listed, and a command for it gets the same refusal as an
   unknown topic. So a refusal says nothing about how somebody feels.
4. **A stage is never taken back.** The public event `BOND_DEEPENED` of the player's command is its only record, and a unique index
   (migration V48) keeps two people from beginning the same stage twice.
5. **A bond below its latest stage is strained.** It is the same comparison again: the value now against what that stage asked for. While
   it is strained, the person meets the player as somebody who thinks worse of them (ADR 0082) whatever the value alone would say. Amends
   are whatever raises the value; no extra rule exists for them.
6. **A person has tastes**: items, or tags of items, that they love, like, dislike or refuse. An item named outright decides over its
   tags. Among tags, one that is refused or disliked decides over one that is liked, because one bad part spoils a gift.
7. **How a gift is taken is seen at once.** The public event says `loved`, `liked` or `disliked`, and says nothing for an item that is
   nothing special. A cause `gift` may count for one of these, or for `neutral`. The price of an item never counts.
8. **What somebody refuses stays with the player.** Nothing changes hands and no value moves. The public event `GIFT_DECLINED` says that
   it was offered. The taste is not shown beforehand.
9. **People remember both**: the new stage for good, and a gift they did not take like any other small thing (ADR 0081).

All gifts of one day share one pace, whatever their taste, so changing the item does not start the day again. A limit counts what moved
the value the same way: a disliked gift uses up nothing of what a loved one may still do.

## Alternatives

- Begin a stage when the value is reached: the engine cannot add the event, and the most important moment of a friendship would happen in
  the middle of a purchase.
- Let stages fall with the value: the player would lose a scene they played, and the author would need a second one for the way back.
- Name the kind of a bond (friendship, rivalry, romance) in the pack: the engine would do nothing with the word. The author's names say
  it. Romance is another matter: it needs consent, and it is not built (docs/17).
- Show what an item means to somebody before it is given: there would be nothing to find out.
- Take the item and dislike it when it is refused: the player would lose something they may need, for a taste they could not know.

## Consequences

- An author who declares stages writes one scene for each. A scene can also tell facts and names, which is how a deeper bond opens a
  secret or a place. A bonus on social checks waits for those checks (P22.12).
- A scene that would tell only something that has not happened yet can be played all the same, and then tells nothing.
- The days are those of the calendar: a stage in the evening and the next in the morning are a day apart.
- A tag that no item has is no error and no warning, because another pack of the campaign may have it.
- Bonds of campaigns that already exist have no stage. Neither sample declares a bond yet.
- The player reads of a stage and of a taste when it happens. A page that keeps them comes with P22.7-C and P22.9.

## Verification

`RelationshipRulesTest`, `RelationshipWorldTest`, `PackCompilerTest`, `LocalActionResolverTest`, `EventStatementsTest`, `EpisodesTest`
and `CharacterReplyAssemblerTest` cover the rules above. They were written and not executed, and migration V48 was not applied to a
database. A static analysis of the sources reports no error; it builds nothing and does not read SQL.
