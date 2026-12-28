package com.lazydevs.agents.eval.model;

import java.util.List;
import java.util.Map;

/**
 * One case and trial after scoring. {@code outcome} separates a failed score from an error, which is no verdict at all:
 * the agent failed or timed out, or a scorer that counts could not check the answer. The {@code weightedScore} of an error
 * covers only the scorers that did give a verdict, and is 0 when none did: show the error, not the number.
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

    /** No verdict: the agent or a scorer that counts failed to do its part. */
    public boolean errored() {
        return ERROR.equals(outcome);
    }

    public boolean passed() {
        return PASS.equals(outcome);
    }
}
