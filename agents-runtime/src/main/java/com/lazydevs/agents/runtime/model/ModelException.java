package com.lazydevs.agents.runtime.model;

/** A failed model call, classified so the router knows whether another model may succeed. */
public class ModelException extends Exception {

    public enum Kind {
        RATE_LIMITED(true), TIMEOUT(true), UNAVAILABLE(true), INVALID_OUTPUT(true),
        BAD_REQUEST(false), AUTH(false), CONTENT_FILTERED(false), BUDGET(false);

        final boolean retryable;

        Kind(boolean retryable) {
            this.retryable = retryable;
        }
    }

    private final Kind kind;

    public ModelException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }

    /** True when trying the next model in the route may help. */
    public boolean fallbackAllowed() {
        return kind.retryable;
    }
}
