package com.lazydevs.agents.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.eval.analysis.FailureClusters;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.ScoreResult;
import com.lazydevs.agents.eval.model.Trace;

class FailureClustersTest {

    static CaseResult failed(String id, String scorer, String reason) {
        Trace t = Trace.failure(id, 1, "v", Trace.OK, null, Instant.EPOCH);
        return new CaseResult(id, 1, List.of(), CaseResult.FAIL, 0.0, scorer, Map.of(scorer, new ScoreResult(0.0, ScoreResult.FAIL, reason, Map.of()),
                "other", new ScoreResult(1.0, ScoreResult.PASS, null, Map.of())), t);
    }

    static CaseResult crashed(String id, String error) {
        return new CaseResult(id, 1, List.of(), CaseResult.ERROR, 0.0, null, Map.of(), Trace.failure(id, 1, "v", Trace.TIMEOUT, error, Instant.EPOCH));
    }

    @Test
    void groupsFailuresByHowAndWhyTheyFailed() {
        var results = List.of(
                failed("c1", "category", "field category: expected \"refund\" but was \"shipping\""),
                failed("c2", "category", "field category: expected \"damage\" but was \"shipping\""),
                failed("c3", "category", "field category: expected \"refund\" but was \"other\""),
                failed("c4", "tone", "The reply is rude and dismissive to the customer"),
                failed("c5", "tone", "Reply was rude, dismissive of the customer complaint"),
                crashed("c6", "no response within 30 s"),
                crashed("c7", "no response within 60 s"),
                new CaseResult("c8", 1, List.of(), CaseResult.PASS, 1.0, null, Map.of(), Trace.failure("c8", 1, "v", Trace.OK, null, Instant.EPOCH)));
        var clusters = new FailureClusters(0.5).of(results);
        assertThat(clusters).extracting(FailureClusters.Cluster::size).containsExactly(3, 2, 2);
        assertThat(clusters.get(0).cases()).containsExactly("c1", "c2", "c3");
        assertThat(clusters.get(0).label()).startsWith("category failed");
        assertThat(clusters.get(0).words()).contains("category", "expected");
        assertThat(clusters).anySatisfy(c -> {
            assertThat(c.cases()).containsExactly("c6", "c7");
            assertThat(c.label()).startsWith("Run timeout");
        });
        assertThat(clusters).anySatisfy(c -> assertThat(c.cases()).containsExactly("c4", "c5"));
        assertThat(Json.write(clusters)).doesNotContain("c8");
    }

    @Test
    void casesThatCouldNotBeCheckedAreNotMixedWithWrongAnswers() {
        Trace t = Trace.failure("e", 1, "v", Trace.OK, null, Instant.EPOCH);
        var right = new ScoreResult(1.0, ScoreResult.PASS, null, Map.of());
        var broken = ScoreResult.error("the tone of the reply is rude");
        var results = List.of(
                failed("w1", "tone", "the tone of the reply is rude"),
                failed("w2", "tone", "the tone of the reply is rude"),
                // The same scorer with the same words, but it gave no verdict.
                new CaseResult("e1", 1, List.of(), CaseResult.ERROR, 1.0, null, Map.of("tone", broken, "other", right), t),
                // One scorer failed the case and another could not check it: still no verdict.
                new CaseResult("e2", 1, List.of(), CaseResult.ERROR, 0.0, null, Map.of("tone", broken,
                        "other", ScoreResult.fail("wrong")), t),
                // An advisory judge that broke or said no is not why the case failed.
                new CaseResult("w3", 1, List.of(), CaseResult.FAIL, 0.0, null, Map.of("tone", ScoreResult.fail("the tone of the reply is rude"),
                        "judge", ScoreResult.error("provider down").withMetadata(Map.of("advisory", true))), t));
        var clusters = new FailureClusters(0.5).of(results);
        assertThat(clusters).hasSize(2);
        assertThat(clusters.get(0).cases()).containsExactly("w1", "w2", "w3");
        assertThat(clusters.get(0).label()).startsWith("tone failed");
        assertThat(clusters.get(1).cases()).containsExactly("e1", "e2");
        assertThat(clusters.get(1).label()).startsWith("Could not check: tone gave no verdict");
        assertThat(clusters.get(1).scorers()).containsExactly("tone");
    }

    @Test
    void unrelatedReasonsStayApart() {
        var clusters = new FailureClusters(0.5).of(List.of(
                failed("a", "judge", "Ignores the refund policy window entirely"),
                failed("b", "judge", "Leaks the customer's email address in the reply")));
        assertThat(clusters).hasSize(2);
    }
}
