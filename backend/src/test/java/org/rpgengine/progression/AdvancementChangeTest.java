package org.rpgengine.progression;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.progression.AdvancementChange.Maximum;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A change is one award or one purchase, never a mix that would hide a build change behind earned experience. */
class AdvancementChangeTest {
    private static final UUID ACTOR = UUID.randomUUID();
    private static final Advancement.Standing AFTER = new Advancement.Standing(110, 2, 1, 1);

    private static AdvancementChange change(Map<String, Integer> attributes, Map<String, Integer> skills, String unlocked,
            Maximum... maxima) {
        return new AdvancementChange(ACTOR, 3, AFTER, attributes, skills, unlocked, List.of(maxima));
    }

    @Test
    void anAwardRaisesPoolsAndBuysNothing() {
        assertFalse(change(null, null, null).purchase());
        assertFalse(change(null, null, null, new Maximum(UUID.randomUUID(), 0, 12), new Maximum(UUID.randomUUID(), 4, 5)).purchase());
        UUID pool = UUID.randomUUID();
        assertThrows(IllegalArgumentException.class, () -> change(null, null, null, new Maximum(pool, 0, 12), new Maximum(pool, 0, 13)));
        assertThrows(IllegalArgumentException.class, () -> change(null, null, null, new Maximum(UUID.randomUUID(), 0, 1),
                new Maximum(UUID.randomUUID(), 0, 1), new Maximum(UUID.randomUUID(), 0, 1)));
        assertThrows(IllegalArgumentException.class, () -> new Maximum(pool, -1, 1));
        assertThrows(IllegalArgumentException.class, () -> new Maximum(pool, 0, -1));
    }

    @Test
    void aPurchaseChangesOnePartOfTheBuildAndNoPool() {
        assertTrue(change(Map.of("might", 3), null, null).purchase());
        assertTrue(change(null, Map.of("bladework", 2), null).purchase());
        assertTrue(change(null, null, "riposte").purchase());
        assertThrows(IllegalArgumentException.class, () -> change(Map.of("might", 3), Map.of("bladework", 2), null));
        assertThrows(IllegalArgumentException.class, () -> change(null, Map.of("bladework", 2), "riposte"));
        assertThrows(IllegalArgumentException.class, () -> change(null, null, "riposte", new Maximum(UUID.randomUUID(), 0, 12)));
    }

    @Test
    void theMapsAreCopied() {
        var ranks = new HashMap<>(Map.of("bladework", 2));
        var change = change(null, ranks, null);
        ranks.put("bladework", 5);
        assertEquals(Map.of("bladework", 2), change.skills());
    }
}
