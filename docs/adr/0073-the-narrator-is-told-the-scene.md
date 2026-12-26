# ADR 0073: The narrator is told the scene, and everybody present may speak

- Status: Accepted (24 December 2026), implemented in P22.2
- Changes the context rule of [docs/07 section 6](../07-turn-protocol.md#p085-publication-receipt-fallback-and-narration-only-retry)
  (P08.5): "speakers are the characters the player addressed" and "authoring definitions are never read".
  [ADR 0007](0007-audience-isolation.md) stands unchanged.

## Context

The narrator received the events of one action and nothing else. It did not know where the player was, whether it was night, who
stood there, what had been promised or which quest was under way. It had to invent the place, and a person standing beside the
player could not say a word unless the player had just spoken to them. Places also appeared only as identifiers. The narration
contract already accepts public facts that the narrator may cite and need not tell, and nothing filled them.

## Decision

1. **Code adds a scene card.** These are background facts, in this order: the place with its public description; the world day and
   part of the day; up to four people the player perceives, with public role and description; up to four open promises between
   the player and somebody present; up to four quests under way that still have an open objective, by title; the player's
   conditions.
2. **Presence is what the commit observed.** A person is present only when the player's character perceived them in the narrated
   commit, which uses the same rule that decides whom the player may speak to. Somebody concealed, gone, or only reported to be
   there is absent.
3. **Only public text enters.** Names, roles, descriptions and titles come from the pinned pack and only where the compiler marks
   them public. A concealed person who was revealed enters by name alone. Goals, authored facts, beliefs, hidden quests and
   promises between other people are not read.
4. **Everybody perceived may speak**, up to the 32 speakers of the contract: first whoever the player addressed, then the people
   named by the events, then those in a promise, then the others by name. The player's character never speaks.
5. **The card has a budget of 1,200 estimated tokens** (2,400 bytes as rendered). Short facts are placed first and descriptions
   fill what is left, so a long description never costs a name or a promise. A fact that does not fit is left out and the next
   one is tried. A description ends at a sentence; every other text is cut at a word and marked.
6. **The hour is told in words.** Prose may state any digit found in a supplied text. "19:40" would let the narrator say "19
   damage", so the card gives the day as a number and the hour as night, morning, afternoon or evening.
7. **No scene for a past moment.** The card is the present state. When the player has already acted again, the earlier action is
   narrated with its events and the addressed characters only, as before this decision.
8. **The instruction says what facts are**: the background after the events, never something that has just happened. The policy
   label becomes `rpgengine.narration.public-policy.v2`. The new label and instruction renew every narrator session.

## Alternatives

- Send the whole context of `ContextAssembler`: it holds beliefs, sightings and history in a form made for other roles, up to 12,000
  tokens, and it treats a report as presence. Past scenes are the subject of P22.3.
- Let only the addressed character speak: a companion or a bystander would stay silent for a whole campaign.
- Store the scene of every commit to narrate late actions fully: more rows for a rare case whose fallback is the earlier behavior.
- Add conditions "visible to others" only: packs cannot mark that yet, and the reader of the narration is the player.
- Fill the disclosure guard with withheld phrases: the narrator never receives them, so the guard would only refuse coincidences.

## Consequences

- A narration request grows by at most 1,200 estimated tokens for the card, plus one line for each person who may speak.
- A playthrough starts at 00:00 of day 1, and the card says "night". A pack whose opening text says otherwise contradicts the clock
  that its own page already shows. Lantern Ford opens at dusk. Since P22.10 a pack can set its first hour
  ([ADR 0094](0094-a-calendar-names-the-moments-of-the-one-clock.md)).
- A place, role or quest without a translation is told in the source language, and the card names that language.
- Conditions, places and quests of a dependency pack have no public name here and are left out.
- When the pack cannot be loaded, also because storage is slow or failing at that moment, the card has only what the campaign's own
  rows say: the time, the names and the promises. The action is still narrated, and the next narration tries the pack again.
- The glossary of the narration is still empty, so a translated term is not enforced in prose.
