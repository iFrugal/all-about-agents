package com.lazydevs.agents.eval.model;

import java.util.Map;

/**
 * Roll-up of an experiment: counts, pass rate with its 95% Wilson interval, per-scorer means, per-tag pass
 * rates, cost, latency, and the cases whose trials disagreed (flaky under repeat trials).
 */
public record Summary(int total, int passed, int failed, int errors, double passRate,
                      Map<String, Double> scorerMeans, Map<String, Double> tagPassRates,
                      double meanLatencyMs, double totalCostUsd, int securityEvents,
                      double passRateCiLow, double passRateCiHigh, java.util.List<String> flakyCases) {
}
