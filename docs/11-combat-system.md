# Turn-Based Combat: AI RPG Skirmish

## 1. Intent and boundaries

Combat should preserve the recognizable experience of tabletop role-playing: ordered turns, meaningful actions, uncertain attacks, defenses, skills, equipment, abilities, conditions, and progression. **AI RPG Skirmish** is the confirmed original default ruleset to implement ([ADR 0006](adr/0006-original-combat.md), accepted 23 October 2026), not a reproduction of Dungeons & Dragons, its content, stat blocks, or rules text.

The engine supports configurable definitions and selected policies. The initial implementation supplies one concrete scheduler and one zone model. A new tactical algorithm requires an explicit ruleset extension. Numerical values here are provisional design defaults to implement and playtest, not claims of proven balance; [section 17](#17-provisional-numerical-defaults) lists them with their calibration gates.

The owner confirms this is the **default**, not a prohibition on supported per-adventure customization. Combat uses a dedicated tactical mode over the same campaign state, then returns to visual-novel play. Authors can vary admitted stat/formula data, equipment, costs, abilities, effects, reaction/stacking policies, zones, templates and objectives within supported primitives/bounds. New schedulers, real-time/grid algorithms and arbitrary code remain extensions. Publish new immutable revisions and preserve frozen active encounters. The later [editor plan](26-adventure-editor-roadmap.md#4-combat-as-a-customizable-mode) exposes supported controls without inventing rules.

Codex may propose encounters, portray participants, select legal enemy tactics, and narrate outcomes. The Java rules engine owns initiative, legality, dice, costs, damage, conditions, defeat, and settlement.

## 2. Combat state machine

```mermaid
stateDiagram-v2
    [*] --> Proposed
    Proposed --> Validated
    Proposed --> Rejected
    Validated --> Entering
    Entering --> RoundOpen
    RoundOpen --> ActorStart
    ActorStart --> AwaitingAction
    AwaitingAction --> Resolving
    Resolving --> AwaitingAction
    Resolving --> ActorEnd
    AwaitingAction --> ActorEnd
    ActorEnd --> ActorStart
    ActorEnd --> RoundEnd
    RoundEnd --> RoundOpen
    Resolving --> OutcomePending
    ActorStart --> OutcomePending
    RoundEnd --> OutcomePending
    OutcomePending --> Settled
    Settled --> NarrativeResume
```

Before entry, persist a validated roster, profiles, zones, equipment, conditions, objectives, risk policy, ruleset hash, and initiating cause. A saved active encounter must include phase, actor cursor, round, remaining action points, reaction state, effect timers, and pending decision. AI thread renewal changes none of these.

**Implemented in P11.1** ([ADR 0028](adr/0028-encounter-lifecycle-frozen-profiles-and-zone-graph.md)). `EncounterPhase` holds exactly these states and arrows, and the V22 migration repeats them as a trigger. Proposed, Validated and Rejected are in-memory states of an entry request: a refused entry stores nothing. The `ENGAGE` commit stores the encounter at `ENTERING` (round 0) with its initiating operation and event, the pinned content revision and ruleset hash, the frozen combat profile, zones, objectives, opening policy and target, the defeat policy (`incapacitated`) and one frozen profile per participant (with the player's worn items and active conditions), each as canonical JSON with a SHA-256. A campaign has at most one active encounter. Initiative, activations, action points, reaction state and effect timers are added by P11.2–P11.4; the operational checkpoint includes the encounter in P11.6.

**Since P11.2** ([ADR 0029](adr/0029-initiative-rounds-activations-and-bounded-combat-dialogue.md)) the stored encounter also holds the actor cursor (initiative rank and remaining action points, set exactly while an activation runs), the speech count of the activation, the passage states set by scene actions, and per participant the initiative total, rank and reaction budget (V23). Every tactical operation writes each phase it passes through as its own row version, so the database checks every arrow; it also refuses a re-roll, a first round before initiative, points granted outside an activation start or beyond the frozen allowance, and speech beyond the allowance. Effect timers and pending decisions of reactions remain P11.4; the checkpoint remains P11.6.

**Since P11.3** ([ADR 0030](adr/0030-attacks-defense-damage-and-healing-with-recorded-draws.md)) each participant also holds a Guard stance (`guarding`, V24), the frozen profile holds its armor, defenses and attacks, and encounter-local Health moves with the fight. An attack's calculation is recorded in the operation's events and draws, not in a table.

**Since P11.4** ([ADR 0031](adr/0031-predeclared-reactions-effect-phases-and-cooldowns.md)) each participant also holds its active effect instances, predeclared reaction policies and ability uses (V25), and the encounter its application counter. Pending decisions of reactions do not exist, because reactions are predeclared; the checkpoint remains P11.6.

**Since P11.5-C.1** ([ADR 0034](adr/0034-ready-equip-and-assess-in-a-fight.md)) the player's participant row also holds `readied` (V31): the Guard, armor, attacks and worn items of its last Ready/equip action, read in place of the frozen values. The database refuses it on a template participant and never lets it return to null.

**Since P11.5-C.2** ([ADR 0035](adr/0035-withdraw-and-the-round-cap.md)) the frozen definition also records the template's disengagement policy at the round cap when it is not the default stalemate; a definition without it, including every one frozen earlier, reads as a stalemate. No column or migration was needed.

**Since P11.5-C.3** ([ADR 0036](adr/0036-explicit-settlement-and-the-return-to-narrative.md)) the last two arrows run: the player's explicit `SETTLE_ENCOUNTER` writes `SETTLED` and then `NARRATIVE_RESUME` as two checked row versions, with no activation cursor, and returns the campaign to exploration in the same commit (section 14). Both phases are inactive, so the campaign can enter another encounter afterwards. No column or migration was needed.

**Since P11.6-A** ([ADR 0037](adr/0037-the-operational-checkpoint-records-the-active-encounter.md)) the operational checkpoint records the active encounter (V32): phase, round, actor cursor, remaining action points, speech count, the offer and truce, `roundEndsAt` (the world time at which the round in progress ends, set while the cursor is set), and per participant its initiative, rank, reaction budget and policies, local pools, stance, effect instances with their clocks, ability uses and readied values. No state was added for this: every fact above was already a stored row, so a restart, a restore or an AI renewal keeps the fight by keeping its rows, and the checkpoint lets restart reconciliation detect a fight changed outside a command. Combat-dialogue operations and transcripts recover the same way since P11.6-B (section 7.1), and the resume card shows the active encounter.

## 3. Encounter entry

A committed action, world trigger, or player-confirmed hostile intent can request combat. A mere narrative mention of a monster does not start a fight. Codex may propose an encounter when appropriate, but the engine validates it before any attack or resource loss.

Entry reveals only observable participants, positions, threats, escape options, and stakes. Hidden participants require registered concealment, an entry condition, and budget accounting. They are not created after a die roll to negate success. The player can negotiate, withdraw, or avoid combat when the established situation permits it.

The transition to combat is atomic with the triggering consequences. If the player's action is already the attack that starts combat, use the explicit opening-action policy: initialize initiative, then execute that attack only at its allowed opening slot. Never apply the same attack once in narrative mode and again on the first tactical turn.

Since P11.1 the player enters an authored encounter with the explicit `ENGAGE` intention at the template's location, optionally naming the hostile participant of an opening strike. Each template declares its opening-action policy: `initiative` (default; the strike resolves at the initiator's own initiative slot in round one and is paid from that activation), `first` (it resolves in an opening slot before round one's first activation, still paid from the initiator's round-one activation, so surprise moves the blow but never adds one) or `forbidden` (the encounter cannot be opened by an attack). Entry draws no die and changes no Health: the strike is stored once as pending and resolved once by the scheduler (P11.2/P11.3). Concealed participants are not supported yet; every participant of a template is observable at entry. Since P11.2 initiative is rolled by the separate `ROLL_INITIATIVE` intention that follows entry, so the frozen `ENTERING` state can be reviewed before dice are cast.

Since P11.3 the opening strike resolves once, inside the initiative operation: under `first` right after round one opens, the player's round-one grant then being short by `strikeCost`, and under `initiative` when the player's round-one activation starts, paid from it. Legality is judged at the slot, because a target can move or fall before it. A strike that cannot be made lapses with a public reason (`OPENING_STRIKE_LAPSED`: out of range, no attack, attacker down and so on), spending and drawing nothing.

Since P13.2-B the player-safe combat projection lists, outside a fight, the templates a plain `ENGAGE` would admit at the player's location, decided by the admission gate itself ([ADR 0042](adr/0042-offered-encounters-reveal-only-what-entry-reveals.md)). This reading of "observable participants, positions, threats, escape options, and stakes" is the most conservative one: each offer shows the participants' roster IDs, sides and starting zones, the player's starting zone, the escape zones, the objectives and the opening-action policy with its lawful targets. "Threats" is the hostile side only; no statistic, threat tier, attack, reaction, layout or display text is revealed, and a template the player cannot enter is never named. The page reads the offers only when the player asks and sends `ENGAGE` only from a confirmed review ([docs/13](13-api-and-ui.md#p132-b-starting-an-offered-fight)).

## 4. Default actor profile

| Field | AI RPG Skirmish default |
| --- | --- |
| Attributes | Force, Finesse, Insight, Resolve; normal supported range 0–6 |
| Skills | Pack-defined competencies; rank 0–5 |
| Health maximum | `18 + 3 × Force + 2 × (level - 1)` |
| Focus maximum | `6 + 2 × Resolve + (level - 1)` for actors using Focus |
| Guard | `10 + Finesse + equipment Guard modifier` |
| Resistance | `10 + Resolve + supported resistance modifier` |
| Armor | Flat reduction 0–4 by default; penetration may reduce it to a minimum of zero |
| Action points | 3 at the start of a valid activation; unused points expire |
| Reaction budget | 1 per round, unless a validated trait changes it |
| Initiative | `2d10 + Finesse + Insight`, rolled once on entry |
| Base stride | One adjacent-zone transition for a normal Move action |

Derived equipment Guard modifiers default to a combined cap of +3 before temporary defensive conditions. Health and Focus stay within bounds. Actors without a Focus mechanic omit that resource rather than showing fictional infinite energy.

The same actor used in exploration carries the same health, conditions, inventory, learned abilities, and equipment into combat. Entry does not equip a weapon, refill ammunition, remove injuries, or grant a new skill.

Since P11.3 an equippable item can declare `combat` {`guard`, `armor`, `attack`} ([pack contract](09-adventure-packs.md#4-definition-model)). At entry the worn items' Guard modifiers (together at most `equipmentGuardCap`), armor (together at most `armorMax`) and weapons freeze into the player's profile, each weapon with the player's rank in its skill. Template participants declare `attacks` next to their explicit statistics.

The derived Health/Focus formulas are the default player and companion progression profile. Creature/archetype templates may instead provide explicit validated Health, defenses, attack scores, and resource limits within their catalog threat bands. These overrides are recorded in the frozen creature definition; they cannot be improvised during the fight or applied silently to a player character.

## 5. Space: zones

An encounter is a small directed graph of **zones**. Each zone has ID, tags, cover, visibility, hazards, capacity if relevant, and traversal edges with cost and requirements. All actors occupy a valid zone. Default range bands are same zone, adjacent zone, or two edges away.

Melee requires the same zone unless an ability specifies reach. Ordinary ranged attacks require a known target within the weapon's maximum zone distance and line of sight. Full cover blocks a direct attack; partial cover grants +2 Guard against relevant ranged attacks. Zone graph distance does not imply physical meters unless authored explicitly.

Move normally costs one action point per traversed normal edge. Difficult terrain doubles the edge's action cost. A character cannot pass a blocked edge or hidden destination. Flying, teleporting, or forced movement requires an explicit capability and valid arrival zone. Leaving a zone does not create a universal free attack; only a declared reaction ability can do so.

Use zones to keep dynamic encounter creation practical. A grid-based tactical map is future scope and must not be implied by a decorative image.

Since P11.1 `ZoneGraph` implements this space: 1–16 zones with tags, cover, visibility and optional capacity, and directed edges that may be difficult or blocked. Range distance counts bordering steps in either direction, through blocked edges too; movement follows unblocked directed edges at `moveCost` per edge, multiplied by `difficultTerrainMultiplier` on difficult terrain. Authors' graphs must be connected, and escape and objective zones must be reachable along unblocked edges from the player's starting zone. Since P11.2 the player's `MOVE_ZONE` crosses one such edge per action at that price into a zone below its capacity, and a declared scene action can block or open one passage (every edge between two zones), which movement follows at once while range does not change.

Since P11.3 attack targeting reads the same space ([ADR 0030](adr/0030-attacks-defense-damage-and-healing-with-recorded-draws.md)). A target is a standing participant of the opposing side. Melee (`range` 0) needs the same zone; a ranged attack reaches its `range` in zone distance, so a closed gate does not stop a shot. From another zone, an obscured zone hides its occupants (no line of sight), full cover stops the attack and partial cover adds `partialCoverBonus` to Guard. Inside one zone neither applies, because nothing stands between the two.

## 6. Initiative and round order

Sort initiative descending, then Finesse descending, then stable actor ID ascending. Persist the results. No new roll occurs on page refresh, AI renewal, or reconnect. New participants enter through an explicit event at the next round boundary using their own initiative; immediate interruption needs a defined trait.

Round-open refreshes each eligible actor's reaction budget once. Each actor then activates in fixed order. Activation-start first expires effects tied to that actor's next activation, processes start triggers in the ordering below, checks whether the actor can act, and grants action points if eligible. Incapacitated actors receive no usable points.

The player may end an activation with points remaining. Points do not carry into another activation. NPC and companion activations use the same scheduler. A round ends after all eligible initiative entries have been processed, then end-round effects and terminal conditions resolve.

Default round duration is **eight in-world seconds**. Advance world time once per completed round. If combat ends partway through a round, settlement advances the unfinished round once to its eight-second boundary. Effect tick rules prevent that clock adjustment from applying a second condition tick.

**Implemented in P11.2** ([ADR 0029](adr/0029-initiative-rounds-activations-and-bounded-combat-dialogue.md)). `ROLL_INITIATIVE` draws two d10 per participant in roster order and stores totals and ranks once with exactly these tie-breaks. `CombatScheduler` opens rounds (refreshing active participants' reaction budgets once), runs activations over active participants in rank order (defeated, escaped and surrendered participants are skipped), grants the profile's action points at activation start, expires them at activation end and adds `roundSeconds` when a round ends. Each operation continues until the player's own activation waits for an action, so it crosses at most one round boundary; since P11.5 the schedule stops wherever a terminal predicate holds (section 13), and the end of round `roundCap` is one, so no round opens beyond the cap. Their unused points expire like the player's. Since P11.3 a non-player participant without an attack still passes; an armed one follows a small interim tactic until constrained choices arrive (P12.3/P12.4): one edge toward the nearest opponent when none is in reach, at most one strike at the nearest opponent in reach (then roster order; since P22.16-B an opponent of the player prefers, among those equally near, the one struck least this round, [section 12](#12-legal-actions-and-ai-tactics)), and the Guard action with what is left. Joining participants, the partial-round boundary at settlement and effect ticks are P11.4–P11.6; since P11.5-C.3 settlement adds the unfinished round's `roundSeconds` once and runs no effect phase for it (section 14). Every frozen role value stays in the supported range 0–6, so every initiative total fits the stored 2–32: a pack cannot map a role to an attribute declared beyond the range (`CONSTRAINT_CONFLICT`), and `ENGAGE` refuses a stored role value outside it or that is not an integer, because a fight that cannot store its initiative could never leave `ENTERING`.

## 7. Action economy

| Action | AP | Default behavior |
| --- | --- | --- |
| Move | 1 per normal edge | Traverse a legal edge; difficult terrain costs 2 |
| Strike | 2 | One legal weapon attack; relevant attribute/skill defined by weapon/ability |
| Guard | 1 | Gain +2 Guard until the start of your next activation; no stacking |
| Use item | 2 | Consume one available item and resolve its defined effects |
| Ready/equip | 1 | Change one valid equipment assignment; hand/slot rules apply |
| Interact | 1 | One bounded scene interaction; important actions use their own definition |
| Assess | 1 | Attempt a supported observation/check; reveal permitted information on success |
| Ability | Definition | Usually 1–3 AP plus supported resource cost and cooldown |
| Withdraw | 2 | Move one legal edge toward an escape zone and suppress supported movement-trigger reactions for that move |
| End activation | Remaining points expire | Pass control to the scheduler |

Guard can be selected once per activation. The +2 from Guard and the +2 from Brace below use the same defensive stacking key; apply the higher applicable bonus, not +4. Partial cover is a separate source and may combine, subject to a default total situational Guard cap of +4.

No ordinary extra attack is granted just because prose describes several blows. A two-attack ability must define its two resolutions, costs, targets, and caps. An invalid action consumes no points or items. A valid attempted attack that misses consumes its declared AP, ammunition, charges, or Focus as specified.

A normal ability must consume at least one AP. A zero-AP exception requires an explicit once-per-activation or once-per-encounter limit and cannot restore its own availability. End activation and changing a permitted predeclared reaction policy are control commands, not repeatable free-effect abilities. Bound automatic effect processing per operation and fail safely on an unsupported cycle.

Since P11.2 the player can Move (`MOVE_ZONE`), Interact through a declared action (`INTERACT`) and End activation (`END_ACTIVATION`) with the frozen costs; an action the player cannot afford, an illegal destination or an undeclared or pointless interaction is refused before anything is spent. The activation stays open at zero points until the explicit end. Since P11.3 the player can also Strike (`STRIKE`, `strikeCost`), take the Guard action (`GUARD`, `guardCost`, once per activation, until the start of the next activation) and Use item (`COMBAT_USE_ITEM`, `useItemCost`, on themselves or on a standing ally in their zone); an illegal attempt spends nothing and a legal miss pays its points and ammunition. Since P11.4 ([ADR 0031](adr/0031-predeclared-reactions-effect-phases-and-cooldowns.md)) the player can also use a learned ability that has a combat form (`COMBAT_USE_ABILITY`), and change a reaction policy (`SET_REACTION_POLICY`), a free control command. A zero-point ability needs an explicit once-per-activation or once-per-encounter limit, no operation restores availability and the cooldown counts rounds. Withdraw came with P11.5-C.2, below.

**Implemented in P11.5-C.1** ([ADR 0034](adr/0034-ready-equip-and-assess-in-a-fight.md)). Ready/equip (`READY_ITEM` {itemInstanceId, change: `equip` or `unequip`}, `readyCost`) changes one real equipment assignment under the exploration slot, tag, capacity and hand rules. Any other `change` is an invalid command, and a full slot or too few free hands is refused, never emptied for the player. The player's Guard, armor and attacks then follow the worn set, computed once with the same arithmetic as entry and stored beside the frozen profile, which never changes. A weapon whose hit applies an effect the fight did not freeze cannot be readied. Assess (`ASSESS` {targetId}, `assessCost`) looks at a different standing participant within `maxRangeEdges` range bands and in sight: from another zone an obscured zone hides its occupants, and cover does not stop a look. It draws `2d10 + insight` against the target's effective Resistance. A success reveals the target's current and maximum Health, Guard, Resistance and armor as its sheet holds them; a failure reveals nothing, and nothing else about the target is ever revealed. Both actions pass through `RESOLVING`, run the declared-action ticks, take an offer off the table and are refused while actions are prevented; an illegal or unaffordable attempt spends nothing. Non-player participants do not ready or assess yet (P12.3/P12.4).

**Implemented in P11.5-C.2** ([ADR 0035](adr/0035-withdraw-and-the-round-cap.md)). Withdraw (`WITHDRAW` {zoneId}) crosses one edge a `MOVE_ZONE` could cross whose destination's cheapest walk to an escape zone, over the current passages, is strictly shorter than from the player's zone. An encounter without escape zones has nothing to withdraw toward. It costs `withdrawCost`, or the edge's Move price when that is higher, so it never makes a crossing cheaper than walking it. It passes through `RESOLVING`, runs the declared-action ticks and takes an offer off the table like a move, and it is refused while movement or actions are prevented. No `leavesZone` reaction, the only movement trigger the kernel supports, is considered for it, and its public record names no reaction. It sets no standing: reaching an escape zone is an escape only through the terminal predicates of section 13. Non-player participants do not withdraw yet (P12.3/P12.4).

**Implemented in P15.4-B** ([ADR 0053](adr/0053-drafts-execute-only-through-an-explicit-fight-command-that-previews-again.md)). Use a draft (`COMBAT_USE_DRAFT` {draft, targetIds}) is the explicit player action that executes a creative draft ([docs/10 section 9](10-gameplay-modules.md#9-creative-abilities-module)). It is legal only in a fight whose pack declares a creative profile. The rule gate previews the draft again under the campaign lock against that profile, the effects the fight froze and the player's current Focus and learned abilities. It then applies the ability rules above to the resulting candidate: the profile's action points (at least 1) and a Focus cost and cooldown derived from the draft's complexity, never from the draft. The scheduler resolves the candidate like a frozen ability, and no reaction answers its damage. Every draft's use is recorded under the reserved ID `#draft`, so a draft waits its own cooldown counted from the player's last draft, whichever it was. Entry freezes the effects the profile permits, so the fight still reads no pack data for them. Using a draft learns nothing, the receipt lists the derived costs, and non-player participants do not draft. A recipe the player learned outside the fight (`LEARN_DRAFT`) is previewed again at entry against the fight pack's profile; when it still fits and its prerequisites are learned, its latest version is frozen as an ordinary ability `#recipe:<id>` with the derived costs, used with `COMBAT_USE_ABILITY` under its own cooldown. At most 8 recipes exist per player.

### 7.1 Dialogue and scene-changing intent during combat

The player can keep talking and describing intentions inside combat through a persistent [dialogue/action composer](13-api-and-ui.md#71-combat-chat). They can address a visible/known participant, call to an ally, ask a question, threaten, bargain, offer surrender, or attempt a supported interaction with the surroundings. Combat is not limited to attack buttons. Words can change subsequent events when their resolved consequences justify it: an agreement can end hostilities, an ally can receive a request, or an interaction can alter an existing zone feature. Requested outcomes are attempts, not established facts.

The following are provisional default policies to implement and playtest, rather than demonstrated balance. Supported adventure profiles can configure their bounds while preserving the scheduler, explicit player decisions and deterministic authority.

Optional [STT/hands-free input](35-speech-input-and-hands-free-play.md) prepares
the same dialogue/action drafts. Consequential interpretations need a public
known-cost/target preview and separate voice confirmation, with voice-only
correction/cancel. Recognition, microphone controls and narration interruption
cannot bypass this section's eligibility/costs or directly alter events. A
draft recorded outside a player decision is never auto-submitted next turn.
Voice input is disabled/unimplemented and requires QA-45 qualification.

| Intent | Default resolution and cost |
| --- | --- |
| Brief speech without a mechanical benefit | One bounded utterance per player activation, 0 AP; persist the player's words and any admitted public reply without advancing initiative, world time or RNG. Enforce text/response bounds; this cannot repeat indefinitely or grant modifiers, reveal undiscovered facts or force cooperation. |
| Persuade, intimidate, negotiate, distract or request a tactical benefit | A supported social/interaction definition, using Interact's 1 AP baseline unless the pinned definition declares another cost. Validate recipient, communication, knowledge, objective/morale policy and any required check. Show known costs and request confirmation before applying an interpretation the player has not chosen. |
| Change the situation through a physical/ability action | Resolve the existing legal action, such as Move, Interact, an ability or item use, with its normal targets, prerequisites, costs and recorded draws. Describing it in chat does not make it free. |
| Ambiguous, unsupported or stale request | Clarify or reject without spending AP, resources, time or draws; preserve the draft/attempt and explain the public reason. |

In-world speech is a saved event even when it costs no AP; it can update the public transcript and canonical revision, while leaving the combat cursor and clock intact. A social effect needs an admitted definition/policy; if unavailable, return an explanation or a speech-only alternative for the player's explicit selection. Do not silently downgrade a consequential request to harmless speech. A combined request such as “drop your weapon while I move behind the crates” must be clarified into supported decisions or an explicitly defined compound action, not executed as several free actions. Speaking to an NPC is distinct from consulting the optional read-only guide.

NPC replies use only the recipient's authorized knowledge and established personality/goals. A reply cannot take a second activation, spend an NPC's resources, move them, reveal secrets or grant an undeclared status. Such effects must use their own legal resolution boundary. Negotiation can fail, be refused or produce a counteroffer. Never accept binding terms for the protagonist. Evaluate accepted agreements, surrender and other terminal predicates through sections 13–14; settlement and rewards still occur once. An unsuccessful or declined negotiation leaves combat active at the correctly resolved actor/AP cursor.

Submission is allowed only at an eligible player decision boundary, normally the player's activation in v1. During NPC resolution, the chat remains readable and editable but cannot interrupt an atomic action or secretly enqueue a future command. This adds no manual reaction window. Limit each admitted response and return to the player decision; reading or generating prose cannot skip turns or stall an unresolved scheduler indefinitely. Missing dialogue generation leaves the last committed state and deterministic actions available, with an honest pending/unavailable status.

**Implemented in P11.2** ([ADR 0029](adr/0029-initiative-rounds-activations-and-bounded-combat-dialogue.md)): `COMBAT_SPEAK` stores one speech-only utterance (at most 500 characters, `speechPerActivation` per activation, default 1) as a public event without action points, draws, world time or cursor movement. Encounter templates declare up to eight `actions`: `social` (intent persuade, intimidate, negotiate, distract or request; recipients hostile, ally or any) and `scene` (an optional zone to act from and one passage to block or open). `INTERACT` attempts one at its declared cost (default `interactCost`, at least 1). A recipient must be addressable: a different participant who is active or has surrendered within `maxRangeEdges` range bands, ignoring blocked edges. Submission is accepted only at the player's own `AWAITING_ACTION`; nothing is queued. A social attempt establishes no outcome; generated replies are P12.4, below.

**Implemented in P11.5-B** ([ADR 0033](adr/0033-negotiation-explicit-answers-and-surrender.md)). A social action may declare a check, `2d10 + role + trained skill` with recorded draws against a fixed difficulty or the recipient's effective Resistance; the public record states the dice, total and result, and an internal one the difficulty and margin. A negotiation addressing hostiles may declare proposed terms and a counteroffer from a closed list: a truce, the recipient's surrender or the player's surrender, with the points accepting them costs. The recipient's response follows from that data and the roll alone: a failed check is a refusal, a success is the counteroffer below the profile's strong margin, otherwise the proposed terms. A refusal leaves combat active at the same actor and points, less the attempt's cost. Any other response stores one offer and binds nobody, whatever the words around it. Only `ANSWER_OFFER`, naming that offer with `accept` or `decline`, applies or removes it. The offer stands through speech and a reaction-policy change and lapses publicly at the end of the activation or at any other action, so nobody can strike first and accept afterwards. A check on a persuade, intimidate, distract or request action records its result and changes nothing else, and no terms exist for those intents yet. Terms cost points only and cannot transfer items. Morale, knowledge and objective policies are not modelled, and a recipient cannot propose terms by itself (P12.3/P12.4). The preview, confirmation and composer exist since P12.2-B ([combat chat](13-api-and-ui.md#p122-b-combat-chat)).

**Implemented in P11.6-B** ([ADR 0038](adr/0038-combat-dialogue-recovery-and-the-resume-card-encounter.md)). A combat conversation recovers through the rows and mechanisms that already carry it, with no new state. Speech, a social attempt with its check and response, an answer and the settlement are ordinary commits. Their public events are the transcript, which the journal panel words. The offer, the truce and the speech count are columns of the encounter that the checkpoint records. A lost response is replayed with the same request. An attempt cut off before its commit, even by a crash that leaves it unresolved until journal recovery, rolls its reserved dice when asked again. The server holds no draft: a request held from before a reconnect is refused as a stale revision or by the rule it now breaks (the speech limit, or a turn no longer the player's). The resume card shows the active encounter's cursor, the speech left, the offer waiting for an explicit answer and the verdict waiting for an explicit settlement, and reading it changes nothing. `CombatRecoveryTest` proves this for a social check and for an accepted agreement with its settlement, each through a simulated restore, renewals and every reconnect read: each effect happens once and the transcript is unchanged. Generated replies, the composer and draft preservation in the page remain P12.

**Implemented in P12.4-B as a contract** ([ADR 0039](adr/0039-a-character-voice-role-for-combat-replies.md), [contract](21-ai-task-contracts-and-prompts.md#15d-implemented-knowledge-scoped-combat-replies-p124-b)). A reply of an addressed opponent or companion that is standing or surrendered is the `combat-reply` task in a new player-facing `character-voice` role and that participant's own character audience. Its context is read from the committed encounter: the speaker's own standing, the participants it can see under the tactic sight rule, the player's words to it, the public outcome statements and optional beliefs; the roster ID of each participant hidden from it and every other participant's campaign actor are guard markers. A reply is at most a 300-character `speech` and a 300-character `narration` of its visible reaction, 450 together, citing every outcome statement and using only numbers already supplied. It has no field to answer or change terms, pay, move or end the fight. `CombatReplyFallback.decide` shows an accepted reply only while the campaign is still at the reply's revision; otherwise nothing generated is shown and no notice is added. It takes no encounter and writes nothing, so a failed, declined, interrupted or late reply leaves the committed events, the open offer and the player's legal actions exactly as they were.

**Implemented in P12.4-C.1, off by default** ([ADR 0069](adr/0069-a-runtime-assists-a-fight-without-deciding-it.md)). When the owner sets `engine.combat.ai.replies.enabled`, a committed speech, or a declared action with a target, queues one reply of the addressed participant. A background worker asks for it after the command has its result, so the player never waits and can act at once. The reply is stored in `combat_reply` and is shown only while the campaign is still at the revision it answers. The player's next step ends it, whether it is queued or running. The speaker is given the beliefs it shares with the player, never one the player does not hold, and it keeps the name the fight already shows. Nothing reads a stored reply back into rules, events, memory or narration. Since P12.4-C.2 the combat chat shows a stored reply after the step it answers ([docs/13](13-api-and-ui.md#p122-b-combat-chat)). A packaged installation sets it with `ENGINE_COMBAT_AI_REPLIES_ENABLED` in `.env` ([docs/22 section 5](22-container-deployment-and-startup.md#5-launcher-contract)).

Requests to “change events” mean attempting a causally supported new event. They do not rewrite completed damage, restore spent resources, add unbudgeted reinforcements, replace frozen encounter definitions or change the rules from prose. Reinforcements and scene changes still satisfy their predeclared phase/trigger and generation bounds. Explicit owner canon corrections remain separate audited administrative operations.

## 8. Checks and attacks

The default attack score is:

`2d10 + relevant attribute + trained skill + situational modifier`

Compare against the target's effective Guard for physical attacks or Resistance for an explicitly mental/energy contest. The ability fixes which defense applies. The situational attack modifier is clamped to -3..+3 after supported effects. Meeting the defense succeeds. A success margin of at least six is a **strong hit** and adds 1d4 damage once if that attack permits it.

This ruleset does not use automatic natural-1 failure, automatic natural-20 success, external proficiency tables, spell slots, or copied action categories. A non-damaging ability defines its own strong-success benefit or none. A check cannot bypass an unavailable target, missing prerequisite, or immunity merely because dice are high.

Dice are generated by the backend, not by Codex. Store algorithm/version, operation ID, draw ordinal, die faces/results, and calculation. Use a server-owned unpredictable seed for normal play; deterministic seeded streams are available for tests and explicit replay. Keep future draw material private so the UI cannot predict rolls.

**Implemented in P11.3** ([ADR 0030](adr/0030-attacks-defense-damage-and-healing-with-recorded-draws.md)). `CombatMath` holds this arithmetic as pure functions. A strike draws the two attack dice, then on a hit each damage die, then on a strong hit the strong-hit die, so a miss reserves no damage draw and a retry replays the same values. The operation's draws keep algorithm, version, ordinal, die and value in `operation_random_draw`; a public `STRIKE_RESOLVED` event states the dice, score, outcome and damage taken, and an internal `STRIKE_CALCULATED` event holds the complete calculation with its draw ordinals. Another participant's defense, armor and Health stay out of the public event and the receipt. Since P11.4 active effects supply the situational attack modifier, Guard and Resistance modifiers and absorption, under the profile's caps in both directions and never below zero.

## 9. Damage and healing

For a successful damaging hit:

`rawDamage = ability dice + attribute contribution + admitted flat modifiers + strong-hit die`

`effectiveArmor = max(0, armor - penetration)`

`damageTaken = max(0, rawDamage - effectiveArmor)`

Temporary absorption is consumed after armor and before Health. Damage cannot reduce Health below zero. Zero damage is a valid outcome; do not invent a mandatory point of damage. If several damage types exist, the ability explicitly partitions them before applying defenses; do not apply full armor independently to arbitrary prose fragments.

Healing restores at most the missing Health. Ordinary healing does not automatically remove a condition or revive a defeated actor. Revival requires a declared supported effect and the pack's defeat policy. Overhealing is not a barrier unless the ability defines one.

Equipment damage dice are original pack data. A neutral starting light blade may deal `1d6 + Force`; a ranged device may deal `1d6 + Finesse` and consume one charge. Neither definition imports an external stat block.

**Implemented in P11.3.** A charge is one unit of the item an attack names as `ammunition`, spent by the attempt from the player's unworn stacks in identity order; there is no separate counter on an instance. One damage type exists, so no partition is needed yet. Reaching zero Health makes a participant `DEFEATED`, never dead: it takes no activation, holds no stance and cannot be targeted, and V24 refuses bringing it back. The `heal` effect restores the Health pool the pack's combat rule names, at most the missing Health, and records `NOT_REVIVED` for a defeated actor, in exploration as in a fight.

## 10. Reactions

v1 reactions use **predeclared policies**, selected outside an enemy's hidden decision and before its roll. The initial default reaction is **Brace**: if an eligible visible attack targets the actor and a reaction is available, spend one reaction to gain +2 Guard against that attack. The actor may select off, first eligible attack, or a supported resource/health predicate. A player changes the policy before combat or during their own activation; it cannot be changed after seeing a roll.

Additional reaction abilities declare trigger, priority, cost, target constraints, and effect. Skip a default Brace when its stacking key would not improve effective defense. Default maximum reaction depth is one: reaction effects cannot trigger reaction chains. Simultaneous eligible reactions are ordered by declared priority, initiative, and stable actor ID. Insufficient resources skips the reaction without inventing costs.

Interactive manual reaction windows are excluded from v1. They require a separate durable pending-action workflow and must not be bolted onto an atomic action by leaving a database transaction open while the player decides.

**Implemented in P11.4** ([ADR 0031](adr/0031-predeclared-reactions-effect-phases-and-cooldowns.md)). Every participant has Brace, on by default: its bonus is the profile's `guardBonus`, under the Guard action's stacking key. A template may set its policy (`off`, `first`, `healthAtMost`, `focusAtLeast`) and declare up to four more reactions, and a learned ability may be one: trigger `attacked`, `hit`, `damaged` or `leavesZone`, priority, Focus cost, `self` or `ally` protection, `any`, `melee` or `ranged` attacks, and one effect (Guard bonus, absorption against this blow, a counter strike or applying an effect). Higher priority fires first. A reaction fires inside the action that provokes it, spends one reaction, and is skipped at no cost when it lacks its Focus, is prevented, cannot reach, or would not raise the defense. An attack from an obscured zone the reactor is outside of is not visible, so it is not answered. A policy changes only before the first round or at the player's own decision. While a reaction resolves no other is considered, so a counter cannot be braced or countered. At most twelve reactions fire per operation, and a counter also needs room in the draw budget, so every mandatory strike still fits.

## 11. Effect timing and stacking

Every effect specifies its phase: round-open, activation-start, action-declared, pre-roll, post-hit, post-damage, activation-end, or round-end. Sort simultaneous effects by phase, explicit priority, source event sequence, then stable effect ID. Resolve each supported effect once for its trigger key.

For a normal attack: validate intention → determine predeclared reactions → allocate/reuse random draws → calculate hit → calculate damage → apply post-hit/post-damage effects → check defeat/objectives → commit the entire resolved action. These are calculation phases inside one operation, not separate unprotected saves.

Durations use a declared clock: instant, until a named actor's next activation, a number of target activations, a number of round-end ticks, world-time expiry, or persistent until a removal condition. Combat effects using activation/round clocks are not also ticked by the world-time advancement event. Converting a remaining combat condition to exploration uses a defined conversion recorded at settlement.

Stacking modes: replace, refresh duration, strongest magnitude, independent instances up to a cap, or additive up to a cap. Default is strongest magnitude with refreshed duration. A condition must define whether it prevents movement, actions, reactions, or resource spending. “Stunned” cannot exist as undefined prose that silently removes turns.

Damage-over-time, healing-over-time, shields, forced movement, and cooldowns require explicit timing. Duration zero expires immediately. An effect whose source is defeated persists or ends according to its definition, never an AI guess.

**Implemented in P11.4** ([ADR 0031](adr/0031-predeclared-reactions-effect-phases-and-cooldowns.md)). A pack condition's `combat` block declares its stacking key and mode (default `strongest`), a clock (`instant`, `nextActivation` of the holder or source, `activations`, `roundEnds`, `worldSeconds`, `persistent`), a priority, Guard, Resistance and attack modifiers, absorption, what it prevents (`movement`, `actions`, `reactions`, `resources`), up to two fixed-amount ticks at one of the eight phases, and what a defeated source does. `CombatEffects` holds these rules as pure functions. Boundary phases fire for the holder's activations and for every round; `actionDeclared` when the holder declares an action that costs points; `preRoll`, `postHit` and `postDamage` when the holder is an attack's target. An effect applied during a phase first fires at a later trigger, and an effect cannot apply another, so processing cannot cycle; 64 ticks per operation still bound it, skipping the rest with a public mark. Tick damage ignores armor and meets absorption; healing stays within the missing Health and never revives. An attack can apply effects after a hit or only after it took Health, and an ability can apply or remove them; an item contract cannot yet. A fallen holder's effects end with it, and an effect waiting for a fallen actor's next activation ends too. Since P11.5-C.3 settlement ends every effect still held and records each one; no pack can declare a conversion to exploration yet, so none becomes an exploration condition and the player's exploration conditions stay as they were (section 14). Forced movement has no primitive yet: `move` in an ability's exploration effects stays refused, and a combat form has no such operation.

## 12. Legal actions and AI tactics

At each activation the backend produces legal candidates with AP/resource costs, target IDs, reachable zones, and public estimates. Disabled options expose known reasons such as no ammunition or out of range. Hidden information is not leaked through a disabled label.

Since P11.2 every tactical receipt lists the player's legal candidates at a decision: affordable moves with their cost, the speech allowance and addressable recipients, each legal declared action with its cost and admissible targets, and the explicit end of the activation. Since P11.3 they also list each frozen attack with its cost, reachable targets and a stable public reason when it cannot be used now (`NO_AMMUNITION`, `NO_TARGET_IN_REACH`, `ACTION_POINTS`), the Guard action and the price of using an item, and each receipt shows every participant's public standing and the operation's strikes. Labels for those reasons join with the combat panel (P12.1). Since P11.4 they also list each frozen ability with its cost, Focus, targets and reason (`LIMIT`, `COOLDOWN`, `PREVENTED`, `FOCUS`, `NO_TARGET_IN_REACH`, `ACTION_POINTS`), the player's reaction policies and reactions left, and each participant's public standing lists the effects it holds. Since P11.5-C.1 they also list the price of readying an item and whether it can be paid, and the price of assessing with the participants that can be assessed; which items can be readied is pinned item data the command checks. Since P11.5-C.2 they also list each zone the player can withdraw to, with its price. Since P12.1-A the same candidates, through the same receipt allowlist, are readable at any time from the combat projection ([API](13-api-and-ui.md#p121-a-combat-projection)), beside the initiative order, the space, public standings, the player's own values, the objectives' status and another participant's defenses only as a successful public assessment revealed them. Labels for the reasons still join with the combat panel (P12.1).

Since P12.3-A the acting non-player participant's knowledge-scoped candidates exist as a pure menu (`TacticCandidates.menu`), and the runtime-neutral `tactic` contract asks for one of them in that participant's own character session. The participant sees itself and, for each participant it can see (same zone, or a zone that is not obscured), only the public standing. A participant hidden in an obscured zone is neither observed nor a target. The candidates are a one-edge move, a strike per frozen attack with reachable observed opponents, Guard and the end of the activation. `Menu.admits` is the revalidation against a menu rebuilt from the committed state ([contract](21-ai-task-contracts-and-prompts.md#15b-implemented-tactic-choice-contract-p123-a)).

Since P12.3-B.1 `CombatScheduler` has a place for that choice (`CombatTactics`). It asks at most once per activation, only for an armed participant that can act and has more than one candidate, and hands over the fight as it stands inside the operation with the menu read from it. An admitted choice runs through the same steps as the fixed tactic: a chosen move is followed by one strike at an opponent then in reach and by Guard, a chosen strike by Guard, and a chosen Guard or end of the activation by nothing, so an activation still makes at most one move, one strike and one Guard. A choice the menu does not list, or a failure, leaves the activation to the fixed tactic with the same steps and draws, and the operation keeps one public notice code.

Since P12.3-B.2 `TacticAdvisor` fills that place when the owner sets `engine.combat.ai.tactics.enabled` (`ENGINE_COMBAT_AI_TACTICS_ENABLED` in `.env`). It is off by default, and then every activation is the fixed tactic's and nothing is recorded. When it is on, a tactical command asks the runtime once for each non-player activation it reaches, in that participant's own session, with its menu and its own beliefs. The player waits at most 15 seconds for one choice and 30 for all the choices of one command, plus 2 for the runtime's own end. A runtime that failed once is not asked again during the same command. Participants without an attack are never asked: the scheduler passes their activation, as before.

Since P12.4-A `TacticFallback.decide` maps every outcome of a tactic call to either the runtime's choice, when the committed menu still admits it, or a fallback with a public notice in the narrative language ([contract](21-ai-task-contracts-and-prompts.md#15c-implemented-tactic-fallback-and-interruption-notice-p124-a)). A fallback means the scheduler's fixed tactic plays the activation: approach the nearest opponent when none is in reach, then at most one strike, then Guard, then end. It is the same ranking as below except that no declared objective is pursued, since non-player participants carry none. The decision is pure. `TacticAdvisor` calls it since P12.3-B.2, and the receipt carries the notice's code, which the page words as one line of the operation since P12.3-B.3.

Codex chooses within the acting NPC's knowledge and candidate set. Revalidate at commit. If unavailable or invalid after one bounded repair, use deterministic fallback: pursue a declared objective if a legal move is available; otherwise Strike a known reachable hostile target; otherwise Guard if eligible; otherwise end activation. Stable ranking avoids nondeterministic target switching in tests. The player is told when AI-assisted tactics fall back if it materially changes the experience, without exposing hidden strategy.

**Whom an opponent strikes (P22.16-B, written, not built and not run).** In a fight entered with combat revision 2 the opponents share their strikes out: the nearest
target first, then the one struck least this round, then roster order. A strike counts when it is made, hit or miss, counters and the opening strike included, and
each round begins from zero. Companions keep to the nearest opponent and then to roster order. The menu a model chooses from lists the targets in the same order
(`TacticCandidates.preference`, [ADR 0109](adr/0109-a-fight-keeps-the-combat-rules-it-began-with.md)).

## 13. Terminal conditions

Check terminal predicates after each resolved action, defeat event, and round-end trigger. Order priority is: explicit objective/campaign emergency rule, no active opposing sides, declared escape/withdrawal completion, accepted surrender/agreement, then configured stalemate/round cap. A default round cap of 30 pauses combat for review or a declared disengagement policy; it does not arbitrarily kill participants.

Supported outcomes: victory, defeat, escape, surrender, negotiated end, objective success without elimination, and stalemate. Reaching zero Health means defeated/incapacitated under the default policy, not automatic death. Permanent death requires the pack's explicit policy and a supported recorded event.

Enemy morale can lead to a surrender proposal using a declared threshold, current losses, goal, and knowledge. The AI may portray fear but cannot force acceptance of terms. The player may spare a defeated enemy; this is a valid outcome with persistent consequences.

**Implemented in P11.5-A** ([ADR 0032](adr/0032-terminal-predicates-from-committed-state.md)): victory, defeat, escape and objective success are decided by a pure function of committed encounter state, so prose establishes nothing. The priority is a fallen player, then a met reach-zone, survive or protect objective in declared order, then no active hostile, then the player in an escape zone. One met objective is enough, a failed one ends nothing by itself, and every status is reported with the verdict. The scheduler stops at `OutcomePending` where the fight was decided, at the three arrows of section 2. A round left unfinished adds no time, and a fight decided at the round's last activation end closes the round without its ticks. The round cap still only pauses an undecided fight.

**Implemented in P11.5-B** ([ADR 0033](adr/0033-negotiation-explicit-answers-and-surrender.md)): surrender and negotiated ends, set only by the player's explicit answer to a stored offer. The full order is a fallen player, the player's surrender, a met reach-zone, survive or protect objective, no active hostile, the player in an escape zone, then an accepted truce. No active hostile reads as a surrender when any hostile surrendered and otherwise as a victory, because settlement must not read a spared opponent as a fallen one. A player who surrendered fails every objective. A surrendered participant keeps its Health, holds no stance or effect, takes no activation and cannot be attacked, but can still be addressed; it never returns to the fight.

**Implemented in P11.5-C.2** ([ADR 0035](adr/0035-withdraw-and-the-round-cap.md)): the round cap and stalemate. The cap is the last predicate: once `roundCap` rounds have completed and nothing above holds, the template's declared `disengagement` names the outcome, `stalemate` by default (the supported stalemate outcome) or `escape` (the sides break off and the player gets away). The verdict is marked `roundCap`, so settlement can tell it from a reached exit, and an escape objective keeps the status the player's zone gives it. The cap reads only the round count and changes no participant's Health, standing, zone, effects or resources; the last round's own end, its ticks and its seconds included, comes first, as in every round, so a tick there that fells the last opponent is still a victory. Where docs/11 offers a pause for review, the outcome pending before settlement is that pause, because a fight waiting at its round end could never move again. Withdraw (section 7) ends a fight only through the escape predicate above.

Not implemented yet: an opponent proposing surrender by itself. Ready/equip, Assess and Withdraw (P11.5-C.1 and C.2, section 7) decide no outcome themselves; a declared-action tick they trigger can still fell the player, and that defeat ends the fight as any other does. Since P11.5-C.3 every outcome leaves `OutcomePending` only by the player's explicit settlement (section 14). An encounter stored at the end of its last round before P11.5-C.2 stays there, because it never reached `OutcomePending` and no command can move it.

## 14. Settlement and return to narrative

Use one settlement key per encounter/outcome policy. Atomically finalize outcome, surviving positions, remaining conditions, time adjustment, casualty/recovery policy, objective updates, rewards, quest/faction changes, event records, and next pending decision. Do not refill resources unless the outcome rule explicitly does so.

Loot starts on the appropriate corpse, container, or world location unless an explicit auto-collect policy is enabled. Defeating an enemy does not necessarily imply looting, killing, or taking prisoners. Record those distinctions.

Publish a mechanical recap and request narration from the finalized public result. Missing narration does not prevent inspecting the saved outcome. Refresh, reconnect, or a new Codex session cannot repeat settlement.

**Implemented in P11.5-C.3** ([ADR 0036](adr/0036-explicit-settlement-and-the-return-to-narrative.md)), with conservative choices where no pack rule exists yet:

- **Explicit and once.** The player settles with `SETTLE_ENCOUNTER` {encounterId}, legal only while that encounter waits at `OutcomePending`; it costs nothing, and anything else there is out of turn. The settlement key is the encounter: the V22 arrows allow `OutcomePending → Settled → NarrativeResume` once, in one commit that also returns the campaign to exploration with no pending decision. A lost response is retried with the same request ID and replays the stored receipt; a fresh request is refused as out of mode. Only a settlement can take a campaign out of encounter mode.
- **Outcome.** The verdict is decided again from the stored state (section 13); the request cannot name it.
- **Time.** A fight that ended inside a round adds that round's `roundSeconds` once, and no effect phase runs for it; a fight decided at a round end adds nothing more. The bounded clock must take the seconds.
- **Remaining conditions.** Every combat effect and Guard stance still held ends and is listed in the recap. No conversion to exploration is declarable yet, so the player's exploration conditions are exactly those it had before.
- **Positions, casualties and recovery.** Unless the encounter says how a lost fight goes on (below), nobody's zone or standing changes, and the player stays at the encounter's location, also after an escape. Nothing is refilled: a defeated player stays at the Health pool's minimum (the `incapacitated` recovery state) and can wait, travel or rest, but cannot start another fight until its Health rises.
- **Objectives, rewards, quests and factions.** The verdict reports every objective's status. Since P13.6-C the settlement pays the experience of the challenge the template names ([encounters section 8](12-encounters-and-progression.md)); no loot or faction step is settled here. Since P13.6-E the player takes the fallen's lots afterwards, at the same location, with `CLAIM_LOOT`. Since P22.8 ([ADR 0086](adr/0086-conditions-read-the-social-world.md); written, not built, not run) the settlement evaluates the quests, including what a condition asks about the verdict of this fight, and a quest that ends with it adds its experience to the same award.
- **Defeat (P22.12-D1, [ADR 0102](adr/0102-a-lost-fight-goes-on-the-way-the-player-was-shown.md); written, not built, not run).** After the verdicts defeat and surrender of the player the settlement also carries out the way the encounter's `defeats` gave when the fight began: another place, time, a floor for Health, things taken, since P22.12-D2 a debt ([ADR 0103](adr/0103-what-a-lost-fight-costs-can-be-owed.md)). It adds its time to the round's, within one step of the clock, and refuses nothing. Zones and standings of the fight stay as they ended.
- **Recap and narration.** One public `ENCOUNTER_SETTLED` event of the player's decision carries the verdict, round, seconds, each participant's final side, zone and standing, and the ended effects; English and Italian statements state it, and narration is requested from that committed result like any command's. The receipt's `combat` block shows `NARRATIVE_RESUME`, the verdict, the standings and `settlement` {seconds, effectsEnded}.

The outcome of a fight that ended inside a round cannot be settled within one round of the clock's end, because that round would not fit.

## 15. Originality and content policy

Use original terminology, formulas, writing, ability definitions, creature designs, and presentation. Familiar turn order and skill checks are design inspiration; changing names alone is not a rights strategy. No SRD text or third-party stat blocks are required by this design. If a future pack deliberately uses licensed external rules material, document its exact source, license, attribution, and compatibility separately. See [publication guidance](18-github-publication.md).

## 16. Required acceptance cases

Invalid targets spend nothing; legal misses spend declared costs; armor can absorb all damage; Guard/Brace stacking is bounded; reaction refresh happens once; a poisoned defeated actor cannot act; no random redraw occurs on retry; renewal preserves the exact actor/AP/effect state; escape does not imply death; a party defeat reaches the configured recovery state; settlement is idempotent; every outcome returns to a valid campaign mode. Combat dialogue additionally verifies bounded no-benefit speech, declared social-action costs and checks, refused/counteroffered/accepted negotiation, NPC knowledge isolation, supported scene interactions, no out-of-turn submission, no prose-based event rewrites, transcript recovery and duplicate-safe agreement settlement. See [the worked example](20-worked-scenarios.md#9-talk-and-change-the-situation-during-a-fight).

## 17. Provisional numerical defaults

On 23 October 2026 (roadmap P00.4), AI RPG Skirmish was confirmed as the implementable default ruleset. A review of this document, the [gameplay modules](10-gameplay-modules.md), [encounters and progression](12-encounters-and-progression.md), and the [worked combat scenario](20-worked-scenarios.md#3-a-complete-two-round-fight) found every formula and value needed for the first implementation. The worked scenario's derived values (Health 24, Focus 10, Guard 12, threat capacity 8, level-2 maxima 26 and 11, 16 seconds of world time) match the formulas.

The confirmation has two parts:

- **Confirmed structure.** These are not tuning values: zone graph space, persistent initiative with stable tie-breaks, an action-point economy that expires at activation end, predeclared reactions with a maximum depth of one, 2d10 checks with margin-based strong hits, flat armor with penetration, explicit effect phases and stacking keys, backend-owned dice, multi-outcome settlement, and recoverable defeat by default. Changing one of them needs a superseding ADR, because it changes the combat scheduler or the probability model ([scope-change procedure](17-risks-and-open-decisions.md#3-scope-change-procedure)).
- **Provisional numbers.** Every value in the table below is a starting point for implementation and tests, not a balance claim. Implement each one as ruleset-profile data in the `RulesetRevision` ([domain model](05-domain-model.md#2-core-aggregates)), not as a hard-coded constant. Tests can then pin today's values, and calibration can change them without code changes.

| Area | Provisional default | Defined in | Calibration gate |
| --- | --- | --- | --- |
| Attributes | Force, Finesse, Insight, Resolve; supported range 0–6; creation range 0–4 with an 8-point budget | [§4](#4-default-actor-profile), [creation](10-gameplay-modules.md#4-character-creation) | P11, P13, P18.3 |
| Skills | Ranks 0–5; creation ranks 0–2 with 6 points; rank cap `min(5, level + 1)` | [§4](#4-default-actor-profile), [advancement](12-encounters-and-progression.md#9-default-advancement-proposal) | P11, P13, P18.3 |
| Derived pools and defenses | Health `18 + 3 × Force + 2 × (level - 1)`; Focus `6 + 2 × Resolve + (level - 1)`; Guard `10 + Finesse + equipment`; Resistance `10 + Resolve + modifier` | [§4](#4-default-actor-profile) | P11, P18.3 |
| Defense caps | Armor 0–4; equipment Guard cap +3; situational Guard cap +4; Guard action and Brace +2 under one stacking key; partial cover +2 | [§4](#4-default-actor-profile), [§5](#5-space-zones), [§7](#7-action-economy) | P11, P18.3 |
| Action economy | 3 AP per activation; 1 reaction per round; Move 1 per edge (difficult terrain 2); Strike 2; Guard 1; Use item 2; Ready/equip 1; Interact 1; Assess 1; Withdraw 2 | [§4](#4-default-actor-profile), [§7](#7-action-economy) | P11, P18.3 |
| Combat dialogue | One bounded speech-only utterance per player activation at 0 AP; consequential social actions use the supported Interact 1 AP baseline or their explicit definition cost | [§7.1](#71-dialogue-and-scene-changing-intent-during-combat) | P11–P12, P18.3 |
| Checks | `2d10 + attribute + skill + modifier`; situational modifier clamped to -3..+3; difficulties 8/12/16/20/24; strong hit at margin 6 or more | [§8](#8-checks-and-attacks), [exploration](10-gameplay-modules.md#2-exploration-and-action-resolution) | P11, P18.3 |
| Effects and reactions | Brace bonus = Guard bonus; at most 8 active effects per participant, 2 ticks per effect, modifiers ±4 and amounts up to 99 per instance, stacking cap up to 8; 4 declared reactions per participant; 12 reactions and 64 automatic ticks per operation; abilities up to 4 operations, 16 dice and a 30-round cooldown (engine bounds, not pack parameters) | [§10](#10-reactions), [§11](#11-effect-timing-and-stacking) | P11, P18.3 |
| Damage | Strong-hit bonus 1d4; neutral sample weapons `1d6 + Force` and `1d6 + Finesse` with one charge | [§9](#9-damage-and-healing) | P11, P18.3 |
| Initiative and time | `2d10 + Finesse + Insight`, rolled once; 8 in-world seconds per round; round cap 30 | [§4](#4-default-actor-profile), [§6](#6-initiative-and-round-order), [§13](#13-terminal-conditions) | P11, P18.3 |
| Range | Same zone, adjacent zone, or two edges away | [§5](#5-space-zones) | P13, P18.3 |
| Threat heuristic | `baseCapacity = 8 + 2 × (level - 1)`; preparedness `0.55 + 0.30 × health + 0.15 × resource`, clamped to 0.55–1.00; bands 60–80/90–110/120–140/150–170%; costs minor 4, standard 8, elite 12, anchor 20; level scaling `ceil(baseCost × (1 + 0.20 × (level - 1)))`; at most party size + 2 hostile bodies | [encounters §4](12-encounters-and-progression.md#4-initial-threat-heuristic) | P13, P18.3 |
| Advancement | Cumulative XP `50 × L × (L - 1)`; awards 10/20/35; one training point per level; one attribute point per even level; attribute cap 6; no default maximum level, which a pack may declare | [advancement](12-encounters-and-progression.md#9-default-advancement-proposal) | P13, P18.3 |
| Generation and repair | One proposal repair per encounter and per tactic before the deterministic fallback | [§12](#12-legal-actions-and-ai-tactics), [encounters §3](12-encounters-and-progression.md#3-planning-pipeline) | P13 |

Since P11.1 these structural rules and numbers are executable data: `CombatProfile` holds the kernel identity (`skirmish-initiative-rounds/1`) and every value of the table above that a pack may tune, with its default and bound; a pack's `combat` rule maps the four roles to its attributes, Health and Focus to its resources, and may override values inside their bounds ([pack contract](09-adventure-packs.md#4-definition-model)). The resolved profile is frozen into each encounter at entry. Scheduler, spatial model, dice and reaction depth cannot be changed by a pack.

Since P13.1-A the threat heuristic row is executable too, but as a fixed engine rule identified as `threat-heuristic/1` (`ThreatBudget`, `EncounterDifficulty`), not as profile data. A pack cannot tune it, because adding parameters to `CombatProfile` would make the profiles stored in active encounters unreadable ([ADR 0040](adr/0040-capability-snapshot-and-a-versioned-threat-heuristic.md)). Actor and template levels are bounded to 1–20 for this heuristic (an engine bound, not a calibrated cap). A retuned value gets a new heuristic identity.

Since P22.16-B what the scheduler does by itself, beside the values above, has a revision of its own (`CombatRevision`). It is frozen into each fight at entry as
`combatRevision`, and a fight goes on under the revision it began with. A definition without the member has revision 1. It is not part of the ruleset hash
([ADR 0109](adr/0109-a-fight-keeps-the-combat-rules-it-began-with.md)).

| Revision | What it brought |
| --- | --- |
| 1 | The scheduler of P11 and P12 |
| 2 | The opponents share their strikes out ([§12](#12-legal-actions-and-ai-tactics)) |

Rules for changing these values:

- P11 and P13 implement the values as listed. A defect found before release, such as an unreachable objective or an unbounded loop, is fixed in this table and in the defining section within the same change.
- Tuning for balance belongs to P18.3. It uses the simulations and statistical checks in [quality and acceptance](15-quality-and-acceptance.md#6-statistical-combat-checks) and human playtests, and every change is published as a new versioned ruleset revision.
- A campaign keeps the ruleset hash it was created with. Moving it to a retuned revision uses the audited migration preview of the [content upgrade flow](20-worked-scenarios.md#8-content-upgrade-during-an-active-campaign), never a silent change.
- Until P18.3 publishes observed ranges with sample sizes, documentation and the UI must not describe these defaults as balanced.
