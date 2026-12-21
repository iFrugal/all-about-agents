package dev.agentrel.core.model;

import java.util.Map;

/** Roll-up of an experiment: counts, pass rate, per-scorer means, per-tag pass rates, cost and latency. */
public record Summary(int total, int passed, int failed, int errors, double passRate,
                      Map<String, Double> scorerMeans, Map<String, Double> tagPassRates,
                      double meanLatencyMs, double totalCostUsd, int securityEvents) {
}
