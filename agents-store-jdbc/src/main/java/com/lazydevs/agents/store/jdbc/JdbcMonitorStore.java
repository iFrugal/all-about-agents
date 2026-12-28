package com.lazydevs.agents.store.jdbc;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.annotation.Transactional;

import com.lazydevs.agents.api.store.MonitorStore;
import com.lazydevs.agents.eval.json.Json;

public class JdbcMonitorStore implements MonitorStore {

    private final JdbcClient jdbc;

    public JdbcMonitorStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void put(String tenant, Monitor m) {
        var def = new Monitor(m.agent(), m.rate(), m.scorers(), m.judge(), m.passThreshold(), m.enabled(), null, null);
        jdbc.sql("delete from monitors where tenant_id = ? and agent = ?").params(tenant, m.agent()).update();
        jdbc.sql("insert into monitors (tenant_id, agent, definition, updated_by, updated_at) values (?, ?, ?, ?, ?)")
                .params(tenant, m.agent(), Json.write(Json.MAPPER.valueToTree(def)), m.updatedBy(), new Timestamp(System.currentTimeMillis())).update();
    }

    @Override
    public Optional<Monitor> find(String tenant, String agent) {
        return jdbc.sql("select definition, updated_by, updated_at from monitors where tenant_id = ? and agent = ?").params(tenant, agent)
                .query().listOfRows().stream().findFirst().map(r -> {
                    Monitor m = Json.MAPPER.readValue((String) r.get("definition"), Monitor.class);
                    return new Monitor(m.agent(), m.rate(), m.scorers(), m.judge(), m.passThreshold(), m.enabled(),
                            (String) r.get("updated_by"), (Timestamp) r.get("updated_at"));
                });
    }

    @Override
    public OnlineScore record(String tenant, OnlineScore s) {
        var keys = new GeneratedKeyHolder();
        Timestamp now = new Timestamp(System.currentTimeMillis());
        jdbc.sql("insert into online_scores (tenant_id, agent, version, trace_id, outcome, score, gate_failed, scores, error, created_at) "
                        + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(tenant, s.agent(), s.version(), s.traceId(), s.outcome(), s.score(), s.gateFailed(), Json.write(s.scores()), s.error(), now)
                .update(keys, "seq");
        return new OnlineScore(keys.getKey().longValue(), s.agent(), s.version(), s.traceId(), s.outcome(), s.score(), s.gateFailed(), s.scores(), s.error(), now);
    }

    @Override
    public List<OnlineScore> recent(String tenant, String agent, int limit) {
        return jdbc.sql("select seq, agent, version, trace_id, outcome, score, gate_failed, scores, error, created_at from online_scores "
                        + "where tenant_id = ? and agent = ? order by seq desc limit ?")
                .params(tenant, agent, Math.max(1, limit)).query().listOfRows().stream().map(JdbcMonitorStore::toScore).toList();
    }

    private static OnlineScore toScore(Map<String, Object> r) {
        return new OnlineScore(((Number) r.get("seq")).longValue(), (String) r.get("agent"), (String) r.get("version"), (String) r.get("trace_id"),
                (String) r.get("outcome"), ((Number) r.get("score")).doubleValue(), (String) r.get("gate_failed"), Json.parse((String) r.get("scores")),
                (String) r.get("error"), (Timestamp) r.get("created_at"));
    }
}
