/**
 * Exploration actions for the interface (P08.8): reads what the player can do now, so that a page can offer it, and asks the
 * selected runtime to read typed words as one of these actions, which the player can then confirm.
 *
 * <p>Nothing here submits, journals or commits. A command leaves only through the ordinary command route, where every rule
 * runs again under the campaign's lock, so an option listed here is an offer and never a permission.
 */
package org.rpgengine.intent;
