package com.lazydevs.agents.api.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.store.ResultStore;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.model.ScorerErrors;
import com.lazydevs.agents.eval.model.Summary;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.model.VersionStamp;

/**
 * What every {@link ResultStore} must do. A new backend (Mongo, Cosmos, a REST service) passes by extending this
 * class and returning a fresh, empty store.
 */
public abstract class ResultStoreContract {

    protected abstract ResultStore newStore();

    static ExperimentResult experiment(String id, String name, Instant at, double passRate) {
        var trace = Trace.failure("c1", 1, "agent@1", Trace.ERROR, "boom", at);
        var c = new CaseResult("c1", 1, List.of("t"), CaseResult.ERROR, 0, null, Map.of(), trace);
        var summary = new Summary(1, 0, 0, 1, passRate, Map.of(), Map.of(), 1.0, 0, 0, 0, 1, List.of(),
                Map.of("judge", new ScorerErrors(2, 3, "boom")), false);
        var stamp = new VersionStamp("p", "d", "cfg", "agent@1", Map.of(), null, null, Map.of(), Set.of());
        return new ExperimentResult(id, name, at, at.plusSeconds(1), stamp, 1, 1.0, 0.5, List.of(c), summary);
    }

    @Test
    void savesAndFindsWithinTheTenantOnly() {
        ResultStore s = newStore();
        s.save("t1", experiment("exp_a", "canary", Instant.parse("2026-12-01T00:00:00Z"), 1.0));
        assertThat(s.find("t1", "exp_a")).get().satisfies(r -> {
            assertThat(r.name()).isEqualTo("canary");
            assertThat(r.results()).hasSize(1);
            assertThat(r.summary().scorerErrors()).containsEntry("judge", new ScorerErrors(2, 3, "boom"));
        });
        assertThat(s.find("t2", "exp_a")).isEmpty();
        assertThat(s.list("t2", null, 10)).isEmpty();
    }

    @Test
    void listsNewestFirstAndFiltersByName() {
        ResultStore s = newStore();
        s.save("t1", experiment("exp_1", "canary", Instant.parse("2026-12-01T00:00:00Z"), 1.0));
        s.save("t1", experiment("exp_2", "canary", Instant.parse("2026-12-02T00:00:00Z"), 0.4));
        s.save("t1", experiment("exp_3", "other", Instant.parse("2026-12-03T00:00:00Z"), 1.0));
        assertThat(s.list("t1", "canary", 10)).extracting(ResultStore.ExperimentRow::id).containsExactly("exp_2", "exp_1");
        assertThat(s.list("t1", null, 2)).extracting(ResultStore.ExperimentRow::id).containsExactly("exp_3", "exp_2");
        assertThat(s.list("t1", "canary", 10).get(0).passed()).isFalse();
        assertThat(s.list("t1", "canary", 10).get(0).scorerErrors()).isEqualTo(2);
        assertThat(s.latestId("t1", "canary")).contains("exp_2");
    }

    @Test
    void baselinesPointAtExistingExperimentsOfTheTenant() {
        ResultStore s = newStore();
        s.save("t1", experiment("exp_b", "canary", Instant.parse("2026-12-01T00:00:00Z"), 1.0));
        assertThatThrownBy(() -> s.setBaseline("t1", "canary", "exp_missing")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> s.setBaseline("t2", "canary", "exp_b")).isInstanceOf(IllegalArgumentException.class);
        s.setBaseline("t1", "canary", "exp_b");
        s.setBaseline("t1", "canary", "exp_b");
        assertThat(s.baseline("t1", "canary")).contains("exp_b");
        assertThat(s.baseline("t2", "canary")).isEmpty();
        assertThat(s.baselines("t1")).singleElement().satisfies(b -> {
            assertThat(b.name()).isEqualTo("canary");
            assertThat(b.experimentId()).isEqualTo("exp_b");
        });
    }
}
