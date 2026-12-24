package org.rpgengine.inference;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * What a backend says about one model when the owner checks a slot: it can serve the model now, it answered that it
 * cannot, or it did not answer. A ready verdict is about the backend and its own list of models; only a task proves
 * that the model runs.
 *
 * @param state the verdict
 * @param code fixed lowercase reason of the two failing states, never text of the backend; null when ready
 */
public record BackendCheck(State state, String code) {
    private static final Pattern CODE = Pattern.compile("[a-z][a-z0-9-]{0,63}");

    /** The verdict of a check. */
    public enum State {
        READY, FAILED, UNREACHABLE
    }

    /** @throws IllegalArgumentException for a missing or malformed code on a failing state, or a code on a ready one */
    public BackendCheck {
        Objects.requireNonNull(state, "state");
        if ((state == State.READY) != (code == null) || (code != null && !CODE.matcher(code).matches())) {
            throw new IllegalArgumentException("inconsistent backend check");
        }
    }

    /** @return the backend can serve the model now */
    public static BackendCheck ready() {
        return new BackendCheck(State.READY, null);
    }

    /**
     * @param code fixed reason
     * @return the backend answered and cannot serve the model
     */
    public static BackendCheck failed(String code) {
        return new BackendCheck(State.FAILED, code);
    }

    /**
     * @param code fixed reason
     * @return the backend gave no usable answer
     */
    public static BackendCheck unreachable(String code) {
        return new BackendCheck(State.UNREACHABLE, code);
    }
}
