package org.rpgengine.rules;

import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;

/**
 * The arithmetic of an attempt outside a fight (P22.12-A, docs/10 section 2): {@code 2d10 + attribute + skill + circumstances} meets or
 * exceeds a difficulty. Nothing here draws, stores or decides legality, so the chance a player was shown and the result of recorded dice
 * come from the same figures.
 *
 * <p>What helps and hinders counts together for at most {@link #CIRCUMSTANCE_CAP} in both directions. No value of a die succeeds or fails
 * by itself, so an attempt can be certain or hopeless.
 */
public final class CheckRules {
    /** Dice of one attempt, and the sides of each. */
    public static final int DICE = 2;
    public static final int SIDES = 10;
    /** Most that all circumstances together add or take away. */
    public static final int CIRCUMSTANCE_CAP = 3;

    /** Static arithmetic only. */
    private CheckRules() {
    }

    /** How hard something is. The pack writes the token, and the player reads the word and the score. */
    public enum Difficulty {
        ROUTINE(8),
        DEMANDING(12),
        DIFFICULT(16),
        SEVERE(20),
        EXCEPTIONAL(24);

        private final int score;

        Difficulty(int score) {
            this.score = score;
        }

        /** @return the total an attempt has to reach */
        public int score() {
            return score;
        }

        /** @return the authored spelling */
        public String token() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** @return the value with that spelling; an unknown one is a defect of the compiler */
        public static Difficulty of(String token) {
            return Arrays.stream(values()).filter(known -> known.token().equals(token)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("unknown difficulty"));
        }
    }

    /**
     * What a character brings to one attempt, and what it has to reach.
     *
     * @param attribute effective value of the attribute
     * @param rank rank of the skill, zero without one
     * @param circumstances what helps minus what hinders, within the cap
     * @param difficulty how hard it is
     */
    public record Figures(int attribute, int rank, int circumstances, Difficulty difficulty) {
        /** Require a difficulty and hold the circumstances within the cap. */
        public Figures {
            Objects.requireNonNull(difficulty, "difficulty");
            circumstances = Math.clamp(circumstances, -CIRCUMSTANCE_CAP, CIRCUMSTANCE_CAP);
        }

        /** @return what is added to the dice */
        public int bonus() {
            return Math.addExact(Math.addExact(attribute, rank), circumstances);
        }

        /** @return how many of a hundred attempts succeed, exactly: there are a hundred pairs of dice */
        public int percent() {
            int pairs = 0;
            for (int first = 1; first <= SIDES; first++) {
                for (int second = 1; second <= SIDES; second++) {
                    pairs += succeeds(first, second) ? 1 : 0;
                }
            }
            return pairs;
        }

        /** @return whether every pair of dice succeeds, so that nothing has to be rolled */
        public boolean certain() {
            return succeeds(1, 1);
        }

        /** @return whether no pair of dice succeeds */
        public boolean hopeless() {
            return !succeeds(SIDES, SIDES);
        }

        /** @return the dice and the bonus together */
        public int total(int first, int second) {
            return Math.addExact(first + second, bonus());
        }

        /** @return whether these dice reach the difficulty */
        public boolean succeeds(int first, int second) {
            return total(first, second) >= difficulty.score();
        }
    }
}
