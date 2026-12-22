package com.lazydevs.agents.server.tenancy;

import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.SecretRedactor;
import tools.jackson.databind.JsonNode;

/**
 * Who changed what and when: every change to datasets, configs, baselines, schedules, keys and labels.
 * Entries are hash-chained per tenant, so a deleted or edited row breaks {@link #verify(String)}.
 */
@Service
public class PlatformAudit {

    private static final String GENESIS = "0".repeat(64);

    private final JdbcClient jdbc;

    public PlatformAudit(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public synchronized void record(String tenant, String actor, String action, String target, JsonNode detail) {
        String prev = jdbc.sql("select hash from platform_audit where tenant_id = ? order by seq desc limit 1")
                .param(tenant).query(String.class).optional().orElse(GENESIS);
        String d = detail == null ? null : SecretRedactor.global().redact(Json.write(detail));
        String hash = Json.sha256(prev + "|" + tenant + "|" + actor + "|" + action + "|" + target + "|" + d);
        jdbc.sql("insert into platform_audit (tenant_id, actor, action, target, detail_json, prev_hash, hash) values (?, ?, ?, ?, ?, ?, ?)")
                .params(tenant, actor, action, target, d, prev, hash).update();
    }

    public record Entry(long seq, String actor, String action, String target, String detailJson, java.sql.Timestamp createdAt) {}

    public List<Entry> recent(String tenant, int limit) {
        return jdbc.sql("select seq, actor, action, target, detail_json, created_at from platform_audit where tenant_id = ? order by seq desc limit ?")
                .params(tenant, limit).query(Entry.class).list();
    }

    /** Returns null when the chain is intact, or the sequence number where it breaks. */
    public Long verify(String tenant) {
        String prev = GENESIS;
        for (Map<String, Object> row : jdbc.sql("select seq, actor, action, target, detail_json, prev_hash, hash from platform_audit where tenant_id = ? order by seq")
                .param(tenant).query().listOfRows()) {
            String expected = Json.sha256(prev + "|" + tenant + "|" + row.get("actor") + "|" + row.get("action") + "|"
                    + row.get("target") + "|" + row.get("detail_json"));
            if (!prev.equals(row.get("prev_hash")) || !expected.equals(row.get("hash"))) {
                return ((Number) row.get("seq")).longValue();
            }
            prev = (String) row.get("hash");
        }
        return null;
    }
}
