# ADR 0100: A person is won over in a short race, and knowing them helps without dice

- Status: Accepted (26 December 2026). Implemented in P22.12-B; written, not built and not run
- Builds on [ADR 0099](0099-an-attempt-shows-its-chance-and-is-rolled-once.md) (the check and what is shown before it), on
  [ADR 0077](0077-a-question-teaches-facts-the-author-wrote.md) (facts the player learns) and on
  [ADR 0086](0086-conditions-read-the-social-world.md) (conditions over the social world)

## Context

One roll is right for climbing a wall. It is wrong for changing somebody's mind: the player would say one thing, and everything they know about
the person would be worth a small bonus. The [plan for long campaigns](../37-long-campaigns-and-social-play.md) asks for a short race in which
several ways are open, some of them offend, and what the player has learned about the person is the best preparation.

## Decision

1. **A contest belongs to a person.** An author lists at most four `contests` in the definition of an NPC. Each says what is at stake, how the
   person faces the player, up to six ways to try, up to three things the person wants, and what is told and what happens at either end.
2. **It is a race to 4 before 3.** A success of the check of ADR 0099 is one step of progress, and two when it beats the score by six or more. A
   failure is one step of strain. The fourth step of progress wins, the third step of strain loses, and progress is looked at first. Every step
   moves one of the two, so a contest has at most six steps. The numbers belong to the engine, not to a pack.
3. **An offence strains whether it helps or not.** A way can offend, always or while a condition holds, and the player reads why before trying.
   Only the step that wins strains nobody any more.
4. **A want needs no dice.** A want names a fact about the person. Once the player knows that fact, they can give the person what it tells of:
   one step of progress, no strain, once in each contest. An unknown want is not mentioned.
5. **One way is always open and never offends.** The compiler refuses a contest without one, so nobody stands in front of a person with nothing
   to say or only ways to lose.
6. **The player sees where it stands and what a step can do.** The list of actions names both figures with their ends, every step with its
   difficulty, bonus and chance, why it offends, and the chance to win from here with the best step every time. That chance is counted exactly over
   all pairs of dice and counts only what is offered now.
7. **Every step is a command of its own.** It names a person, a contest and a step. The dice are drawn and recorded in its commit. A step takes no
   time in the world. Between two steps the player can do anything else, and the contest stays where it is.
8. **The events are the record.** One public event `CONTEST_STEP` for each step holds how it went and where the contest stands. No table repeats
   it. The step that decides also has the result and the author's words for it, and the effects of that end follow in the same commit.
9. **Won is over for good; lost can be tried again** after 1 to 30 calendar days, from the beginning. What the person wants can then be given
   again.
10. **The end counts at once and is remembered.** The condition `contest` asks whether one was won or lost. The cause `contest-ended` lets a bond
    follow. The person remembers the end, and until then the steps are talk to them.

## Alternatives

- One roll with a large bonus for knowing the person. It is over before anything was said, and the best preparation stays a number.
- A model that judges how convincing the player's own words are. It would decide the rules, differently each time, and the player could not know
  the chance. The words of a step are the author's; the player's own words stay free and decide nothing.
- Attributes and dice on the other side. Two unknown sums say less to the player than one score. An author makes somebody hard to move with a
  higher difficulty.
- Progress and strain that a pack can set. The chances would have to be balanced again for every pack. Difficulties, offences and wants are
  enough to make a contest easy or hard.
- A contest that has to be finished at once. It would lock the game in a second kind of fight.

## Consequences

- With one way at difficulty 12, a bonus of 0, 2 or 4 wins 31, 70 or 93 contests out of 100. One known want makes that 46, 80 or 95. A way that
  always offends wins only 3, 15 or 38.
- A step that cannot fail is still rolled, because a high roll counts twice. One that no dice could bring off is listed with that reason and
  refused.
- V56 adds no table: a unique index refuses the same standing twice in one round of a contest, `actor_episode` knows the kind `CONTEST` and
  `relationship_change` the cause `CONTEST_ENDED`.
- A step is not speech. It does not make `spokenWith` true, is no `spoken-to` cause and does not tell the player somebody's name.
- A want whose fact nothing teaches can never be given. Since P22.12-C the import report says so
  ([ADR 0101](0101-a-question-of-a-quest-has-three-ways-to-its-answer.md)).
- Losing with nothing to lose costs only the days until the next try. An author who wants it to matter writes a `setback` or a condition.
- Words that the player types never propose a step. While a [moment](0097-a-moment-begins-by-itself-and-the-player-decides.md) waits for a
  decision, a step uses up one of its commands like anything else.
- The instructions of the narrator change, so their policy label becomes `rpgengine.narration.public-policy.v18`, which renews the sessions.
