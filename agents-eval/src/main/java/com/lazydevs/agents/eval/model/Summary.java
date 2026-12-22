package com.lazydevs.agents.eval.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Roll-up of an experiment: counts, pass rate with its 95% Wilson interval, per-scorer means, per-tag pass
 * rates, cost, latency, and the cases whose trials disagreed (flaky under repeat trials).
 *
 * <p>{@code errors} counts case runs without a verdict. {@code scorerErrors} says how often each scorer that failed
 * did so; an advisory scorer can fail on every case without one of them being an error. It is empty for results stored
 * before it was recorded.
 *
 * <p>{@code costUnknown} says that {@code totalCostUsd} leaves out calls whose price is not known, see {@link Usage}.
 */
public record Summary(int total, int passed, int failed, int errors, double passRate,
                      Map<String, Double> scorerMeans, Map<String, Double> tagPassRates,
                      double meanLatencyMs, double totalCostUsd, int securityEvents,
                      double passRateCiLow, double passRateCiHigh, java.util.List<String> flakyCases,
                      Map<String, ScorerErrors> scorerErrors, Boolean costUnknown) {
    public Summary {
        costUnknown = costUnknown == null ? totalCostUsd == 0 && total > 0 : costUnknown;
        scorerErrors = scorerErrors == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(scorerErrors));
    }

    /** Scorer failures over all scorers and case runs. A method, so it is not written to stored results. */
    public int scorerErrorCount() {
        return scorerErrors.values().stream().mapToInt(ScorerErrors::errors).sum();
    }
}
