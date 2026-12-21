package dev.agentrel.app.store;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import dev.agentrel.core.json.Json;
import dev.agentrel.core.model.Trace;
import dev.agentrel.core.security.SecretRedactor;
import tools.jackson.databind.JsonNode;

/** Traces produced elsewhere (OpenTelemetry, production sampling), redacted before they are stored. */
@Repository
public class TraceStore {

    private final JdbcClient jdbc;

    public TraceStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public String save(String tenant, String source, String externalId, Trace t, JsonNode raw) {
        String id = "tr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        SecretRedactor red = SecretRedactor.global();
        jdbc.sql("insert into traces (id, tenant_id, source, external_id, case_id, trial, trace_json, raw_json) values (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(id, tenant, source, externalId, t.caseId(), t.trial(), red.redact(Json.write(t)),
                        raw == null ? null : red.redact(Json.write(raw)))
                .update();
        return id;
    }

    public Optional<Trace> latest(String tenant, String source, String caseId) {
        return jdbc.sql("select trace_json from traces where tenant_id = ? and source = ? and case_id = ? order by received_at desc, id desc limit 1")
                .params(tenant, source, caseId).query(String.class).optional()
                .map(s -> Json.MAPPER.readValue(s, Trace.class));
    }

    public List<Trace> recent(String tenant, String source, int limit) {
        return jdbc.sql("select trace_json from traces where tenant_id = ? and source = ? order by received_at desc limit ?")
                .params(tenant, source, limit).query(String.class).list().stream()
                .map(s -> Json.MAPPER.readValue(s, Trace.class)).toList();
    }
}
