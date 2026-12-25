/**
 * Encounter lifecycle and frozen tactical state of the default AI RPG Skirmish ruleset (P11.1, ADR 0028).
 * {@code EncounterPhase} is the combat state machine, {@code OpeningPolicy} the slot an opening strike resolves
 * at, {@code EncounterObjective} the pure objective predicates, {@code EncounterTemplate} and {@code CombatRules}
 * the prose-free projection of a pinned pack's encounters and combat profiles, {@code FrozenEncounter} the pure
 * freezing of a template, profile and the player's committed facts at entry, and {@code EncounterWriter} its
 * storage inside a canonical commit. The pure combat profile and zone graph live in {@code org.rpgengine.rules},
 * which the pack compiler also uses. Entry only freezes and draws nothing.
 *
 * <p>Since P11.2 (ADR 0029) {@code EncounterAction} is a declared social or scene action, {@code TacticalIntent} the
 * player's tactical intentions, {@code EncounterState} the stored tactical state read back by {@code EncounterWriter},
 * {@code TacticalRules} their pure legality (turn, movement, addressing, speech allowance, declared actions, action
 * points) and {@code CombatScheduler} the pure initiative roll and initiative-round scheduler, whose
 * {@code TacticalPlan} the commit writes one row version per step. Nothing here reads natural language.
 *
 * <p>Since P11.3 (ADR 0030) {@code CombatMath} is the pure attack, defense, damage and healing arithmetic,
 * {@code CombatAttack} a frozen attack, {@code EncounterGear} what an equippable item adds at entry, and the scheduler
 * resolves strikes, the Guard action, item use, the opening strike and a small non-player tactic. Dice come only from
 * the recorded draw source it is given.
 *
 * <p>Since P11.4 (ADR 0031) {@code CombatEffect} is a frozen timed effect, {@code CombatEffects} its pure stacking, order and
 * clock rules, {@code CombatReaction} a predeclared reaction with its policy and {@code CombatAbility} a frozen ability, which
 * the scheduler resolves with the same recorded draws.
 *
 * <p>Since P11.5 (ADR 0032) {@code EncounterOutcome} holds the pure terminal predicates over an {@code EncounterState}, and the
 * scheduler stops at {@code OUTCOME_PENDING} when one holds. Also since P11.5
 * (ADR 0033) {@code Negotiation} holds declared checks and terms, a stored offer and the pure response of a recipient; only an
 * explicit {@code TacticalIntent.AnswerOffer} applies terms, and {@code EncounterWriter} stores the offer and an accepted truce.
 * The player's explicit {@code TacticalIntent.Settle} (ADR 0036) completes the fight: the scheduler finalizes the stored
 * verdict and leaves the encounter at {@code NARRATIVE_RESUME}.
 *
 * <p>Since P12.3 {@code TacticCandidates} is the pure, knowledge-scoped menu of a non-player participant's decision: what it
 * observes and its legal candidates, which the tactic contract of {@code org.rpgengine.inference.contract} offers to the
 * narration runtime and which revalidates a choice. Since P12.3-B {@code CombatTactics} is where the scheduler takes such a
 * choice from, opened per operation by a {@code CombatTacticsSource}; without one its fixed tactic decides every non-player
 * activation, which is the default. Since P12.4-C {@code CombatReplyQueue} is told of every committed step, so that an addressed
 * participant can answer later.
 *
 * <p>Since P13.1 (ADR 0040) encounter planning has its pure inputs and limits: {@code CapabilitySnapshot} is the hashed
 * reading of the party's capabilities before entry, {@code EncounterDifficulty} the selected band and {@code ThreatBudget}
 * the docs/12 section 4 capacity, threat band and hostile-body limit, whose {@code check} admits or refuses a proposed
 * hostile roster with every finding. The optional preparation of {@code org.rpgengine.encounters} calls them (P13.2-C).
 *
 * <p>Since P13.2-A (ADR 0041) {@code EncounterOption} is one eligible authored template at a costed level: the starting zones
 * and hostile limit a composition must respect, the composition of a variant that only selects and places the template's
 * hostile participants, and the deterministic fallback to the first authored template that fits the budget. The
 * {@code encounter} contract of {@code org.rpgengine.inference.contract} proposes such compositions, and the same preparation
 * asks for them.
 *
 * <p>Since P13.3-A (ADR 0043) {@code EncounterFeasibility} checks a {@code FrozenEncounter} for the player entering it: an
 * objective no walk, round or means of the player can meet, and a hostile participant that is a hidden hard counter (one the
 * player can never harm or reach while an objective needs it out of the fight, or one that can deny the player every remaining
 * action). {@code EncounterAdmission} in {@code org.rpgengine.inference.contract} freezes the planned encounter once and admits
 * it only without a finding, and the preparation admits its result through it.
 */
package org.rpgengine.combat;
