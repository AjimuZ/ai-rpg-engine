# ADR 0085: A bond is known in words, and as of the last meeting

- Status: Accepted (25 December 2026), implemented in P22.7-C
- Extends [ADR 0050](0050-relationship-changes-cite-their-cause-and-companions-follow-the-player.md),
  [ADR 0083](0083-bonds-follow-what-the-player-does-not-how-often.md) and
  [ADR 0084](0084-a-bond-grows-by-scenes-and-is-never-taken-back.md), whose values stayed hidden from everybody, and
  [ADR 0073](0073-the-narrator-is-told-the-scene.md): the scene card gains one kind of fact.

## Context

Bonds moved and nobody could see it. The player read that a stage had begun and how a gift was taken, once, when it happened. The narrator
did not know that two people were friends, or that one of them travelled along.

Showing the stored values would be simple and wrong in two ways. A number invites the player to fill a bar. And a bond changes while the
two are apart: a quest ends elsewhere, or a promise runs out. A page that showed it at once would report the thoughts of somebody far
away (ADR 0007).

## Decision

1. **The player knows a bond as it was the last time the two dealt with each other.** That is the latest commit in which something happened
   to or with that person before the eyes of the player's character: a noticed `TARGET` row of `actor_episode` (ADR 0081). Later changes
   show at the next meeting, when the person shows them too. Somebody the character never dealt with has no bond on the page.
2. **Words, never numbers.** The page says the author's name for the stage, whether something stands between the two, whether the person
   travels along, up to three latest reasons, and the tastes discovered. No value, dimension, threshold or limit leaves the server.
3. **A reason is a kind of thing and a direction.** "Brought you closer: a promise you kept." The same kind with the same direction is told
   once, with its latest time. An ended quest is named; a fight is only "how a fight ended"; a deed is only "what they saw you do", because
   the author's word for it is an instrument of the rules. When one side of a bond gains and another loses, the reason says both.
4. **A cause that is no public event gives no reason.** The bond can be strained without one: the player then sees that something is wrong
   and not why, as with a person.
5. **What does the bond good is computed**, by the rule that already decides which way a bond leans (ADR 0082): more of a dimension that
   gifts and kept promises lower is harm.
6. **The narrator is told the same, from the same reader.** For the people present the scene card says what the bond has become, whether
   something stands between the two, and who travels along. These are short facts after the promises, inside the same budget. A person who
   answers for themselves gets the fact about their own bond, and no longer a separate one about travelling.
7. **A scene that deepens a bond is set apart from the questions** in the list of actions, and the page says that it changes something and
   happens once. A player could otherwise take it for one more question.
8. **Somebody hidden makes up their mind unseen.** A hidden person who saw a deed and decided to come along was recorded as noticed. A memory
   counts as noticed now only when the event was dealt with openly or the character sees the person.

## Alternatives

- Show values, bars or hearts: they would be read as a task, and every threshold of the author would be visible.
- Show every change at once: simpler, and a page would know what the character cannot.
- Keep a copy of the bond as last seen: a second truth to keep in step. Both dates are already stored.
- Tell how far the next stage is: it would turn a friendship into a wait. The scene appears when it is ready.
- Write a sentence for each pair of cause and direction: twenty-four sentences in two languages for the same meaning.

## Consequences

- No migration: the page reads rows that already exist. For what happened before migration V46 nobody remembers anything, so a bond of
  an old campaign shows after the next meeting.
- The panels and the player export gain `bonds`, and a topic in the list of actions gains `deepens`. Both are required by the page.
- At most 100 people are listed, those dealt with last, and at most 64 tastes for each.
- The policy labels become `rpgengine.narration.public-policy.v12` and `rpgengine.narration.character-policy.v2`, which renews the sessions
  of the narrator and of the people.
- Without the pinned content nothing says what a stored value means, so no bond is listed.
- The name of a stage keeps the language the campaign had when it began.
- A person still never begins a scene themselves. That waits for authored moments (P22.11).

## Verification

`BondViewTest`, `RelationshipWorldTest`, `RelationshipRulesTest`, `EpisodesTest`, `SceneCardTest`, `PlayPanelsTest` and the page specs
`campaign-panels.spec.ts` and `campaign-actions.spec.ts` cover the rules above. They were written and not executed. A static analysis of
the backend sources and a type check of the page report no new error; they build nothing and do not read SQL.
