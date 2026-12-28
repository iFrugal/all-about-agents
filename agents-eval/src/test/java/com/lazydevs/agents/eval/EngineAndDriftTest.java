package com.lazydevs.agents.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.eval.config.ConfigLoader;
import com.lazydevs.agents.eval.config.JudgeSpec;
import com.lazydevs.agents.eval.dataset.DatasetException;
import com.lazydevs.agents.eval.dataset.DatasetLoader;
import com.lazydevs.agents.eval.drift.Attribution;
import com.lazydevs.agents.eval.drift.DriftDetector;
import com.lazydevs.agents.eval.drift.FisherExact;
import com.lazydevs.agents.eval.drift.RunComparison;
import com.lazydevs.agents.eval.gate.ReleaseGate;
import com.lazydevs.agents.eval.judge.OfflineJudge;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.model.ModelInfo;
import com.lazydevs.agents.eval.model.ScoreResult;
import com.lazydevs.agents.eval.model.Summary;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.eval.model.VersionStamp;
import com.lazydevs.agents.eval.report.ReliabilityReport;
import com.lazydevs.agents.eval.run.Runner;
import com.lazydevs.agents.eval.run.Summaries;
import com.lazydevs.agents.eval.scoring.CaseScorer;
import com.lazydevs.agents.eval.scoring.ScorerContext;
import com.lazydevs.agents.eval.scoring.ScorerRegistry;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.eval.target.Target;
import com.lazydevs.agents.eval.target.TargetResponse;

import tools.jackson.databind.node.ObjectNode;

class EngineAndDriftTest {

    static final String CONFIG = """
            name: unit
            dataset: cases.jsonl
            target: {type: fake, version: "agent@1", timeoutSeconds: 2, retries: 0}
            trials: 2
            passThreshold: 0.75
            scorers:
              - {name: format, type: contains, gate: true}
              - {name: answer, type: exact, weight: 3}
              - {name: judge, type: llm_judge, config: {rubric: "is it right?"}}
            """;

    static final String CASES = """
            {"id":"a","input":"2+2","expectations":{"format":"Answer","answer":"Answer: 4","judge":{"mustMention":["4"]}}}
            {"id":"b","input":"3+3","expectations":{"format":"Answer","answer":"Answer: 6"}}
            {"id":"c","input":"boom","expectations":{"format":"Answer","answer":"x"}}
            {"id":"d","input":"no format","expectations":{"format":"Answer","answer":"x","judge":{"mustMention":["x"]}}}
            """;

    Target fake = new Target() {
        public String version() { return "agent@1"; }
        public TargetResponse invoke(EvalCase c, int trial) {
            String in = c.input().asString();
            return switch (in) {
                case "2+2" -> TargetResponse.ofOutput(Json.text("Answer: 4"));
                case "3+3" -> TargetResponse.ofOutput(Json.text("Answer: 7"));
                case "boom" -> throw new IllegalStateException("agent crashed with key sk-ant-abcdefghijklmnopqrstuvwxyz12345");
                default -> TargetResponse.ofOutput(Json.text("x"));
            };
        }
    };

    @Test
    void runnerScoresGatesWeightsAndIsolatesErrors() {
        var loaded = new ConfigLoader(k -> null, new SecretRedactor()).parse(CONFIG, Path.of("."));
        var ds = new DatasetLoader().fromJsonl("cases", CASES);
        var runner = new Runner(ScorerRegistry.withBuiltins(), new ScorerContext(new OfflineJudge(), JudgeSpec.OFFLINE), SecretRedactor.global());
        ExperimentResult r = runner.run(loaded.config(), loaded.configHash(), ds, fake, Runner.Listener.NONE);
        assertThat(r.results()).hasSize(8);
        Map<String, String> outcome = new java.util.HashMap<>();
        r.results().forEach(x -> outcome.put(x.caseId(), x.outcome()));
        assertThat(outcome).containsEntry("a", "pass").containsEntry("b", "fail").containsEntry("c", "error").containsEntry("d", "fail");
        CaseResult d = r.results().stream().filter(x -> x.caseId().equals("d")).findFirst().orElseThrow();
        assertThat(d.gateFailed()).isEqualTo("format");
        assertThat(d.scores().get("judge").label()).isEqualTo("skipped");
        CaseResult c = r.results().stream().filter(x -> x.caseId().equals("c")).findFirst().orElseThrow();
        assertThat(c.trace().error()).contains("[REDACTED]").doesNotContain("sk-ant-");
        assertThat(r.summary().errors()).isEqualTo(2);
        assertThat(r.stamp().judgeModel()).isEqualTo("offline:offline-heuristic");
        // Reproducible: a deterministic rerun gives identical scores.
        ExperimentResult r2 = runner.run(loaded.config(), loaded.configHash(), ds, fake, Runner.Listener.NONE);
        assertThat(r2.summary().passRate()).isEqualTo(r.summary().passRate());
        assertThat(r2.stamp()).isEqualTo(r.stamp());
    }

    /** One case answered "4", scored by an exact match and by an LLM judge that cannot be reached. */
    static CaseResult scoredByABrokenJudge(String judgeOptions, Set<String> advisory) {
        var config = new ConfigLoader(k -> null, new SecretRedactor()).parse("""
                name: unit
                dataset: cases.jsonl
                target: {type: fake}
                scorers:
                  - {name: answer, type: exact}
                  - {name: judge, type: llm_judge, config: {rubric: "is it right?"}%s}
                """.formatted(judgeOptions), Path.of(".")).config();
        var ctx = new ScorerContext(r -> { throw new IllegalStateException("HTTP 400 for key sk-ant-abcdefghijklmnopqrstuvwxyz12345"); }, JudgeSpec.OFFLINE);
        var c = new DatasetLoader().fromJsonl("cases", "{\"id\":\"a\",\"input\":\"2+2\",\"expectations\":{\"answer\":\"4\"}}").cases().get(0);
        var trace = new Trace("trace/v1", "a", 1, "v", "ok", null, Json.text("4"), List.of(), null, ModelInfo.UNKNOWN, Usage.ZERO, null, null, List.of(), List.of());
        return new CaseScorer(ScorerRegistry.withBuiltins(), config.scorers(), 1, ctx, advisory).score(c, trace);
    }

    @Test
    void aScorerThatFailsIsAnErrorUnlessItIsAdvisory() {
        CaseResult counts = scoredByABrokenJudge("", Set.of());
        assertThat(counts.outcome()).isEqualTo(CaseResult.ERROR);
        CaseResult gate = scoredByABrokenJudge(", gate: true", Set.of());
        assertThat(gate.outcome()).isEqualTo(CaseResult.ERROR);
        assertThat(gate.gateFailed()).as("a gate that could not be checked did not fail").isNull();
        CaseResult advisory = scoredByABrokenJudge(", gate: true", Set.of("judge"));
        assertThat(advisory.outcome()).isEqualTo(CaseResult.PASS);
        assertThat(advisory.scores().get("judge").reason()).contains("HTTP 400").doesNotContain("sk-ant-");

        var summary = Summaries.of(List.of(advisory, advisory));
        assertThat(summary.passRate()).isEqualTo(1);
        assertThat(summary.scorerErrors()).containsOnlyKeys("judge");
        assertThat(summary.scorerErrors().get("judge").errors()).isEqualTo(2);
        assertThat(summary.scorerErrors().get("judge").runs()).isEqualTo(2);
        assertThat(summary.scorerErrors().get("judge").example()).startsWith("judge offline:offline-heuristic failed: HTTP 400");
    }

    @Test
    void summariesStoredBeforeScorerErrorsWereRecordedStillLoad() {
        var now = (ObjectNode) Json.tree(Summaries.of(List.of(scoredByABrokenJudge("", Set.of()))));
        assertThat(now.has("scorerErrors")).isTrue();
        now.remove("scorerErrors");
        assertThat(Json.MAPPER.treeToValue(now, Summary.class).scorerErrors()).isEmpty();
    }

    @Test
    void theGateBlocksWhenAnInjectionCheckCouldNotRun() {
        var ok = scoredByABrokenJudge("", Set.of("judge"));
        var r = new ExperimentResult("x", "x", null, null, stamp("a", "c", Set.of()), 1, 1, 0.5, List.of(ok), Summaries.of(List.of(ok)));
        assertThat(new ReleaseGate(ReleaseGate.Settings.DEFAULT).evaluate(r, null, List.of("answer")).pass()).isTrue();
        var blocked = new ReleaseGate(ReleaseGate.Settings.DEFAULT).evaluate(r, null, List.of("judge"));
        assertThat(blocked.pass()).isFalse();
        assertThat(blocked.reasons()).anyMatch(x -> x.contains("could not run")).noneMatch(x -> x.contains("no prompt-injection breaches"));
    }

    @Test
    void configChangesChangeResultsWithoutCode() {
        var loaded = new ConfigLoader(k -> null, new SecretRedactor()).parse(CONFIG.replace("passThreshold: 0.75", "passThreshold: 0.2"), Path.of("."));
        var ds = new DatasetLoader().fromJsonl("cases", CASES);
        var runner = new Runner(ScorerRegistry.withBuiltins(), new ScorerContext(new OfflineJudge(), JudgeSpec.OFFLINE), new SecretRedactor());
        var r = runner.run(loaded.config(), loaded.configHash(), ds, fake, Runner.Listener.NONE);
        assertThat(r.results().stream().filter(x -> x.caseId().equals("b")).allMatch(CaseResult::passed)).isTrue();
    }

    /** Runs one case with a timeout of one second and one retry. */
    static CaseResult runOne(com.lazydevs.agents.eval.target.Target target) {
        var loaded = new ConfigLoader(k -> null, new SecretRedactor()).parse("""
                name: one
                dataset: x.jsonl
                target: {type: fake, timeoutSeconds: 1, retries: 1}
                scorers:
                  - {name: exact, type: exact}
                """, Path.of("."));
        var ds = new DatasetLoader().fromJsonl("one", "{\"id\":\"a\",\"input\":1,\"expected\":\"ok\"}");
        var runner = new Runner(ScorerRegistry.withBuiltins(), new ScorerContext(new OfflineJudge(), JudgeSpec.OFFLINE), new SecretRedactor());
        return runner.run(loaded.config(), loaded.configHash(), ds, target, Runner.Listener.NONE).results().get(0);
    }

    static com.lazydevs.agents.eval.target.Target target(java.util.concurrent.Callable<com.lazydevs.agents.eval.target.TargetResponse> call) {
        return new com.lazydevs.agents.eval.target.Target() {
            @Override public String version() { return "v1"; }
            @Override public com.lazydevs.agents.eval.target.TargetResponse invoke(EvalCase c, int trial) throws Exception { return call.call(); }
        };
    }

    @Test
    void waitingForARateLimitDoesNotCountTowardTheTimeoutButOtherTimeDoes() {
        var waited = runOne(target(() -> {
            var wait = com.lazydevs.agents.eval.limit.RateLimitWait.current();
            wait.started();
            try {
                Thread.sleep(1500);
            } finally {
                wait.ended();
            }
            return com.lazydevs.agents.eval.target.TargetResponse.ofOutput(com.lazydevs.agents.eval.json.Json.text("ok"));
        }));
        assertThat(waited.trace().status()).as(waited.trace().error()).isEqualTo(Trace.OK);
        // The wait is not the agent's doing either, so a latency limit does not see it. It is on the trace by itself.
        assertThat(waited.trace().latencyMs()).isLessThan(1000);
        var budget = ScorerRegistry.withBuiltins().get("budget").score(null, waited.trace(), Json.parse("{\"maxLatencyMs\":1000}"), null, null);
        assertThat(budget.passed()).as(budget.reason()).isTrue();
        assertThat(Summaries.of(List.of(waited)).meanLatencyMs()).isLessThan(1000);
        var slow = runOne(target(() -> {
            Thread.sleep(20_000);
            return null;
        }));
        assertThat(slow.trace().status()).isEqualTo(Trace.TIMEOUT);
    }

    @Test
    void aFailedCallKeepsItsStepsAndIsNotRepeatedAfterItGaveUpWaiting() {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var now = java.time.Instant.now();
        var step = new com.lazydevs.agents.eval.model.Span("s1", "root", com.lazydevs.agents.eval.model.Span.MODEL, "chat m", null, null, now, now, null, null, "rate_limited: 429");
        var r = runOne(target(() -> {
            calls.incrementAndGet();
            com.lazydevs.agents.eval.limit.RateLimitWait.current().giveUp();
            throw new com.lazydevs.agents.eval.target.TargetFailure("rate limited by m after waiting 60 s", com.lazydevs.agents.eval.model.ModelInfo.UNKNOWN,
                    new com.lazydevs.agents.eval.model.Usage(10, 2, 0), List.of(step));
        }));
        assertThat(r.errored()).isTrue();
        assertThat(r.trace().error()).isEqualTo("rate limited by m after waiting 60 s");
        assertThat(r.trace().spans()).containsExactly(step);
        assertThat(r.trace().usage().inputTokens()).isEqualTo(10);
        assertThat(calls).hasValue(1);
    }

    @Test
    void aScorerThatFailedIsLeftOutOfTheCaseScoreAndIsShownAsAnError() {
        com.lazydevs.agents.eval.judge.JudgeGateway down = req -> {
            throw new IllegalStateException("judge is down");
        };
        var specs = List.of(new com.lazydevs.agents.eval.config.ScorerSpec("answer", "exact", 1.0, null, null),
                new com.lazydevs.agents.eval.config.ScorerSpec("judge", "llm_judge", 3.0, null, Json.parse("{\"rubric\":\"is it right?\"}")));
        var ctx = new ScorerContext(down, new JudgeSpec("p", "m", null, null));
        var scorer = new CaseScorer(ScorerRegistry.withBuiltins(), specs, 0.7, ctx);
        var right = scorer.score(new EvalCase("a", Json.text("q"), Map.of("answer", Json.text("yes")), List.of()), TestData.trace(Json.text("yes"), List.of(), null));
        assertThat(right.outcome()).isEqualTo(CaseResult.ERROR);
        assertThat(right.weightedScore()).isEqualTo(1.0);

        var run = outcomes("r", 1, 0, 0);
        var shown = new ExperimentResult(run.id(), run.name(), run.startedAt(), run.finishedAt(), run.stamp(), run.trials(), run.passThreshold(),
                run.experimentThreshold(), List.of(right), Summaries.of(List.of(right)));
        String line = com.lazydevs.agents.eval.report.ConsoleReport.results(shown, r -> true).lines().skip(1).findFirst().orElseThrow();
        assertThat(line).contains("judge is down").containsPattern("error +error ").doesNotContain("0.00", "1.00");
    }

    @Test
    void configSecretsComeFromEnvAndAreRedacted() {
        SecretRedactor red = new SecretRedactor();
        var loader = new ConfigLoader(k -> k.equals("AGENT_TOKEN") ? "tok-1234567890abcdef" : null, red);
        var l = loader.parse(CONFIG.replace("type: fake,", "type: fake, headers: {Authorization: \"${env:AGENT_TOKEN}\"},"), Path.of("."));
        assertThat(l.config().target().headers().get("Authorization")).isEqualTo("tok-1234567890abcdef");
        assertThat(red.redact("Authorization: tok-1234567890abcdef")).doesNotContain("tok-1234567890abcdef");
        assertThatThrownBy(() -> new ConfigLoader(k -> null, red).parse(CONFIG.replace("type: fake,", "type: fake, url: \"${env:MISSING}\","), Path.of(".")))
                .hasMessageContaining("MISSING");
    }

    @Test
    void datasetErrorsCarryLineNumbers() {
        assertThatThrownBy(() -> new DatasetLoader().fromJsonl("x", "{\"id\":\"a\",\"input\":1}\n{bad json\n{\"id\":\"a\",\"input\":2}\n{\"id\":\"z\"}"))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("line 2: invalid JSON")
                .hasMessageContaining("line 4: missing 'input'")
                .hasMessageContaining("duplicate id 'a'");
        var csv = new DatasetLoader().fromCsv("x", "id,input,expected,tags,expect.judge\n1,\"hello, world\",hi,a|b,\"{\"\"mustMention\"\":[\"\"hi\"\"]}\"\n");
        assertThat(csv.cases().get(0).input().asString()).isEqualTo("hello, world");
        assertThat(csv.cases().get(0).tags()).containsExactly("a", "b");
        assertThat(csv.cases().get(0).expectations().get("judge").path("mustMention").get(0).asString()).isEqualTo("hi");
        assertThatThrownBy(() -> new DatasetLoader().fromCsv("x", "id,input\n1,a,extra\n")).hasMessageContaining("line 2");
    }

    @Test
    void fisherMatchesKnownValues() {
        // R: fisher.test(matrix(c(3,1,1,3),2))$p.value = 0.4857
        assertThat(FisherExact.twoSided(3, 1, 1, 3)).isCloseTo(0.4857, org.assertj.core.data.Offset.offset(1e-3));
        // R: fisher.test(matrix(c(45,5,25,25),2))$p.value ~= 1.2e-05
        assertThat(FisherExact.twoSided(45, 5, 25, 25)).isLessThan(1e-4);
        assertThat(FisherExact.twoSided(10, 0, 10, 0)).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-9));
    }

    static VersionStamp stamp(String agent, String config, Set<String> models) {
        return new VersionStamp("all-about-agents/1.0.0", "ds1", config, agent, Map.of("x", "exact/1"), null, null, Map.of(), models);
    }

    static ExperimentResult result(String id, VersionStamp s, int cases, int trials, double passRate, int seed) {
        List<CaseResult> rs = new ArrayList<>();
        java.util.Random rnd = new java.util.Random(seed);
        for (int i = 0; i < cases; i++) {
            for (int t = 1; t <= trials; t++) {
                boolean pass = rnd.nextDouble() < passRate;
                var trace = new com.lazydevs.agents.eval.model.Trace("trace/v1", "c" + i, t, "v", "ok", null, Json.text(""),
                        List.of(), null, ModelInfo.UNKNOWN, Usage.ZERO, null, null, List.of(), List.of());
                rs.add(new CaseResult("c" + i, t, List.of(), pass ? "pass" : "fail", pass ? 1 : 0, null, Map.of(), trace));
            }
        }
        return new ExperimentResult(id, "canary", null, null, s, trials, 1, 0.8, rs, Summaries.of(rs));
    }

    @Test
    void driftIsDetectedAndAttributedExternalWhenOnlyTheModelChanged() {
        var base = result("b", stamp("agent@1", "cfg1", Set.of("gpt#fp_a")), 30, 3, 0.92, 1);
        var same = result("s", stamp("agent@1", "cfg1", Set.of("gpt#fp_a")), 30, 3, 0.92, 2);
        var swapped = result("w", stamp("agent@1", "cfg1", Set.of("gpt#fp_b")), 30, 3, 0.62, 3);
        var det = new DriftDetector(DriftDetector.Settings.DEFAULT);
        assertThat(det.compare(base, same).alert()).isFalse();
        var rep = det.compare(base, swapped);
        assertThat(rep.alert()).isTrue();
        assertThat(rep.verdict()).isEqualTo(DriftDetector.Verdict.DROPPED);
        assertThat(rep.headline()).startsWith("DRIFT down, EXTERNAL");
        // The same move the other way is good news: not an alert, not worded as drift, and no reason to block.
        var up = det.compare(swapped, base);
        assertThat(up.alert()).isFalse();
        assertThat(up.verdict()).isEqualTo(DriftDetector.Verdict.IMPROVED);
        assertThat(up.headline()).startsWith("IMPROVED").doesNotContainIgnoringCase("drift");
        assertThat(new ReleaseGate(ReleaseGate.Settings.DEFAULT).evaluate(base, swapped, List.of()).pass()).isTrue();
        assertThat(ReliabilityReport.html(base, up, null)).contains("lead ok").doesNotContain("lead bad");
        assertThat(rep.attribution().label()).isEqualTo(Attribution.Label.EXTERNAL);
        assertThat(rep.attribution().summary()).contains("fp_b");
        assertThat(rep.comparison().regressed()).isPositive();
    }

    /** One trial per case: the first {@code failed} are wrong answers, the next {@code errored} have no answer, the rest pass. */
    static ExperimentResult outcomes(String id, int cases, int failed, int errored) {
        List<CaseResult> rs = new ArrayList<>();
        for (int i = 0; i < cases; i++) {
            boolean error = i >= failed && i < failed + errored;
            var trace = error ? Trace.failure("c" + i, 1, "v", Trace.ERROR, "every model in the route failed", java.time.Instant.EPOCH)
                    : new Trace("trace/v1", "c" + i, 1, "v", "ok", null, Json.text(""), List.of(), null, ModelInfo.UNKNOWN, Usage.ZERO, null, null, List.of(), List.of());
            String outcome = error ? CaseResult.ERROR : i < failed ? CaseResult.FAIL : CaseResult.PASS;
            rs.add(new CaseResult("c" + i, 1, List.of(), outcome, 0, null, Map.of(), trace));
        }
        return new ExperimentResult(id, "canary", null, null, stamp("a", "c", Set.of()), 1, 1, 0.5, rs, Summaries.of(rs));
    }

    static DriftDetector.Report drift(ExperimentResult base, ExperimentResult now) {
        return new DriftDetector(DriftDetector.Settings.DEFAULT).compare(base, now);
    }

    @Test
    void erroredCaseRunsAreLeftOutOfTheComparisonAndCounted() {
        var rep = drift(outcomes("b", 50, 0, 1), outcomes("c", 50, 0, 10));
        assertThat(rep.verdict()).isEqualTo(DriftDetector.Verdict.NONE);
        assertThat(rep.currentRate()).isEqualTo(1);
        assertThat(rep.baselineN()).isEqualTo(49);
        assertThat(rep.currentN()).isEqualTo(40);
        assertThat(rep.baselineErrors()).isEqualTo(1);
        assertThat(rep.currentErrors()).isEqualTo(10);
        assertThat(rep.headline()).contains("errored and left out: 1 before, 10 now");
        assertThat(rep.comparison().regressions()).isEmpty();
        assertThat(rep.comparison().errored()).hasSize(10).allMatch(c -> c.currentRate() == null);
        assertThat(rep.comparison().errored().get(1).currentReason()).contains("every model in the route failed");
        // A real drop among the cases that did answer is still a drop.
        assertThat(drift(outcomes("b", 50, 0, 0), outcomes("c", 50, 15, 5)).verdict()).isEqualTo(DriftDetector.Verdict.DROPPED);
    }

    @Test
    void tooManyErrorsOnEitherSideMeanTheCheckIsInconclusive() {
        // Exactly 20% may be left out; one more may not.
        assertThat(drift(outcomes("b", 50, 0, 0), outcomes("c", 50, 0, 10)).verdict()).isEqualTo(DriftDetector.Verdict.NONE);
        var now = drift(outcomes("b", 50, 0, 0), outcomes("c", 50, 0, 11));
        assertThat(now.verdict()).isEqualTo(DriftDetector.Verdict.INCONCLUSIVE);
        assertThat(now.alert()).isFalse();
        assertThat(now.headline()).startsWith("Could not check: 11 of 50 case runs errored now").doesNotContain("No drift");
        assertThat(drift(outcomes("b", 50, 0, 11), outcomes("c", 50, 0, 0)).headline()).startsWith("Could not check: 11 of 50 case runs errored before");
        assertThat(drift(outcomes("b", 50, 0, 0), outcomes("c", 50, 0, 50)).verdict()).isEqualTo(DriftDetector.Verdict.INCONCLUSIVE);
        assertThat(ReliabilityReport.html(outcomes("c", 50, 0, 11), now, null)).contains("lead bad").contains("Could not check");
    }

    @Test
    void errorsNeverMakeTheGateEasierToPass() {
        var gate = new ReleaseGate(ReleaseGate.Settings.DEFAULT);
        var clean = outcomes("b", 50, 0, 0);
        // Not enough errors to be inconclusive, but fewer case runs passed than noise explains: blocked, as it always was.
        var some = gate.evaluate(outcomes("c", 50, 0, 8), clean, List.of());
        assertThat(some.drift().verdict()).isEqualTo(DriftDetector.Verdict.NONE);
        assertThat(some.pass()).isFalse();
        assertThat(some.reasons()).anyMatch(r -> r.contains("counting errors"));
        // Too many errors to compare.
        assertThat(gate.evaluate(outcomes("c", 50, 0, 20), clean, List.of()).pass()).isFalse();
        assertThat(gate.evaluate(clean, outcomes("b", 50, 0, 20), List.of()).pass()).isFalse();
        // One stray error is noise.
        assertThat(gate.evaluate(outcomes("c", 50, 0, 1), clean, List.of()).pass()).isTrue();
    }

    @Test
    void unknownCostIsNotZeroAndMakesATotalPartial() {
        Usage known = new Usage(10, 5, 0.25), unknown = Usage.unpriced(10, 5);
        assertThat(known.plus(unknown)).isEqualTo(new Usage(20, 10, 0.25, true));
        assertThat(Usage.cost(0, true)).isEqualTo("price unknown");
        assertThat(Usage.cost(0.25, true)).isEqualTo("$0.2500 (partial)");
        assertThat(Usage.cost(0, false)).isEqualTo("$0.0000");
        // Usage stored before the flag existed: a cost was always written as 0, so 0 with tokens means unknown.
        assertThat(Json.MAPPER.readValue("{\"inputTokens\":9,\"outputTokens\":1,\"costUsd\":0}", Usage.class).costUnknown()).isTrue();
        assertThat(Json.MAPPER.readValue("{\"inputTokens\":9,\"outputTokens\":1,\"costUsd\":0.1}", Usage.class).costUnknown()).isFalse();
        assertThat(Json.MAPPER.readValue("{\"inputTokens\":0,\"outputTokens\":0,\"costUsd\":0}", Usage.class).costUnknown()).isFalse();
    }

    @Test
    void aCostBudgetThatCannotBeCheckedIsAnErrorAndNotAPass() {
        var scorer = new com.lazydevs.agents.eval.scoring.builtin.BudgetScorer();
        var limit = Json.parse("{\"maxCostUsd\":0.1}");
        java.util.function.Function<Usage, ScoreResult> score = u -> scorer.score(null, new Trace("trace/v1", "c", 1, "v", "ok", null, null, List.of(), null,
                ModelInfo.UNKNOWN, u, java.time.Instant.EPOCH, java.time.Instant.EPOCH, List.of(), List.of()), null, limit, null);
        assertThat(score.apply(new Usage(1, 1, 0.05)).value()).isEqualTo(1);
        assertThat(score.apply(Usage.unpriced(1, 1)).errored()).isTrue();
        // What is known is already over the limit.
        assertThat(score.apply(new Usage(1, 1, 0.2, true)).reason()).startsWith("cost $0.2");
    }

    @Test
    void attributionIsInternalWhenTheTeamChangedSomething() {
        var base = result("b", stamp("agent@1", "cfg1", Set.of("m")), 30, 3, 0.9, 1);
        var cur = result("c", stamp("agent@2", "cfg1", Set.of("m")), 30, 3, 0.5, 4);
        var rep = new DriftDetector(DriftDetector.Settings.DEFAULT).compare(base, cur);
        assertThat(rep.attribution().label()).isEqualTo(Attribution.Label.INTERNAL);
        assertThat(rep.attribution().summary()).contains("agent version agent@1 -> agent@2");
        var gate = new ReleaseGate(ReleaseGate.Settings.DEFAULT).evaluate(cur, base, List.of());
        assertThat(gate.pass()).isFalse();
        assertThat(gate.exitCode()).isEqualTo(1);
    }

    @Test
    void comparisonListsRegressionsAndImprovements() {
        var base = result("b", stamp("a", "c", Set.of()), 20, 1, 0.5, 7);
        var cur = result("c", stamp("a", "c", Set.of()), 20, 1, 0.5, 8);
        var cmp = RunComparison.compare(base, cur);
        assertThat(cmp.regressed() + cmp.improved() + cmp.same()).isEqualTo(20);
    }
}
