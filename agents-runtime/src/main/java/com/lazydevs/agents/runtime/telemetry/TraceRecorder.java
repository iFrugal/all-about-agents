package com.lazydevs.agents.runtime.telemetry;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.ModelInfo;
import com.lazydevs.agents.eval.model.SecurityEvent;
import com.lazydevs.agents.eval.model.Span;
import com.lazydevs.agents.eval.model.ToolCall;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.runtime.router.ModelRouter;
import tools.jackson.databind.JsonNode;

/**
 * Builds the same trace/v1 record the eval engine scores, while an agent runs. Production runs, eval runs and
 * imported traces therefore share one shape: any production trace can be scored or promoted into a dataset.
 */
public final class TraceRecorder {

    /** Id of the first span: the agent call itself, which every other span belongs to. */
    public static final String ROOT = "root";

    private final String agentVersion;
    private final String requestId;
    private final JsonNode input;
    private final Instant start = Instant.now();
    private final List<Span> spans = new ArrayList<>();
    private final List<SecurityEvent> events = new ArrayList<>();
    private Usage usage = Usage.ZERO;
    private ModelInfo model = ModelInfo.UNKNOWN;
    private int seq;

    /** @param input what the agent was asked, in the shape an eval case gives it, so that the trace can become a case */
    public TraceRecorder(String agentVersion, String requestId, JsonNode input) {
        this.input = input;
        this.agentVersion = agentVersion;
        this.requestId = requestId;
    }

    public synchronized void span(String type, String name, JsonNode input, JsonNode output, Instant s, Long tokens, Double c, String error) {
        spans.add(new Span("s" + (++seq), ROOT, type, name, input, output, s, Instant.now(), tokens, c, error));
    }

    /** Records one routed model call, with a span for every attempt so fallbacks are visible. */
    public synchronized void model(ModelRouter.Routed r, Instant s, JsonNode input) {
        for (ModelRouter.Attempt a : r.attempts()) {
            boolean answered = "ok".equals(a.outcome());
            spans.add(new Span("s" + (++seq), ROOT, Span.MODEL, "chat " + a.model(), answered ? input : null,
                    answered ? Json.text(r.reply().text() == null ? "" : r.reply().text()) : null, s, Instant.now(),
                    answered ? r.reply().usage().inputTokens() + r.reply().usage().outputTokens() : null,
                    answered ? cost(r.reply().usage()) : null, answered ? null : a.outcome() + ": " + a.error()));
        }
        usage = usage.plus(r.reply().usage());
        model = new ModelInfo(r.model(), r.reply().reportedModel() == null ? r.model() : r.reply().reportedModel(), r.reply().fingerprint());
    }

    /** Adds what a subagent spent, so this run's budget and usage include it. */
    public synchronized void addUsage(Usage u) {
        usage = usage.plus(u);
    }

    public synchronized void failedRoute(List<ModelRouter.Attempt> attempts, Instant s) {
        for (ModelRouter.Attempt a : attempts) {
            spans.add(new Span("s" + (++seq), ROOT, Span.MODEL, "chat " + a.model(), null, null, s, Instant.now(), null, null,
                    a.outcome() + ": " + a.error()));
        }
    }

    public synchronized void events(List<SecurityEvent> e) {
        events.addAll(e);
    }

    public synchronized Usage usage() {
        return usage;
    }

    /** A span's cost, null when not all of it is known. */
    private static Double cost(Usage u) {
        return u.costUnknown() ? null : (Double) u.costUsd();
    }

    public synchronized Trace build(String status, String error, JsonNode output, List<ToolCall> calls, JsonNode endState) {
        List<Span> all = new ArrayList<>();
        all.add(new Span(ROOT, null, Span.AGENT, "invoke_agent " + agentVersion, input, output, start, Instant.now(),
                usage.inputTokens() + usage.outputTokens(), cost(usage), error));
        all.addAll(spans);
        return new Trace(Trace.SCHEMA_VERSION, requestId, 1, agentVersion, status, error, output, calls, endState, model,
                usage, start, Instant.now(), all, List.copyOf(events));
    }
}
