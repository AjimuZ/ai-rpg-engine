/**
 * Optional runtime assistance in a fight (P12.3-B and P12.4-C, docs/11 sections 7.1 and 12, docs/adr/0069): the settings, the
 * readers of the task binding and of a participant's beliefs, the advisor that asks a runtime for the choice of a non-player
 * activation, and the service and worker that let an addressed participant answer after the commit.
 *
 * <p>Both parts are off by default and hold no rule. {@code CombatScheduler} asks through {@code CombatTactics}, checks every
 * choice against the menu it read, and plays its fixed tactic when there is none. A reply reaches only the table
 * {@code combat_reply}, which nothing of the world reads. No other package names this one, so a fight never depends on it.
 */
package org.rpgengine.combatai;
