/**
 * Optional preparation of fights in the background (P13.2-C, docs/12 section 3, ADR 0065): the settings, the service that asks
 * for, runs and reports one preparation, and the worker thread that runs what was asked. A preparation reads the player as
 * {@code ENGAGE} would, lets the runtime propose a composition of an authored template, falls back to an authored template
 * when it cannot, and stores one plan. It is off by default and never on the path of a player action: nothing here starts a
 * fight, only the player's {@code ENGAGE} enters a plan, and the authored encounters stay available whether a preparation
 * exists, fails or is switched off. {@code EncounterPlanController} is the owner's route to ask for a preparation and read it.
 */
package org.rpgengine.encounters;
