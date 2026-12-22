package com.lazydevs.agents.store.jdbc;

import java.util.List;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.lazydevs.agents.api.store.AuditStore;

/** Appends with optimistic concurrency: a unique (tenant, previous hash) index rejects a second append on the same head. */
public class JdbcAuditStore implements AuditStore {

    private static final String COLS = "seq, actor, action, target, detail_json, prev_hash, hash, created_at";
    private static final int ATTEMPTS = 20;

    private final JdbcClient jdbc;

    public JdbcAuditStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void append(String tenant, String actor, String action, String target, String detailJson) {
        for (int attempt = 1; ; attempt++) {
            String prev = jdbc.sql("select hash from platform_audit where tenant_id = ? order by seq desc limit 1")
                    .param(tenant).query(String.class).optional().orElse(GENESIS);
            String hash = AuditStore.hash(prev, tenant, actor, action, target, detailJson);
            try {
                jdbc.sql("insert into platform_audit (tenant_id, actor, action, target, detail_json, prev_hash, hash) values (?, ?, ?, ?, ?, ?, ?)")
                        .params(tenant, actor, action, target, detailJson, prev, hash).update();
                return;
            } catch (DuplicateKeyException e) {
                if (attempt >= ATTEMPTS) throw e;
                Thread.onSpinWait();
            }
        }
    }

    @Override
    public List<Entry> recent(String tenant, int limit) {
        return jdbc.sql("select " + COLS + " from platform_audit where tenant_id = ? order by seq desc limit ?")
                .params(tenant, limit).query(Entry.class).list();
    }

    @Override
    public List<Entry> chain(String tenant) {
        return jdbc.sql("select " + COLS + " from platform_audit where tenant_id = ? order by seq").param(tenant).query(Entry.class).list();
    }
}
