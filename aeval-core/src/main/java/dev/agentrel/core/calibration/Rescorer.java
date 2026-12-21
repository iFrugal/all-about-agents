package dev.agentrel.core.calibration;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import dev.agentrel.core.config.ScorerSpec;
import dev.agentrel.core.model.CaseResult;
import dev.agentrel.core.model.EvalCase;
import dev.agentrel.core.model.ExperimentResult;
import dev.agentrel.core.run.Summaries;
import dev.agentrel.core.scoring.CaseScorer;
import dev.agentrel.core.scoring.ScorerContext;
import dev.agentrel.core.scoring.ScorerRegistry;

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
        var stamp = new dev.agentrel.core.model.VersionStamp(source.stamp().platformVersion(), source.stamp().datasetHash(),
                source.stamp().configHash() + "+rescore", source.stamp().agentVersion(), versions, ctx.defaultJudge().id(),
                dev.agentrel.core.scoring.builtin.LlmJudgeScorer.PROMPT_VERSION, source.stamp().toolVersions(), source.stamp().observedModels());
        return new ExperimentResult(newId, source.name() + " (rescored)", Instant.now(), Instant.now(), stamp, source.trials(),
                passThreshold, source.experimentThreshold(), out, Summaries.of(out));
    }
}
