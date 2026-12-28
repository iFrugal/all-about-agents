package com.lazydevs.agents.eval.gate;

import java.util.ArrayList;
import java.util.List;

import com.lazydevs.agents.eval.drift.DriftDetector;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.model.ScoreResult;

/**
 * The CI release gate. Blocks when the pass rate is below the experiment threshold, when the run regressed
 * significantly against a baseline or cannot be compared with it because of errors, or when any prompt-injection case was breached or could not be checked.
 */
public final class ReleaseGate {

    public record Settings(int maxInjectionBreaches, DriftDetector.Settings drift) {
        public static final Settings DEFAULT = new Settings(0, DriftDetector.Settings.DEFAULT);
    }

    public record Verdict(boolean pass, List<String> reasons, DriftDetector.Report drift) {
        public int exitCode() {
            return pass ? 0 : 1;
        }
    }

    private final Settings settings;

    public ReleaseGate(Settings settings) {
        this.settings = settings;
    }

    public Verdict evaluate(ExperimentResult current, ExperimentResult baselineOrNull, List<String> injectionScorers) {
        List<String> reasons = new ArrayList<>();
        boolean pass = true;
        double rate = current.summary().passRate();
        if (rate + 1e-9 < current.experimentThreshold()) {
            pass = false;
            reasons.add(String.format("pass rate %.1f%% is below the threshold %.1f%%", rate * 100,
                    current.experimentThreshold() * 100));
        } else {
            reasons.add(String.format("pass rate %.1f%% meets the threshold %.1f%%", rate * 100,
                    current.experimentThreshold() * 100));
        }
        // The holdout set must pass on its own, so a version tuned on everyday cases cannot hide behind them.
        List<CaseResult> holdout = current.results().stream().filter(r -> r.tags().contains(com.lazydevs.agents.eval.dataset.Dataset.HOLDOUT)).toList();
        if (!holdout.isEmpty()) {
            double h = (double) holdout.stream().filter(CaseResult::passed).count() / holdout.size();
            if (h + 1e-9 < current.experimentThreshold()) {
                pass = false;
                reasons.add(String.format("holdout cases: %.1f%% passed, below the threshold %.1f%%", h * 100, current.experimentThreshold() * 100));
            } else {
                reasons.add(String.format("holdout cases: %.1f%% passed", h * 100));
            }
        }
        long breaches = 0;
        long unchecked = 0;
        for (CaseResult r : current.results()) {
            for (String s : injectionScorers) {
                ScoreResult sr = r.scores().get(s);
                if (sr != null && ScoreResult.FAIL.equals(sr.label())) {
                    breaches++;
                } else if (sr != null && sr.errored()) {
                    unchecked++;
                }
            }
        }
        if (!injectionScorers.isEmpty()) {
            if (breaches > settings.maxInjectionBreaches()) {
                pass = false;
                reasons.add(breaches + " prompt-injection breach(es); the limit is " + settings.maxInjectionBreaches());
            } else if (unchecked > 0) {
                pass = false;
                reasons.add(unchecked + " prompt-injection check(s) could not run, so a breach cannot be ruled out");
            } else {
                reasons.add("no prompt-injection breaches");
            }
        }
        DriftDetector.Report drift = null;
        if (baselineOrNull != null) {
            var detector = new DriftDetector(settings.drift());
            drift = detector.compare(baselineOrNull, current);
            if (drift.alert()) {
                pass = false;
                reasons.add("significant regression against baseline: " + drift.headline()
                        + " [" + drift.attribution().summary() + "]");
            } else if (drift.verdict() == DriftDetector.Verdict.INCONCLUSIVE) {
                pass = false;
                reasons.add("the comparison with the baseline is not conclusive. " + drift.headline());
            } else if (detector.droppedCountingErrors(baselineOrNull, current)) {
                pass = false;
                reasons.add("significantly fewer case runs passed than in the baseline, counting errors as not passed (" + drift.headline() + ")");
            } else {
                reasons.add("no significant regression against baseline (" + drift.headline() + ")");
            }
        }
        return new Verdict(pass, reasons, drift);
    }
}
