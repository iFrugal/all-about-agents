package com.lazydevs.agents.runtime.agentic;

import java.util.concurrent.atomic.AtomicBoolean;

/** Lets a caller stop a run. The loop checks it before every model call and every tool call. */
public final class Cancellation {
    private final AtomicBoolean cancelled = new AtomicBoolean();

    public void cancel() {
        cancelled.set(true);
    }

    public boolean cancelled() {
        return cancelled.get();
    }
}
