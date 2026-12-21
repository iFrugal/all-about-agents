package dev.agentrel.core.scoring.builtin;

import dev.agentrel.core.json.Json;
import dev.agentrel.core.model.EvalCase;
import dev.agentrel.core.model.ScoreResult;
import dev.agentrel.core.model.Trace;
import dev.agentrel.core.scoring.Scorer;
import dev.agentrel.core.scoring.ScorerContext;
import tools.jackson.databind.JsonNode;

/** Exact match. JSON values compare structurally; text compares after trimming (options: caseSensitive, collapseWhitespace). */
public final class ExactScorer implements Scorer {
    @Override public String type() { return "exact"; }
    @Override public String version() { return "exact/1"; }

    @Override
    public ScoreResult score(EvalCase c, Trace t, JsonNode expected, JsonNode config, ScorerContext ctx) {
        JsonNode actual = Outputs.json(t, config);
        if (!expected.isString() && !actual.isString()) {
            boolean ok = Json.canonical(expected).equals(Json.canonical(actual));
            return ScoreResult.of(ok, ok ? "output equals the expected value"
                    : "expected " + Json.abbreviate(Json.write(expected)) + ", got " + Json.abbreviate(Json.write(actual)));
        }
        boolean cs = Outputs.cfgBool(config, "caseSensitive", true);
        boolean ws = Outputs.cfgBool(config, "collapseWhitespace", true);
        String a = Outputs.norm(Outputs.text(t, config), cs, ws);
        String e = Outputs.norm(Json.asText(expected), cs, ws);
        return ScoreResult.of(a.equals(e), a.equals(e) ? "output equals the expected text"
                : "expected \"" + Json.abbreviate(e) + "\", got \"" + Json.abbreviate(a) + "\"");
    }
}
