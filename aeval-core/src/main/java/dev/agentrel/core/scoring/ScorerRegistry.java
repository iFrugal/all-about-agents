package dev.agentrel.core.scoring;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

import dev.agentrel.core.scoring.builtin.BudgetScorer;
import dev.agentrel.core.scoring.builtin.CommandScorer;
import dev.agentrel.core.scoring.builtin.SimilarityScorer;
import dev.agentrel.core.scoring.builtin.ContainsScorer;
import dev.agentrel.core.scoring.builtin.EndStateScorer;
import dev.agentrel.core.scoring.builtin.ExactScorer;
import dev.agentrel.core.scoring.builtin.FieldMatchScorer;
import dev.agentrel.core.scoring.builtin.InjectionScorer;
import dev.agentrel.core.scoring.builtin.JsonSchemaScorer;
import dev.agentrel.core.scoring.builtin.LlmJudgeScorer;
import dev.agentrel.core.scoring.builtin.NumericScorer;
import dev.agentrel.core.scoring.builtin.RegexScorer;
import dev.agentrel.core.scoring.builtin.ToolCallScorer;

/** Scorers by type name. New scorers register here with no change to the engine. */
public final class ScorerRegistry {

    private final Map<String, Scorer> scorers = new ConcurrentHashMap<>();

    public static ScorerRegistry withBuiltins() {
        ScorerRegistry r = new ScorerRegistry();
        r.register(new ExactScorer());
        r.register(new ContainsScorer());
        r.register(new RegexScorer());
        r.register(new JsonSchemaScorer());
        r.register(new NumericScorer());
        r.register(new FieldMatchScorer());
        r.register(new ToolCallScorer());
        r.register(new EndStateScorer());
        r.register(new LlmJudgeScorer());
        r.register(new InjectionScorer());
        r.register(new BudgetScorer());
        r.register(new SimilarityScorer());
        r.register(new CommandScorer());
        return r;
    }

    public ScorerRegistry register(Scorer s) {
        scorers.put(s.type(), s);
        return this;
    }

    public Scorer get(String type) {
        Scorer s = scorers.get(type);
        if (s == null) {
            throw new IllegalArgumentException("Unknown scorer type '" + type + "'. Known: " + new TreeMap<>(scorers).keySet());
        }
        return s;
    }

    public Map<String, Scorer> all() {
        return new TreeMap<>(scorers);
    }
}
