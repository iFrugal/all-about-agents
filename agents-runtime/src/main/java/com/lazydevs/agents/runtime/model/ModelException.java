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
    private final java.time.Duration retryAfter;

    public ModelException(Kind kind, String message) {
        this(kind, message, null);
    }

    /** {@code retryAfter}: how long the provider asked callers to wait (its Retry-After), or null. */
    public ModelException(Kind kind, String message, java.time.Duration retryAfter) {
        super(message);
        this.kind = kind;
        this.retryAfter = retryAfter;
    }

    public java.time.Duration retryAfter() {
        return retryAfter;
    }

    public Kind kind() {
        return kind;
    }

    /** True when trying the next model in the route may help. */
    public boolean fallbackAllowed() {
        return kind.retryable;
    }
}
