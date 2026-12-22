package com.lazydevs.agents.server.harness.store.jdbc;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import com.lazydevs.agents.server.harness.AgentDefinition;
import com.lazydevs.agents.server.harness.store.AgentStore;
import com.lazydevs.agents.eval.json.Json;

@Repository
public class JdbcAgentStore implements AgentStore {

    private final JdbcClient jdbc;

    public JdbcAgentStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void insert(String tenant, String actor, AgentDefinition def) {
        int exists = jdbc.sql("select count(*) from agents where tenant_id = ? and name = ? and version = ?")
                .params(tenant, def.name(), def.version()).query(Integer.class).single();
        if (exists > 0) {
            throw new IllegalArgumentException("agent " + def.name() + "@" + def.version() + " already exists; save a new version");
        }
        jdbc.sql("insert into agents (tenant_id, name, version, kind, spec_json, created_by) values (?, ?, ?, ?, ?, ?)")
                .params(tenant, def.name(), def.version(), def.kind(), Json.write(def), actor).update();
    }

    @Override
    public Optional<AgentDefinition> find(String tenant, String name, String version) {
        String sql = "select spec_json from agents where tenant_id = ? and name = ?" + (version == null ? "" : " and version = ?")
                + " order by created_at desc limit 1";
        var spec = jdbc.sql(sql).param(tenant).param(name);
        if (version != null) spec = spec.param(version);
        return spec.query(String.class).optional().map(s -> Json.MAPPER.readValue(s, AgentDefinition.class));
    }

    @Override
    public List<AgentRow> list(String tenant) {
        return jdbc.sql("select name, version, kind, created_by, created_at from agents where tenant_id = ? order by name, created_at desc")
                .param(tenant).query(AgentRow.class).list();
    }
}
