package org.rpgengine.inference;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Downloads of catalog models into the owner's model directory, done by a service outside the engine (P21.3-F.10, ADR
 * 0063). The engine passes only a catalog ID and the license ID the owner confirmed. It never learns an address or a path,
 * and nothing here has a place for one.
 */
public interface ModelDownloads {
    /** Whether the files of one model are in the directory, judged by names and sizes. */
    enum ModelState {
        /** Every file is there. */
        INSTALLED,
        /** Some of its files are missing. */
        INCOMPLETE,
        /** None of its files is there. */
        MISSING,
        /** Another file has the name of one of its files, so a download would be refused. */
        CONFLICT
    }

    /** Where a download stands. */
    enum JobState {
        RUNNING, COMPLETED, FAILED, CANCELLED
    }

    /**
     * One download, running or ended.
     *
     * @param id opaque name, different for each download
     * @param model catalog ID
     * @param state where it stands
     * @param receivedBytes bytes received so far, files that were already there included
     * @param totalBytes size of the whole model
     * @param error fixed code of the failure, exactly when {@code state} is {@code FAILED}
     */
    record Job(String id, String model, JobState state, long receivedBytes, long totalBytes, String error) {
        private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9._-]{0,63}");

        /** @throws IllegalArgumentException for a malformed name or code, or numbers that do not fit together */
        public Job {
            Objects.requireNonNull(state, "state");
            if (!named(id) || !named(model) || receivedBytes < 0 || receivedBytes > totalBytes
                    || (state == JobState.FAILED ? !named(error) : error != null)) {
                throw new IllegalArgumentException("inconsistent download");
            }
        }

        private static boolean named(String text) {
            return text != null && NAME.matcher(text).matches();
        }
    }

    /**
     * What the service knows now.
     *
     * @param models state of each model of its catalog, by catalog ID
     * @param freeBytes free space of the directory's disk, or null when it cannot be read
     * @param job the running download, else the last one since the service started, or null when there was none
     */
    record Status(Map<String, ModelState> models, Long freeBytes, Job job) {
        /** @throws IllegalArgumentException for a negative space */
        public Status {
            models = Map.copyOf(models);
            if (freeBytes != null && freeBytes < 0) {
                throw new IllegalArgumentException("inconsistent status");
            }
        }
    }

    /** Why a request changed nothing. */
    enum Refusal {
        /** The service's catalog has no such model. */
        UNKNOWN_MODEL,
        /** The model has another license than the one the owner confirmed. */
        LICENSE_CHANGED,
        /** Another download runs. */
        BUSY,
        /** Every file of the model is there. */
        INSTALLED,
        /** Another file has the name of one of the model's files. */
        FILE_CONFLICT,
        /** No download runs that could be cancelled. */
        NOT_RUNNING,
        /** The service gave no usable answer. The request may still have been accepted, which {@link #read} shows. */
        UNAVAILABLE
    }

    /**
     * Answer to a request: a download or the reason why there is none.
     *
     * @param job the download, or null when refused
     * @param refusal the reason, or null when accepted
     */
    record Outcome(Job job, Refusal refusal) {
        /** @throws IllegalArgumentException unless exactly one of the two is given */
        public Outcome {
            if ((job == null) == (refusal == null)) {
                throw new IllegalArgumentException("inconsistent outcome");
            }
        }

        /** @return the outcome of an accepted request */
        public static Outcome accepted(Job job) {
            return new Outcome(Objects.requireNonNull(job, "job"), null);
        }

        /** @return the outcome of a request that changed nothing */
        public static Outcome refused(Refusal refusal) {
            return new Outcome(null, Objects.requireNonNull(refusal, "refusal"));
        }
    }

    /**
     * Ask the service now; bounded by the time limit of the implementation.
     *
     * @return what it knows, or empty when it gave no usable answer
     */
    Optional<Status> read();

    /**
     * Start the download of one model. It returns when the service has accepted the request, not when the files are there.
     *
     * @param model catalog ID
     * @param license license ID that was shown to the owner and confirmed
     * @return the running download or the reason why none was started
     */
    Outcome start(String model, String license);

    /**
     * Ask the running download to stop. It ends shortly after; one that has already received every byte completes.
     *
     * @return the download that was asked to stop or the reason why there is none
     */
    Outcome cancel();
}
