package com.lazydevs.agents.eval.model;

import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;

/**
 * One test case: an input for the agent and zero or more typed expectations.
 * An expectation is the ground truth for one scorer, keyed by the scorer's name (or its type).
 */
public record EvalCase(String id, JsonNode input, Map<String, JsonNode> expectations, List<String> tags) {
    public EvalCase {
        expectations = expectations == null ? Map.of() : Map.copyOf(expectations);
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    public JsonNode expectation(String scorerName, String scorerType) {
        JsonNode e = expectations.get(scorerName);
        return e != null ? e : expectations.get(scorerType);
    }
}
