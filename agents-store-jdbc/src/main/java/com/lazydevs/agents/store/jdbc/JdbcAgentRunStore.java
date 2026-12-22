package com.lazydevs.agents.store.jdbc;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;

import com.lazydevs.agents.api.store.AgentRunStore;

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
    public void status(String id, String status) {
        jdbc.sql("update agent_runs set status = ? where id = ? and finished_at is null").params(status, id).update();
    }

    @Override
    public void finished(String id, String status, String answer, String traceId) {
        jdbc.sql("update agent_runs set status = ?, answer = ?, trace_id = ?, finished_at = ? where id = ?")
                .params(status, answer, traceId, Timestamp.from(Instant.now()), id).update();
    }

    @Override
    public Optional<RunState> find(String tenant, String id) {
        return jdbc.sql("select " + COLS + " from agent_runs where tenant_id = ? and id = ?")
                .params(tenant, id).query(RunState.class).optional();
    }

    @Override
    public List<RunState> list(String tenant, String agent, int limit) {
        // Runs record "name@version", so one agent's runs are those that start with its name and an "@".
        var q = jdbc.sql("select " + COLS + " from agent_runs where tenant_id = ?" + (agent == null ? "" : " and agent like ? escape '!'")
                + " order by created_at desc, id desc limit ?").param(tenant);
        if (agent != null) q = q.param(agent.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "@%");
        return q.param(limit).query(RunState.class).list();
    }
}
