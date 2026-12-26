/**
 * Player panels and journal (P10.5): one authorized, read-only snapshot of everything the interface
 * shows about a playthrough beyond the resume card - the world clock, the character sheet with its
 * conditions, resources and abilities, the inventory with worn equipment, the discovered quests with
 * their objectives and outcomes, what the player knows and has promised, and the history of public
 * events in the campaign's language.
 *
 * <p>{@link org.rpgengine.panels.PlayPanels} reads committed rows only, in a single repeatable-read
 * transaction, so every list describes the same state revision; it never advances time, writes a row
 * or calls a model. Display text comes from the pinned pack through
 * {@link org.rpgengine.panels.PanelContent}, which keeps only text whose source visibility is public.
 * A panel therefore cannot show hidden quests, secret definitions or internal events, and no panel
 * infers a bonus or a restoration from prose: numbers are the stored and recomputed values.
 *
 * <p>Since P12.1 {@link org.rpgengine.panels.CombatPanels} projects the active fight for the combat panel in the same
 * read-only way: initiative, action points, zones, public standings and conditions, the player's own values, defenses known
 * only from public assessments, objectives, legal candidates with costs and targets, and the verdict awaiting settlement.
 * Since P13.2-B it also names, outside a fight, the authored encounters the player may start now, chosen by the
 * {@code ENGAGE} admission gates themselves and limited to what entry reveals. Since P12.4-C.2 it carries the replies a runtime
 * wrote for an addressed participant of the active fight, read from their table and never requested here.
 *
 * <p>Since P13.6-F the player panels also carry, in content that declares them, the player's level, points and priced
 * choices and the lots a defeated opponent left at the player's location ({@link org.rpgengine.panels.GrowthPanels}).
 *
 * <p>Since P22.9 {@link org.rpgengine.panels.Book} gives a page to each place, thing, quest and adversary the player's character
 * knows, and tells the past turn by turn. {@link org.rpgengine.panels.Chronicle} words public events for both the panels and the
 * book, with the public names of things in place of their identities. Since P22.13-A
 * {@link org.rpgengine.panels.Milestones} picks the turning points of the story out of them, for the book and for a model that has lost
 * its conversation.
 */
package org.rpgengine.panels;
