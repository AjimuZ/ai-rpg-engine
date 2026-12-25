package org.rpgengine.inference.claude;

/**
 * Failure of one exchange with the runtime, carrying only a fixed diagnostic code (for example
 * {@code connection-lost}). Received text and paths are never attached, because they can hold account data or task
 * context.
 */
final class SupervisorException extends Exception {
    private static final long serialVersionUID = 1L;

    /** @param code fixed lowercase code */
    SupervisorException(String code) {
        super(code);
    }

    /** @return the fixed code */
    String code() {
        return getMessage();
    }
}
