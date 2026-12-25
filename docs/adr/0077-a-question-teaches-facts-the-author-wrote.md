# ADR 0077: A question teaches facts the author wrote

- Status: Accepted (25 December 2026), implemented in P22.5-A
- Builds on the knowledge ledger of P09.1 ([memory and continuity](../08-memory-and-continuity.md)) and the names of
  [ADR 0076](0076-a-person-is-known-by-a-label-until-the-name-is-learned.md). [ADR 0007](0007-audience-isolation.md) stands unchanged.

## Context

Talking changed a number and nothing else. No action of the player wrote a claim, so "What you know" stayed empty however long
somebody played, and a narrator asked for news could only invent it or refuse. The facts a pack lists under `facts` had no identity:
nothing could unlock one, translate one or say that it was known.

## Decision

1. **A fact may have an `id`**, unique in its place or NPC. Its text then has at most 500 characters, can be translated, and is
   never public text: no screen and no narration holds it before somebody has told it, whatever its `visibility` says.
2. **An NPC may declare up to 12 `topics`**: an `id`, the question the player asks (at most 140 characters), an optional condition
   over the player's quests, visits, belongings, standing and time, and one to four facts it tells. The facts belong to the NPC or
   to another place or NPC of the same pack.
3. **`SPEAK` has an optional `topicId`.** The text stays the player's own words, and the page sends the author's question as them.
   Without a topic, words teach nothing, whatever they say.
4. **The engine writes what is learned**: for each fact that is new to the character, the public event `FACT_LEARNED`, the claim if
   the campaign does not hold it yet, and the player's belief `KNOWS`, told by that person.
5. **A fact is one claim for the whole campaign**, whoever tells it. The claim stores which fact of the pack it states (V44,
   `knowledge_claim.fact_ref`), and a unique index keeps it single. A fact the character knows, one that is common knowledge and one
   the world has corrected are not told again.
6. **Only a topic that still teaches something is listed.** Asking a known one again is admitted and teaches nothing.
7. **An unknown topic, one of somebody else and one whose condition is not met are the same refusal**, `PREREQUISITE_UNMET`, so a
   refusal says nothing about what a person knows.
8. **A fact about a concealed person does not say whom it is about.** Its subject stays a definition ID, which no reader turns into
   a name.
9. **The narrator receives the event after it is committed** and is told that it is the person's answer: in their own way, with
   nothing added and nothing left out. The policy label becomes `rpgengine.narration.public-policy.v6`, which renews every narrator
   session.
10. **No model text can create an entry.** The proposal contract of a model has no topic, and typed words are not matched to topics.

## Alternatives

- A `once` flag, as first designed: point 6 gives the same list without a second record of what was asked, and a flag would hide a
  topic whose answer the world has not given yet.
- Let the narrator answer and extract facts from its prose: an invented sentence would become something the world holds true.
- Match typed words to topics: it needs an interpretation that does not exist (P08.8), and a wrong match would tell a secret.
- An identity derived from the campaign and the fact, as first written: a playthrough restored as a copy gets new identities, so it
  would have offered every question again and recorded each fact a second time. Repaired on the day it was found.
- One claim for each person who tells it: a correction would have to find all of them, and the page would show the fact twice.
- A new command `ASK`: it would repeat the rules of `SPEAK` for perception, bonds and learned names.
- A refusal that says a topic is closed: it would confirm that the person has something to say about it.

## Consequences

- Lantern Ford and Neon Alley have nine topics together: seven are open from the start and two open after a visit. Those of Neon Alley
  are also in Italian. Playthroughs that already exist keep the version they started with, without topics.
- The catalog of command rules now holds the questions and the answers in both languages. It is private to the engine.
- A fact stays true as told. Nothing in play corrects one yet, except the owner's correction.
- "What you know" says who told each thing and when. A person whose name is not learned stands there under the label.
- `NAME_GIVEN_AWAY` also reads the questions, because they are listed before the name is learned. It does not read the facts: an
  author may want one to give a name away, which does not teach the name. Since P22.5-B.2 an entry of `reveals` can be
  `{"nameOf": "…"}` instead: it teaches the name of another public person who has a label.
- Hearsay comes with P22.5-B: today everything a person tells is known, never only heard.
- Speech with a topic needs the pinned pack. When it cannot be loaded, words without a topic can still be said.

## Verification

`TopicsInPlayTest` plays the questions on a real campaign: what is listed, what is learned, once and from whom, what stays hidden,
the refusals, a corrected fact and a playthrough restored as a copy. `KnowledgeLedgerTest`, `PlayPanelsTest`, `PackCompilerTest`, `PackLocalizationTest`, `TypedCommandTest`, `LocalActionResolverTest`,
`EventStatementsTest`, `ActionsHttpTest`, `campaign-actions.spec.ts` and `campaign-panels.spec.ts` have new cases. Written, not executed. A static analysis of the
sources reports no error; it builds nothing and does not read SQL.
