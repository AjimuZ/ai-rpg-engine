# ADR 0083: Bonds follow what the player does, not how often

- Status: Accepted (25 December 2026), implemented in P22.7-A
- Extends [ADR 0050](0050-relationship-changes-cite-their-cause-and-companions-follow-the-player.md): its triggers, its bound of 64
  changes in a commit, and the order in which companions follow and causes are applied. The rest of it stays as it is.

## Context

A bond moved by the same amount every time. Saying hello ten times made a stranger a companion in ten minutes, so the number measured
patience. At the same time, the things a story is made of did not count: how a quest or a fight ended, and whether the player was
merciful or cruel in it. A commit's event count is fixed before any rule of the world runs, so a bond rule cannot add an event.

## Decision

1. **Repeating counts less.** For the same person and the same cause, the first change in a world day counts in full, the second for 60
   percent, the third for 30 percent, and later ones for nothing. A change is rounded to the nearest whole number. Only recorded changes
   are counted, and one event counts once even when it moves two dimensions. A world day begins at 00:00 of the world clock. The three
   numbers are first values to calibrate, and they apply to every pack.
2. **A broken promise always counts in full.** Otherwise breaking the third promise of the day would be nearly free.
3. **A cause may have a `limit`**: the most it moves its dimension in all, 1..200, whichever way.
4. **The end of a quest or of a fight is a cause.** `quest-ended` names a quest of the pack and may name an outcome;
   `encounter-ended` names a fight of the pack and may name a verdict, defeat and surrender included. Each quest and fight counts apart
   from others for pacing and limit. They reach the person wherever they are, because the author says that it concerns them.
5. **A deed is a word the author puts on an ending.** A quest outcome lists up to four `deeds`; a fight lists up to four
   `{deed, verdicts}`. A cause `deed` names the word. A deed is judged only by people who are where the player is. The word is shared by
   all packs of a campaign, so somebody of one pack can judge what happens in another. The engine gives no word a meaning.
6. **The engine never reads a deed from text.** Neither the player's words nor a model's can cause one.
7. **Companions travel before causes are judged.** Whoever travelled with the player before this command arrives first, so they see
   what happens on arrival. Whoever joins because of it was not on the road and stays where they are.
8. **The row says what it was about.** `relationship_change.cause_ref` (migration V47) holds the canonical ID of the quest or fight, or
   the deed, exactly for the three new causes. A commit records up to 256 changes. Later ones are left out; the command itself never
   fails for this reason.
9. **What a bond did is remembered.** When the end of a quest makes somebody join or leave, they remember it as something they were told,
   unless they were there ([ADR 0081](0081-people-remember-what-they-were-part-of-or-saw.md)).

The compiler warns (`DEED_NOT_SHOWN`) about a cause whose deed nothing in its own pack shows. It is not an error, because another pack
of the campaign may show it.

## Alternatives

- A cooldown in minutes: it invites waiting beside the person until it is over. A day is a unit the player already thinks in.
- Ever smaller changes over the whole campaign: a long friendship would freeze. A limit does this where the author wants it.
- Mark a quest or fight itself with a deed, whatever its ending: letting an enemy go and killing them would be the same deed.
- Let everybody hear of every deed: it would travel faster than the rumors that exist for this purpose (ADR 0078).
- A fixed list of deeds in the engine: each genre has its own, and the engine would have to judge them.

## Consequences

- A pack that relied on repeating one cause on one day needs more days, or larger numbers. Neither sample declares bonds yet.
- Bonds that already exist keep their values. Pacing and limits also count what was recorded before this change.
- What people heard about somebody through a rumor changes no bond yet. A deed done outside a quest or a fight cannot be marked until
  choices exist (P22.11).
- How an ending is meant is not known to the engine, so it does not count when it decides whether a dimension measures something bad
  (ADR 0082).
- No text shows a bond to the player yet (P22.7-C). Until then a quest that ends in secret can change a bond without a trace.

## Verification

`RelationshipRulesTest`, `RelationshipWorldTest`, `EpisodesTest`, `PackCompilerTest` and `CombatPackTest` cover the rules above. They
were written and not executed, and migration V47 was not applied to a database. A static analysis of the sources reports no error; it
builds nothing and does not read SQL.
