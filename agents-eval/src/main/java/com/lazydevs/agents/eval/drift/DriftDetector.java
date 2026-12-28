package com.lazydevs.agents.eval.drift;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.run.Summaries;

/**
 * Compares a canary run with its stored baseline, on the cases both of them have.
 *
 * <p>A move counts only when the pass rate changed by at least {@code minEffect} and Fisher's exact test says it is
 * unlikely to be run-to-run noise (p below {@code alpha}). The test is two-sided, so the {@link Verdict} says which way
 * it went, and only a drop is an alert. Detection is statistical: a small shift on a small canary can go unnoticed, so
 * canary size and trial count trade cost against sensitivity.
 *
 * <p>A case run that errored has no verdict, so it is neither right nor wrong: it is left out of the test and counted.
 * When more than {@code maxErrorShare} of the case runs on either side errored, or nothing is left to compare, what
 * remains no longer stands for the whole suite and the verdict is {@link Verdict#INCONCLUSIVE}.
 */
public final class DriftDetector {

    /** @param maxErrorShare the largest share of case runs that may have errored on either side, 0.2 by default */
    public record Settings(double alpha, double minEffect, double maxErrorShare) {
        public static final Settings DEFAULT = new Settings(0.05, 0.05);

        public Settings(double alpha, double minEffect) {
            this(alpha, minEffect, 0.2);
        }
    }

    public enum Verdict {
        /** No move beyond noise. */
        NONE,
        /** A significant drop. The only verdict that is an alert. */
        DROPPED,
        /** A significant rise. */
        IMPROVED,
        /** Too many case runs errored to tell. */
        INCONCLUSIVE
    }

    /**
     * {@code baselineN} and {@code currentN} count the case runs that were compared; {@code baselineErrors} and
     * {@code currentErrors} the ones left out because they errored. {@code problem} says why a check is inconclusive.
     */
    public record Report(Verdict verdict, String problem, double baselineRate, double currentRate, double pValue,
                         int baselineN, int currentN, int baselineErrors, int currentErrors, Attribution.Result attribution,
                         RunComparison.Result comparison, Map<String, Double> scorerDeltas) {
        public boolean alert() {
            return verdict == Verdict.DROPPED;
        }

        public String headline() {
            String move = String.format("pass rate %.1f%% -> %.1f%% (p=%.4f, n=%d vs %d)",
                    baselineRate * 100, currentRate * 100, pValue, baselineN, currentN);
            if (baselineErrors + currentErrors > 0) {
                move += String.format("; errored and left out: %d before, %d now", baselineErrors, currentErrors);
            }
            return switch (verdict) {
                case NONE -> "No drift: " + move;
                case DROPPED -> "DRIFT down, " + attribution.label() + ": " + move;
                case IMPROVED -> "IMPROVED, " + attribution.label() + ": " + move;
                case INCONCLUSIVE -> "Could not check: " + problem;
            };
        }
    }

    /** Case runs of one side, over the shared cases. */
    private record Counts(int passed, int failed, int errors) {
        static Counts of(Map<String, List<CaseResult>> side, Set<String> ids) {
            int p = 0, f = 0, e = 0;
            for (String id : ids) {
                for (CaseResult r : side.get(id)) {
                    if (r.passed()) p++;
                    else if (r.errored()) e++;
                    else f++;
                }
            }
            return new Counts(p, f, e);
        }

        int compared() {
            return passed + failed;
        }

        int all() {
            return passed + failed + errors;
        }

        double rate() {
            return compared() == 0 ? 0 : (double) passed / compared();
        }

        Counts errorsAsFailures() {
            return new Counts(passed, failed + errors, 0);
        }
    }

    private final Settings settings;

    public DriftDetector(Settings settings) {
        this.settings = settings;
    }

    public Report compare(ExperimentResult baseline, ExperimentResult current) {
        Counts b = counts(baseline, current, true);
        Counts c = counts(baseline, current, false);
        String problem = problem(b, c);
        Verdict verdict = problem != null ? Verdict.INCONCLUSIVE : !moved(b, c) ? Verdict.NONE
                : c.rate() < b.rate() ? Verdict.DROPPED : Verdict.IMPROVED;
        Map<String, Double> deltas = new LinkedHashMap<>();
        Map<String, Double> means = scorerMeans(current, baseline);
        scorerMeans(baseline, current).forEach((k, v) -> {
            Double now = means.get(k);
            if (now != null) {
                deltas.put(k, now - v);
            }
        });
        return new Report(verdict, problem, b.rate(), c.rate(), p(b, c), b.compared(), c.compared(), b.errors(), c.errors(),
                Attribution.attribute(baseline.stamp(), current.stamp()),
                RunComparison.compare(baseline, current), deltas);
    }

    /**
     * Whether significantly fewer case runs passed when one that errored counts as not passed. A gate asks this as well,
     * so that leaving errors out of {@link #compare} never lets a run through that would have been blocked.
     */
    public boolean droppedCountingErrors(ExperimentResult baseline, ExperimentResult current) {
        Counts b = counts(baseline, current, true).errorsAsFailures();
        Counts c = counts(baseline, current, false).errorsAsFailures();
        return moved(b, c) && c.rate() < b.rate();
    }

    /** The mean of each scorer over the cases that {@code other} has too: a gate run also has the holdout cases. */
    private static Map<String, Double> scorerMeans(ExperimentResult r, ExperimentResult other) {
        Set<String> ids = RunComparison.byCase(other).keySet();
        List<CaseResult> shared = r.results().stream().filter(c -> ids.contains(c.caseId())).toList();
        return shared.size() == r.results().size() ? r.summary().scorerMeans() : Summaries.of(shared).scorerMeans();
    }

    private static Counts counts(ExperimentResult baseline, ExperimentResult current, boolean ofBaseline) {
        var b = RunComparison.byCase(baseline);
        var c = RunComparison.byCase(current);
        Set<String> shared = new LinkedHashSet<>(b.keySet());
        shared.retainAll(c.keySet());
        return Counts.of(ofBaseline ? b : c, shared);
    }

    private boolean moved(Counts b, Counts c) {
        return Math.abs(b.rate() - c.rate()) >= settings.minEffect() && p(b, c) < settings.alpha();
    }

    private static double p(Counts b, Counts c) {
        return FisherExact.twoSided(b.passed(), b.failed(), c.passed(), c.failed());
    }

    /** Why these two sides cannot be compared, or null when they can. */
    private String problem(Counts b, Counts c) {
        if (b.all() == 0 || c.all() == 0) {
            return "the two runs have no case in common";
        }
        List<String> sides = new ArrayList<>();
        if (tooManyErrors(b)) sides.add(b.errors() + " of " + b.all() + " case runs errored before");
        if (tooManyErrors(c)) sides.add(c.errors() + " of " + c.all() + " case runs errored now");
        return sides.isEmpty() ? null : String.join(" and ", sides)
                + String.format(", and at most %.0f%% may. Among the rest, the pass rate went from %.1f%% to %.1f%%.",
                        settings.maxErrorShare() * 100, b.rate() * 100, c.rate() * 100);
    }

    private boolean tooManyErrors(Counts s) {
        return s.compared() == 0 || s.errors() > settings.maxErrorShare() * s.all() + 1e-9;
    }

    public static List<String> flipped(Report r) {
        return r.comparison().regressions().stream().map(RunComparison.CaseDelta::caseId).toList();
    }
}
