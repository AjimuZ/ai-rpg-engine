# ADR 0087: The book is read from what play has stored, and only what is known goes in

- Status: Accepted (25 December 2026), in part implemented in P22.9: places, things, quests, adversaries and the chronicle
- Extends [ADR 0027](0027-player-panels-and-journal-projection.md): the journal of the panels now says what things are called, and the past
  has pages of its own beside it. Follows [ADR 0007](0007-audience-isolation.md): nothing the player's character does
  not know reaches the player.

## Context

In a long campaign the player forgets. The panels show the present state and one list of past events, newest first. Nothing says which
places the character has seen, when they first held an item, or how the last fight with somebody ended. The lines of that list named
places, items and quests by their technical identity.

Other projects either let a model write such a book, which then drifts away from what happened, or ask the player to keep it.

## Decision

1. **The book is a projection.** Its pages are read from moves, visits, held and exchanged items, quest states, fights, public events and
   the published story. No model writes it, opening it stores nothing, and a campaign begun before it existed has one.
2. **Known first, then everything else.** The entries the character knows are decided before search, order, count and cursor are applied.
   What is unknown leaves no empty line, no count and no answer to a search. Its page is refused with the same code as that of something that
   does not exist.
3. **What counts as known:**
   - a *place*: the character has been there, or knows a way there from where they have been, or was told that it exists, or was told
     something about it. A place the pack keeps secret is in the book only after a visit, or after its existence was revealed. A secret way
     or a rumor about it is not enough;
   - a *thing*: the character has it, or a public event shows that they gave, received, used, wore, traded or were refused it;
   - a *quest*: by the rule of the panels, so an undiscovered one is absent and a hidden one appears once it has ended;
   - an *adversary*: the character was in a fight with them. An offered fight that never began is not enough. What an assessment made known
     is shown as such; winning teaches nothing;
   - the *chronicle*: every public event.
4. **Sentences name things.** A copy of the event is given the public names before it is worded. The stored event keeps its identities, and an
   identity without a public name is shown as it is.
5. **A turn is what one command brought about**: its sentences and the story published about it, as it was told then.
6. **Everything comes in parts.** An index and the events of a page have a cursor and at most 100 lines a part. One request examines at most
   1,000 stored events, so a search of the chronicle can end without a result and still offer to go on.
7. **The page changes only when a reply has arrived.** Until then, and after a failed read, what was open stays open. The book is closed at
   first and reads nothing until the player opens it.

## Alternatives

- Pages written by a model: they cost a call for each change, and a mistake would be read as a fact for the rest of the campaign.
- Tables filled by each command: another copy of the truth, empty for the campaigns that exist, and to be repaired after every correction.
- Say that something is missing, such as "3 of 12 places": it gives away how much there is.
- Send the names with the stored events: a name corrected in a later revision of the pack would not be corrected in the past.

## Consequences

- No migration. People, facts, bonds, factions, unread marks and private notes are not in the book yet (rest of P22.9).
- The narrator still receives the sentences with identities. Only the journal, the player export and the book use the names.
- Names come from the public texts of the campaign's own pack. Things of a dependency, and a secret place the character has visited, show
  their identity. So do attacks, reactions, slots, and an outcome the author gave no description.
- The page of an adversary shows the newest 100 fights with them.
- The story of a turn is history. A correction made later does not change it.
- The index of things and the list of moves are read whole for each request. How long that takes in a very long campaign has not been
  measured.

## Verification

`BookTest` plays a real campaign with a secret place, a way that is closed and fights, and reads every section, the parts, the past of a
campaign with 5,000 events and the routes. `EventWordingTest`, `PlayPanelsTest` and `campaign-book.spec.ts` cover the sentences and the
page. They were written and not executed. A static analysis of the backend sources reports no error; it builds nothing and does not read SQL.
