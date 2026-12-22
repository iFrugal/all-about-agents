package com.lazydevs.agents.eval.drift;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.ExperimentResult;

/** Case-by-case comparison of two runs: which cases regressed, improved or stayed the same, and why. */
public final class RunComparison {

    public enum Change { REGRESSED, IMPROVED, SAME, NEW, REMOVED }

    public record CaseDelta(String caseId, Change change, double baselineRate, double currentRate,
                            String baselineReason, String currentReason) {}

    public record Result(String baselineId, String currentId, List<CaseDelta> cases, int regressed, int improved,
                         int same) {
        public List<CaseDelta> regressions() {
            return cases.stream().filter(c -> c.change() == Change.REGRESSED).toList();
        }

        public List<CaseDelta> improvements() {
            return cases.stream().filter(c -> c.change() == Change.IMPROVED).toList();
        }
    }

    private RunComparison() {}

    public static Result compare(ExperimentResult baseline, ExperimentResult current) {
        Map<String, List<CaseResult>> b = byCase(baseline);
        Map<String, List<CaseResult>> c = byCase(current);
        Set<String> ids = new LinkedHashSet<>(b.keySet());
        ids.addAll(c.keySet());
        List<CaseDelta> out = new ArrayList<>();
        int reg = 0;
        int imp = 0;
        int same = 0;
        for (String id : ids) {
            List<CaseResult> br = b.get(id);
            List<CaseResult> cr = c.get(id);
            if (br == null) {
                out.add(new CaseDelta(id, Change.NEW, 0, rate(cr), null, reason(cr)));
                continue;
            }
            if (cr == null) {
                out.add(new CaseDelta(id, Change.REMOVED, rate(br), 0, reason(br), null));
                continue;
            }
            double rb = rate(br);
            double rc = rate(cr);
            Change ch;
            // A case changes when its majority outcome flips, or its pass rate moves by half or more.
            boolean bPass = rb >= 0.5;
            boolean cPass = rc >= 0.5;
            if ((bPass && !cPass) || rb - rc >= 0.5) {
                ch = Change.REGRESSED;
                reg++;
            } else if ((!bPass && cPass) || rc - rb >= 0.5) {
                ch = Change.IMPROVED;
                imp++;
            } else {
                ch = Change.SAME;
                same++;
            }
            out.add(new CaseDelta(id, ch, rb, rc, reason(br), reason(cr)));
        }
        return new Result(baseline.id(), current.id(), out, reg, imp, same);
    }

    static Map<String, List<CaseResult>> byCase(ExperimentResult r) {
        Map<String, List<CaseResult>> m = new LinkedHashMap<>();
        for (CaseResult cr : r.results()) {
            m.computeIfAbsent(cr.caseId(), k -> new ArrayList<>()).add(cr);
        }
        return m;
    }

    static double rate(List<CaseResult> rs) {
        return rs.isEmpty() ? 0 : (double) rs.stream().filter(CaseResult::passed).count() / rs.size();
    }

    /** The first failing scorer's reason from a failing trial, or the error. */
    static String reason(List<CaseResult> rs) {
        for (CaseResult r : rs) {
            if (!r.passed()) {
                if (r.trace() != null && r.trace().error() != null) {
                    return r.outcome() + ": " + r.trace().error();
                }
                return r.scores().entrySet().stream()
                        .filter(e -> e.getValue() != null && !e.getValue().passed() && e.getValue().counted())
                        .map(e -> e.getKey() + ": " + e.getValue().reason())
                        .findFirst().orElse(r.outcome());
            }
        }
        return "pass";
    }
}
