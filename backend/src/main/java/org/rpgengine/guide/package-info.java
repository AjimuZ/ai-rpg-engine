/**
 * In-game help (P15.3-B, docs/10 section 10): built-in topics about how the game works, and what the player's character has
 * already discovered, matched against a question without any inference; a written answer is optional.
 *
 * <p>{@link org.rpgengine.guide.GuideHelp} holds the reviewed topics in English and Italian;
 * {@link org.rpgengine.guide.GuideKnowledge} words the player's own panels and finds the entries a question is about. Both are
 * pure: they read what {@link org.rpgengine.panels.PlayPanels} already shows the player, so nothing hidden can be asked for, and
 * asking changes nothing. {@link org.rpgengine.guide.GuideService} answers a question with those entries and, when
 * {@link org.rpgengine.guide.GuideSettings} allows it, with a written answer that rests on them and nothing else.
 */
package org.rpgengine.guide;
