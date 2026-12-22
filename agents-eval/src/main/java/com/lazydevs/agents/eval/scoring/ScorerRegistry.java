package com.lazydevs.agents.eval.scoring;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

import com.lazydevs.agents.eval.scoring.builtin.BudgetScorer;
import com.lazydevs.agents.eval.scoring.builtin.CommandScorer;
import com.lazydevs.agents.eval.scoring.builtin.SimilarityScorer;
import com.lazydevs.agents.eval.scoring.builtin.ContainsScorer;
import com.lazydevs.agents.eval.scoring.builtin.EndStateScorer;
import com.lazydevs.agents.eval.scoring.builtin.ExactScorer;
import com.lazydevs.agents.eval.scoring.builtin.FieldMatchScorer;
import com.lazydevs.agents.eval.scoring.builtin.InjectionScorer;
import com.lazydevs.agents.eval.scoring.builtin.JsonSchemaScorer;
import com.lazydevs.agents.eval.scoring.builtin.LlmJudgeScorer;
import com.lazydevs.agents.eval.scoring.builtin.NumericScorer;
import com.lazydevs.agents.eval.scoring.builtin.RegexScorer;
import com.lazydevs.agents.eval.scoring.builtin.ToolCallScorer;

/**
 * Scorers by type name. The built-ins and any scorer on the classpath listed in
 * {@code META-INF/services/com.lazydevs.agents.eval.scoring.Scorer} are found with {@link ServiceLoader}; a Spring app adds
 * its Scorer beans on top. A later registration of the same type replaces the earlier one, so a plugin can override
 * a built-in. Adding a scorer never needs an edit here or in the engine.
 */
public final class ScorerRegistry {

    private final Map<String, Scorer> scorers = new ConcurrentHashMap<>();

    /** The built-in scorers. */
    public static List<Scorer> builtins() {
        return List.of(new ExactScorer(), new ContainsScorer(), new RegexScorer(), new JsonSchemaScorer(), new NumericScorer(),
                new FieldMatchScorer(), new ToolCallScorer(), new EndStateScorer(), new LlmJudgeScorer(), new InjectionScorer(),
                new BudgetScorer(), new SimilarityScorer(), new CommandScorer());
    }

    /** Built-ins plus every scorer that ServiceLoader finds. */
    public static ScorerRegistry withBuiltins() {
        return of(List.of());
    }

    /** Built-ins, then ServiceLoader plugins, then {@code extra} (for example Spring beans), later ones winning. */
    public static ScorerRegistry of(Collection<? extends Scorer> extra) {
        ScorerRegistry r = new ScorerRegistry();
        builtins().forEach(r::register);
        ServiceLoader.load(Scorer.class).forEach(r::register);
        extra.forEach(r::register);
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
