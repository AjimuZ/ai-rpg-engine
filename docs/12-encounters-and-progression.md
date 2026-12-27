# Dynamic Encounters, Difficulty, and Progression

## 1. Generation responsibilities

Codex composes context-sensitive candidates. The engine provides allowed templates, supported mechanics, current capabilities, and a threat budget; it validates the result and owns every final calculation. “AI-generated combat” means generated composition and tactics inside enforceable rules, not AI-selected victory or arbitrary statistics.

Separate **encounter planning**, **encounter execution**, and **outcome settlement**. Generation occurs before entry, not repeatedly before every enemy action.

Since P11.1 authored encounter templates exist as pack data (location, zones, roster with explicit statistics and threat tier, objectives, escape zones and opening policy) and the player can enter one explicitly; the compiler enforces the default roster limit of section 4 (at most party size plus two hostile bodies). Planning, threat budgets and generated proposals (sections 2–7) remain P13.

Since P13.1-A the inputs and limits of planning exist as pure, deterministic code ([ADR 0040](adr/0040-capability-snapshot-and-a-versioned-threat-heuristic.md)). `CapabilitySnapshot` implements part of section 2. `ThreatBudget` with `EncounterDifficulty` implements the capacity, band, cost and hostile-body rules of section 4 and refuses an invalid or out-of-band hostile roster. Since P13.2-C.2 `EncounterPlanningFacts` reads a campaign into a snapshot (section 2). An authored template entered with `ENGAGE` is not budget-checked.

Since P13.2-A the proposal step exists as a contract and a pure decision ([ADR 0041](adr/0041-template-bounded-encounter-compositions-and-an-authored-fallback.md), [docs/21 section 15e](21-ai-task-contracts-and-prompts.md#15e-implemented-template-bounded-encounter-proposals-p132-a)). A proposal only selects among authored content; see section 3.

Since P13.3-A the decided encounter is frozen once and admitted only when feasible for the player, again as pure code ([ADR 0043](adr/0043-planned-encounters-are-frozen-once-and-admitted-only-when-feasible.md)); see sections 3 and 5.

Since P13.2-C.4 a background service connects these parts for one campaign and stores the result ([ADR 0065](adr/0065-a-prepared-fight-is-a-stored-plan-the-player-chooses-to-enter.md)); see the end of section 3. It is off by default. Since P13.2-C.5 `ENGAGE` can name a prepared fight, since P13.2-C.6 the owner's route asks for one and shows it, and since P13.2-C.7 the page has a button for it.

Since P13.4-A challenge rewards settle once per challenge source and loot changes owner only by an explicit claim ([ADR 0044](adr/0044-challenge-keyed-rewards-and-claimed-loot.md)). Settled fights and ended quests pay their experience since P13.6-C, the player claims loot since P13.6-E, and the player panels list what can be claimed since P13.6-F. See section 8.

Since P13.4-B settled XP turns into levels whose entitlements are recorded once and spent only by validated purchases ([ADR 0045](adr/0045-level-entitlements-recorded-once-and-spent-only-by-purchase.md)). Since P13.6-C a settlement applies the award, and since P13.6-D the player spends the points one choice at a time. See section 9.

## 2. Encounter input snapshot

Capture pack/ruleset hashes, source revision, scene tags, known threats, participating actors, health and resource ratios, conditions, equipped and accessible items, ammunition, learned abilities, skill ranks, party size, mobility, damage/defense coverage, escape options, objective, recent challenge history, and selected difficulty policy.

Do not assume an item in storage is equipped. Do not count an unknown ability, a depleted charge, an absent companion, or an unaccepted reward. Consider encumbrance, injuries, exhaustion if enabled, and terrain restrictions. Private world facts may constrain planning, but an enemy's tactical knowledge is separately filtered.

The snapshot has an identifier/hash. If a participating actor's mechanical state changes before entry, revalidate or regenerate; never start from stale equipment assumptions.

**Implemented (P13.1-A).** `CapabilitySnapshot` records these items:

- the content and combat-profile hashes, the source revision, the location and scene tags;
- the selected difficulty and the heuristic identity;
- per actor: membership (player or companion), status (active, defeated, absent or excluded), an explicit level of 1–20, Health, the spendable combat resources it relies on, worn equipment (never stored items), active conditions, learned abilities, skill ranks and accessible ammunition.

Its canonical JSON does not depend on input order, and its SHA-256 is the snapshot's identity. A plan is stale when a fresh reading hashes differently. `CapabilitySnapshot.Actor.player` reads the player from the same committed facts encounter entry freezes, treating the profile's Focus as a relied resource whenever the player has one. Not yet captured: known threats, mobility, damage and defense coverage, escape options, the objective and recent challenge history.

**Implemented (P13.2-C.2).** `EncounterPlanningFacts.read` fills a snapshot from one committed state, in the caller's read-only transaction:

- the options are the encounters the player could start now, the first eight in template ID order; when there is none, nothing is read;
- the player's facts come from the same derivation (`EntryFacts`) that `ENGAGE` freezes with, so a plan and an entry never read the player differently;
- the player's level is the stored one, at most 20, and 1 when the content declares no advancement; every opponent is costed at level 1, because an authored template does not grow with the player;
- ammunition counts the units the player can spend for a worn weapon, with an explicit 0 when none is left;
- the only actor is the player: companions are not read.

The snapshot names its revision, so every commit makes an earlier reading stale, even one that changed no capability.

## 3. Planning pipeline

1. Determine why an encounter is eligible: authored trigger, world clock, player hostility, exploration complication, or explicitly allowed emergent event.
2. Establish objective and stakes: survive, protect, retrieve, escape, disable, negotiate, or eliminate.
3. Calculate the permitted threat band and roster/action-economy limits.
4. Select compatible environment and creature/archetype templates.
5. Ask Codex for a bounded candidate: roster references or permitted variants, zones, tactics, motivations, initial visibility, retreat behavior, and potential reward source.
6. Validate schemas, IDs, ability graphs, numerical ranges, threat weights, knowledge, solvability, spatial connectivity, reward limits, and canon.
7. Allow at most one proposal repair. If still invalid, use a deterministic safe eligible template or report no valid encounter; do not invent an unavoidable fight.
8. Assign stable campaign-scoped identities to admitted generated content.
9. Freeze the encounter and show observable stakes before the first irreversible action where possible.
10. Execute using the combat module and settle exactly once.

**Implemented (P13.2-A), steps 4–7 only.** The caller supplies the eligible authored templates (step 4), each as an `EncounterOption` with the level its hostile participants are costed at, together with the capability snapshot. The `encounter` contract asks the runtime to choose one template, a subset of its hostile participants and a starting zone for each (step 5). The validator checks the offered template, the participants, the starting zones (never an escape zone), zone capacities, the hostile-body limit and the threat band of section 4 (step 6). At most one repair follows, then `EncounterFallback` takes the first offered authored template whose unchanged roster fits the band, or reports that no valid encounter exists (step 7). An accepted composition is kept only while a fresh reading has the same snapshot hash. Not implemented: deciding eligibility (step 1), objective and stakes (step 2), motivation, visibility, retreat behavior and reward sources in the proposal (step 5), solvability, reachability and canon checks (step 6), campaign-scoped identities and freezing (steps 8–9, P13.3).

**Implemented (P13.3-A), parts of steps 6–9** ([ADR 0043](adr/0043-planned-encounters-are-frozen-once-and-admitted-only-when-feasible.md)). `EncounterAdmission` freezes the decided encounter once, with the identity, profile, player facts and combat forms entry uses and no opening strike, and admits it only when `EncounterFeasibility` finds no unreachable objective and no hidden hard counter in that frozen definition (section 5). An infeasible proposal is not repaired: it falls back to the first offered authored template that fits the band and is feasible, or to no encounter. Entry may store the admitted definition only while the snapshot, the offered option and a fresh freeze are unchanged. Still not implemented: eligibility, campaign-scoped identities, reinforcement phases, canon checks and an opening strike chosen at entry.

**Implemented (P13.2-C.4), the background run of steps 4–9** ([ADR 0065](adr/0065-a-prepared-fight-is-a-stored-plan-the-player-chooses-to-enter.md)). `EncounterPlanning` prepares one fight for the present campaign revision:

- the player asks for it; asking again returns the same preparation, and a failed one can be asked for at most three times per revision;
- the eligible templates of step 4 are the encounters the player could start now; when there is none, no job is made;
- the state is read again after the runtime answered. A commit in between ends the job without a plan;
- a runtime that is off, fails or answers badly still gives an authored encounter that fits, or none;
- the result is one stored plan. The state it reports never says why a fight was chosen or whether a runtime took part.

It is off by default (`engine.encounters.enabled`; `ENGINE_ENCOUNTERS_ENABLED` in the `.env` of a packaged installation, [docs/22 section 5](22-container-deployment-and-startup.md#5-launcher-contract)). Since P13.2-C.6 the player's client asks for it and reads it through `/encounter/plan` ([docs/13](13-api-and-ui.md#p132-c6-preparing-a-fight)). Since P13.2-C.7 the list of offered fights has a button that asks, shows the prepared fight and starts it after a review.

**Implemented (P13.2-C.5), entry into a prepared fight.** `ENGAGE` may name the plan beside its template ([turn protocol](07-turn-protocol.md#p111-encounter-entry)). All rules of an ordinary entry apply, and the plan must have been made for this campaign, this template and the present revision and generation. Entry then freezes the fight again and starts it only when the definition is the admitted one. Any commit after the preparation makes the plan useless; the player prepares again or enters the authored encounter.

## 4. Initial threat heuristic

The first implementation needs an understandable heuristic, not a false claim of exact win probability. The following is a **proposed calibration model** to test and adjust; its values are listed in the [provisional numerical defaults register](11-combat-system.md#17-provisional-numerical-defaults).

For each participating player/companion actor:

`baseCapacity = 8 + 2 × (level - 1)`

`preparedness = clamp(0.55 + 0.30 × healthRatio + 0.15 × relevantResourceRatio, 0.55, 1.00)`

If the actor does not rely on a spendable combat resource, use a resource ratio of 1. If an actor is defeated, excluded, or absent, contribute zero. Sum `baseCapacity × preparedness` and round down to obtain party capacity, with a minimum of one for an otherwise active party. Rare equipment and combinations may require an explicit bounded capacity adjustment from a reviewed rules profile, not an AI guess.

| Difficulty | Enemy threat target relative to capacity | Intended use |
| --- | --- | --- |
| Gentle | 60–80% | Teaching and low-stakes scenes |
| Standard | 90–110% | Default meaningful challenge |
| Hard | 120–140% | Communicated risk and stronger tactics |
| Severe | 150–170% | Explicitly selected dangerous content with known stakes |

Default base enemy threat costs at level 1: minor 4, standard 8, elite 12, anchor 20. For higher-level templates use `ceil(baseCost × (1 + 0.20 × (level - 1)))` as an initial scaling candidate. Catalog profiles assign bounded health, attack, damage, defense, and ability ranges for each cost and level; changing a profile outside those ranges requires a new reviewed cost. AI cannot declare an arbitrarily strong enemy “minor” to fit the budget.

**What a tier stands for** (P22.16-C, [ADR 0110](adr/0110-a-threat-tier-stands-for-a-body.md); written, not built and not run). `TierBody` holds one body for each tier:

| Tier at level 1 | Health | Guard | Armor | Attack bonus | Average damage |
| --- | --- | --- | --- | --- | --- |
| Minor | 9 | 12 | 0 | +1 | 4.5 |
| Standard | 14 | 12 | 1 | +2 | 5.5 |
| Elite | 21 | 13 | 1 | +3 | 5.5 |
| Anchor | 28 | 13 | 1 | +3 | 6.5 |

The attack bonus is the attribute plus the skill, and the damage counts before armor. All tiers grow in the same way:

- Health: a tenth of the first value with each level, rounded down;
- Guard: 1 more at levels 2, 4, 6, 8, 10 and 14;
- attack bonus: 1 more at levels 4, 8, 12 and 16;
- average damage: 1 more at levels 3, 6, 9, 12 and 15;
- armor does not grow.

An author gives an opponent its tier (`threat`) and level (`level`, 1 when absent). The compiler compares the opponent with that body in steps. One step is one point of Guard, armor, attack bonus or
average damage, or a quarter of the tier's Health. When one statistic is more than two steps away, or all together more than one, the report has the warning
`OPPONENT_OFF_TIER` with the values of both. The comparison takes the best bonus and the highest average of all attacks. It assumes the default combat profile and leaves out Resistance, range,
penetration, strong hits, reactions, conditions and what a hit applies. Allies are not compared.

Threat totals are necessary but insufficient. Also limit hostile active bodies to at most party size plus two by default, prevent unsupported repeated control effects, cap area damage and burst combinations, and reject inaccessible invulnerable targets. Boss phases count their complete expected action economy and resources. A solo anchor with extra activations must pay for those activations explicitly.

**Implemented (P13.1-A).** `ThreatBudget.of(snapshot)` derives the following, and `check(roster)` admits a list of hostile bodies (ID, tier, level) only when it has no finding:

- **Capacity.** Only active actors above zero Health count. The resource ratio is the lowest among the actor's relied resources, or 1 if it relies on none. The sum is exact and rounded down once. Both ratios lie in 0–1, so the clamp never binds.
- **Band.** `100 × cost` is compared with `capacity × percent` in integers.
- **Hostile-body limit.** Party size + 2, and never more than the 8 non-player participants of one fight.

Findings come in a fixed order: `NO_ACTIVE_PARTY`, then per entry in roster order `INVALID_ID`, `RESERVED_ID` (`player`), `DUPLICATE_ID` and `LEVEL_OUT_OF_RANGE`, then `EMPTY_ROSTER`, `TOO_MANY_HOSTILES` and `OVER_BUDGET` or `UNDER_BUDGET`. A roster below the band is refused too, so a proposal cannot misstate the selected difficulty. Consequence: one fresh level-1 actor has a Gentle band of 4.8–6.4 that no level-1 cost meets (a level-2 minor, cost 5, does), a calibration point for P18.3.

Since P22.16-C the author of a strong body declared "minor" is warned, as described above; the budget itself still counts the tier, and every opponent as level 1. Not implemented: control, area and burst caps, extra activations, reinforcement phases (P13.3) and template allies. Ammunition is recorded but does not change capacity. Inaccessible and invulnerable targets are refused since P13.3-A (section 5).

## 5. Feasibility and fairness checks

- At least one known legal action can advance the objective, or an escape/negotiation solution exists and is discoverable.
- A required damage type or traversal capability is available or can be obtained through an admitted action.
- A permanently unreachable enemy cannot force an unwinnable elimination objective.
- Terrain does not seal all exits unless the authored stakes explicitly allow entrapment and the encounter remains valid.
- Consecutive control abilities cannot deny all player turns indefinitely; impose duration, immunity-window, and stacking caps.
- Randomness cannot create a mechanical infinite loop. A round/action/effect budget stops unexpected cycles.
- NPC knowledge cannot target undisclosed weaknesses, hidden inventory, or the player's unexpressed plans.
- Threat escalation must not secretly scale upward whenever the player gains an advantage.

These checks bound obvious failures; they do not prove balance or narrative fairness. Run simulations and human playtests to calibrate damage, survivability, encounter length, and tactic quality.

**Implemented (P13.3-A), pure and not yet called.** `EncounterFeasibility.check(frozen)` reads the frozen encounter for the player who would enter it and reports, objectives first in declared order and then hostile participants in roster order:

- **Unreachable objective.** A reach-zone or escape objective whose zone no walk of the player reaches (`no-path`), a survive objective of more rounds than the round cap (`round-cap`), or a defeat-hostiles or protect objective while a hostile is countered (`countered`). The walk follows unblocked edges and the passages a declared scene action opens from a walked zone. A zone other than the player's that the other starting participants already fill is closed, because the player cannot make them leave and a defeated participant keeps its place.
- **Hidden hard counter.** Entry reveals no statistic, attack, reaction or effect, so every counter is hidden and refused. While a stake needs hostiles out of the fight: a hostile that no attack, hostile-targeting ability or surrender negotiation of the player can ever harm (`unharmable`), or that none of those can reach wherever it walks (`out-of-reach`). Under any stake: a hostile whose attack or reaction on its attacker can stop the player's actions for the rest of the fight (`action-lock`: persistent, or at least the round cap in activations, round ends or world seconds).

Each means is judged on its best case: the best roll, the largest damage, the lowest defense effects can leave, ammunition assumed available. Allies, reactions and opponents' choices are not counted as the player's means. Not checked by it: a required damage type (the ruleset has none), repeated short control effects (immunity windows), the player's own entry conditions that prevent movement, mechanical loops and secret escalation.

## 6. Dynamic variation without arbitrary mutation

Allowed variation: roster composition within a threat band, original visual/name variants, motivations, zone layout, cover, environmental objectives, legal ability combinations, and tactical priorities. All mechanics freeze at entry.

Disallowed adaptation: increasing HP because the player hits hard; adding an immunity after an attack; changing initiative order to save an enemy; inventing a counterspell after seeing the chosen ability; reducing loot after victory without a rule; or secretly spending player resources to raise tension.

Reinforcements and transformations are authored/validated phases with triggers and pre-accounted threat budgets. They may be hidden as information, but they are not unbudgeted retroactive corrections.

## 7. Tactics and optimization

Build legal candidate actions locally and rank them by declared behavior: protect objective, survive, pursue target, support ally, or retreat. Codex may choose a candidate and targets using the actor's observations. Deterministic fallback guarantees progress when AI is unavailable.

Optimize runtime by caching compiled definitions, calculating reachable zones once per relevant revision, batching public state reads, using local arithmetic, and avoiding AI calls for UI inspection or every effect. Batch narrative descriptions after a resolved enemy activation where this preserves player decision points. Do not batch past a reaction policy change window, defeat, new revelation, or player turn.

Progression “optimization” means evaluating balance and offering legal build comparisons. The engine never reallocates the player's skills or equipment automatically. A guide can explain costs and choices without selecting advancement for the player.

## 8. Rewards

Each encounter declares a reward source, eligibility, outcome-dependent policy, and unique settlement key. Rewards may include XP, currency, discovered facts, items, reputation, quest progress, access, or rescued actors. Surrender or clever avoidance can earn a challenge reward without requiring death.

Since P10.2 the creation primitive exists: units that enter a campaign are written to the append-only `item_creation` ledger with their operation, announcing event and a source key (a `REWARD` source must name a reward settlement of the same commit), and a transfer moves an existing instance without creating units. Loot ownership, container rules and reward tables remain P13.4. Loot derives from admitted inventories, containers, or an authored/generated reward table. An item cannot both remain equipped on a living enemy and appear in the player's pack unless a transfer event explains it. Default defeated-enemy loot is available to inspect/collect, not automatically owned.

Since P10.3 quest rewards use that primitive: an ending quest settles its item rewards once for the protagonist under the source key `quest:<quest id>:outcome`, and the settlement is unique per source and recipient, so a returning player, a replayed request or a restored save cannot pay it twice. The same table will carry `challengeSourceId` settlements for encounters (P13.4); a quest key and a challenge key are distinct sources, which is how a quest milestone can pay in addition to the fight's XP.

A quest and its associated fight may refer to the same `challengeSourceId`. The default policy awards that challenge XP once; a separate quest milestone can reward an additional distinct objective. Do not duplicate rewards through aliases, repeated journal views, respawn abuse, or restore/retry delivery.

**Implemented (P13.4-A)** as pure rules ([ADR 0044](adr/0044-challenge-keyed-rewards-and-claimed-loot.md)).

- **Challenge rewards.** `ChallengeRewards.plan(recipient, settled, claims)` takes the source keys the recipient's ledger already holds and a list of endings. It returns each owed settlement once and the reason for every part that pays nothing.
  - A declared `Source` has a `challengeSourceId`, a magnitude (minor 10, standard 20, major 35 XP, section 9), the outcomes that earn it and reward-table items.
  - A challenge settles under `challenge:<challengeSourceId>` for the first claim that earns it. The claim is either a fight whose verdict is in the policy (by default victory, hostile surrender, objective or agreement; an escape only when declared; never a defeat or the player's surrender) or a completed quest naming the source.
  - Every later claim on that key is `ALREADY_SETTLED`: the same template entered again, an alias template, the quest after the fight, or a replay. A loss is `NOT_EARNED` and leaves the challenge open.
  - A quest's own milestone XP and items settle under its existing `quest:<questId>:outcome` key.
  - Each settlement carries a canonical ledger form (`xp`, `items`, origin, `challengeSourceId`). The ledger's unique key refuses a plan read from a stale ledger.
- **Loot.** `EncounterLoot.open(encounterId, outcome, standings, holdings)` turns each holding carried into the fight into one lot.
  - Only a hostile left defeated gives `AVAILABLE` lots, owned by nobody, its equipped items included. Allies and active, escaped and surrendered opponents keep theirs, and nothing opens after a defeat or the player's surrender.
  - `claim(lotId, recipient)` moves a whole lot once as a transfer with source key `loot:<encounterId>:<lotId>`, recording any unequip. A held, claimed or unknown lot is refused.
  - No claim creates or loses a unit.
- **Declared by packs since P13.6-A.** An encounter names its challenge, magnitude and earning outcomes, a hostile participant the lots it carries, and a quest outcome its milestone and shared challenge ([docs/09 section 4](09-adventure-packs.md)). `ProgressionRules` projects them with canonical IDs, so two packs that name the same challenge never share a reward.
- **Paid in play since P13.6-C** (written, not compiled and not run), when the pack that declares the player's creation profile also declares `progression`:
  - `SETTLE_ENCOUNTER` claims the challenge its template names, with the verdict that settlement finalizes. A legacy save whose pinned content is unsealed still settles and earns nothing.
  - An exploration command that ends quests claims every ending it caused in one plan. A quest's milestone XP joins the settlement of its items under `quest:<questId>:outcome`; the challenge it shares with a fight has its own settlement. An ending without experience is recorded exactly as before.
  - The settlements, the award of section 9 and the events commit together. The ledger's unique key and the version of the player's record refuse a second payment.
- **Claimed in play since P13.6-E** (written, not compiled and not run). The exploration command `CLAIM_LOOT` {encounterId, lotId} takes one lot at the location of its fight ([turn protocol](07-turn-protocol.md#p136-e-claimed-loot)):
  - Settling a fight hands nothing out. The lots stay open for as long as the campaign lasts, also after the player leaves and returns.
  - A lot is claimed once per campaign, not once per fight. A template won again offers each lot nobody took once, from the newest fight that left it, so a repeated fight is no source of items.
  - An opponent that exists only in its template has no item instances. Its units enter the item ledger at the claim, as one creation citing the lot's settlement.
  - Every refusal is `LOOT_UNAVAILABLE` and writes nothing.
- **Listed since P13.6-F** (written, not built and not run). The player panels list the lots the player could claim here now, with the name of the opponent that carried them ([API](13-api-and-ui.md#p136-f-growth-and-loot-in-the-panels)).
- **Shown since P13.6-G** (written, not built and not run). The playthrough page lists the lots and takes one after a review ([API](13-api-and-ui.md#p136-f-growth-and-loot-in-the-panels)).
- **Decisions:** [ADR 0092](adr/0092-experience-and-loot-change-hands-only-in-a-canonical-commit.md).
- **Not implemented.** A challenge cannot declare items. Containers, partial lot claims and campaign-scoped holdings are missing. Only the newest 64 settled fights at a location are searched for lots.

## 9. Default advancement proposal

AI RPG Skirmish uses a simple optional level-and-training profile. Packs may instead select supported milestone advancement. Cumulative XP required to reach level `L` is:

`50 × L × (L - 1)`

| Level | Total XP threshold |
| --- | --- |
| 1 | 0 |
| 2 | 100 |
| 3 | 300 |
| 4 | 600 |
| 5 | 1,000 |

Default challenge awards are 10 for a minor meaningful challenge, 20 for a standard one, and 35 for a major one. Awards depend on source/outcome policy, not every attack or enemy token. Repeating a trivial safe action is not a new meaningful challenge.

Each gained level grants one training point. Every even level grants one attribute point. Attributes cap at six. A skill's supported rank cap is `min(5, level + 1)`; buying the next rank costs that new rank in training points and requires its declared prerequisite. Initial creation uses its own six-point skill allocation with ranks 0–2. Abilities may require skill ranks, a teacher/discovery, or an advancement choice, but their requirements are structured.

Health maximum increases by two per gained level and Focus maximum by one, unless the growth profile of the pack says otherwise. Current pools do **not** automatically increase or refill when their maxima rise. Attribute changes may alter maxima through formulas; current values are clamped only if a maximum decreases. Award XP after encounter settlement, open advancement choices at the next safe boundary, and do not interrupt a frozen encounter to change its mechanical profile.

If an award crosses multiple thresholds, record every gained level and entitlement exactly once. Unspent choices remain pending. The UI previews effects before a purchase and commits a validated purchase operation. A new ability is not usable until that operation succeeds.

**Implemented (P13.4-B)** as pure rules ([ADR 0045](adr/0045-level-entitlements-recorded-once-and-spent-only-by-purchase.md)).

- **Standing.** `Advancement.Standing` records cumulative XP (at most 1,000,000,000), the level reached and the pending training and attribute points. A `Profile` declares an optional maximum level (none by default), the Health and Focus maximum gained per level (2 and 1) and the unlock cost (1 training point, a provisional default).
- **Award.** `Advancement.award(profile, standing, xp, health, focus)` adds settled XP and returns one `Gain` per level above the recorded one up to the level the new total reaches: one training point each, plus one attribute point on an even level. It raises the Health and Focus maxima by the per-level gains times the levels gained and leaves both current values unchanged. A zero or repeated award grants nothing, and a standing whose level is not the one its XP reaches is refused. Past a declared maximum level XP still accumulates and grants nothing.
- **Purchase.** `Advancement.purchase(rules, standing, build, purchase)` spends pending points on one choice:
  - `SkillRank`: the next rank, at most `min(5, level + 1)` and the skill's declared `maxRank`, costing that rank in training points;
  - `AttributeIncrease`: +1 to a base attribute, at most 6 and the attribute's range maximum, costing one attribute point;
  - `Unlock`: an ability at rank one once its skill-rank and ability prerequisites hold, costing the profile's unlock cost.

  Checks run in the order definition, cap or learned state, prerequisites, points. A refusal (`UNKNOWN_DEFINITION`, `RANK_CAP`, `ATTRIBUTE_CAP`, `ALREADY_LEARNED`, `PREREQUISITE_MISSING`, `NOT_ENOUGH_TRAINING`, `NO_ATTRIBUTE_POINT`) spends nothing and returns the inputs unchanged.
- **Applied in play since P13.6-C** (written, not compiled and not run). `character_state` holds each character's standing (V39). One commit makes at most one award, the sum of what it settled:
  - the public `EXPERIENCE_GAINED` {actorId, amount, total}, and `LEVEL_GAINED` {actorId, level, trainingPoints, attributePoints, gains: [{level, trainingPoints, attributePoints}]} when a threshold was crossed;
  - the receipt's `advancement` {gained, experience, fromLevel, level, trainingPoints, attributePoints, changes}, where `changes` is empty for an award;
  - raised Health and Focus maxima with unchanged current values. A quest can end with the command that enters a fight, and that fight then uses the raised maxima from its first round;
  - a total at 1,000,000,000 XP absorbs the excess, so a full record never blocks a settlement.
- **Spent in play since P13.6-D** (written, not compiled and not run). The exploration command `ADVANCE_CHARACTER` {kind, id} buys one rank, one attribute point or one listed ability through `Advancement.purchase` ([turn protocol](07-turn-protocol.md#p136-d-advancement-choices)):
  - the commit accepts only the one step the command names, writes the public `CHARACTER_ADVANCED` and lists the change in the receipt's `advancement`;
  - a learned ability can be used at once. A fight cannot be interrupted to spend points, and the next `ENGAGE` freezes the new values, ranks and abilities;
  - a missing prerequisite is `PREREQUISITE_UNMET`; an unknown, unlisted, capped, repeated or unaffordable choice is `ADVANCEMENT_UNAVAILABLE`, and both spend nothing.
- **Readable since P13.6-F** (written, not built and not run). The player panels carry the level, its thresholds, the pending points and every choice with its price, refusal and prerequisites. `Advancement.cost` names the price, and `purchase` charges that same value ([API](13-api-and-ui.md#p136-f-growth-and-loot-in-the-panels)).
- **Shown since P13.6-G** (written, not built and not run). The playthrough page shows level, points and choices, and buys one after a review.
- **In the included adventures since P13.6-H.** Lantern Ford declares a profile with one ability to learn, three sources of 35 experience and one carried item. Neon Alley declares none.
- **Decisions:** [ADR 0092](adr/0092-experience-and-loot-change-hands-only-in-a-canonical-commit.md).
- **Not implemented.** No pack declares a level-aware formula, a skill prerequisite, a teacher or a discovery requirement. Milestone profiles (section 10) are missing. `CapabilitySnapshot` still accepts levels 1–20 only.

**Implemented (P13.5-A), pure.** `AdvancementPreview` shows the effect of advancement choices without committing them:

- `options(rules, standing, build)` lists every attribute, skill and ability choice with its cost and the exact build changes (attribute value, skill rank, ability learned), or its refusal reason. Each option is a single choice from the same start, so committing one changes what the others would cost.
- `path(...)` applies a proposed sequence in order to a hypothetical copy and stops at the first refusal, reporting the applied count, the refusal, the end standing and build and the points spent. `compare(...)` previews two sequences from the same start and returns both paths, the differences between their end builds and the points each leaves pending.
- A preview calls `Advancement.purchase` on immutable inputs and stores nothing, so the player's build and pending points never change automatically; only a separate validated purchase commits a choice. Since P13.6-D `ADVANCE_CHARACTER` reads one option to learn what the accepted purchase changes.
- **Not previewed.** Effects of pack formulas (for example a pool maximum that follows an attribute) are absent because no level-aware formula is read yet. Since P13.6-F the player panels carry every option, and since P13.6-G the page shows them. No screen compares two sequences.

## 10. Milestones and alternative profiles

A milestone profile advances through named predicates such as completing a chapter, resolving a faction conflict, or discovering a technique. It can grant skill points or abilities without levels, provided the encounter-capacity profile has an explicit power tier mapping. Do not feed an undefined level into the default threat formula.

v1 supports selecting and configuring supplied advancement policies. Entirely different advancement algorithms require a compatible ruleset implementation. Changes during an active campaign use an audited migration with a before/after preview.

## 11. Balance evaluation

Measure expected damage per activation, effective durability, action denial, resource consumption, average rounds, escape success, encounter outcome distribution, dominant ability combinations, and reward pacing. Test characters at low and high allowed builds, injured parties, no-ammunition states, and asymmetric party roles.

Use deterministic simulations for large sweeps and recorded seeds for regressions. Use human playtests for clarity and perceived fairness. Publish observed ranges with sample size; a heuristic score is not a certified probability or a promise that every generated fight is fair.
