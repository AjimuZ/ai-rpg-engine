/**
 * Reward ledger with per-campaign source/recipient settlement identity, and since P13.4-A the pure planning of once-only
 * challenge-source rewards ({@link org.rpgengine.progression.ChallengeRewards}) and exact loot ownership
 * ({@link org.rpgengine.progression.EncounterLoot}). Since P13.4-B
 * {@link org.rpgengine.progression.Advancement} turns settled XP into levels, records each level's entitlements once and
 * spends them only through validated purchases. Since P13.5-A
 * {@link org.rpgengine.progression.AdvancementPreview} shows the cost and effect of purchases and compares proposed
 * sequences without ever changing a standing or a build. Since P13.6-A packs declare the inputs of all three, and
 * {@link org.rpgengine.progression.ProgressionRules} projects them from the pinned content. Since
 * P13.6-B {@link org.rpgengine.progression.ProgressionStore} keeps an actor's standing in {@code character_state} (V39) and
 * applies an {@link org.rpgengine.progression.AdvancementChange} as one compare-and-set. Since P13.6-C the commit of a
 * settled fight or an ended quest pays its rewards once and carries the award, and since P13.6-D the player spends the points
 * one choice at a time with {@code ADVANCE_CHARACTER}. Since P13.6-E {@code CLAIM_LOOT} takes one lot a defeated opponent left,
 * whole and once per campaign. ADR 0092 records these decisions.
 */
package org.rpgengine.progression;
