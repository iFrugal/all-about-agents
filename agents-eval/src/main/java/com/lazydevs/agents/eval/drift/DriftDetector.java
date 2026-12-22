package com.lazydevs.agents.eval.drift;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.ExperimentResult;

/**
 * Compares a canary run with its stored baseline.
 *
 * <p>A move counts only when the pass rate changed by at least {@code minEffect} and Fisher's exact test says it is
 * unlikely to be run-to-run noise (p below {@code alpha}). The test is two-sided, so the {@link Verdict} says which way
 * it went, and only a drop is an alert. Detection is statistical: a small shift on a small canary can go unnoticed, so
 * canary size and trial count trade cost against sensitivity.
 */
public final class DriftDetector {

    public record Settings(double alpha, double minEffect) {
        public static final Settings DEFAULT = new Settings(0.05, 0.05);
    }

    public enum Verdict {
        /** No move beyond noise. */
        NONE,
        /** A significant drop. The only verdict that is an alert. */
        DROPPED,
        /** A significant rise. */
        IMPROVED
    }

    public record Report(Verdict verdict, double baselineRate, double currentRate, double pValue,
                         int baselineN, int currentN, Attribution.Result attribution,
                         RunComparison.Result comparison, Map<String, Double> scorerDeltas) {
        public boolean alert() {
            return verdict == Verdict.DROPPED;
        }

        public String headline() {
            String move = String.format("pass rate %.1f%% -> %.1f%% (p=%.4f, n=%d vs %d)",
                    baselineRate * 100, currentRate * 100, pValue, baselineN, currentN);
            return switch (verdict) {
                case NONE -> "No drift: " + move;
                case DROPPED -> "DRIFT down, " + attribution.label() + ": " + move;
                case IMPROVED -> "IMPROVED, " + attribution.label() + ": " + move;
            };
        }
    }

    private final Settings settings;

    public DriftDetector(Settings settings) {
        this.settings = settings;
    }

    public Report compare(ExperimentResult baseline, ExperimentResult current) {
        var bCases = RunComparison.byCase(baseline);
        var cCases = RunComparison.byCase(current);
        int bp = 0, bf = 0, cp = 0, cf = 0;
        for (String id : bCases.keySet()) {
            if (!cCases.containsKey(id)) {
                continue;
            }
            for (CaseResult r : bCases.get(id)) {
                if (r.passed()) bp++; else bf++;
            }
            for (CaseResult r : cCases.get(id)) {
                if (r.passed()) cp++; else cf++;
            }
        }
        double rb = bp + bf == 0 ? 0 : (double) bp / (bp + bf);
        double rc = cp + cf == 0 ? 0 : (double) cp / (cp + cf);
        double p = FisherExact.twoSided(bp, bf, cp, cf);
        boolean moved = Math.abs(rb - rc) >= settings.minEffect() && p < settings.alpha();
        Verdict verdict = !moved ? Verdict.NONE : rc < rb ? Verdict.DROPPED : Verdict.IMPROVED;
        Map<String, Double> deltas = new LinkedHashMap<>();
        baseline.summary().scorerMeans().forEach((k, v) -> {
            Double now = current.summary().scorerMeans().get(k);
            if (now != null) {
                deltas.put(k, now - v);
            }
        });
        return new Report(verdict, rb, rc, p, bp + bf, cp + cf,
                Attribution.attribute(baseline.stamp(), current.stamp()),
                RunComparison.compare(baseline, current), deltas);
    }

    public static List<String> flipped(Report r) {
        return r.comparison().regressions().stream().map(RunComparison.CaseDelta::caseId).toList();
    }
}
