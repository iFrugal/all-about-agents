package com.lazydevs.agents.eval.calibration;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import com.lazydevs.agents.eval.config.ScorerSpec;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.run.Summaries;
import com.lazydevs.agents.eval.scoring.CaseScorer;
import com.lazydevs.agents.eval.scoring.ScorerContext;
import com.lazydevs.agents.eval.scoring.ScorerRegistry;

/**
 * Scores stored traces again with a new scorer config, with no agent call. Used to compare scoring configs on
 * the same traces, and to re-check a judge on its calibration set when the judge model may have changed.
 */
public final class Rescorer {

    private Rescorer() {}

    public static ExperimentResult rescore(ExperimentResult source, Function<String, EvalCase> cases, List<ScorerSpec> specs,
                                           double passThreshold, ScorerRegistry registry, ScorerContext ctx, String newId) {
        CaseScorer scorer = new CaseScorer(registry, specs, passThreshold, ctx);
        List<CaseResult> out = new ArrayList<>();
        for (CaseResult r : source.results()) {
            EvalCase c = cases.apply(r.caseId());
            if (c == null) {
                continue;
            }
            out.add(scorer.score(c, r.trace()));
        }
        Map<String, String> versions = new java.util.LinkedHashMap<>();
        specs.forEach(s -> versions.put(s.effectiveName(), registry.get(s.type()).version() + "@rescore"));
        var stamp = new com.lazydevs.agents.eval.model.VersionStamp(source.stamp().platformVersion(), source.stamp().datasetHash(),
                source.stamp().configHash() + "+rescore", source.stamp().agentVersion(), versions, ctx.defaultJudge().id(),
                com.lazydevs.agents.eval.scoring.builtin.LlmJudgeScorer.PROMPT_VERSION, source.stamp().toolVersions(), source.stamp().observedModels());
        return new ExperimentResult(newId, source.name() + " (rescored)", Instant.now(), Instant.now(), stamp, source.trials(),
                passThreshold, source.experimentThreshold(), out, Summaries.of(out));
    }
}
