# ADR 0091: A romance is a question with an answer, and it is off by default

- Status: Accepted (25 December 2026), implemented in P22.7-D. Written, not built and not run
- Decided by the owner on 25 December 2026: the module belongs to the first version. It was the open decision "Romance module in v1" of
  [docs/17](../17-risks-and-open-decisions.md)
- Extends [ADR 0050](0050-relationship-changes-cite-their-cause-and-companions-follow-the-player.md) and
  [ADR 0084](0084-a-bond-grows-by-scenes-and-is-never-taken-back.md), which left romance out. Their rules stay: a value of a bond still
  creates no consent.
- Follows [ADR 0075](0075-a-character-card-says-how-a-person-speaks-and-who-they-are.md) (only `adult: true` makes a character an adult) and
  [ADR 0085](0085-a-bond-is-known-in-words-and-as-of-the-last-meeting.md) (a bond is told in words, as of the last meeting)

## Context

A long campaign among people makes players wish for love stories. A model left alone with that wish does what the player types: it lets
anybody fall in love, forgets it ten turns later, or gives in when the player insists. A number does no better. If a value of 60 meant a
couple, somebody would be a couple with the player without having been asked, and gifts would buy it.

The engine must also be able to say that there is no romance: most adventures do not want one, and no one may meet one by surprise.

## Decision

1. **Two switches, both off.** A pack enables the module `romance` beside `relationships`, and the player turns it on for one campaign and
   confirms that the protagonist is an adult. The compiler refuses the rules for an NPC without `adult: true`, the reader of the rules
   ignores them there, and the database refuses a campaign that is on without that confirmation. The rule gate reads the player's choice at
   admission and again at commit.
2. **A step is a question and an answer.** The steps are interested, courting, together and committed. The player asks for the next one with
   `ASK_ROMANCE`. The person answers from the author's rules: yes, not yet with a reason the player reads, or no. No model and no draw
   decides, so asking twice in the same situation gives the same answer.
3. **A no is final, and it costs nothing.** The author lists how far a person goes; the first step that is missing, or `never`, is a no
   that no value moves. The question does not come back. Until it is asked, nothing shows that the answer would be no. After "not yet"
   it comes back on the next world day. No answer moves a value of the bond.
4. **Either side can step back.** The player ends a romance from anywhere with `END_ROMANCE`. The person steps back when the bond falls
   below the value the author set. That is read from the recorded change that crossed the line, not stored a second time, and it stays when
   the value rises again. Seven world days must pass before a new beginning. The rest of the bond stays as it is.
5. **The public events `ROMANCE_ANSWERED` and `ROMANCE_ENDED` are the only record of a step.** Somebody present is seen as they are;
   somebody elsewhere as of the last meeting, so nobody learns from the page that they were left while they were away.
6. **Only the question counts.** Words the player types never start, change or end a romance, and the interpretation of typed words never
   proposes it. The narrator and a person who answers may speak of love only when an event or a fact of the scene says so.
7. **Never explicit.** Scenes are tender and close before intimacy. The player can make them more reserved and can set the last step they want
   to be offered; no setting goes the other way. The image policy does not change.
8. **Turned off means absent.** Nothing is offered, asked or told, on the page or to a model. What was recorded stays and shows again
   when the player turns it on again.

## Alternatives

- A romance that begins when a value is reached: nobody was asked, and a gift would buy it.
- A chance that grows with the value: asking again would work in the end, which teaches that a no means "try again".
- A cost for being refused: players would not dare to ask, and an author's no would punish them for not knowing it.
- Showing beforehand who is not interested: a list of who can be courted is a spoiler, and it turns people into goals.
- Reading advances in the player's own words: a joke or a misread sentence would change what two people are to each other.
- An event when the person steps back: a rule of the world cannot add an event to a commit whose events are already counted (ADR 0050),
  and the change that crossed the line already says when and why.
- A setting for the whole installation: one player may want it in one story and not in another.
- Asking for the player's age: the engine has one local owner and stores no such data. The word asked for is about the character.

## Consequences

- Migration V50 with one table, `campaign_romance`, and three kinds of memory: a question that got another answer, a step, and an ending.
- `GET …/actions` has a member `romance`, and `bonds` and the book say where a romance stands. `POST …/romance` stores what the player
  allows; it changes no revision.
- The player finds out by asking. An author who wants to be kind about a no can say it before, in a topic.
- Whoever is exclusive answers "not yet" while the player is with somebody else. An author writes `exclusive: false` for somebody who does
  not mind; both people must not mind. A partner who has died does not count.
- The policy labels of the narrator and of the people change, so their sessions are renewed once.
- Neither sample adventure declares a romance.
- Left open: conditions of quests on a romance, a boundary of the player towards one person, the other person asking first (P22.11), and the
  settings in the export of a campaign. A restored copy starts with romance turned off.

## Verification

`RomanceRulesTest` covers the order of the answers, a step the author left out, days, exclusivity and what each recorded thing makes of a
standing. `RomanceInPlayTest` covers a campaign with real PostgreSQL: both switches, each answer, a no that is never offered again, asking on the
next day, stepping back on both sides, somebody elsewhere, and the settings route. `PackCompilerTest`, `TypedCommandTest`,
`LocalActionResolverTest`, `EventStatementsTest`, `SceneCardTest`, `EpisodesTest`, `ActionsHttpTest` and four specs of the page have new cases.
They were written and not executed. A static analysis of the backend sources and a type check of the page report no error; they build nothing and
read neither SQL nor templates.
