package com.lazydevs.agents.server.store.jdbc;

import com.lazydevs.agents.server.store.TraceRedaction;
import com.lazydevs.agents.server.store.TraceStore;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.Trace;
import tools.jackson.databind.JsonNode;

/** JDBC implementation of {@link TraceStore}. */
@Repository
public class JdbcTraceStore implements TraceStore {

    private final JdbcClient jdbc;
    private final boolean redactPii;

    public JdbcTraceStore(JdbcClient jdbc, @Value("${agents.privacy.redact-pii:true}") boolean redactPii) {
        this.jdbc = jdbc;
        this.redactPii = redactPii;
    }

    @Override
    public String save(String tenant, String source, String externalId, Trace t, JsonNode raw) {
        String id = "tr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        String traceJson = TraceRedaction.trace(t, redactPii);
        String rawJson = TraceRedaction.raw(raw, redactPii);
        jdbc.sql("insert into traces (id, tenant_id, source, external_id, case_id, trial, trace_json, raw_json) values (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(id, tenant, source, externalId, t.caseId(), t.trial(), traceJson, rawJson)
                .update();
        return id;
    }

    @Override
    public Optional<Trace> find(String tenant, String id) {
        return jdbc.sql("select trace_json from traces where tenant_id = ? and id = ?")
                .params(tenant, id).query(String.class).optional()
                .map(s -> Json.MAPPER.readValue(s, Trace.class));
    }

    @Override
    public Optional<Trace> findAny(String tenant, String idOrExternalId) {
        return find(tenant, idOrExternalId).or(() -> jdbc.sql(
                        "select trace_json from traces where tenant_id = ? and external_id = ? order by received_at desc, id desc limit 1")
                .params(tenant, idOrExternalId).query(String.class).optional()
                .map(s -> Json.MAPPER.readValue(s, Trace.class)));
    }

    @Override
    public Optional<Trace> latest(String tenant, String source, String caseId) {
        return jdbc.sql("select trace_json from traces where tenant_id = ? and source = ? and case_id = ? order by received_at desc, id desc limit 1")
                .params(tenant, source, caseId).query(String.class).optional()
                .map(s -> Json.MAPPER.readValue(s, Trace.class));
    }

    @Override
    public List<Trace> recent(String tenant, String source, int limit) {
        return jdbc.sql("select trace_json from traces where tenant_id = ? and source = ? order by received_at desc limit ?")
                .params(tenant, source, limit).query(String.class).list().stream()
                .map(s -> Json.MAPPER.readValue(s, Trace.class)).toList();
    }

    @Override
    public List<Row> list(String tenant, String source, int limit) {
        return jdbc.sql("select id, source, external_id, case_id, received_at from traces where tenant_id = ? and (? is null or source = ?) order by received_at desc, id desc limit ?")
                .params(tenant, source, source, limit).query(Row.class).list();
    }

    @Override
    public int purgeBefore(String tenant, java.time.Instant cutoff) {
        return jdbc.sql("delete from traces where tenant_id = ? and received_at < ?")
                .params(tenant, java.sql.Timestamp.from(cutoff)).update();
    }
}
