package dev.agentrel.app.store;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import dev.agentrel.core.json.Json;
import dev.agentrel.core.model.Trace;
import dev.agentrel.core.privacy.PiiRedactor;
import dev.agentrel.core.security.SecretRedactor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Traces produced elsewhere (OpenTelemetry, production sampling). Secrets are always removed before a trace is
 * stored; personal data (emails, phones, cards, SSNs, IBANs, IPs) is removed too unless
 * aeval.privacy.redact-pii is false. Identity fields (case id, agent version, model) are kept as sent.
 */
@Repository
public class TraceStore {

    private static final List<String> KEEP = List.of("schemaVersion", "caseId", "trial", "targetVersion", "status", "model", "usage",
            "start", "end");

    public record Row(String id, String source, String externalId, String caseId, java.sql.Timestamp receivedAt) {}

    private final JdbcClient jdbc;
    private final boolean redactPii;

    public TraceStore(JdbcClient jdbc, @Value("${aeval.privacy.redact-pii:true}") boolean redactPii) {
        this.jdbc = jdbc;
        this.redactPii = redactPii;
    }

    public String save(String tenant, String source, String externalId, Trace t, JsonNode raw) {
        String id = "tr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        SecretRedactor red = SecretRedactor.global();
        String traceJson = red.redact(Json.write(redactPii ? scrub(t) : Json.tree(t)));
        String rawJson = raw == null ? null : red.redact(Json.write(redactPii ? PiiRedactor.all().redact(raw) : raw));
        jdbc.sql("insert into traces (id, tenant_id, source, external_id, case_id, trial, trace_json, raw_json) values (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(id, tenant, source, externalId, t.caseId(), t.trial(), traceJson, rawJson)
                .update();
        return id;
    }

    static JsonNode scrub(Trace t) {
        ObjectNode tree = (ObjectNode) Json.tree(t);
        ObjectNode out = (ObjectNode) PiiRedactor.all().redact(tree);
        KEEP.forEach(k -> {
            if (tree.has(k)) {
                out.set(k, tree.get(k));
            }
        });
        return out;
    }

    /**
     * Production sampling: keeps a trace when a hash of its id falls under the rate, so retries of the same
     * trace get the same answer and the sample is not biased by arrival order.
     */
    public static boolean sampled(String traceId, double rate) {
        if (rate >= 1) return true;
        if (rate <= 0 || traceId == null) return false;
        long h = Long.parseUnsignedLong(Json.sha256(traceId).substring(0, 15), 16);
        return (h % 1_000_000) < rate * 1_000_000;
    }

    public Optional<Trace> find(String tenant, String id) {
        return jdbc.sql("select trace_json from traces where tenant_id = ? and id = ?")
                .params(tenant, id).query(String.class).optional()
                .map(s -> Json.MAPPER.readValue(s, Trace.class));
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

    public List<Row> list(String tenant, String source, int limit) {
        return jdbc.sql("select id, source, external_id, case_id, received_at from traces where tenant_id = ? and (? is null or source = ?) order by received_at desc, id desc limit ?")
                .params(tenant, source, source, limit).query(Row.class).list();
    }

    /** Deletes traces older than the cutoff (retention). Returns how many were removed. */
    public int purgeBefore(String tenant, java.time.Instant cutoff) {
        return jdbc.sql("delete from traces where tenant_id = ? and received_at < ?")
                .params(tenant, java.sql.Timestamp.from(cutoff)).update();
    }
}
