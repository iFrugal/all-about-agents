package com.lazydevs.agents.eval.scoring;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.lazydevs.agents.eval.config.ScorerSpec;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ScoreResult;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.security.SecretRedactor;
import tools.jackson.databind.JsonNode;

/**
 * Turns a trace into a case result.
 *
 * <p>Gates run first, then cheap scorers, then expensive ones. When a gate fails, expensive scorers are
 * skipped (no judge spend on a case that already failed). The case score is the weighted mean of the scorers
 * that gave a verdict; one that failed is left out. A case passes when no gate failed and the weighted score meets the pass threshold. An agent
 * error or timeout is recorded as an error, separate from a failed score, and so is a case that a scorer could not
 * check: a broken scorer says nothing about the agent's answer. Advisory scorers never change the outcome.
 */
public final class CaseScorer {

    private final ScorerRegistry registry;
    private final List<ScorerSpec> specs;
    private final double passThreshold;
    private final ScorerContext ctx;
    private final java.util.Set<String> advisory;

    public CaseScorer(ScorerRegistry registry, List<ScorerSpec> specs, double passThreshold, ScorerContext ctx) {
        this(registry, specs, passThreshold, ctx, java.util.Set.of());
    }

    /**
     * @param advisory scorers that report but do not count toward the case score or gate it, such as an LLM judge
     *                 whose agreement with human labels is below the threshold or not yet measured
     */
    public CaseScorer(ScorerRegistry registry, List<ScorerSpec> specs, double passThreshold, ScorerContext ctx,
                      java.util.Set<String> advisory) {
        this.registry = registry;
        this.specs = specs;
        this.passThreshold = passThreshold;
        this.ctx = ctx;
        this.advisory = java.util.Set.copyOf(advisory);
        specs.forEach(s -> registry.get(s.type()));
    }

    public CaseResult score(EvalCase c, Trace trace) {
        if (!trace.ok()) {
            return new CaseResult(c.id(), trace.trial(), c.tags(), CaseResult.ERROR, 0, null, Map.of(), trace);
        }
        List<ScorerSpec> ordered = new ArrayList<>(specs);
        ordered.sort(Comparator.comparing((ScorerSpec s) -> !s.isGate())
                .thenComparing(s -> registry.get(s.type()).expensive()));
        Map<String, ScoreResult> results = new LinkedHashMap<>();
        String gateFailed = null;
        String gateBroken = null;
        boolean scorerFailed = false;
        for (ScorerSpec spec : ordered) {
            Scorer scorer = registry.get(spec.type());
            String name = spec.effectiveName();
            if (gateFailed != null && scorer.expensive()) {
                results.put(name, ScoreResult.skipped("skipped because gate '" + gateFailed + "' failed"));
                continue;
            }
            if (gateBroken != null && scorer.expensive()) {
                results.put(name, ScoreResult.skipped("skipped because gate '" + gateBroken + "' could not be checked"));
                continue;
            }
            JsonNode expectation = c.expectation(name, spec.type());
            if (expectation == null && scorer.needsExpectation()) {
                results.put(name, ScoreResult.skipped("no expectation for this scorer on this case"));
                continue;
            }
            ScoreResult r;
            try {
                r = scorer.score(c, trace, expectation, spec.config(), ctx);
            } catch (RuntimeException e) {
                // The message is stored and shown, and a provider's error can repeat the key it was sent.
                r = ScoreResult.error("scorer failed: " + SecretRedactor.global().redact(String.valueOf(e.getMessage())));
            }
            if (advisory.contains(name)) {
                results.put(name, r.withMetadata(java.util.Map.of("advisory", true)));
                continue;
            }
            results.put(name, r);
            if (r.errored()) {
                scorerFailed = true;
                if (spec.isGate() && gateBroken == null) gateBroken = name;
            } else if (spec.isGate() && !r.passed() && gateFailed == null) {
                gateFailed = name;
            }
        }
        double num = 0;
        double den = 0;
        for (ScorerSpec spec : specs) {
            ScoreResult r = results.get(spec.effectiveName());
            if (r != null && r.counted() && !r.errored() && !advisory.contains(spec.effectiveName())) {
                num += spec.effectiveWeight() * r.value();
                den += spec.effectiveWeight();
            }
        }
        double weighted = den == 0 ? 0 : num / den;
        boolean anyScored = den > 0;
        String outcome = scorerFailed ? CaseResult.ERROR
                : gateFailed == null && anyScored && weighted + 1e-9 >= passThreshold ? CaseResult.PASS : CaseResult.FAIL;
        Map<String, ScoreResult> inSpecOrder = new LinkedHashMap<>();
        specs.forEach(s -> inSpecOrder.put(s.effectiveName(), results.get(s.effectiveName())));
        return new CaseResult(c.id(), trace.trial(), c.tags(), outcome, weighted, gateFailed, inSpecOrder, trace);
    }
}
