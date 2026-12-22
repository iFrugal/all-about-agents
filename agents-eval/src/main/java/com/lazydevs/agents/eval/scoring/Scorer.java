package com.lazydevs.agents.eval.scoring;

import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ScoreResult;
import com.lazydevs.agents.eval.model.Trace;
import tools.jackson.databind.JsonNode;

/**
 * A pluggable function from a case, a trace and its expectation to a score.
 * Scorers read the trace only; they never call the agent.
 */
public interface Scorer {

    /** Type name used in config. */
    String type();

    /** Bumped whenever the scoring logic changes, so results stay comparable. */
    String version();

    /** Expensive scorers (judges) run after the gates and are skipped when a gate fails. */
    default boolean expensive() {
        return false;
    }

    /**
     * The judge prompt version this scorer uses, or null when it calls no judge. When any scorer in a config returns
     * one, the run's version stamp records the judge model and this prompt version, so judge changes show as drift.
     */
    default String judgePromptVersion() {
        return null;
    }

    /** Whether the scorer can run without a per-case expectation (for example, using config only). */
    default boolean needsExpectation() {
        return true;
    }

    ScoreResult score(EvalCase evalCase, Trace trace, JsonNode expectation, JsonNode config, ScorerContext ctx);
}
