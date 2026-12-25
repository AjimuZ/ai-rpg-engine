# ADR 0092: Experience and loot change hands only in a canonical commit

- Status: Accepted (25 December 2026). Implemented in P13.6-A to P13.6-H; written, not built and not run
- Builds on [ADR 0036](0036-explicit-settlement-and-the-return-to-narrative.md) (explicit settlement),
  [ADR 0044](0044-challenge-keyed-rewards-and-claimed-loot.md) (rewards and loot) and
  [ADR 0045](0045-level-entitlements-recorded-once-and-spent-only-by-purchase.md) (levels and purchases), whose rules it puts into
  play. It replaces one detail of ADR 0044: how a claimed item enters the campaign (decision 6)

## Context

The rules for rewards, levels, purchases and loot existed as pure code that nothing called. Putting them into play left open where a
character's progress is stored, which packs take part, when experience is paid, what a purchase and a claim are, and what happens
in campaigns that started before any of this existed.

## Decision

1. **Progress lives beside the build it changes.** Experience, level and unspent points are four columns of `character_state` (V39), next to
   the attributes and ranks. One compare on that row's version covers an award or a purchase. The database refuses a level below its
   threshold, more points than the levels granted, and any fall of experience or level.
2. **A pack opts in.** Only the pack that declares the player's creation profile decides how that player grows, with one `progression`
   definition. Without it nothing is paid, and the page shows no growth section.
3. **Experience is paid by the commit that ends its source.** Settling a fight pays its challenge, and the command that ends a quest pays
   the quest. One commit makes one award, the sum of all it settled, and its events follow those of the ending. The rules are those of
   the pinned content at that moment. A saved game whose content cannot be read still settles its fight and earns nothing, because a
   missing file must never trap a player in a finished fight.
4. **Points are spent by an explicit command outside a fight.** `ADVANCE_CHARACTER` names one choice, never a price or a value. Nothing is
   chosen, spent or refilled for the player. A purchase evaluates no quest: one commit carries one change of the progress record, and
   a quest that ended with it could need a second one. The next command evaluates the quests.
5. **Loot is taken by an explicit command, once per campaign.** Settling a fight hands nothing out. `CLAIM_LOOT` takes one lot whole, where
   the fight took place, now or much later. A lot belongs to the encounter template: winning the same fight again offers what was not
   taken yet and never a second copy.
6. **A claimed item is created at the claim.** ADR 0044 calls a claim a transfer. An opponent that exists only in its template owns no item
   rows, so there is nothing to transfer. Its items enter the ledger of created items at the claim, citing the settlement of the lot. The
   ledger's unique key refuses a second creation, so the promise of ADR 0044 stands: no claim makes or loses a unit.

## Alternatives

- A table of its own for progress. Every purchase would have to guard two rows, and a build and its points could disagree.
- Growth switched on for every pack. Existing adventures would pay experience for fights their authors never balanced for it.
- Paying at the moment the fight is decided. The player confirms the result first (ADR 0036), and a reward before that could not be
  reviewed with it.
- Handing loot out with the settlement. The player would own things nobody chose to pick up, and leaving something behind would not be
  possible.
- Creating the opponents' items when a fight starts. Every fight would write rows that a defeat or an escape makes useless, and a
  repeated fight would create them again.

## Consequences

- Experience never comes from narration, from a single blow or from repeating a safe action.
- A campaign that started before V39 begins at level 1 without points. Content sealed before P13.6-A cannot declare growth or loot, so a
  campaign pinned to it stays as it is. Nothing is paid afterwards for a fight or a quest that has already ended.
- Lots stay open as long as the campaign lasts. Only the newest 64 settled fights of a place are searched for them.
- A challenge cannot pay items, and a lot cannot be divided. Only the lots that the template declares for a hostile participant are loot:
  what an NPC owns in the world is not taken by winning a fight against them.
- The comment at the head of migration V39 names ADR 0063, the number this record was expected to get. An applied migration cannot be
  changed; this record is the one it means.

## Verification

`ProgressionRulesTest`, `ProgressionStoreTest`, `AdvancementChangeTest`, `AdvancementCommandsTest`, `LootCommandsTest`, `GrowthPanelsTest`, the
two page suites of P13.6-G and, on the included adventure, `SampleBalanceTest` and `FirstStartProvisioningTest`. None of the new cases has
been executed, and V39 has not been applied to a real database.
