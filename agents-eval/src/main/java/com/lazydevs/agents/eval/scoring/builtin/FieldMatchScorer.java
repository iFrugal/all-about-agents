package com.lazydevs.agents.eval.scoring.builtin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ScoreResult;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.scoring.Scorer;
import com.lazydevs.agents.eval.scoring.ScorerContext;
import tools.jackson.databind.JsonNode;

/**
 * Field-level match on structured output. Each top-level field of the expectation is one check; the value
 * is the share that match. Passes when the share reaches config.minFraction (default 1.0).
 */
public final class FieldMatchScorer implements Scorer {
    @Override public String type() { return "field_match"; }
    @Override public String version() { return "field_match/1"; }

    @Override
    public ScoreResult score(EvalCase c, Trace t, JsonNode expected, JsonNode config, ScorerContext ctx) {
        if (!expected.isObject() || expected.isEmpty()) {
            return ScoreResult.error("field_match expects a non-empty object");
        }
        JsonNode out = Outputs.json(t, config);
        int ok = 0;
        List<String> diffs = new ArrayList<>();
        for (Map.Entry<String, JsonNode> e : expected.properties()) {
            List<String> d = Json.subsetDiff(e.getValue(), out.path(e.getKey()));
            if (d.isEmpty()) {
                ok++;
            } else {
                diffs.add(e.getKey() + (d.get(0).startsWith("/") ? "" : ": ") + d.get(0));
            }
        }
        double v = (double) ok / expected.size();
        boolean pass = v + 1e-9 >= Outputs.cfgNum(config, "minFraction", 1.0);
        return new ScoreResult(v, pass ? ScoreResult.PASS : ScoreResult.FAIL,
                diffs.isEmpty() ? (expected.size() == 1 ? "the field matches" : "all " + expected.size() + " fields match") : ok + "/" + expected.size() + " fields match; " + String.join("; ", diffs),
                Map.of("diffs", diffs));
    }
}
