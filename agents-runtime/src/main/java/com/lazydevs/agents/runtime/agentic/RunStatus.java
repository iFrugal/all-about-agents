package com.lazydevs.agents.runtime.agentic;

import java.util.Locale;

/**
 * Where an agentic run is. {@link #RUNNING} and {@link #WAITING_APPROVAL} are live; the rest are how it ended.
 * Stored and sent over the API as {@link #value()}, the lower-case name, such as {@code waiting_approval}.
 */
public enum RunStatus {
    RUNNING, WAITING_APPROVAL, OK, STEP_LIMIT, BUDGET, CANCELLED, FAILED,
    /** The server running it stopped before it finished; it can be started again from its task. */
    INTERRUPTED;

    public String value() {
        return name().toLowerCase(Locale.ROOT);
    }

    public boolean finished() {
        return this != RUNNING && this != WAITING_APPROVAL;
    }

    public static RunStatus of(String value) {
        return valueOf(value.toUpperCase(Locale.ROOT));
    }
}
