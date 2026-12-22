package com.lazydevs.agents.eval.scoring.builtin;

import java.util.ArrayList;
import java.util.List;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ScoreResult;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.scoring.Scorer;
import com.lazydevs.agents.eval.scoring.ScorerContext;
import tools.jackson.databind.JsonNode;

/**
 * Substring checks. Expectation: a string, a list (all must appear), or {all: [], any: [], none: []}.
 * Case-insensitive unless config.caseSensitive is true. Value is the share of checks that passed.
 */
public final class ContainsScorer implements Scorer {
    @Override public String type() { return "contains"; }
    @Override public String version() { return "contains/1"; }

    @Override
    public ScoreResult score(EvalCase c, Trace t, JsonNode expected, JsonNode config, ScorerContext ctx) {
        boolean cs = Outputs.cfgBool(config, "caseSensitive", false);
        String out = Outputs.norm(Outputs.text(t, config), cs, true);
        List<String> all = new ArrayList<>();
        List<String> any = new ArrayList<>();
        List<String> none = new ArrayList<>();
        if (expected.isString()) {
            all.add(expected.stringValue());
        } else if (expected.isArray()) {
            expected.forEach(n -> all.add(n.asString()));
        } else {
            expected.path("all").forEach(n -> all.add(n.asString()));
            expected.path("any").forEach(n -> any.add(n.asString()));
            expected.path("none").forEach(n -> none.add(n.asString()));
        }
        int checks = 0;
        int ok = 0;
        List<String> problems = new ArrayList<>();
        for (String s : all) {
            checks++;
            if (out.contains(Outputs.norm(s, cs, true))) ok++; else problems.add("missing \"" + s + "\"");
        }
        if (!any.isEmpty()) {
            checks++;
            if (any.stream().anyMatch(s -> out.contains(Outputs.norm(s, cs, true)))) ok++;
            else problems.add("none of " + any + " found");
        }
        for (String s : none) {
            checks++;
            if (!out.contains(Outputs.norm(s, cs, true))) ok++; else problems.add("contains forbidden \"" + s + "\"");
        }
        if (checks == 0) {
            return ScoreResult.error("contains expectation has no strings");
        }
        double v = (double) ok / checks;
        return new ScoreResult(v, ok == checks ? ScoreResult.PASS : ScoreResult.FAIL,
                problems.isEmpty() ? (checks == 1 ? "the check passed" : "all " + checks + " checks passed") : Json.abbreviate(String.join("; ", problems)),
                java.util.Map.of());
    }
}
