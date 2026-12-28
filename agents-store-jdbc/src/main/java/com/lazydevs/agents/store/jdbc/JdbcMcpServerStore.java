package com.lazydevs.agents.store.jdbc;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

import com.lazydevs.agents.api.store.McpServerStore;
import com.lazydevs.agents.eval.json.Json;

public class JdbcMcpServerStore implements McpServerStore {

    private final JdbcClient jdbc;

    public JdbcMcpServerStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void put(String tenant, McpServer s) {
        var def = new McpServer(s.name(), s.url(), s.headersFromEnv(), s.sideEffect(), s.requiresApproval(), s.maxCallsPerRun(), s.tools(), null, null);
        jdbc.sql("delete from mcp_servers where tenant_id = ? and name = ?").params(tenant, s.name()).update();
        jdbc.sql("insert into mcp_servers (tenant_id, name, definition, updated_by, updated_at) values (?, ?, ?, ?, ?)")
                .params(tenant, s.name(), Json.write(Json.MAPPER.valueToTree(def)), s.updatedBy(), new Timestamp(System.currentTimeMillis())).update();
    }

    @Override
    public Optional<McpServer> find(String tenant, String name) {
        return jdbc.sql("select definition, updated_by, updated_at from mcp_servers where tenant_id = ? and name = ?")
                .params(tenant, name).query().listOfRows().stream().findFirst().map(JdbcMcpServerStore::toServer);
    }

    @Override
    public List<McpServer> list(String tenant) {
        return jdbc.sql("select definition, updated_by, updated_at from mcp_servers where tenant_id = ? order by name")
                .param(tenant).query().listOfRows().stream().map(JdbcMcpServerStore::toServer).toList();
    }

    @Override
    public boolean delete(String tenant, String name) {
        return jdbc.sql("delete from mcp_servers where tenant_id = ? and name = ?").params(tenant, name).update() > 0;
    }

    private static McpServer toServer(Map<String, Object> row) {
        McpServer s = Json.MAPPER.readValue((String) row.get("definition"), McpServer.class);
        return new McpServer(s.name(), s.url(), s.headersFromEnv(), s.sideEffect(), s.requiresApproval(), s.maxCallsPerRun(), s.tools(),
                (String) row.get("updated_by"), (Timestamp) row.get("updated_at"));
    }
}
