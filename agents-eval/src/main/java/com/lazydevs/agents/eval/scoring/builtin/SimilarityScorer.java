package com.lazydevs.agents.eval.scoring.builtin;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ScoreResult;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.scoring.Scorer;
import com.lazydevs.agents.eval.scoring.ScorerContext;
import tools.jackson.databind.JsonNode;

/**
 * Fuzzy similarity to a reference. config.metric: "token_f1" (default), "jaccard" or "levenshtein";
 * config.threshold (default 0.7). Embedding similarity plugs in through the same interface later.
 */
public final class SimilarityScorer implements Scorer {
    @Override public String type() { return "similarity"; }
    @Override public String version() { return "similarity/1"; }

    @Override
    public ScoreResult score(EvalCase c, Trace t, JsonNode expected, JsonNode config, ScorerContext ctx) {
        String a = Outputs.norm(Outputs.text(t, config), false, true);
        String b = Outputs.norm(Json.asText(expected), false, true);
        String metric = Outputs.cfgText(config, "metric", "token_f1");
        double v = switch (metric) {
            case "jaccard" -> jaccard(a, b);
            case "levenshtein" -> levenshteinRatio(a, b);
            case "token_f1" -> tokenF1(a, b);
            default -> throw new IllegalArgumentException("unknown similarity metric '" + metric + "'");
        };
        double threshold = Outputs.cfgNum(config, "threshold", 0.7);
        return new ScoreResult(v, v + 1e-9 >= threshold ? ScoreResult.PASS : ScoreResult.FAIL,
                String.format("%s similarity %.3f (threshold %.2f)", metric, v, threshold), Map.of("metric", metric));
    }

    static String[] tokens(String s) {
        return s.replaceAll("[^\\p{L}\\p{N}\\s]", " ").trim().split("\\s+");
    }

    static double tokenF1(String a, String b) {
        Map<String, Integer> ca = new HashMap<>();
        for (String t : tokens(a)) if (!t.isEmpty()) ca.merge(t, 1, Integer::sum);
        int na = ca.values().stream().mapToInt(Integer::intValue).sum();
        int nb = 0;
        int overlap = 0;
        for (String t : tokens(b)) {
            if (t.isEmpty()) continue;
            nb++;
            Integer k = ca.get(t);
            if (k != null && k > 0) {
                overlap++;
                ca.put(t, k - 1);
            }
        }
        if (na == 0 || nb == 0) return na == nb ? 1 : 0;
        double p = (double) overlap / na, r = (double) overlap / nb;
        return p + r == 0 ? 0 : 2 * p * r / (p + r);
    }

    static double jaccard(String a, String b) {
        Set<String> sa = new HashSet<>(Set.of(tokens(a)));
        Set<String> sb = new HashSet<>(Set.of(tokens(b)));
        Set<String> union = new HashSet<>(sa);
        union.addAll(sb);
        sa.retainAll(sb);
        return union.isEmpty() ? 1 : (double) sa.size() / union.size();
    }

    static double levenshteinRatio(String a, String b) {
        if (a.length() > 5000 || b.length() > 5000) {
            return tokenF1(a, b);
        }
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] tmp = prev; prev = cur; cur = tmp;
        }
        int max = Math.max(a.length(), b.length());
        return max == 0 ? 1 : 1 - (double) prev[b.length()] / max;
    }
}
