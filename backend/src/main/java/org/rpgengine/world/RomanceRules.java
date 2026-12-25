package org.rpgengine.world;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * How one person of the world answers a romance (P22.7-D, ADR 0091), compiled only from a pack that enables the {@code romance} module
 * and only for somebody the author declares an adult.
 *
 * <p>Each step is a question the player asks, and the person answers from these rules alone: yes, not yet with a reason the player
 * reads, or no for good. The steps the author lists are how far the person ever goes, so the first one that is missing is the
 * boundary of the person, and no value moves it. No model and no draw decides an answer; asking again without a change gets the same one.
 *
 * @param dimension local identifier of the bond's dimension that the steps ask for, or null for somebody who is not interested
 * @param exclusive whether the person wants to be the only one
 * @param endsBelow value under which the person steps back
 * @param asks the steps the person can agree to, in order and without a gap; none for somebody who is not interested
 */
public record RomanceRules(String dimension, boolean exclusive, int endsBelow, List<Ask> asks) {
    /** Days before a romance that ended can begin again, whoever ended it. */
    public static final int PAUSE_DAYS = 7;
    /** Days after the step before it, for each step, where the author names none; a romance begins without waiting. */
    private static final int[] STEP_DAYS = {0, 2, 5, 14};

    /** What two people can be to each other, in order. The database pins the names. */
    public enum Step {
        /** They have told each other that they like each other. */
        INTERESTED,
        /** They see each other. */
        COURTING,
        /** They are a couple. */
        TOGETHER,
        /** They have promised each other a life together. */
        COMMITTED;

        /** @return the spelling used in packs, commands and events */
        public String token() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** @return the next step, or null after the last */
        public Step next() {
            return this == COMMITTED ? null : values()[ordinal() + 1];
        }

        /**
         * @param token a spelling, or null
         * @return the step it names, or null for any other spelling
         */
        public static Step of(String token) {
            for (Step step : values()) {
                if (step.token().equals(token)) {
                    return step;
                }
            }
            return null;
        }
    }

    /** What the person says. Everything between yes and no is "not yet", with the reason the player reads. */
    public enum Answer {
        YES,
        /** The player's character is with somebody else, and one of the two people wants to be the only one. */
        EXCLUSIVE,
        /** Something stands between the two that has to be made good first. */
        STRAINED,
        /** The author wants a scene of the bond to have been played before. */
        STORY,
        /** They do not know each other well enough. */
        BOND,
        /** It is too soon after the last step, or after an ending. */
        TIME,
        /** Never: the person is not interested, or does not go that far. */
        NO;

        /** @return how an event spells the answer: {@code yes}, {@code not-yet} or {@code no} */
        public String token() {
            return this == YES ? "yes" : this == NO ? "no" : "not-yet";
        }

        /** @return how an event spells the reason of a "not yet", or null for a yes and a no */
        public String reason() {
            return this == YES || this == NO ? null : name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * What one step asks for.
     *
     * @param step the step
     * @param atLeast value of the dimension from which the person agrees
     * @param afterDays world days since the step before
     * @param stage stage of the bond that must have begun, or null
     */
    public record Ask(Step step, int atLeast, int afterDays, String stage) {
        /** Require the step and a bounded pause. */
        public Ask {
            Objects.requireNonNull(step, "step");
            if (afterDays < 0 || afterDays > RelationshipRules.MAX_STAGE_DAYS) {
                throw new IllegalArgumentException("steps are 0.." + RelationshipRules.MAX_STAGE_DAYS + " days apart");
            }
        }
    }

    /**
     * What the answer depends on.
     *
     * @param value current value of the dimension
     * @param reached whether a stage of the bond has begun, by its identifier
     * @param strained whether the bond is below what its latest stage asked for
     * @param taken whether the player's character is with somebody else and one of the two people wants to be the only one
     * @param days world days since the last step, or since the ending before a new beginning; null before anything happened
     */
    public record Situation(int value, Set<String> reached, boolean strained, boolean taken, Long days) { }

    /** Require steps in order without a gap, each asking for at least as much as the one before, and an ending below the first. */
    public RomanceRules {
        asks = List.copyOf(asks);
        if (asks.isEmpty() != (dimension == null)) {
            throw new IllegalArgumentException("somebody who agrees to a step has a dimension that decides it");
        }
        for (int index = 0; index < asks.size(); index++) {
            if (asks.get(index).step() != Step.values()[index]
                    || index > 0 && asks.get(index).atLeast() < asks.get(index - 1).atLeast()) {
                throw new IllegalArgumentException("steps are in order, and none asks for less than the one before");
            }
        }
        if (!asks.isEmpty() && endsBelow > asks.getFirst().atLeast()) {
            throw new IllegalArgumentException("a romance does not end above where it begins");
        }
    }

    /**
     * Answer the question for a step.
     *
     * @param step the step the player asks for, which is the next one
     * @param is what the answer depends on
     * @return the answer; of several reasons, the one the player can do most about
     */
    public Answer answer(Step step, Situation is) {
        Ask ask = asks.stream().filter(known -> known.step() == step).findFirst().orElse(null);
        if (ask == null) {
            return Answer.NO;
        }
        if (is.taken()) {
            return Answer.EXCLUSIVE;
        }
        if (is.strained()) {
            return Answer.STRAINED;
        }
        if (ask.stage() != null && !is.reached().contains(ask.stage())) {
            return Answer.STORY;
        }
        if (is.value() < ask.atLeast()) {
            return Answer.BOND;
        }
        return is.days() != null && is.days() < (step == Step.INTERESTED ? PAUSE_DAYS : ask.afterDays()) ? Answer.TIME : Answer.YES;
    }

    /**
     * Read the validated {@code romance} block of an NPC. The compiler refuses the block for somebody who is not declared an adult; this
     * looks again, so that no other way into the rules can go around it.
     *
     * @param npc data of the NPC definition
     * @param dimensions dimensions of its bond
     * @return the rules, or null without a block or without {@code adult: true}
     */
    static RomanceRules of(Map<?, ?> npc, Map<String, RelationshipRules.Dimension> dimensions) {
        if (!Boolean.TRUE.equals(npc.get("adult")) || !(npc.get("relationship") instanceof Map<?, ?> bond)
                || !(bond.get("romance") instanceof Map<?, ?> declared)) {
            return null;
        }
        if (Boolean.TRUE.equals(declared.get("never"))) {
            return new RomanceRules(null, false, 0, List.of());
        }
        String dimension = (String) declared.get("dimension");
        var asks = new ArrayList<Ask>();
        for (Object entry : (List<?>) declared.get("steps")) {
            var step = (Map<?, ?>) entry;
            asks.add(new Ask(Step.of((String) step.get("step")), ((Number) step.get("atLeast")).intValue(),
                    step.get("afterDays") instanceof Number days ? days.intValue() : STEP_DAYS[asks.size()],
                    (String) step.get("stage")));
        }
        return new RomanceRules(dimension, !Boolean.FALSE.equals(declared.get("exclusive")),
                declared.get("endsBelow") instanceof Number below ? below.intValue() : dimensions.get(dimension).initial(), asks);
    }
}
