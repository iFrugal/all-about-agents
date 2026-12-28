package com.lazydevs.agents.runtime.model;

/**
 * Receives a model's reply as it is generated. Text sent here is a preview: the final, sanitized reply replaces it,
 * so a consumer must show deltas as plain text (never render links, images or HTML from them).
 */
public interface DeltaSink {

    /** More text of the current reply. */
    void delta(String text);

    /**
     * {@code failedModel} failed mid-reply: drop the text so far. The next attempt, on another model or later on the same
     * one, sends its text from the start.
     */
    default void restart(String failedModel, String reason) {}

    DeltaSink NONE = t -> {};
}
