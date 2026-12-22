package com.lazydevs.agents.eval.report;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import com.lazydevs.agents.eval.drift.RunComparison;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.model.ScoreResult;

/** Plain-text tables for the terminal and CI logs. */
public final class ConsoleReport {

    private ConsoleReport() {}

    public static String summary(ExperimentResult r) {
        var s = r.summary();
        StringBuilder b = new StringBuilder();
        b.append(String.format("%s  %s%n", r.id(), r.name()));
        b.append(String.format("  pass rate %s [95%% CI %s-%s]  (%d passed, %d failed, %d errors of %d runs; threshold %s)  %s%n",
                ReliabilityReport.pct(s.passRate()), ReliabilityReport.pct(s.passRateCiLow()), ReliabilityReport.pct(s.passRateCiHigh()),
                s.passed(), s.failed(), s.errors(), s.total(),
                ReliabilityReport.pct(r.experimentThreshold()), r.passed() ? "PASS" : "BELOW THRESHOLD"));
        for (Map.Entry<String, Double> e : s.scorerMeans().entrySet()) {
            b.append(String.format("  %-14s mean %.3f%n", e.getKey(), e.getValue()));
        }
        s.scorerErrors().forEach((k, v) -> b.append(String.format("  WARNING: scorer %s failed on %d of %d case runs, e.g. %s%n",
                k, v.errors(), v.runs(), Json.abbreviate(String.valueOf(v.example()).replace('\n', ' ')))));
        if (!s.tagPassRates().isEmpty()) {
            b.append("  slices: ");
            s.tagPassRates().forEach((k, v) -> b.append(k).append(' ').append(ReliabilityReport.pct(v)).append("  "));
            b.append('\n');
        }
        if (s.flakyCases() != null && !s.flakyCases().isEmpty()) {
            b.append("  flaky (trials disagree): ").append(s.flakyCases().size()).append(" cases ")
                    .append(Json.abbreviate(s.flakyCases().toString())).append('\n');
        }
        b.append(String.format("  agent %s | dataset %s | config %s | models %s%n", r.stamp().agentVersion(),
                r.stamp().datasetHash(), r.stamp().configHash(), r.stamp().observedModels()));
        return b.toString();
    }

    public static String results(ExperimentResult r, Predicate<CaseResult> filter) {
        StringBuilder b = new StringBuilder();
        List<String> scorers = r.results().isEmpty() ? List.of() : List.copyOf(r.results().get(0).scores().keySet());
        b.append(String.format("%-26s %-5s %-7s %-6s", "case", "trial", "outcome", "score"));
        scorers.forEach(s -> b.append(String.format(" %-10s", trim(s, 10))));
        b.append("  reason\n");
        for (CaseResult c : r.results()) {
            if (!filter.test(c)) {
                continue;
            }
            b.append(String.format("%-26s %-5d %-7s %-6s", trim(c.caseId(), 26), c.trial(), c.outcome(),
                    c.errored() ? "error" : String.format("%.2f", c.weightedScore())));
            String reason = c.trace().error() == null ? "" : c.trace().error();
            for (String s : scorers) {
                ScoreResult v = c.scores().get(s);
                b.append(String.format(" %-10s", v == null ? "-" : v.label()));
                if (reason.isEmpty() && v != null && v.counted() && !v.passed()) {
                    reason = s + ": " + v.reason();
                }
            }
            b.append("  ").append(Json.abbreviate(reason.replace('\n', ' '))).append('\n');
        }
        return b.toString();
    }

    public static String comparison(RunComparison.Result c) {
        StringBuilder b = new StringBuilder();
        b.append(String.format("%s -> %s: %d regressed, %d improved, %d unchanged, %d errored%n", c.baselineId(), c.currentId(),
                c.regressed(), c.improved(), c.same(), c.errored().size()));
        for (RunComparison.CaseDelta d : c.cases()) {
            if (d.change() == RunComparison.Change.SAME) {
                continue;
            }
            b.append(String.format("  %-9s %-26s %s -> %s  %s%n", d.change(), trim(d.caseId(), 26),
                    rate(d.baselineRate()), rate(d.currentRate()), Json.abbreviate(String.valueOf(why(d)))));
        }
        return b.toString();
    }

    private static String rate(Double r) {
        return r == null ? "error" : ReliabilityReport.pct(r);
    }

    private static String why(RunComparison.CaseDelta d) {
        boolean now = d.change() == RunComparison.Change.REGRESSED
                || d.change() == RunComparison.Change.ERRORED && d.currentRate() == null;
        return now ? d.currentReason() : d.baselineReason();
    }

    private static String trim(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n - 1) + "~";
    }
}
