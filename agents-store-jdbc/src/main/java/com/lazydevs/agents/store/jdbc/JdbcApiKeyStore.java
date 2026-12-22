package com.lazydevs.agents.store.jdbc;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;

import com.lazydevs.agents.api.store.ApiKeyStore;

public class JdbcApiKeyStore implements ApiKeyStore {

    private static final String COLS = "id, tenant_id as tenant, name, role, prefix, created_at, revoked_at, last_used_at";

    private final JdbcClient jdbc;

    public JdbcApiKeyStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void create(String id, String tenant, String name, String role, String keyHash, String prefix) {
        jdbc.sql("insert into api_keys (id, tenant_id, name, role, key_hash, prefix) values (?, ?, ?, ?, ?, ?)")
                .params(id, tenant, name, role, keyHash, prefix).update();
    }

    @Override
    public Optional<Key> findActive(String keyHash) {
        return jdbc.sql("select " + COLS + " from api_keys where key_hash = ? and revoked_at is null").param(keyHash).query(Key.class).optional();
    }

    @Override
    public void touch(String id, Instant at) {
        jdbc.sql("update api_keys set last_used_at = ? where id = ?").params(Timestamp.from(at), id).update();
    }

    @Override
    public boolean revoke(String tenant, String id, Instant at) {
        return jdbc.sql("update api_keys set revoked_at = ? where tenant_id = ? and id = ? and revoked_at is null")
                .params(Timestamp.from(at), tenant, id).update() > 0;
    }

    @Override
    public List<Key> list(String tenant) {
        return jdbc.sql("select " + COLS + " from api_keys where tenant_id = ? order by created_at, id").param(tenant).query(Key.class).list();
    }
}
