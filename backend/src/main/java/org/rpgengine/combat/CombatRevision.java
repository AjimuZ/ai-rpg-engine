package org.rpgengine.combat;

/**
 * Revision of the engine's own combat rules a fight is played with (P22.16, docs/11 section 17, ADR 0109): what the scheduler
 * does by itself, beside the values of the frozen {@link org.rpgengine.rules.CombatProfile}. It is frozen at entry with the rest
 * of the definition, so an engine that learns new rules finishes a fight under those it began with.
 *
 * <p>Revisions build on each other: a later one keeps what an earlier one brought. They are
 * <ol>
 *   <li>{@link #FIRST}: every participant strikes the nearest opponent, then the first in roster order;</li>
 *   <li>an opponent of the player strikes the nearest, then the one struck least this round, then the first in roster order
 *       ({@link #spreadsStrikes}).</li>
 * </ol>
 *
 * @param number the revision, from 1 to the newest this engine knows
 */
public record CombatRevision(int number) {
    private static final int NEWEST = 2;
    /** The rules of every fight frozen before revisions were recorded. */
    public static final CombatRevision FIRST = new CombatRevision(1);
    /** The rules a fight entered now is frozen with. */
    public static final CombatRevision CURRENT = new CombatRevision(NEWEST);

    /** Refuse a revision this engine does not know: a fight is never played by other rules than its own. */
    public CombatRevision {
        if (number < 1 || number > NEWEST) {
            throw new IllegalArgumentException("unknown combat revision " + number);
        }
    }

    /**
     * Read the revision of a stored definition.
     *
     * @param stored the definition's {@code combatRevision}, or null when it has none
     * @return the revision; {@link #FIRST} without the member, as in every definition frozen before it existed
     * @throws IllegalArgumentException for anything but a revision this engine knows
     */
    public static CombatRevision fromCanonical(Object stored) {
        if (stored == null) {
            return FIRST;
        }
        if (stored instanceof Integer number) {
            return new CombatRevision(number);
        }
        throw new IllegalArgumentException("a combat revision is a whole number");
    }

    /** @return whether the opponents of the player share their strikes out among those equally near */
    public boolean spreadsStrikes() {
        return number >= 2;
    }
}
