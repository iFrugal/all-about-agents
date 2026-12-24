package com.lazydevs.agents.runtime.run;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import com.lazydevs.agents.runtime.agentic.Cancellation;

/** Runs each agentic run on its own virtual thread in this process. */
public final class InProcessRunExecutor implements RunExecutor {

    private final Map<String, Cancellation> running = new ConcurrentHashMap<>();

    @Override
    public void submit(String runId, Consumer<Cancellation> work) {
        Cancellation c = new Cancellation();
        if (running.putIfAbsent(runId, c) != null) throw new IllegalStateException("run " + runId + " is already running");
        Thread.ofVirtual().name("agent-" + runId).start(() -> {
            try {
                work.accept(c);
            } finally {
                running.remove(runId);
            }
        });
    }

    @Override
    public boolean cancel(String runId) {
        Cancellation c = running.get(runId);
        if (c == null) return false;
        c.cancel();
        return true;
    }

    @Override
    public java.util.Set<String> running() {
        return java.util.Set.copyOf(running.keySet());
    }

    @Override
    public boolean isRunning(String runId) {
        return running.containsKey(runId);
    }
}
