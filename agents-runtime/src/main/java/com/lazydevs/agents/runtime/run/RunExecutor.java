package com.lazydevs.agents.runtime.run;

import java.util.function.Consumer;

import com.lazydevs.agents.runtime.agentic.Cancellation;

/**
 * Where long agentic runs execute. The built-in {@link InProcessRunExecutor} uses virtual threads in this process
 * (runs are lost on restart, and cancel only reaches runs on this node). A durable executor (Temporal, a queue)
 * implements the same interface so runs survive restarts and spread across nodes.
 */
public interface RunExecutor {

    /** Starts {@code work} for run {@code runId}; the work must check the cancellation it is given. */
    void submit(String runId, Consumer<Cancellation> work);

    /** Asks a running run to stop. Returns false when this executor is not running it. */
    boolean cancel(String runId);

    boolean isRunning(String runId);

    /** The runs this executor is running now, so their owner can report them alive. */
    default java.util.Set<String> running() {
        return java.util.Set.of();
    }
}
