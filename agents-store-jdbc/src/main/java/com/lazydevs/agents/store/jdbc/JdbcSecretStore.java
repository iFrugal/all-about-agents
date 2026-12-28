package com.lazydevs.agents.store.jdbc;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

import com.lazydevs.agents.api.store.SecretStore;

public class JdbcSecretStore implements SecretStore {

    private static final String COLS = "name, ciphertext, key_id, updated_by, updated_at";

    private final JdbcClient jdbc;

    public JdbcSecretStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void put(String tenant, Secret s) {
        jdbc.sql("delete from secrets where tenant_id = ? and name = ?").params(tenant, s.name()).update();
        jdbc.sql("insert into secrets (tenant_id, name, ciphertext, key_id, updated_by, updated_at) values (?, ?, ?, ?, ?, ?)")
                .params(tenant, s.name(), s.ciphertext(), s.keyId(), s.updatedBy(), new Timestamp(System.currentTimeMillis())).update();
    }

    @Override
    public Optional<Secret> find(String tenant, String name) {
        return jdbc.sql("select " + COLS + " from secrets where tenant_id = ? and name = ?").params(tenant, name)
                .query().listOfRows().stream().findFirst().map(JdbcSecretStore::toSecret);
    }

    @Override
    public List<Secret> list(String tenant) {
        return jdbc.sql("select " + COLS + " from secrets where tenant_id = ? order by name").param(tenant)
                .query().listOfRows().stream().map(JdbcSecretStore::toSecret).toList();
    }

    @Override
    public List<Owned> all() {
        return jdbc.sql("select tenant_id, " + COLS + " from secrets order by tenant_id, name")
                .query().listOfRows().stream().map(r -> new Owned((String) r.get("tenant_id"), toSecret(r))).toList();
    }

    @Override
    public boolean delete(String tenant, String name) {
        return jdbc.sql("delete from secrets where tenant_id = ? and name = ?").params(tenant, name).update() > 0;
    }

    private static Secret toSecret(Map<String, Object> r) {
        return new Secret((String) r.get("name"), (String) r.get("ciphertext"), (String) r.get("key_id"), (String) r.get("updated_by"),
                (Timestamp) r.get("updated_at"));
    }
}
