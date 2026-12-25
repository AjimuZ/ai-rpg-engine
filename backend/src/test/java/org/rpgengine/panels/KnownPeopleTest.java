package org.rpgengine.panels;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.rpgengine.panels.KnownPeople.Change;
import org.rpgengine.world.LifeStatus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** What the character knows of a life (P22.9-B): as of the last sight, and then only what they were told. */
class KnownPeopleTest {
    /** Taken at commit 5, freed at commit 9; the arguments say which of the two the character knows. */
    private static List<Change> taken(boolean known, boolean freed) {
        return List.of(new Change(5, LifeStatus.ACTIVE, LifeStatus.CAPTIVE, known), new Change(9, LifeStatus.CAPTIVE, LifeStatus.ACTIVE, freed));
    }

    @Test
    void theLastSightDecides() {
        assertEquals(LifeStatus.ACTIVE, KnownPeople.life(LifeStatus.ACTIVE, List.of(), 3L));
        assertEquals(LifeStatus.ACTIVE, KnownPeople.life(LifeStatus.ACTIVE, taken(false, false), 4L), "it happened afterwards");
        assertEquals(LifeStatus.CAPTIVE, KnownPeople.life(LifeStatus.ACTIVE, taken(false, false), 5L), "seen in the commit of the change");
        assertEquals(LifeStatus.ACTIVE, KnownPeople.life(LifeStatus.ACTIVE, taken(false, false), 9L));
    }

    @Test
    void newsCountsAfterTheLastSight() {
        assertEquals(LifeStatus.CAPTIVE, KnownPeople.life(LifeStatus.ACTIVE, taken(true, false), 4L));
        assertEquals(LifeStatus.ACTIVE, KnownPeople.life(LifeStatus.ACTIVE, taken(true, true), 4L));
        assertEquals(LifeStatus.ACTIVE, KnownPeople.life(LifeStatus.ACTIVE, taken(true, false), 9L), "old news does not undo what was seen");
    }

    @Test
    void whoeverWasNeitherSeenNorSpokenOfHasNoKnownLife() {
        assertNull(KnownPeople.life(LifeStatus.ACTIVE, List.of(), null));
        assertNull(KnownPeople.life(LifeStatus.ACTIVE, taken(false, false), null));
        assertEquals(LifeStatus.CAPTIVE, KnownPeople.life(LifeStatus.ACTIVE, taken(true, false), null));
    }
}
