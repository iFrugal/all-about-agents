package com.lazydevs.agents.runtime.agentic;

import com.lazydevs.agents.runtime.model.DeltaSink;

import tools.jackson.databind.JsonNode;

/**
 * Live view of an agentic run, for streaming it to a person. Every method has a no-op default. Arguments and
 * results passed here are what the guard let through; model text is a preview (see {@link DeltaSink}).
 */
public interface RunListener extends DeltaSink {

    /** A new loop step begins. */
    default void step(int step) {}

    @Override
    default void delta(String text) {}

    /** The model answered in this step (its text may be empty when it only calls tools). */
    default void modelDone(String model, int toolCalls) {}

    default void toolCall(String tool, JsonNode arguments) {}

    /** {@code decision} is the guard's decision for the call, such as allowed, denied or approval_denied. */
    default void toolResult(String tool, boolean ok, String decision) {}

    default void finished(RunStatus status, String answer) {}

    RunListener NONE = new RunListener() {};
}
