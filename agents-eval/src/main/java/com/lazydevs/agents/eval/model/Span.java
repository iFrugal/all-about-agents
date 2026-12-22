package com.lazydevs.agents.eval.model;

import java.time.Instant;

import tools.jackson.databind.JsonNode;

/** A step inside a trace. Types mirror OpenTelemetry GenAI operations. */
public record Span(String id, String parentId, String type, String name, JsonNode input, JsonNode output,
                   Instant start, Instant end, Long tokens, Double cost, String error) {
    public static final String MODEL = "model";
    public static final String TOOL = "tool";
    public static final String AGENT = "agent";
    public static final String RETRIEVAL = "retrieval";
    public static final String CUSTOM = "custom";
}
