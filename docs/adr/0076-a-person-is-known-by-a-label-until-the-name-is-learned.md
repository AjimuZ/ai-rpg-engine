# ADR 0076: A person is known by a label until the name is learned

- Status: Accepted (25 December 2026), implemented in P22.4-B
- Extends the character card of [ADR 0075](0075-a-character-card-says-how-a-person-speaks-and-who-they-are.md) and the actors of
  [ADR 0070](0070-a-campaign-starts-with-the-npcs-of-its-packs.md). [ADR 0007](0007-audience-isolation.md) stands unchanged.

## Context

Every screen and every narration called a stranger by name from the first glance. The list of actions offered to speak with "Mara"
before anybody had said who she was, and the narrator, told the same name, used it. A first meeting was not a meeting, and the
in-game book of P22.9 would have had nothing to learn about people. Nine readers took `actor.display_name` each in its own query,
so a rule added to one of them would have been missing from the others.

## Decision

1. **An NPC definition may have `knownAs`**, a public label of at most 120 characters: what the player calls the person until the
   name is learned. Without it the name is public from the start, so existing packs and playthroughs do not change.
2. **The label is written like a name**, without an article: "Ferry keeper", "Custode del traghetto". It stands where a name stands
   in every sentence, list and heading. With an article, Italian would need another preposition in each of them ("a la custode"
   for "alla custode").
3. **The name and the label are both stored when the campaign is created** (V43, `actor.known_as`), in its language. Neither
   changes later: learning a name adds knowledge and rewrites nothing.
4. **Knowing a name is knowledge like any other** (ADR 0007): a current, true claim about the person with the property `name`, which
   the viewer knows or believes, or which is common knowledge. A rumor is not enough. The people of the world know each other's
   names, and a player's character knows its own.
5. **One rule for every reader.** The SQL function `actor_name_for(viewer, actor)` answers what a viewer calls a person, and
   `KnownNames` is its Java side. The actions, the resume card, the panels, the player's export, the image requests, the public
   context and the narration with its scene and memories all use it, and they sort by its answer, because the order of the real
   names would tell something about them. Only privileged readers read the stored name: the quest planner, the privileged
   context, the checkpoint and the owner's full export.
6. **The first talk teaches the name.** `SPEAK` to somebody whose name the player does not know commits, beside the words, the public
   event `NAME_LEARNED` with the label and the name, a claim and the player's belief, told by that person. The engine decides it
   and no model text can. The narration of that same talk already uses the name, and is told that it has just been given.
7. **The narrator is told what a label is**: the character does not know the name, so it must not make one up. The policy label
   becomes `rpgengine.narration.public-policy.v5`, which renews every narrator session.
8. **The compiler warns when a public text gives the name away** (`NAME_GIVEN_AWAY`): the label itself, the role, the description or
   the voice, sample lines included. It is a warning, because a name can also be an ordinary word.

## Alternatives

- Replace the stored name when it is learned: a correction or a restore would have to undo it, and the people of the world would
  not know the name either.
- A table of learned names: the ledger already records who knows what, from whom and since when, and it can be corrected.
- Decide in Java, reader by reader: queries that sort or limit people need the answer inside the query.
- Let the narrator decide when a name is given: whether the player knows it would then depend on a sentence of a model.
- A label with an article, as first designed: see point 2.
- Refuse a pack that gives a name away: sealed revisions are compiled again on every load.

## Consequences

- The people of both samples have a label. Playthroughs that already exist keep the version they started with, with public names.
- Speaking to the person was the only way to learn a name at first. Since P22.5-B.2 a topic of somebody else can give it too
  (`{"nameOf": "…"}` under `reveals`, [ADR 0077](0077-a-question-teaches-facts-the-author-wrote.md)): the same event, claim and
  belief, told by the person asked. Reading a name in a book or on a sign teaches nothing yet.
- Texts published before the talk keep the label. Texts stated from events, such as the journal, use the name afterwards.
- The planner knows every name, so a quest it writes may name somebody the player has not met. So may the other texts of a pack, such
  as places and quests, and the identifiers a fight shows. The compiler checks only the four texts above, in the source language.
- A corrected claim takes effect at once: when the owner declares it false, the person has the label again. Correcting the value of
  the claim does not change the stored name.
- Two people may have the same label. They stay two entries with their own identity, as two people of the same name do today.
- A database that applied V43 before V40–V42 exist refuses them later, because Flyway keeps the order. No release has V43 alone, and
  all of them have been in one tree since 25 December 2026.

## Verification

`NamesLearnedInPlayTest` checks on a real campaign every surface of point 5 before and after the talk, the order, the memories, the
privileged readers and who counts as knowing a name. `LocalActionResolverTest`, `EventStatementsTest`, `PackCompilerTest`,
`NpcPlacementTest` and `FirstStartProvisioningTest` have new or changed cases. Written, not executed. A static analysis of the
sources reports no error; it builds nothing and does not read SQL.
