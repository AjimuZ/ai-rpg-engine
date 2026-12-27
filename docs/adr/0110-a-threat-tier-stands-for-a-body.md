# ADR 0110: A threat tier stands for a body, and an author is told when an opponent differs

- Status: Accepted (27 December 2026). Written with P22.16-C; not built and not run
- Builds on [ADR 0040](0040-capability-snapshot-and-a-versioned-threat-heuristic.md) (what an opponent costs) and
  [ADR 0041](0041-template-bounded-encounter-compositions-and-an-authored-fallback.md) (the engine only chooses among declared opponents)

## Context

The difficulty of a prepared fight counts what an author calls each opponent: `minor`, `standard`, `elite` or `anchor`. Nothing said what such an opponent is. One
with 30 Health could be called minor, and the engine would have offered it as an easy fight. The checks of P22.16-A had to assume a body for each tier.

The combat document also had a formula for the player's Health, `18 + 3 × Force + 2 × (level - 1)`, that no code ever read. Packs declare the pool.

## Decision

1. **Each tier has one body** (`TierBody`): Health, Guard, armor, attack bonus and average damage at level 1, listed in [docs/12](../12-encounters-and-progression.md#4-initial-threat-heuristic).
   They were chosen by calculation, with the costs of today, so that the fights of each difficulty can be won about as often as
   [docs/37](../37-long-campaigns-and-social-play.md#13-combat-what-was-measured-and-what-to-change) wants.
2. **One growth for all tiers.** It follows a character who spends every point on fighting, so an opponent of the party's own level stays about as hard at every level.
3. **An opponent has a level**, `level` in the pack, 1 when absent.
4. **Bodies are compared in steps.** One point of Guard, armor, attack bonus or average damage is a step, and so is a quarter of the tier's Health. Each changes the
   share of fights won by about as much. No statistic may be more than two steps away, and all of them together no more than one. A weak side can make up for a strong one.
5. **The author gets a warning** (`OPPONENT_OFF_TIER`) that names the statistics. The pack still compiles.
6. **The pools are declared.** The two formulas for Health and Focus are gone from the documents. A pack declares its pools and what a level adds. The recommended
   Health is 16 plus 2 for each level.

## Alternatives

- **A range for each statistic.** Every statistic at the upper edge of its own range makes another opponent: calculated, the elite won against 72 times in 100 is then won
  against 4 times. The sum is what counts.
- **An error instead of a warning.** Packs that are installed would no longer load, and an author may want exactly that fight.
- **Count the statistics instead of the tier.** The difficulty would follow a wrong word by itself. It would also make the name of a tier meaningless to the author, and the
  comparison leaves out too much for that: reactions, conditions and what a hit applies.
- **Health from Force.** Force already decides most fights ([docs/37](../37-long-campaigns-and-social-play.md#13-combat-what-was-measured-and-what-to-change)); more Health would
  make it decide all of them.

## Consequences

- Nothing changes in a fight, and no stored value changes. The level is read by the warning only. The cost of a prepared fight still counts every opponent
  as level 1 until the next version of the threat heuristic.
- The opponents of both samples fit: they do one point less damage than a standard one.
- The comparison assumes the default combat profile. It leaves out Resistance, range, penetration, strong hits, reactions, conditions and what a hit applies.
- An opponent that never attacks does not fit any tier, and the warning says so by its damage of 0.
- The reference fights of [docs/15](../15-quality-and-acceptance.md#reference-fights) now use these bodies. The figures in
  [ADR 0109](0109-a-fight-keeps-the-combat-rules-it-began-with.md) were calculated with the ones assumed before.
