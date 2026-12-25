/**
 * Optional runtime assistance in a fight (P12.3-B, docs/11 section 12): the settings, the reader of the task binding, the reader
 * of a participant's own beliefs and the advisor that asks a runtime for the choice of a non-player activation. It is off by
 * default and holds no rule: {@code CombatScheduler} asks through {@code CombatTactics}, checks every answer against the menu it
 * read, and plays its fixed tactic when there is none. No other package names this one, so a fight never depends on it.
 */
package org.rpgengine.combatai;
