package org.rpgengine.narration;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.rpgengine.narration.BondView.Effect;
import org.rpgengine.world.RelationshipRules;
import org.rpgengine.world.RelationshipRules.Cause;
import org.rpgengine.world.RelationshipRules.Dimension;
import org.rpgengine.world.RelationshipRules.Trigger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pure proof of how a change of a bond is told without its number (P22.7-C, ADR 0085). What the player may know of a bond is proven on
 * a real campaign by {@code RelationshipWorldTest}.
 */
class BondViewTest {
    private static final RelationshipRules BOND = new RelationshipRules(Map.of("trust", new Dimension(-10, 10, 0), "resentment",
            new Dimension(0, 10, 0)), List.of(new Cause(Trigger.GIFT, "trust", 2), new Cause(Trigger.PROMISE_BROKEN, "trust", -4),
                    new Cause(Trigger.PROMISE_BROKEN, "resentment", 3)), null);

    /** More of something bad does harm, and good on one side with harm on another is told as both. */
    @Test
    void saysWhetherAChangeDidTheBondGood() {
        assertEquals(Effect.BETTER, BondView.effect(BOND, "+trust"));
        assertEquals(Effect.BETTER, BondView.effect(BOND, "+trust -resentment"));
        assertEquals(Effect.WORSE, BondView.effect(BOND, "+resentment -trust"));
        assertEquals(Effect.MIXED, BondView.effect(BOND, "+resentment +trust"));
        // One ending can be marked with two deeds that the person judges differently.
        assertEquals(Effect.MIXED, BondView.effect(BOND, "+trust -trust"));
    }
}
