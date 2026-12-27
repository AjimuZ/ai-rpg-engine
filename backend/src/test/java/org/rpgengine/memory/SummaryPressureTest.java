package org.rpgengine.memory;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.rpgengine.memory.MemorySummaries.Untold;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** When a summary is due and how far it reaches (P22.13-B, ADR 0105), without a database. */
class SummaryPressureTest {
    private static final int FULL = MemorySummaries.MAX_RANGE;
    private final List<Untold> untold = new ArrayList<>();

    /** A handful of events costs no summary; 32 do, and what comes after them waits for the next one. */
    @Test
    void pressureAloneAsksWhenASummaryIsFull() {
        singles(FULL - 1);
        assertEquals(0, due(false, FULL));
        singles(1);
        assertEquals(FULL, due(false, FULL));
        singles(1);
        assertEquals(FULL, due(false, FULL), "one event more than a summary may tell");
    }

    /** From half of the pressure on, the end of a scene asks for a summary that stops there. */
    @Test
    void theEndOfASceneAsksEarlierAndIsWhereTheSummaryStops() {
        singles(14);
        scene(1);
        assertEquals(0, due(false, FULL), "fifteen events are fewer than half");
        untold.clear();
        singles(15);
        scene(1);
        assertEquals(16, due(false, FULL));
        singles(8);
        scene(1);
        singles(3);
        assertEquals(25, due(false, FULL), "the last scene that ended, without the next one's beginning");
        untold.clear();
        singles(9);
        scene(1);
        singles(10);
        assertEquals(0, due(false, FULL), "a scene that ended early asks for nothing");
        singles(12);
        assertEquals(FULL, due(false, FULL), "and does not cut a full summary short");
    }

    /** The default asks for a summary while a renewed session still has room for what no summary tells. */
    @Test
    void theDefaultPressureIsHalfOfWhatASummaryMayTell() {
        int usual = MemorySettings.defaults().pressure();
        assertEquals(FULL / 2, usual);
        singles(usual - 1);
        assertEquals(0, due(false, usual));
        singles(1);
        assertEquals(usual, due(false, usual));
        untold.clear();
        singles(6);
        scene(1);
        assertEquals(0, due(false, usual));
        singles(1);
        scene(1);
        assertEquals(9, due(false, usual), "the end of a scene asks from eight on");
        untold.clear();
        singles(10);
        command(FULL);
        assertEquals(10, due(false, usual), "a long command waits for a summary of its own");
    }

    /** What one command did is told together. */
    @Test
    void aCommandIsNotTornApart() {
        singles(14);
        scene(3);
        singles(4);
        assertEquals(17, due(false, FULL), "the scene ends with the whole command");
        untold.clear();
        singles(30);
        command(3);
        assertEquals(30, due(false, FULL), "the command that goes on beyond the limit waits");
        untold.clear();
        command(FULL + 1);
        assertEquals(FULL, due(false, FULL), "unless it alone is longer than a summary may be");
        untold.clear();
        singles(10);
        command(FULL - 9);
        assertEquals(FULL, due(false, FULL), "or what comes before it is less than half of the pressure");
    }

    /** Nothing can join a stretch between two summaries, so it does not wait. */
    @Test
    void aStretchBetweenTwoSummariesIsToldAtOnce() {
        singles(1);
        assertEquals(1, due(true, FULL));
        singles(FULL - 1);
        assertEquals(FULL, due(true, FULL));
        singles(1);
        assertEquals(FULL, due(true, FULL), "in parts when it is long");
        untold.clear();
        singles(19);
        scene(1);
        singles(13);
        assertEquals(20, due(true, FULL), "and then up to the end of a scene");
    }

    /** Events outside commands stand alone, and the smallest pressure asks for every command. */
    @Test
    void eventsWithoutACommandStandAlone() {
        for (int index = 0; index < FULL + 1; index++) {
            untold.add(new Untold(untold.size() + 1, null, false));
        }
        assertEquals(FULL, due(false, FULL));
        untold.clear();
        singles(1);
        assertEquals(1, due(false, 1));
        scene(2);
        singles(1);
        assertEquals(3, due(false, 1));
    }

    private int due(boolean closed, int pressure) {
        return MemorySummaries.due(untold, closed, pressure);
    }

    /** Add commands of one event each. */
    private void singles(int count) {
        for (int index = 0; index < count; index++) {
            command(1);
        }
    }

    /** Add one command of several events. */
    private void command(int events) {
        add(events, false);
    }

    /** Add one command of several events, the first of which ends a scene. */
    private void scene(int events) {
        add(events, true);
    }

    private void add(int events, boolean scene) {
        UUID operation = UUID.randomUUID();
        for (int index = 0; index < events; index++) {
            untold.add(new Untold(untold.size() + 1, operation, scene && index == 0));
        }
    }
}
