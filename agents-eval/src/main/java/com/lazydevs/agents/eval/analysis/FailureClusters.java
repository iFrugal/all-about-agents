package com.lazydevs.agents.eval.analysis;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.ScoreResult;
import com.lazydevs.agents.eval.model.Trace;

/**
 * Groups the failed cases of a run so a person reads a handful of failure kinds instead of every case. Deterministic
 * and offline: cases are first split by how they failed (the run error, the scorers that gave no verdict, or the scorers
 * that failed), so a case that could not be checked never sits with wrong answers. Advisory scorers are left out, because
 * they do not decide the outcome. Then, within
 * that, joined when the words of their failure reasons overlap enough (Jaccard similarity of the reason words, with
 * numbers, ids and quoted values removed). No model is called.
 */
public final class FailureClusters {

    /** One kind of failure. {@code scorers} are those that failed, or that gave no verdict when the case could not be checked; {@code reason} is a representative reason; {@code words} are the words most cases share. */
    public record Cluster(String label, int size, List<String> scorers, String status, String reason, List<String> words, List<String> cases) {}

    private static final Pattern NOISE = Pattern.compile("\"[^\"]*\"|'[^']*'|\\b[\\w.-]*\\d[\\w.-]*\\b|[^a-z ]");
    private static final Set<String> STOP = Set.of("the", "a", "an", "and", "or", "of", "to", "in", "is", "was", "be", "it", "its", "for", "on", "at",
            "by", "with", "not", "no", "does", "did", "but", "that", "this", "as", "are", "has", "have", "from", "than", "which");

    private final double similarity;

    /** @param similarity how alike two reasons must be (0 to 1) to share a cluster; 0.5 is a good start */
    public FailureClusters(double similarity) {
        if (similarity < 0 || similarity > 1) throw new IllegalArgumentException("similarity must be between 0 and 1");
        this.similarity = similarity;
    }

    public List<Cluster> of(List<CaseResult> results) {
        Map<String, List<CaseResult>> bySignature = new LinkedHashMap<>();
        for (CaseResult r : results) {
            if (CaseResult.PASS.equals(r.outcome())) continue;
            bySignature.computeIfAbsent(signature(r), k -> new ArrayList<>()).add(r);
        }
        List<Cluster> out = new ArrayList<>();
        for (List<CaseResult> group : bySignature.values()) {
            for (List<CaseResult> members : byReason(group)) {
                out.add(cluster(members));
            }
        }
        out.sort(Comparator.comparingInt(Cluster::size).reversed().thenComparing(Cluster::label));
        return out;
    }

    /** How the case failed: a run error, the scorers that gave no verdict, or the scorers that failed. */
    static String signature(CaseResult r) {
        if (!Trace.OK.equals(r.trace().status())) return "status:" + r.trace().status();
        return (r.errored() ? "unchecked:" : "scorers:") + String.join(",", failedScorers(r));
    }

    /** The scorers behind the outcome: those that gave no verdict for an errored case, else those that failed it. */
    static List<String> failedScorers(CaseResult r) {
        String label = r.errored() ? ScoreResult.ERROR : ScoreResult.FAIL;
        List<String> names = new ArrayList<>();
        r.scores().forEach((name, s) -> {
            if (label.equals(s.label()) && !Boolean.TRUE.equals(s.metadata().get("advisory"))) names.add(name);
        });
        names.sort(null);
        return names;
    }

    static String reasonText(CaseResult r) {
        if (!Trace.OK.equals(r.trace().status())) return r.trace().error() == null ? r.trace().status() : r.trace().error();
        StringBuilder b = new StringBuilder();
        for (String name : failedScorers(r)) {
            String reason = r.scores().get(name).reason();
            if (reason != null) b.append(reason).append(' ');
        }
        return b.toString().strip();
    }

    static Set<String> words(String text) {
        Set<String> out = new TreeSet<>();
        String clean = NOISE.matcher(text.toLowerCase(Locale.ROOT)).replaceAll(" ");
        for (String w : clean.split("\\s+")) {
            if (w.length() > 2 && !STOP.contains(w)) out.add(w);
        }
        return out;
    }

    static double jaccard(Set<String> a, Set<String> b) {
        if (a.isEmpty() && b.isEmpty()) return 1;
        Set<String> both = new HashSet<>(a);
        both.retainAll(b);
        Set<String> any = new HashSet<>(a);
        any.addAll(b);
        return (double) both.size() / any.size();
    }

    /** Single-link grouping by reason words: a case joins the first group with a member alike enough. */
    private List<List<CaseResult>> byReason(List<CaseResult> group) {
        List<List<CaseResult>> groups = new ArrayList<>();
        List<List<Set<String>>> groupWords = new ArrayList<>();
        for (CaseResult r : group) {
            Set<String> w = words(reasonText(r));
            int home = -1;
            for (int g = 0; g < groups.size() && home < 0; g++) {
                for (Set<String> other : groupWords.get(g)) {
                    if (jaccard(w, other) >= similarity) {
                        home = g;
                        break;
                    }
                }
            }
            if (home < 0) {
                groups.add(new ArrayList<>());
                groupWords.add(new ArrayList<>());
                home = groups.size() - 1;
            }
            groups.get(home).add(r);
            groupWords.get(home).add(w);
        }
        return groups;
    }

    private static Cluster cluster(List<CaseResult> members) {
        CaseResult first = members.get(0);
        Map<String, Integer> counts = new HashMap<>();
        for (CaseResult r : members) {
            for (String w : words(reasonText(r))) counts.merge(w, 1, Integer::sum);
        }
        int half = Math.max(1, (members.size() + 1) / 2);
        List<String> common = counts.entrySet().stream().filter(e -> e.getValue() >= half)
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .limit(6).map(Map.Entry::getKey).toList();
        List<String> scorers = failedScorers(first);
        String status = first.trace().status();
        String label = !Trace.OK.equals(status) ? "Run " + status + (common.isEmpty() ? "" : ": " + String.join(" ", common.subList(0, Math.min(3, common.size()))))
                : (first.errored() ? "Could not check: " + String.join(" + ", scorers) + " gave no verdict"
                        : scorers.isEmpty() ? "Below the pass mark" : String.join(" + ", scorers) + " failed")
                + (common.isEmpty() || !Trace.OK.equals(status) ? "" : ": " + String.join(" ", common.subList(0, Math.min(3, common.size()))));
        List<String> cases = members.stream().map(r -> r.trial() > 1 ? r.caseId() + " (trial " + r.trial() + ")" : r.caseId()).toList();
        String reason = reasonText(first);
        return new Cluster(label, members.size(), scorers, status, reason.length() > 300 ? reason.substring(0, 300) + "..." : reason, common, cases);
    }
}
