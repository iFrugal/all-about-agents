package com.lazydevs.agents.eval.model;

import java.util.Map;

/**
 * The fixed result shape every scorer returns: a value in [0, 1], a label, a human-readable reason,
 * and metadata (judge model, prompt version, raw judge output, diffs). The value of a skipped or errored result means
 * nothing: check {@link #counted} and {@link #errored} before using or showing it.
 */
public record ScoreResult(double value, String label, String reason, Map<String, Object> metadata) {
    public static final String PASS = "pass";
    public static final String FAIL = "fail";
    public static final String SKIPPED = "skipped";
    public static final String ERROR = "error";

    public ScoreResult {
        if (Double.isNaN(value) || value < 0 || value > 1) {
            throw new IllegalArgumentException("score value must be in [0, 1], got " + value);
        }
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }

    public static ScoreResult pass(String reason) {
        return new ScoreResult(1, PASS, reason, Map.of());
    }

    public static ScoreResult fail(String reason) {
        return new ScoreResult(0, FAIL, reason, Map.of());
    }

    public static ScoreResult of(boolean ok, String reason) {
        return ok ? pass(reason) : fail(reason);
    }

    public static ScoreResult skipped(String reason) {
        return new ScoreResult(0, SKIPPED, reason, Map.of());
    }

    public static ScoreResult error(String reason) {
        return new ScoreResult(0, ERROR, reason, Map.of());
    }

    public ScoreResult withMetadata(Map<String, Object> extra) {
        java.util.HashMap<String, Object> m = new java.util.HashMap<>(metadata);
        m.putAll(extra);
        return new ScoreResult(value, label, reason, m);
    }

    public boolean passed() {
        return PASS.equals(label);
    }

    /** The scorer could not give a verdict: it failed, or its judge did. */
    public boolean errored() {
        return ERROR.equals(label);
    }

    public boolean counted() {
        return !SKIPPED.equals(label);
    }
}
