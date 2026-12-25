# ADR 0081: People remember what they were part of or saw

- Status: Accepted (25 December 2026), implemented in P22.6-B
- Closes the gap named in [ADR 0074](0074-the-narrator-recalls-earlier-scenes-by-words-and-by-people.md): only an instruction kept
  somebody from speaking about a scene they were not part of. Builds on audience isolation
  ([ADR 0007](0007-audience-isolation.md)) and on the lives of people
  ([ADR 0080](0080-what-becomes-of-a-person-is-an-event-with-a-cause.md)).

## Context

The narrator is reminded of earlier scenes, but nothing said who else had been there. Anybody standing beside the player could be made
to speak about them. Before a character can answer for itself, the engine has to know what that character can remember.

## Decision

1. **A commit writes one memory for each person and public event.** `actor_episode` holds the person, the event, the role, the kind,
   the place, the revision and the time. The rows are immutable and copy nothing of the event.
2. **Without a row a person does not remember.** Older playthroughs have no rows for what happened before, and nothing guesses them.
3. **There are three roles.** `TARGET`: it happened to this person or with them. `WITNESS`: they stood where the player's character is
   when the command is done. `TOLD`: it is a promise of theirs that ended while they were elsewhere; the ledger already lets both
   parties know how it stands.
4. **Only public events are remembered.** What a person says reaches the player, so a memory may not hold what the player could not
   know. Somebody taken captive out of the player's sight therefore has no memory of it here; the pack's fact tells it.
5. **Somebody hidden remembers too**, and the row says that the player's character did not notice them. No text for the player or the
   narrator names them as present, also later, when the player knows of them.
6. **The dead remember nothing.** The database refuses their memories, those of the player's character and those of an event that is
   not public.
7. **What is remembered:** words, a fact or rumor told, a gift, a trade, an ability or a thing used on somebody, a promise made or
   ended, what becomes of a person, a fight, and beginning or ceasing to travel with the player's character. Words that taught or
   promised something are remembered as that only. Journeys, quests and what the character does with their own things are not.
8. **Some memories are pinned**, so that later ones cannot crowd them out: the first thing that happened to a person, a gift, a promise
   made, kept or broken, being taken or freed, joining and leaving, and for whoever stood by, a capture, a rescue and a death.
9. **Nobody standing by sees time run out.** A promise broken by its time, or kept by a quest, reaches only the other person.
10. **The narrator is told who was there.** A recalled scene names up to three others who are present now and were noticed then. The
    instruction says that the player's character, whoever was spoken to or is part of the promise, and those named know the memory,
    and nobody else.

The policy label of the narrator becomes `rpgengine.narration.public-policy.v10`, which renews every narrator session.

## Alternatives

- Ask a model what each person remembers: it would cost a call for each person, and be wrong without anybody noticing.
- Compute it when needed from the sightings: a sighting keeps only the last place, so who was there earlier is lost.
- Copy the words into the memory: a corrected statement would live on in the copies.
- Remember internal events too: a captive would tell the player what nobody told them, past the rules that decide who can tell it.
- One memory for each commit: a gift that also keeps a promise would lose one of the two, and conditions will ask for each (P22.8).
- Take who was there before their routine moved them: after a long wait they would have seen what happened hours after they had left.

## Consequences

- Each command adds a row for each person who is there and each event worth remembering, at most 256. What happened to a person comes
  before what others saw. In a place with more than 64 people nobody who only stood by remembers.
- Who came and went during a long wait is not recorded: whoever is there at the end was there.
- A person who was hidden is never named as present by the narrator, also when it would be a good surprise. The person's own answers can
  tell it (P22.6-C).
- Confessions and stated boundaries become kinds of their own with P22.7 and P22.11.
- Nobody tells others what they saw: only sightings and rumors travel.
- Creatures remember nothing.

## Verification

`EpisodesTest` (each event, roles, pins, joining and leaving, bounds) and `EpisodesInPlayTest` (real campaigns: who was there, a
promise that ends far away, a death, somebody hidden, what the narrator is told, forged rows, a restored copy), with new cases in
`RecallTest` and `RelationshipWorldTest`. Written, not executed; migration V46 was not applied to a database. A static analysis of the
sources reports no error; it builds nothing and does not read SQL.
