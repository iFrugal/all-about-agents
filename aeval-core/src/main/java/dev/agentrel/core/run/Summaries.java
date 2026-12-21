package dev.agentrel.core.run;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import dev.agentrel.core.model.CaseResult;
import dev.agentrel.core.model.ScoreResult;
import dev.agentrel.core.model.Summary;

/** Rolls scores up from scorer to case, to tag slice, to experiment. */
public final class Summaries {

    private Summaries() {}

    public static Summary of(List<CaseResult> results) {
        int total = results.size();
        int passed = 0;
        int errors = 0;
        Map<String, double[]> scorer = new LinkedHashMap<>();
        Map<String, int[]> tags = new TreeMap<>();
        double latency = 0;
        double cost = 0;
        int security = 0;
        for (CaseResult r : results) {
            if (r.passed()) passed++;
            if (CaseResult.ERROR.equals(r.outcome())) errors++;
            for (Map.Entry<String, ScoreResult> e : r.scores().entrySet()) {
                if (e.getValue() != null && e.getValue().counted() && !ScoreResult.ERROR.equals(e.getValue().label())) {
                    double[] acc = scorer.computeIfAbsent(e.getKey(), k -> new double[2]);
                    acc[0] += e.getValue().value();
                    acc[1]++;
                }
            }
            for (String t : r.tags()) {
                int[] acc = tags.computeIfAbsent(t, k -> new int[2]);
                acc[1]++;
                if (r.passed()) acc[0]++;
            }
            latency += r.trace().latencyMs();
            cost += r.trace().usage().costUsd();
            security += r.trace().securityEvents().size();
        }
        Map<String, Double> means = new LinkedHashMap<>();
        scorer.forEach((k, v) -> means.put(k, v[1] == 0 ? 0 : v[0] / v[1]));
        Map<String, Double> tagRates = new LinkedHashMap<>();
        tags.forEach((k, v) -> tagRates.put(k, (double) v[0] / v[1]));
        return new Summary(total, passed, total - passed - errors, errors, total == 0 ? 0 : (double) passed / total,
                means, tagRates, total == 0 ? 0 : latency / total, cost, security);
    }
}
