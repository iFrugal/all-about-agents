package com.lazydevs.agents.eval.run;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.ScoreResult;
import com.lazydevs.agents.eval.model.ScorerErrors;
import com.lazydevs.agents.eval.model.Summary;
import com.lazydevs.agents.eval.model.Usage;

/** Rolls scores up from scorer to case, to tag slice, to experiment. */
public final class Summaries {

    private Summaries() {}

    /** 95% Wilson score interval for a proportion; well behaved at small n and near 0 or 1. */
    public static double[] wilson(int successes, int n) {
        if (n == 0) {
            return new double[] {0, 0};
        }
        double z = 1.959964;
        double p = (double) successes / n;
        double denom = 1 + z * z / n;
        double centre = (p + z * z / (2.0 * n)) / denom;
        double half = z * Math.sqrt(p * (1 - p) / n + z * z / (4.0 * n * n)) / denom;
        return new double[] {Math.max(0, centre - half), Math.min(1, centre + half)};
    }

    public static Summary of(List<CaseResult> results) {
        int total = results.size();
        int passed = 0;
        int errors = 0;
        Map<String, double[]> scorer = new LinkedHashMap<>();
        Map<String, ScorerErrors> tried = new LinkedHashMap<>();
        Map<String, int[]> tags = new TreeMap<>();
        double latency = 0;
        Usage usage = Usage.ZERO;
        int security = 0;
        for (CaseResult r : results) {
            if (r.passed()) passed++;
            if (r.errored()) errors++;
            for (Map.Entry<String, ScoreResult> e : r.scores().entrySet()) {
                ScoreResult s = e.getValue();
                if (s == null || !s.counted()) {
                    continue;
                }
                ScorerErrors t = tried.getOrDefault(e.getKey(), new ScorerErrors(0, 0, null));
                tried.put(e.getKey(), new ScorerErrors(t.errors() + (s.errored() ? 1 : 0), t.runs() + 1,
                        t.example() == null && s.errored() ? s.reason() : t.example()));
                if (!s.errored()) {
                    double[] acc = scorer.computeIfAbsent(e.getKey(), k -> new double[2]);
                    acc[0] += s.value();
                    acc[1]++;
                }
            }
            for (String t : r.tags()) {
                int[] acc = tags.computeIfAbsent(t, k -> new int[2]);
                acc[1]++;
                if (r.passed()) acc[0]++;
            }
            latency += r.trace().latencyMs();
            usage = usage.plus(r.trace().usage());
            security += r.trace().securityEvents().size();
        }
        Map<String, Double> means = new LinkedHashMap<>();
        scorer.forEach((k, v) -> means.put(k, v[1] == 0 ? 0 : v[0] / v[1]));
        Map<String, Double> tagRates = new LinkedHashMap<>();
        tags.forEach((k, v) -> tagRates.put(k, (double) v[0] / v[1]));
        Map<String, int[]> perCase = new LinkedHashMap<>();
        for (CaseResult r : results) {
            int[] acc = perCase.computeIfAbsent(r.caseId(), k -> new int[2]);
            acc[1]++;
            if (r.passed()) acc[0]++;
        }
        List<String> flaky = new java.util.ArrayList<>();
        perCase.forEach((k, v) -> {
            if (v[0] > 0 && v[0] < v[1]) flaky.add(k);
        });
        Map<String, ScorerErrors> failed = new LinkedHashMap<>(tried);
        failed.values().removeIf(t -> t.errors() == 0);
        double[] ci = wilson(passed, total);
        return new Summary(total, passed, total - passed - errors, errors, total == 0 ? 0 : (double) passed / total,
                means, tagRates, total == 0 ? 0 : latency / total, usage.costUsd(), security, ci[0], ci[1], flaky, failed,
                usage.costUnknown());
    }
}
