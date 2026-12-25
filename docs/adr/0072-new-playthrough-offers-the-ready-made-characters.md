# ADR 0072: New playthrough offers the ready-made characters of a pack

- Status: Accepted (24 December 2026), implemented in P22.1-B
- Supersedes in part: [ADR 0047](0047-installed-pack-listing-and-browser-playthrough-creation.md), the part of decision 5 that
  sends no archetype, and its deferred alternative "Expose creation profiles and archetypes now". Every other rule of it
  stands.

## Context

The page created a character whose attributes and skills are all at their lowest value, because no read listed anything else. ADR
0047 called that "a valid character". It is valid, but in both samples it wins less than 1 percent of the simulated first fights,
and about 10 percent after P22.1-A. The ready-made character of the same packs wins 61 and 93 percent. The packs already declare
that character, and the server already creates it from an `archetypeId`.

## Decision

1. **One read lists them.** `GET /api/v1/packs/{contentRevisionId}/characters?adventureId=<uuid>&locale=en|it` returns
   `{contentRevisionId, locale, characters}`, in the order of the pack. A character has an identity, a name and the value of
   every attribute and skill, each with its name. Every name states its language and whether it is a fallback.
2. **The values come from creation.** The read resolves each archetype with the code that creates a character, so the page cannot
   show values that differ from the ones created. An archetype that this code refuses is left out of the list. A sealed pack can
   hold one, because the compiler checks a rank in a dependency's skill only against the global limit.
3. **Nothing else leaves the server.** Budgets, traits, starting items, abilities, lore and secrets are not in the reply. The scope
   rules and error codes are the ones of the installed-pack listing.
4. **The first one is preselected.** The page shows each character with its values and sends the `archetypeId` of the selected one.
5. **The untrained character stays.** It is the last choice, described as much harder. It is also what a playthrough starts with
   when a pack has no ready-made characters or they cannot be read. The page says so in both cases and never blocks creation.

## Alternatives

- Raise the lowest values of the samples: every other pack would keep the problem, and the minimum would no longer be one.
- Let the server pick the first archetype when none is sent: an existing request would create another character than before.
- Offer free allocation of points: it needs the budgets, costs and exclusions of the profile and its own page. It remains open.
- Put the characters in the pack listing: a page of up to 100 revisions would have to resolve every one of them.

## Consequences

- A new playthrough made without touching the choice gets the first ready-made character. Existing playthroughs do not change.
- The order of the archetypes in a pack now matters: the first is what most players get.
- Another version of a pack has its own characters. A choice that the selected version does not have falls back to its first one.

## Verification

`ReadyCharactersTest`, `CampaignCreationHttpTest#listsReadyMadeCharactersAndCreatesTheChosenOne` and
`playthrough-creation.spec.ts`. Written, not executed. The win rates come from a simulator, not from the engine.
