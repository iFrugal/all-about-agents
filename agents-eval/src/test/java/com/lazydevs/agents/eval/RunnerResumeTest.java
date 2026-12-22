package com.lazydevs.agents.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.eval.config.ConfigLoader;
import com.lazydevs.agents.eval.config.JudgeSpec;
import com.lazydevs.agents.eval.dataset.DatasetLoader;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.judge.OfflineJudge;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.model.ModelInfo;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.eval.run.Runner;
import com.lazydevs.agents.eval.scoring.ScorerContext;
import com.lazydevs.agents.eval.scoring.ScorerRegistry;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.eval.target.Target;
import com.lazydevs.agents.eval.target.TargetFailure;
import com.lazydevs.agents.eval.target.TargetResponse;

/** A run reports each case as it finishes, and continues from the case runs an earlier part of it finished. */
class RunnerResumeTest {

    static final String CASES = """
            {"id":"b","input":"b","expectations":{"says":["good"]}}
            {"id":"a","input":"a","expectations":{"says":["good"]}}
            {"id":"c","input":"c","expectations":{"says":["good"]}}
            """;

    interface Agent {
        TargetResponse answer(String id, int trial) throws Exception;
    }

    static TargetResponse says(String text, Usage usage) {
        return new TargetResponse(Json.text(text), List.of(), null, ModelInfo.UNKNOWN, usage, List.of(), List.of());
    }

    static ExperimentResult run(int concurrency, int trials, Agent agent, Runner.Listener listener, List<CaseResult> prior, Instant started) {
        var loaded = new ConfigLoader(k -> null, new SecretRedactor()).parse("""
                name: unit
                dataset: cases.jsonl
                target: {type: fake, retries: 0, timeoutSeconds: 30}
                concurrency: %d
                trials: %d
                scorers: [{name: says, type: contains}]
                """.formatted(concurrency, trials), Path.of("."));
        Target target = new Target() {
            @Override public String version() { return "agent@1"; }
            @Override public TargetResponse invoke(EvalCase c, int trial) throws Exception { return agent.answer(c.id(), trial); }
        };
        return new Runner(ScorerRegistry.withBuiltins(), new ScorerContext(new OfflineJudge(), JudgeSpec.OFFLINE), SecretRedactor.global())
                .run(loaded.config(), loaded.configHash(), new DatasetLoader().fromJsonl("cases", CASES), target, listener, Set.of(), prior, started);
    }

    static List<String> keys(List<CaseResult> results) {
        return results.stream().map(r -> r.caseId() + r.trial()).toList();
    }

    @Test
    void casesAreReportedAsTheyFinishAndReturnedInDatasetOrder() {
        // Each case waits until the ones that come after it in the dataset have been reported.
        var a = new CountDownLatch(1);
        var c = new CountDownLatch(1);
        List<String> reported = new ArrayList<>();
        ExperimentResult r = run(6, 2, (id, trial) -> {
            if (!id.equals("c")) assertThat((id.equals("b") ? a : c).await(20, TimeUnit.SECONDS)).isTrue();
            return says("good", Usage.ZERO);
        }, (done, total, x) -> {
            assertThat(total).isEqualTo(6);
            reported.add(done + x.caseId());
            if (done == 2) c.countDown();
            if (done == 4) a.countDown();
        }, List.of(), Instant.now());
        assertThat(reported).containsExactly("1c", "2c", "3a", "4a", "5b", "6b");
        assertThat(keys(r.results())).containsExactly("b1", "b2", "a1", "a2", "c1", "c2");
    }

    @Test
    void aResumedRunKeepsVerdictsAndRunsErroredCasesAgain() {
        Set<String> rateLimited = Set.of("a2", "c1");
        Agent first = (id, trial) -> {
            if (rateLimited.contains(id + trial)) throw new TargetFailure("rate limited by x:y after waiting 60 s", null, new Usage(100, 1, 0.5), List.of());
            return says(id.equals("b") ? "bad" : "good", id.equals("b") ? Usage.unpriced(10, 2) : new Usage(10, 2, 0.25));
        };
        List<CaseResult> before = new ArrayList<>(run(1, 2, first, Runner.Listener.NONE, List.of(), Instant.now()).results());
        // c2 had not run yet when it stopped.
        before.removeIf(r -> r.caseId().equals("c") && r.trial() == 2);
        assertThat(before.stream().filter(CaseResult::errored)).hasSize(2);

        Set<String> asked = ConcurrentHashMap.newKeySet();
        List<Integer> done = new ArrayList<>();
        Instant started = Instant.parse("2026-03-02T10:00:00Z");
        ExperimentResult r = run(1, 2, (id, trial) -> {
            assertThat(asked.add(id + trial)).isTrue();
            return says("good", new Usage(10, 2, 0.25));
        }, (n, total, x) -> done.add(n), before, started);

        assertThat(asked).as("only the errored ones and the one that had not run").containsExactlyInAnyOrder("a2", "c1", "c2");
        assertThat(done).containsExactly(4, 5, 6);
        assertThat(keys(r.results())).containsExactly("b1", "b2", "a1", "a2", "c1", "c2");
        assertThat(r.startedAt()).isEqualTo(started);
        assertThat(r.summary().total()).isEqualTo(6);
        assertThat(r.summary().passed()).isEqualTo(4);
        assertThat(r.summary().failed()).isEqualTo(2);
        assertThat(r.summary().errors()).isZero();
        assertThat(r.summary().costUnknown()).as("two kept cases have no price").isTrue();
        // The failed attempts were paid for as well: 4 priced answers and 2 failures.
        assertThat(r.summary().totalCostUsd()).isEqualTo(4 * 0.25 + 2 * 0.5);
        assertThat(r.results().stream().mapToLong(x -> x.trace().usage().inputTokens()).sum()).isEqualTo(6 * 10 + 2 * 100);
    }

    @Test
    void aCaseThatKeepsFailingCountsEachAttemptOnce() {
        Agent down = (id, trial) -> { throw new TargetFailure("down", null, new Usage(100, 0, 0), List.of()); };
        List<CaseResult> results = List.of();
        for (int i = 0; i < 3; i++) results = run(3, 1, down, Runner.Listener.NONE, results, Instant.now()).results();
        assertThat(results).hasSize(3).allSatisfy(r -> assertThat(r.trace().usage().inputTokens()).isEqualTo(300));
    }

    @Test
    void aRunThatNobodyWantsAnyMoreStartsNoFurtherCases() {
        var calls = new AtomicInteger();
        long start = System.nanoTime();
        assertThatThrownBy(() -> run(1, 20, (id, trial) -> {
            calls.incrementAndGet();
            Thread.sleep(50);
            return says("good", Usage.ZERO);
        }, (done, total, r) -> {
            throw new IllegalStateException("taken over");
        }, List.of(), Instant.now())).hasMessageContaining("taken over");
        // The case that was running next may finish. The other 58 are not paid for.
        assertThat(calls.get()).isLessThanOrEqualTo(3);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
    }
}
