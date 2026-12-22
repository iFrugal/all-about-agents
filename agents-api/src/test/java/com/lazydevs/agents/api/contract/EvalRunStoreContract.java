package com.lazydevs.agents.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.store.EvalRunStore;
import com.lazydevs.agents.api.store.EvalRunStore.EvalRun;
import com.lazydevs.agents.api.store.EvalRunStore.Status;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.Trace;

/**
 * What every {@link EvalRunStore} must do: checkpoint case trials, and fence writes so only the execution that holds
 * a run can change it. A run can be taken over only when it failed or its heartbeat is stale.
 */
public abstract class EvalRunStoreContract {

    protected abstract EvalRunStore newStore();

    static Timestamp t(long s) {
        return Timestamp.from(Instant.ofEpochSecond(1_800_000_000L + s));
    }

    static CaseResult result(String id, int trial) {
        return new CaseResult(id, trial, List.of(), CaseResult.PASS, 1.0, null, Map.of(),
                Trace.failure(id, trial, "v", Trace.OK, null, Instant.ofEpochSecond(1_800_000_000L)));
    }

    @Test
    void checkpointsAndFencesAnOldExecution() {
        EvalRunStore s = newStore();
        s.create(new EvalRun("er_1", "t1", "suite.yaml", "ch", "dh", Status.RUNNING, 0, 3, null, null, null, null, "alice", "A", t(0), t(0)));
        assertThat(s.saveCase("t1", "er_1", "A", result("c1", 1))).isTrue();
        assertThat(s.saveCase("t1", "er_1", "A", result("c1", 1))).isFalse();
        assertThat(s.progress("t1", "er_1", "A", 1, t(10))).isTrue();

        // Still fresh: no take-over. Stale: B takes over, and A can no longer write.
        assertThat(s.claim("t1", "er_1", "B", t(5), t(20))).isFalse();
        assertThat(s.claim("t1", "er_1", "B", t(15), t(20))).isTrue();
        assertThat(s.saveCase("t1", "er_1", "A", result("c2", 1))).isFalse();
        assertThat(s.progress("t1", "er_1", "A", 2, t(21))).isFalse();
        assertThat(s.finish("t1", "er_1", "A", Status.DONE, "exp_a", 1.0, 0, null, t(22))).isFalse();

        assertThat(s.saveCase("t1", "er_1", "B", result("c2", 1))).isTrue();
        assertThat(s.cases("t1", "er_1")).extracting(CaseResult::caseId).containsExactly("c1", "c2");
        assertThat(s.cases("t2", "er_1")).isEmpty();

        assertThat(s.finish("t1", "er_1", "B", Status.FAILED, null, null, null, "provider down", t(30))).isTrue();
        EvalRun failed = s.find("t1", "er_1").orElseThrow();
        assertThat(failed.status()).isEqualTo(Status.FAILED);
        assertThat(failed.error()).isEqualTo("provider down");
        assertThat(failed.done()).isEqualTo(1);
        assertThat(failed.scorerErrors()).isNull();

        // A failed run can be resumed at once; a finished one never.
        assertThat(s.claim("t1", "er_1", "C", t(0), t(40))).isTrue();
        assertThat(s.find("t1", "er_1").orElseThrow().error()).isNull();
        assertThat(s.finish("t1", "er_1", "C", Status.DONE, "exp_c", 0.5, 3, null, t(50))).isTrue();
        assertThat(s.claim("t1", "er_1", "D", t(100), t(60))).isFalse();
        EvalRun done = s.find("t1", "er_1").orElseThrow();
        assertThat(done.experimentId()).isEqualTo("exp_c");
        assertThat(done.passRate()).isEqualTo(0.5);
        assertThat(done.scorerErrors()).isEqualTo(3);

        assertThat(s.find("t2", "er_1")).isEmpty();
        assertThat(s.claim("t2", "er_1", "E", t(1000), t(60))).isFalse();
        s.create(new EvalRun("er_2", "t1", "suite.yaml", "ch", "dh", Status.RUNNING, 0, 1, null, null, null, null, "alice", "A", t(5), t(5)));
        assertThat(s.list("t1", 10)).extracting(EvalRun::id).containsExactly("er_2", "er_1");
    }

    @Test
    void anErroredCheckpointCanBeReplacedByItsNextAttempt() {
        EvalRunStore s = newStore();
        s.create(new EvalRun("er_1", "t1", "suite.yaml", "ch", "dh", Status.RUNNING, 0, 2, null, null, null, null, "alice", "A", t(0), t(0)));
        CaseResult errored = new CaseResult("c1", 1, List.of(), CaseResult.ERROR, 0, null, Map.of(),
                Trace.failure("c1", 1, "v", Trace.ERROR, "rate limited", Instant.ofEpochSecond(1_800_000_000L)));
        assertThat(s.saveCase("t1", "er_1", "A", errored)).isTrue();
        CaseResult second = result("c1", 2), better = result("c1", 1);
        assertThat(s.saveCase("t1", "er_1", "A", second)).isTrue();

        assertThat(s.replaceCase("t1", "er_1", "B", result("c1", 1))).as("another owner").isFalse();
        assertThat(s.replaceCase("t2", "er_1", "A", result("c1", 1))).as("another tenant").isFalse();
        assertThat(s.replaceCase("t1", "er_1", "A", result("c9", 1))).as("never saved").isFalse();
        assertThat(s.cases("t1", "er_1")).extracting(Json::write).containsExactly(Json.write(errored), Json.write(second));

        assertThat(s.replaceCase("t1", "er_1", "A", better)).isTrue();
        assertThat(s.cases("t1", "er_1")).extracting(Json::write).containsExactly(Json.write(better), Json.write(second));
        assertThat(s.finish("t1", "er_1", "A", Status.FAILED, null, null, null, "stopped", t(9))).isTrue();
        assertThat(s.replaceCase("t1", "er_1", "A", errored)).as("the run has ended").isFalse();
    }

    @Test
    void aCheckpointKeepsWhatTheSummaryNeeds() {
        EvalRunStore s = newStore();
        s.create(new EvalRun("er_1", "t1", "suite.yaml", "ch", "dh", Status.RUNNING, 0, 1, null, null, null, null, "alice", "A", t(0), t(0)));
        Instant at = Instant.ofEpochSecond(1_800_000_000L);
        Trace trace = new Trace(Trace.SCHEMA_VERSION, "c1", 1, "v", Trace.OK, null, Json.text("hi"), List.of(), null,
                com.lazydevs.agents.eval.model.ModelInfo.UNKNOWN, com.lazydevs.agents.eval.model.Usage.unpriced(10, 2), at, at.plusSeconds(9), List.of(), List.of())
                .withWaited(java.time.Duration.ofSeconds(7));
        CaseResult r = new CaseResult("c1", 1, List.of("tag"), CaseResult.PASS, 1.0, null,
                Map.of("tone", com.lazydevs.agents.eval.model.ScoreResult.error("the judge is down")), trace);
        assertThat(s.saveCase("t1", "er_1", "A", r)).isTrue();
        CaseResult back = s.cases("t1", "er_1").getFirst();
        assertThat(back.trace().usage()).isEqualTo(trace.usage());
        assertThat(back.trace().waitedMs()).isEqualTo(7000);
        assertThat(back.trace().latencyMs()).isEqualTo(2000);
        assertThat(back.tags()).containsExactly("tag");
        assertThat(back.scores().get("tone").errored()).isTrue();
    }
}
