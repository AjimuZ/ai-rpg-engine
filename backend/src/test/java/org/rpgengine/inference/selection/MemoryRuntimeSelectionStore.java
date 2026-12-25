package org.rpgengine.inference.selection;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** In-memory {@link RuntimeSelectionStore} for tests without a database; {@link #failure} scripts a storage failure. */
public final class MemoryRuntimeSelectionStore implements RuntimeSelectionStore {
    /** Every recorded change, oldest first. */
    public final List<Change> changes = new ArrayList<>();
    /** Number of saves that succeeded. */
    public int saves;
    /** Thrown by the next saves while not null. */
    public RuntimeException failure;
    private Selection selection;

    /** Start without a record. */
    public MemoryRuntimeSelectionStore() {
    }

    @Override
    public synchronized Optional<Selection> current() {
        return Optional.ofNullable(selection);
    }

    @Override
    public synchronized void save(Selection next, Change change) {
        if (failure != null) {
            throw failure;
        }
        selection = next;
        saves++;
        if (change != null) {
            changes.add(change);
        }
    }

    @Override
    public synchronized Optional<Change> lastChange() {
        return changes.isEmpty() ? Optional.empty() : Optional.of(changes.getLast());
    }
}
