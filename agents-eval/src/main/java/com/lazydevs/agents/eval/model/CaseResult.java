package com.lazydevs.agents.eval.model;

import java.util.List;
import java.util.Map;

/**
 * One case and trial after scoring. {@code outcome} separates an agent error from a failed score.
 */
public record CaseResult(String caseId, int trial, List<String> tags, String outcome, double weightedScore,
                         String gateFailed, Map<String, ScoreResult> scores, Trace trace) {
    public static final String PASS = "pass";
    public static final String FAIL = "fail";
    public static final String ERROR = "error";

    public CaseResult {
        tags = tags == null ? List.of() : List.copyOf(tags);
        scores = scores == null ? Map.of() : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(scores));
    }

    public boolean passed() {
        return PASS.equals(outcome);
    }
}
