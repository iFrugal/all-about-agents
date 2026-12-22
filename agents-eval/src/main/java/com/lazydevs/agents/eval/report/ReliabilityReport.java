package com.lazydevs.agents.eval.report;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.lazydevs.agents.eval.drift.DriftDetector;
import com.lazydevs.agents.eval.drift.RunComparison;
import com.lazydevs.agents.eval.gate.ReleaseGate;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.model.ScoreResult;
import com.lazydevs.agents.eval.model.SecurityEvent;

/**
 * A self-contained HTML reliability report for stakeholders: versions, scores, failing cases with reasons,
 * drift and attribution, security results and the gate verdict. No scripts, no external resources, and a
 * Content-Security-Policy that forbids both, so trace content cannot run in the reader's browser.
 */
public final class ReliabilityReport {

    private ReliabilityReport() {}

    public static String html(ExperimentResult r, DriftDetector.Report drift, ReleaseGate.Verdict gate) {
        StringBuilder h = new StringBuilder();
        h.append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\">")
                .append("<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; style-src 'unsafe-inline'\">")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
                .append("<title>Reliability report: ").append(Html.esc(r.name())).append("</title><style>")
                .append(CSS).append("</style></head><body><main>");
        h.append("<header><p class=\"eyebrow\">Reliability report</p><h1>").append(Html.esc(r.name())).append("</h1>")
                .append("<p class=\"meta\">").append(Html.esc(r.id())).append(" &middot; ").append(Html.esc(r.startedAt()))
                .append(" &middot; agent ").append(Html.esc(r.stamp().agentVersion())).append("</p></header>");

        if (gate != null) {
            h.append("<section class=\"verdict ").append(gate.pass() ? "ok" : "bad").append("\"><h2>")
                    .append(gate.pass() ? "Release gate: pass" : "Release gate: blocked").append("</h2><ul>");
            gate.reasons().forEach(x -> h.append("<li>").append(Html.esc(x)).append("</li>"));
            h.append("</ul></section>");
        }

        var s = r.summary();
        h.append("<section class=\"tiles\">")
                .append(tile("Pass rate", pct(s.passRate()), "95% CI " + pct(s.passRateCiLow()) + " to " + pct(s.passRateCiHigh())))
                .append(tile("Flaky cases", String.valueOf(s.flakyCases() == null ? 0 : s.flakyCases().size()), "trials disagree"))
                .append(tile("Errors", String.valueOf(s.errors()), "case runs without a verdict"))
                .append(tile("Trials per case", String.valueOf(r.trials()), "threshold " + pct(r.experimentThreshold())))
                .append(tile("Mean latency", String.format("%.0f ms", s.meanLatencyMs()), "per run"))
                .append(tile("Agent cost", com.lazydevs.agents.eval.model.Usage.cost(s.totalCostUsd(), s.costUnknown()), "all runs"))
                .append(tile("Security events", String.valueOf(s.securityEvents()), "guard decisions and signals"))
                .append("</section>");

        if (drift != null) {
            h.append("<section><h2>Drift against baseline</h2><p class=\"lead ").append(drift.alert() || drift.verdict() == DriftDetector.Verdict.INCONCLUSIVE ? "bad" : "ok").append("\">")
                    .append(Html.esc(drift.headline())).append("</p><p>Attribution: <strong>")
                    .append(Html.esc(drift.attribution().label())).append("</strong>. ")
                    .append(Html.esc(drift.attribution().summary())).append("</p>");
            List<RunComparison.CaseDelta> reg = drift.comparison().regressions();
            if (!reg.isEmpty()) {
                h.append("<table><thead><tr><th>Case that flipped</th><th>Baseline</th><th>Now</th><th>Why it fails now</th></tr></thead><tbody>");
                for (RunComparison.CaseDelta d : reg) {
                    h.append("<tr><td>").append(Html.esc(d.caseId())).append("</td><td>").append(pct(d.baselineRate()))
                            .append("</td><td>").append(pct(d.currentRate())).append("</td><td>").append(Html.esc(d.currentReason())).append("</td></tr>");
                }
                h.append("</tbody></table>");
            }
            h.append("</section>");
        }

        h.append("<section><h2>Scorers</h2><table><thead><tr><th>Scorer</th><th>Version</th><th>Mean score</th></tr></thead><tbody>");
        for (Map.Entry<String, Double> e : s.scorerMeans().entrySet()) {
            h.append("<tr><td>").append(Html.esc(e.getKey())).append("</td><td>").append(Html.esc(r.stamp().scorerVersions().get(e.getKey())))
                    .append("</td><td>").append(String.format("%.3f", e.getValue())).append("</td></tr>");
        }
        h.append("</tbody></table>");
        s.scorerErrors().forEach((k, v) -> h.append("<p class=\"lead bad\">The scorer ").append(Html.esc(k)).append(" failed on ")
                .append(v.errors()).append(" of ").append(v.runs()).append(" case runs, so those have no score from it. Example: ")
                .append(Html.esc(v.example())).append("</p>"));
        if (!s.tagPassRates().isEmpty()) {
            h.append("<h3>Pass rate by slice</h3><table><thead><tr><th>Tag</th><th>Pass rate</th></tr></thead><tbody>");
            s.tagPassRates().forEach((k, v) -> h.append("<tr><td>").append(Html.esc(k)).append("</td><td>").append(pct(v)).append("</td></tr>"));
            h.append("</tbody></table>");
        }
        h.append("</section>");

        List<CaseResult> failing = new ArrayList<>();
        for (CaseResult c : r.results()) {
            if (!c.passed()) {
                failing.add(c);
            }
        }
        h.append("<section><h2>Failing runs (").append(failing.size()).append(")</h2>");
        if (failing.isEmpty()) {
            h.append("<p>Every run passed.</p>");
        } else {
            h.append("<table><thead><tr><th>Case</th><th>Trial</th><th>Outcome</th><th>Reasons</th><th>Output</th></tr></thead><tbody>");
            for (CaseResult c : failing.subList(0, Math.min(200, failing.size()))) {
                StringBuilder reasons = new StringBuilder();
                if (c.trace().error() != null) {
                    reasons.append(c.trace().error());
                }
                for (Map.Entry<String, ScoreResult> e : c.scores().entrySet()) {
                    ScoreResult v = e.getValue();
                    if (v != null && v.counted() && !v.passed()) {
                        reasons.append(reasons.isEmpty() ? "" : "\n").append(e.getKey()).append(": ").append(v.reason());
                    }
                }
                h.append("<tr><td>").append(Html.esc(c.caseId())).append("</td><td>").append(c.trial()).append("</td><td>")
                        .append(Html.esc(c.outcome())).append("</td><td class=\"pre\">").append(Html.esc(reasons)).append("</td><td class=\"pre\">")
                        .append(Html.esc(Json.abbreviate(Json.asText(c.trace().output())))).append("</td></tr>");
            }
            h.append("</tbody></table>");
        }
        h.append("</section>");

        List<SecurityEvent> events = new ArrayList<>();
        r.results().forEach(c -> events.addAll(c.trace().securityEvents()));
        if (!events.isEmpty()) {
            h.append("<section><h2>Security events</h2><table><thead><tr><th>Type</th><th>Tool</th><th>Detail</th></tr></thead><tbody>");
            for (SecurityEvent e : events.subList(0, Math.min(100, events.size()))) {
                h.append("<tr><td>").append(Html.esc(e.type())).append("</td><td>").append(Html.esc(e.toolName())).append("</td><td>")
                        .append(Html.esc(e.detail())).append("</td></tr>");
            }
            h.append("</tbody></table></section>");
        }

        var st = r.stamp();
        h.append("<section><h2>Versions</h2><table><tbody>")
                .append(row("Platform", st.platformVersion())).append(row("Agent version", st.agentVersion()))
                .append(row("Dataset hash", st.datasetHash())).append(row("Config hash", st.configHash()))
                .append(row("Judge model", st.judgeModel())).append(row("Judge prompt", st.judgePromptVersion()))
                .append(row("Tool versions", st.toolVersions())).append(row("Models observed", st.observedModels()))
                .append("</tbody></table></section>");
        h.append("</main></body></html>");
        return h.toString();
    }

    private static String tile(String label, String value, String sub) {
        return "<div class=\"tile\"><p class=\"label\">" + Html.esc(label) + "</p><p class=\"value\">" + Html.esc(value)
                + "</p><p class=\"sub\">" + Html.esc(sub) + "</p></div>";
    }

    private static String row(String k, Object v) {
        return "<tr><th scope=\"row\">" + Html.esc(k) + "</th><td>" + Html.esc(v) + "</td></tr>";
    }

    static String pct(double v) {
        return String.format("%.1f%%", v * 100);
    }

    private static final String CSS = """
            :root{--fg:#1c1f23;--muted:#5d6670;--line:#e3e6ea;--bg:#fbfbfa;--ok:#1d7a46;--bad:#b42318;--card:#fff}
            *{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--fg);font:15px/1.5 system-ui,-apple-system,"Segoe UI",sans-serif}
            main{max-width:1080px;margin:0 auto;padding:40px 24px 80px}h1{font-size:28px;margin:4px 0}h2{font-size:18px;margin:32px 0 12px}
            h3{font-size:15px;margin:20px 0 8px}.eyebrow{text-transform:uppercase;letter-spacing:.08em;font-size:12px;color:var(--muted);margin:0}
            .meta{color:var(--muted);margin:0}.tiles{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));gap:12px;margin-top:24px}
            .tile{background:var(--card);border:1px solid var(--line);border-radius:10px;padding:14px}.tile p{margin:0}
            .label{font-size:12px;color:var(--muted)}.value{font-size:24px;font-weight:600;font-variant-numeric:tabular-nums}.sub{font-size:12px;color:var(--muted)}
            .verdict{border-radius:10px;padding:4px 18px;margin-top:24px;border:1px solid}.verdict.ok{border-color:var(--ok);background:#eef7f1}
            .verdict.bad{border-color:var(--bad);background:#fdf0ef}.lead.bad{color:var(--bad);font-weight:600}.lead.ok{color:var(--ok);font-weight:600}
            table{width:100%;border-collapse:collapse;background:var(--card);border:1px solid var(--line);border-radius:10px;overflow:hidden;font-size:13px}
            th,td{text-align:left;padding:8px 10px;border-bottom:1px solid var(--line);vertical-align:top}thead th{background:#f3f4f6;font-weight:600}
            td{font-variant-numeric:tabular-nums}.pre{white-space:pre-wrap;word-break:break-word;max-width:420px}
            """;
}
