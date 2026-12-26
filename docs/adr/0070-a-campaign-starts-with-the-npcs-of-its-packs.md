# ADR 0070: A campaign starts with the NPCs of its packs

- Status: Accepted (24 December 2026), implemented in P15.7-A
- Context: P15.7, [ADR 0049](0049-npc-schedules-witnesses-and-first-hand-reports.md),
  [ADR 0050](0050-relationship-changes-cite-their-cause-and-companions-follow-the-player.md), docs/05, docs/09, docs/10

## Context

A pack can declare NPCs with a place, a routine, reports and a bond with the player, and the engine has rules for all of
them. The rules work on `actor` rows, but campaign creation inserted only the player. A real playthrough therefore had
nobody to talk to, and only tests ever made the rows these rules need.

## Decision

1. **Creation places every NPC.** The creation transaction inserts one actor of kind `NPC` for each `npc` definition of the
   whole pinned closure, at revision 0. `definition_id` is the canonical ID (`pack#id` for a dependency), so any later rule
   finds the actor from its definition.
2. **The place is the authored `location`.** The compiler already requires it to be the entry of the NPC's schedule in force
   at 00:00, which is the world time of a new campaign without a calendar. Since P22.10 a calendar can begin later
   ([ADR 0094](0094-a-calendar-names-the-moments-of-the-one-clock.md)): an NPC with a schedule then starts where the schedule puts it at that hour.
3. **Secret NPCs are placed too.** Presence is a fact of the world, and who may see it is a question for the perception rules,
   which already hide a secret NPC until it is revealed to the player. Creation discloses nothing.
4. **The name is stored in the campaign's narrative language**, else in the pack's source language. It does not follow a
   later change of language. `actor.display_name` holds 120 characters, so a longer name is cut with an ellipsis. Control
   characters become a space, because storage and the narrator's contracts refuse them.
5. **At most 500 NPCs, and everything is resolved before the first insert.** The player can come to know where each NPC is, and
   each NPC can witness the player; one view of the world holds 1,000 such sightings and fails above that. A closure with
   more NPCs is refused as a whole with `CREATION_CONTENT_UNSUPPORTED` (422), which the page explains as permanent.
6. **The compiler warns the author and refuses nothing new.** The warnings are `TOO_MANY_NPCS` (the pack and its direct
   dependencies exceed 500), `LONG_NPC_NAME` (the name will be cut) and `CROWDED_LOCATION` (more than 64 NPCs start at one
   place, where a player then perceives nobody).
7. **Existing campaigns get no NPCs.** Nothing is added to a campaign after its creation.

## Alternatives

- Create an NPC when the player first reaches its place. The world rules would then act on NPCs that depend on where the
  player went: a schedule, a witness or a report could not involve anyone not yet met.
- Leave secret NPCs out until they are revealed. A reveal would then have to invent a row in the middle of a commit, and a
  secret NPC could never have witnessed anything before.
- Add the NPCs to existing campaigns with a migration. The operational snapshot lists every actor, so each stored checkpoint
  would stop matching its campaign. A migration also cannot read a compiled pack.
- Store no name and resolve it at every read. Every actor row carries a name today, and receipts, sightings and contexts
  read it from there.

- Refuse a pack with too many NPCs when it is compiled. A sealed revision is compiled again whenever one of its campaigns is
  loaded, so a campaign in progress on such a pack would stop accepting commands for good.

## Consequences

- Speech, gifts, routines, witnesses, reports and bonds now apply to packaged play whenever a pack declares NPCs. A pack
  without NPCs behaves exactly as before.
- An NPC has no attributes, skills, resources or belongings yet: the authored `profile` is read by encounters only. Since
  P17.1-D.2 a merchant starts with its goods and its money ([ADR 0088](0088-a-merchant-sells-what-it-holds-at-pinned-prices.md)).
- An ability or an item aimed at an NPC still takes its cost and then changes nothing, because the NPC has no resource to
  change. Only an internal event records that. Refusing such a use is open work of P15.7.
- Every NPC the player sees at the current place is a mandatory item of the model's context. By a hand estimate, not a
  measurement, 15 to 20 of them at one place can exceed the budget of a renewed model session, which then starts without its
  continuity block. Bounding them is open work of P15.7.
- Before the first action the resume card shows nobody present and no portrait can be asked for, because both read what the
  player has observed, and a new campaign has no observation yet. The action list names the people at once.
- An encounter participant that portrays an NPC stays separate from the actor. Defeating it changes nothing about the actor.
- Every commit reads the campaign's NPCs with world rules, and an operational snapshot lists every actor, so a large cast
  makes both larger. Report routes are evaluated again at every commit, also after delivery. No measurement exists.
