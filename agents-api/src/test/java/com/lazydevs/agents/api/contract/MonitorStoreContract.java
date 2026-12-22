package com.lazydevs.agents.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.store.MonitorStore;
import com.lazydevs.agents.api.store.MonitorStore.Monitor;
import com.lazydevs.agents.api.store.MonitorStore.OnlineScore;
import com.lazydevs.agents.eval.config.JudgeSpec;
import com.lazydevs.agents.eval.config.ScorerSpec;
import com.lazydevs.agents.eval.json.Json;

/** What every {@link MonitorStore} must do: keep monitors and scores per agent, newest first, never mixing tenants. */
public abstract class MonitorStoreContract {

    protected abstract MonitorStore newStore();

    @Test
    void keepsMonitorsAndScores() {
        MonitorStore s = newStore();
        var spec = new ScorerSpec("shape", "json_schema", null, true, Json.parse("{\"schema\":{\"type\":\"object\"}}"));
        s.put("t1", new Monitor("triage", 0.25, List.of(spec), new JudgeSpec("p", "m", 0.0, 200), 0.7, true, "alice", null));
        Monitor m = s.find("t1", "triage").orElseThrow();
        assertThat(m.rate()).isEqualTo(0.25);
        assertThat(m.scorers()).containsExactly(spec);
        assertThat(m.judge().model()).isEqualTo("m");
        assertThat(m.updatedBy()).isEqualTo("alice");
        assertThat(m.updatedAt()).isNotNull();
        s.put("t1", new Monitor("triage", 1.0, List.of(spec), null, null, false, "bob", null));
        assertThat(s.find("t1", "triage").orElseThrow().enabled()).isFalse();

        OnlineScore a = s.record("t1", new OnlineScore(0, "triage", "1", "tr_1", "pass", 1.0, null, Json.parse("{\"shape\":{\"value\":1}}"), null, null));
        s.record("t1", new OnlineScore(0, "triage", "1", "tr_2", "fail", 0.0, "shape", Json.object(), null, null));
        s.record("t1", new OnlineScore(0, "other", "1", "tr_3", "pass", 1.0, null, Json.object(), null, null));
        assertThat(a.seq()).isPositive();
        assertThat(a.createdAt()).isNotNull();
        List<OnlineScore> recent = s.recent("t1", "triage", 10);
        assertThat(recent).extracting(OnlineScore::traceId).containsExactly("tr_2", "tr_1");
        assertThat(recent.get(0).gateFailed()).isEqualTo("shape");
        assertThat(recent.get(1).scores().at("/shape/value").asInt()).isEqualTo(1);
        assertThat(s.recent("t1", "triage", 1)).hasSize(1);
        assertThat(recent.get(0).error()).isNull();
        s.record("t1", new OnlineScore(0, "triage", "1", "tr_4", "error", 0.0, null, Json.object(), "rate limited", null));
        assertThat(s.recent("t1", "triage", 1).get(0).error()).isEqualTo("rate limited");
        assertThat(s.recent("t1", "triage", 1).get(0).errored()).isTrue();
    }

    @Test
    void neverCrossesTenants() {
        MonitorStore s = newStore();
        s.put("t1", new Monitor("triage", 1.0, List.of(), null, null, true, "alice", null));
        s.record("t1", new OnlineScore(0, "triage", "1", "tr_1", "pass", 1.0, null, Json.object(), null, null));
        assertThat(s.find("t2", "triage")).isEmpty();
        assertThat(s.recent("t2", "triage", 10)).isEmpty();
    }
}
