package dev.agentrel.core.scoring.builtin;

import java.util.List;
import java.util.Map;

import dev.agentrel.core.json.Json;
import dev.agentrel.core.model.EvalCase;
import dev.agentrel.core.model.ScoreResult;
import dev.agentrel.core.model.Trace;
import dev.agentrel.core.scoring.Scorer;
import dev.agentrel.core.scoring.ScorerContext;
import tools.jackson.databind.JsonNode;

/**
 * Checks the environment after the run, the strongest signal for an agent that acts: it measures the outcome
 * and ignores how the agent phrased its reply. The expectation is a fragment of the expected end state; every
 * field in it must match (config.mode "subset" default, or "exact" for full equality).
 */
public final class EndStateScorer implements Scorer {
    @Override public String type() { return "end_state"; }
    @Override public String version() { return "end_state/1"; }

    @Override
    public ScoreResult score(EvalCase c, Trace t, JsonNode expected, JsonNode config, ScorerContext ctx) {
        if (t.endState() == null) {
            return ScoreResult.fail("the target reported no end state");
        }
        boolean exact = "exact".equals(Outputs.cfgText(config, "mode", "subset"));
        List<String> diffs = exact && !Json.canonical(expected).equals(Json.canonical(t.endState()))
                ? List.of("end state differs from the expected state")
                : Json.subsetDiff(expected, t.endState());
        if (diffs.isEmpty()) {
            return ScoreResult.pass("end state matches");
        }
        return new ScoreResult(0, ScoreResult.FAIL,
                Json.abbreviate(diffs.size() + " difference(s): " + String.join("; ", diffs.subList(0, Math.min(3, diffs.size())))),
                Map.of("diffs", diffs));
    }
}
