package com.lazydevs.agents.eval.config;

import tools.jackson.databind.JsonNode;

/**
 * One scorer in an experiment. {@code weight} is its share of the case score, {@code gate} fails the
 * case outright when the scorer fails, {@code config} is the scorer's own settings.
 */
public record ScorerSpec(String name, String type, Double weight, Boolean gate, JsonNode config) {
    public String effectiveName() {
        return name == null || name.isBlank() ? type : name;
    }

    public double effectiveWeight() {
        return weight == null ? 1.0 : weight;
    }

    public boolean isGate() {
        return gate != null && gate;
    }
}
