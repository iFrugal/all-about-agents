package com.lazydevs.agents.server.tenancy;

import com.lazydevs.agents.api.store.AuditStore;

import java.util.List;

import org.springframework.stereotype.Service;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.SecretRedactor;
import tools.jackson.databind.JsonNode;

/**
 * Who changed what and when: every change to datasets, configs, baselines, schedules, keys and labels.
 * Entries are hash-chained per tenant, so a deleted or edited row breaks {@link #verify(String)}.
 */
@Service
public class PlatformAudit {

    private final AuditStore store;

    public PlatformAudit(AuditStore store) {
        this.store = store;
    }

    /**
     * Appends an entry. Synchronized so appends on this server queue rather than collide; the store's unique chain
     * index stops two servers from forking a tenant's chain.
     */
    public synchronized void record(String tenant, String actor, String action, String target, JsonNode detail) {
        store.append(tenant, actor, action, target, detail == null ? null : SecretRedactor.global().redact(Json.write(detail)));
    }

    public record Entry(long seq, String actor, String action, String target, String detailJson, java.sql.Timestamp createdAt) {}

    public List<Entry> recent(String tenant, int limit) {
        return store.recent(tenant, limit).stream()
                .map(e -> new Entry(e.seq(), e.actor(), e.action(), e.target(), e.detailJson(), e.createdAt())).toList();
    }

    /** Returns null when the chain is intact, or the sequence number where it breaks. */
    public Long verify(String tenant) {
        String prev = AuditStore.GENESIS;
        for (AuditStore.Entry e : store.chain(tenant)) {
            String expected = AuditStore.hash(prev, tenant, e.actor(), e.action(), e.target(), e.detailJson());
            if (!prev.equals(e.prevHash()) || !expected.equals(e.hash())) {
                return e.seq();
            }
            prev = e.hash();
        }
        return null;
    }
}
