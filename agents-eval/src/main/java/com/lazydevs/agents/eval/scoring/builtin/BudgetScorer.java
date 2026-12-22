package com.lazydevs.agents.eval.scoring.builtin;

import java.util.ArrayList;
import java.util.List;

import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ScoreResult;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.scoring.Scorer;
import com.lazydevs.agents.eval.scoring.ScorerContext;
import tools.jackson.databind.JsonNode;

/** Operational budget from config: maxLatencyMs, maxCostUsd (an error when the cost is not known), maxToolCalls. */
public final class BudgetScorer implements Scorer {
    @Override public String type() { return "budget"; }
    @Override public String version() { return "budget/1"; }
    @Override public boolean needsExpectation() { return false; }

    @Override
    public ScoreResult score(EvalCase c, Trace t, JsonNode expected, JsonNode config, ScorerContext ctx) {
        JsonNode limits = expected != null ? expected : config;
        List<String> over = new ArrayList<>();
        if (limits != null && limits.has("maxLatencyMs") && t.latencyMs() > limits.get("maxLatencyMs").asLong()) {
            over.add("latency " + t.latencyMs() + " ms > " + limits.get("maxLatencyMs").asLong());
        }
        if (limits != null && limits.has("maxCostUsd") && t.usage().costUsd() > limits.get("maxCostUsd").asDouble()) {
            over.add("cost $" + t.usage().costUsd() + " > $" + limits.get("maxCostUsd").asDouble());
        }
        if (limits != null && limits.has("maxToolCalls") && t.toolCalls().size() > limits.get("maxToolCalls").asInt()) {
            over.add(t.toolCalls().size() + " tool calls > " + limits.get("maxToolCalls").asInt());
        }
        if (over.isEmpty() && limits != null && limits.has("maxCostUsd") && t.usage().costUnknown()) {
            return ScoreResult.error("maxCostUsd cannot be checked: the price of the model is not known");
        }
        return ScoreResult.of(over.isEmpty(), over.isEmpty() ? "within budget" : String.join("; ", over));
    }
}
