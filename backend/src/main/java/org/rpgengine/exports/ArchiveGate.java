package org.rpgengine.exports;

import java.util.concurrent.Semaphore;

import org.springframework.stereotype.Component;

/**
 * Let one archive operation run at a time (P16.2-D): an upload with its check, an import or the making of an export.
 * Each can hold a whole archive and its expansion in memory, so their number, not their duration, is the bound.
 * Nobody waits: a second request is refused at once and can be repeated. The permit ends when the bytes are made, so
 * sending a finished download does not hold it.
 */
@Component
class ArchiveGate {
    private final Semaphore permit = new Semaphore(1);

    /** Start with the single permit free. */
    ArchiveGate() {
    }

    /**
     * Run one archive operation, or refuse it. Not reentrant: work must not call this method again.
     *
     * @param work the whole operation, the reading of its input included
     * @return the result of the work
     * @throws Busy when another archive operation is running; the work has not started
     * @throws E whatever the work throws; the permit is returned first
     */
    <T, E extends Exception> T exclusively(Work<T, E> work) throws E {
        if (!permit.tryAcquire()) {
            throw new Busy();
        }
        try {
            return work.run();
        } finally {
            permit.release();
        }
    }

    /** One archive operation. */
    @FunctionalInterface
    interface Work<T, E extends Exception> {
        /** @return the result of the operation */
        T run() throws E;
    }

    /** Another archive operation is running; nothing was read or written. */
    static final class Busy extends RuntimeException {
        private static final long serialVersionUID = 1L;

        /** Construct a fixed refusal without request details. */
        Busy() {
            super("another archive operation is running");
        }
    }
}
