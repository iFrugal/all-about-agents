package com.lazydevs.agents.store.jdbc;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;

import com.lazydevs.agents.api.store.ReleaseStore;

public class JdbcReleaseStore implements ReleaseStore {

    private static final String COLS = "seq, agent, version, action, experiment_id, actor, note, created_at";

    private final JdbcClient jdbc;

    public JdbcReleaseStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Release record(String tenant, String agent, String version, Action action, String experimentId, String actor, String note) {
        jdbc.sql("insert into agent_releases (tenant_id, agent, version, action, experiment_id, actor, note) values (?, ?, ?, ?, ?, ?, ?)")
                .params(tenant, agent, version, action.value(), experimentId, actor, note).update();
        return live(tenant, agent).orElseThrow();
    }

    @Override
    public Optional<Release> live(String tenant, String agent) {
        return jdbc.sql("select " + COLS + " from agent_releases where tenant_id = ? and agent = ? order by seq desc limit 1")
                .params(tenant, agent).query(JdbcReleaseStore::row).optional();
    }

    @Override
    public Map<String, String> liveVersions(String tenant) {
        Map<String, String> live = new LinkedHashMap<>();
        jdbc.sql("""
                select r.agent, r.version from agent_releases r
                where r.tenant_id = ? and r.seq = (select max(x.seq) from agent_releases x where x.tenant_id = r.tenant_id and x.agent = r.agent)
                order by r.agent""").param(tenant).query((rs, i) -> live.put(rs.getString(1), rs.getString(2))).list();
        return live;
    }

    @Override
    public List<Release> history(String tenant, String agent, int limit) {
        return jdbc.sql("select " + COLS + " from agent_releases where tenant_id = ? and agent = ? order by seq desc limit ?")
                .params(tenant, agent, limit).query(JdbcReleaseStore::row).list();
    }

    private static Release row(ResultSet rs, int i) throws SQLException {
        return new Release(rs.getLong("seq"), rs.getString("agent"), rs.getString("version"), Action.of(rs.getString("action")),
                rs.getString("experiment_id"), rs.getString("actor"), rs.getString("note"), rs.getTimestamp("created_at"));
    }
}
