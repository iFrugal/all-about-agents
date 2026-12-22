package com.lazydevs.agents.eval.drift;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.model.ToolCall;

/**
 * Span-level comparison that locates a changed dependency: for tool calls with identical name and arguments
 * in both runs, it reports the tools whose results differ. A tool API or retrieval index that changed shows up
 * here even when the agent and the model did not.
 */
public final class DependencyDrift {

    public record ToolChange(String tool, int comparedCalls, int changedResults, List<String> examples) {
        public double changeRate() {
            return comparedCalls == 0 ? 0 : (double) changedResults / comparedCalls;
        }
    }

    private DependencyDrift() {}

    public static List<ToolChange> compare(ExperimentResult baseline, ExperimentResult current) {
        Map<String, String> base = new HashMap<>();
        for (CaseResult r : baseline.results()) {
            for (ToolCall c : r.trace().toolCalls()) {
                if (c.executed() && c.result() != null) {
                    base.putIfAbsent(key(c), Json.canonical(c.result()));
                }
            }
        }
        Map<String, int[]> counts = new TreeMap<>();
        Map<String, List<String>> examples = new HashMap<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (CaseResult r : current.results()) {
            for (ToolCall c : r.trace().toolCalls()) {
                String k = key(c);
                if (!c.executed() || c.result() == null || !base.containsKey(k) || !seen.add(k)) {
                    continue;
                }
                int[] n = counts.computeIfAbsent(c.name(), x -> new int[2]);
                n[0]++;
                if (!base.get(k).equals(Json.canonical(c.result()))) {
                    n[1]++;
                    List<String> ex = examples.computeIfAbsent(c.name(), x -> new ArrayList<>());
                    if (ex.size() < 3) {
                        ex.add(Json.abbreviate(Json.write(c.arguments())));
                    }
                }
            }
        }
        List<ToolChange> out = new ArrayList<>();
        counts.forEach((tool, n) -> out.add(new ToolChange(tool, n[0], n[1], examples.getOrDefault(tool, List.of()))));
        return out;
    }

    private static String key(ToolCall c) {
        return c.name() + "|" + Json.canonical(c.arguments() == null ? Json.object() : c.arguments());
    }
}
