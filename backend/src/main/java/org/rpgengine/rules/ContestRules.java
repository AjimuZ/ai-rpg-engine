package org.rpgengine.rules;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * The arithmetic of a contest with a person (P22.12-B, docs/37 section 10): a short race to {@link #GOAL} before {@link #PRESSURE} runs
 * out. Every step is an attempt of {@link CheckRules}, or something the person is known to want, which needs no dice.
 *
 * <p>Nothing here draws, stores or decides legality. The chance a player reads and the result of recorded dice come from the same rules.
 */
public final class ContestRules {
    /** Steps toward winning, and strain the other person takes before they end it. */
    public static final int GOAL = 4;
    public static final int PRESSURE = 3;
    /** A success this far above its score counts twice. */
    public static final int MARGIN = 6;
    /** Most steps of one contest: every one of them moves the goal or the pressure. */
    public static final int MAX_STEPS = GOAL + PRESSURE - 1;

    /** Static arithmetic only. */
    private ContestRules() {
    }

    /** How a contest stands. */
    public enum Result {
        OPEN,
        WON,
        LOST;

        /** @return the spelling that packs, events and the page use */
        public String token() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * How far a contest has come.
     *
     * @param goal steps toward winning, at most {@link #GOAL}
     * @param pressure strain on the other person, at most {@link #PRESSURE}
     */
    public record Standing(int goal, int pressure) {
        /** Where every contest begins. */
        public static final Standing START = new Standing(0, 0);

        /** Require both within their bounds. */
        public Standing {
            if (goal < 0 || goal > GOAL || pressure < 0 || pressure > PRESSURE) {
                throw new IllegalArgumentException("a contest is out of bounds");
            }
        }

        /** @return whether it is decided; a goal that is reached wins whatever the pressure */
        public Result result() {
            return goal == GOAL ? Result.WON : pressure == PRESSURE ? Result.LOST : Result.OPEN;
        }
    }

    /**
     * What one step did.
     *
     * @param gained steps toward winning, 0, 1 or 2
     * @param pressed strain added, 0, 1 or 2
     * @param after how the contest stands then
     */
    public record Step(int gained, int pressed, Standing after) {
        /** Require the standing. */
        public Step {
            Objects.requireNonNull(after, "after");
        }
    }

    /**
     * One way the player can try.
     *
     * @param figures what it is rolled with
     * @param offends whether it strains the other person also when it succeeds
     */
    public record Approach(CheckRules.Figures figures, boolean offends) {
        /** Require the figures. */
        public Approach {
            Objects.requireNonNull(figures, "figures");
        }
    }

    /**
     * Give the person something they are known to want: one step, without dice and without strain.
     *
     * @param before an open contest
     * @return the step
     */
    public static Step known(Standing before) {
        return step(before, 1, 0);
    }

    /**
     * Try an approach.
     *
     * @param before an open contest
     * @param approach what is tried
     * @param first first die
     * @param second second die
     * @return the step
     */
    public static Step tried(Standing before, Approach approach, int first, int second) {
        int gained = gain(approach.figures(), first, second);
        return step(before, gained, (gained == 0 ? 1 : 0) + (approach.offends() ? 1 : 0));
    }

    /**
     * The chance to win from here with the best choice at every step, as things are now.
     *
     * @param from how the contest stands
     * @param wants how many known wants are still to be met
     * @param approaches what can be tried again and again
     * @return a whole percentage; 0 and 100 are only said when they are certain
     */
    public static int percent(Standing from, int wants, List<Approach> approaches) {
        if (from.result() != Result.OPEN) {
            return from.result() == Result.WON ? 100 : 0;
        }
        int[][] outcomes = approaches.stream().map(ContestRules::outcomes).toArray(int[][]::new);
        // chance[goal][pressure][wants]: every step leads to more of one or fewer of the last, so the later ones are known first.
        var chance = new double[GOAL + 1][PRESSURE + 1][wants + 1];
        for (int goal = GOAL; goal >= 0; goal--) {
            for (int pressure = PRESSURE; pressure >= 0; pressure--) {
                for (int left = 0; left <= wants; left++) {
                    var at = new Standing(goal, pressure);
                    double best = at.result() == Result.WON ? 1 : 0;
                    if (at.result() == Result.OPEN) {
                        if (left > 0) {
                            best = chance(chance, known(at), left - 1);
                        }
                        for (int index = 0; index < outcomes.length; index++) {
                            int strain = approaches.get(index).offends() ? 1 : 0;
                            double tried = 0;
                            for (int gained = 0; gained < outcomes[index].length; gained++) {
                                tried += outcomes[index][gained] / 100.0
                                        * chance(chance, step(at, gained, (gained == 0 ? 1 : 0) + strain), left);
                            }
                            best = Math.max(best, tried);
                        }
                    }
                    chance[goal][pressure][left] = best;
                }
            }
        }
        double best = chance[from.goal()][from.pressure()][wants];
        return best <= 0 ? 0 : best >= 1 - 1e-9 ? 100 : (int) Math.clamp(Math.round(best * 100), 1, 99);
    }

    private static double chance(double[][][] chance, Step step, int wants) {
        return chance[step.after().goal()][step.after().pressure()][wants];
    }

    /** How many of the hundred pairs of dice gain nothing, one step and two. */
    private static int[] outcomes(Approach approach) {
        int[] counted = new int[3];
        for (int first = 1; first <= CheckRules.SIDES; first++) {
            for (int second = 1; second <= CheckRules.SIDES; second++) {
                counted[gain(approach.figures(), first, second)]++;
            }
        }
        return counted;
    }

    private static int gain(CheckRules.Figures figures, int first, int second) {
        return !figures.succeeds(first, second) ? 0
                : figures.total(first, second) - figures.difficulty().score() >= MARGIN ? 2 : 1;
    }

    /** The goal is looked at first: what wins the contest strains nobody any more. */
    private static Step step(Standing before, int gained, int pressed) {
        if (before.result() != Result.OPEN) {
            throw new IllegalArgumentException("a decided contest has no further step");
        }
        int goal = Math.min(GOAL, before.goal() + gained);
        int strain = goal == GOAL ? 0 : pressed;
        return new Step(gained, strain, new Standing(goal, Math.min(PRESSURE, before.pressure() + strain)));
    }
}
