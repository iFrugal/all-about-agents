package com.lazydevs.agents.eval.model;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import tools.jackson.databind.JsonNode;

/**
 * The neutral record of what the agent did on one case and trial. Scorers read traces, never agents.
 * Schema version is stored so the shape can evolve without breaking stored results. {@code waitedMs} is the part of the
 * time between start and end that an eval's call spent waiting for rate limits; {@link #latencyMs} leaves it out.
 */
public record Trace(String schemaVersion, String caseId, int trial, String targetVersion, String status,
                    String error, JsonNode output, List<ToolCall> toolCalls, JsonNode endState,
                    ModelInfo model, Usage usage, Instant start, Instant end, List<Span> spans,
                    List<SecurityEvent> securityEvents, Long waitedMs) {

    public static final String SCHEMA_VERSION = "trace/v1";
    public static final String OK = "ok";
    public static final String ERROR = "error";
    public static final String TIMEOUT = "timeout";

    public Trace {
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        spans = spans == null ? List.of() : List.copyOf(spans);
        securityEvents = securityEvents == null ? List.of() : List.copyOf(securityEvents);
        model = model == null ? ModelInfo.UNKNOWN : model;
        usage = usage == null ? Usage.ZERO : usage;
        waitedMs = waitedMs == null ? 0 : waitedMs; // Traces from before it was recorded do not have it.
    }

    public Trace(String schemaVersion, String caseId, int trial, String targetVersion, String status, String error, JsonNode output,
                 List<ToolCall> toolCalls, JsonNode endState, ModelInfo model, Usage usage, Instant start, Instant end, List<Span> spans,
                 List<SecurityEvent> securityEvents) {
        this(schemaVersion, caseId, trial, targetVersion, status, error, output, toolCalls, endState, model, usage, start, end, spans, securityEvents, 0L);
    }

    /** This trace, with how much of its time was spent waiting for rate limits. */
    public Trace withWaited(Duration waited) {
        return new Trace(schemaVersion, caseId, trial, targetVersion, status, error, output, toolCalls, endState, model, usage, start, end, spans,
                securityEvents, waited.toMillis());
    }

    public boolean ok() {
        return OK.equals(status);
    }

    /** How long the agent took, without the time it waited for rate limits. */
    public long latencyMs() {
        return start == null || end == null ? 0 : Math.max(0, Duration.between(start, end).toMillis() - waitedMs);
    }

    public static Trace failure(String caseId, int trial, String targetVersion, String status, String error,
                                Instant start) {
        return failure(caseId, trial, targetVersion, status, error, start, Usage.ZERO);
    }

    /** @param usage what the failed calls used, as far as it is known */
    public static Trace failure(String caseId, int trial, String targetVersion, String status, String error,
                                Instant start, Usage usage) {
        return new Trace(SCHEMA_VERSION, caseId, trial, targetVersion, status, error, null, List.of(), null,
                ModelInfo.UNKNOWN, usage, start, Instant.now(), List.of(), List.of());
    }
}
