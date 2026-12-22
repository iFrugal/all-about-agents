package com.lazydevs.agents.store.jdbc;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;

import com.lazydevs.agents.api.store.AgentRunStore;
import com.lazydevs.agents.runtime.agentic.RunStatus;

public class JdbcAgentRunStore implements AgentRunStore {

    private static final String COLS = "id, agent, status, answer, trace_id, created_at, finished_at";

    private final JdbcClient jdbc;

    public JdbcAgentRunStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void started(String id, String tenant, String agent, String actor) {
        jdbc.sql("insert into agent_runs (id, tenant_id, agent, status, created_by) values (?, ?, ?, 'running', ?)")
                .params(id, tenant, agent, actor).update();
    }

    @Override
    public void status(String id, RunStatus status) {
        jdbc.sql("update agent_runs set status = ? where id = ? and finished_at is null").params(status.value(), id).update();
    }

    @Override
    public void finished(String id, RunStatus status, String answer, String traceId) {
        jdbc.sql("update agent_runs set status = ?, answer = ?, trace_id = ?, finished_at = ? where id = ?")
                .params(status.value(), answer, traceId, Timestamp.from(Instant.now()), id).update();
    }

    @Override
    public Optional<RunState> find(String tenant, String id) {
        return jdbc.sql("select " + COLS + " from agent_runs where tenant_id = ? and id = ?")
                .params(tenant, id).query(JdbcAgentRunStore::row).optional();
    }

    @Override
    public List<RunState> list(String tenant, String agent, int limit) {
        // Runs record "name@version", so one agent's runs are those that start with its name and an "@".
        var q = jdbc.sql("select " + COLS + " from agent_runs where tenant_id = ?" + (agent == null ? "" : " and agent like ? escape '!'")
                + " order by created_at desc, id desc limit ?").param(tenant);
        if (agent != null) q = q.param(agent.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "@%");
        return q.param(limit).query(JdbcAgentRunStore::row).list();
    }

    private static RunState row(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new RunState(rs.getString("id"), rs.getString("agent"), RunStatus.of(rs.getString("status")), rs.getString("answer"),
                rs.getString("trace_id"), rs.getTimestamp("created_at"), rs.getTimestamp("finished_at"));
    }
}
