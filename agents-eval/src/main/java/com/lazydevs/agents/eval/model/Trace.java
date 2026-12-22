package com.lazydevs.agents.eval.model;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import tools.jackson.databind.JsonNode;

/**
 * The neutral record of what the agent did on one case and trial. Scorers read traces, never agents.
 * Schema version is stored so the shape can evolve without breaking stored results.
 */
public record Trace(String schemaVersion, String caseId, int trial, String targetVersion, String status,
                    String error, JsonNode output, List<ToolCall> toolCalls, JsonNode endState,
                    ModelInfo model, Usage usage, Instant start, Instant end, List<Span> spans,
                    List<SecurityEvent> securityEvents) {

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
    }

    public boolean ok() {
        return OK.equals(status);
    }

    public long latencyMs() {
        return start == null || end == null ? 0 : Duration.between(start, end).toMillis();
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
