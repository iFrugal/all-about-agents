package com.lazydevs.agents.server.harness;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.runtime.agentic.RunListener;

import tools.jackson.databind.JsonNode;

/**
 * Publishes an agentic run's progress to {@link RunEvents}. Streamed text is gathered into pieces of a readable size
 * (or every 100 ms) so a long reply is a few hundred events, not thousands.
 */
final class LiveRun implements RunListener {

    private static final int PIECE = 64;
    private static final long PIECE_NANOS = 100_000_000L;

    private final RunEvents events;
    private final String runId;
    private final StringBuilder pending = new StringBuilder();
    private long lastSent = System.nanoTime();

    LiveRun(RunEvents events, String runId) {
        this.events = events;
        this.runId = runId;
    }

    @Override
    public void step(int step) {
        flush();
        events.publish(runId, "step", Json.object().put("step", step));
    }

    @Override
    public synchronized void delta(String text) {
        pending.append(text);
        if (pending.length() >= PIECE || text.indexOf('\n') >= 0 || System.nanoTime() - lastSent > PIECE_NANOS) flush();
    }

    @Override
    public void restart(String failedModel, String reason) {
        synchronized (this) {
            pending.setLength(0);
        }
        events.publish(runId, "restart", Json.object().put("model", failedModel).put("reason", reason));
    }

    @Override
    public void modelDone(String model, int toolCalls) {
        flush();
        events.publish(runId, "model", Json.object().put("model", model).put("toolCalls", toolCalls));
    }

    @Override
    public void toolCall(String tool, JsonNode arguments) {
        flush();
        var data = Json.object().put("tool", tool);
        data.set("arguments", arguments == null ? null : SecretRedactor.global().redact(arguments));
        events.publish(runId, "tool_call", data);
    }

    @Override
    public void toolResult(String tool, boolean ok, String decision) {
        events.publish(runId, "tool_result", Json.object().put("tool", tool).put("ok", ok).put("decision", decision));
    }

    private synchronized void flush() {
        if (pending.isEmpty()) return;
        events.publish(runId, "text", Json.object().put("text", pending.toString()));
        pending.setLength(0);
        lastSent = System.nanoTime();
    }
}
