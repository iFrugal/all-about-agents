package com.lazydevs.agents.store.jdbc;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

import com.lazydevs.agents.api.store.JudgeCheckStore;

public class JdbcJudgeCheckStore implements JudgeCheckStore {

    private static final String COLS = "tenant_id, name, config_path, scorer, cron, webhook_url, max_drop, enabled, created_at, counts_from, last_run_at, last_kappa, last_error";

    private final JdbcClient jdbc;

    public JdbcJudgeCheckStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void put(Check c) {
        int updated = jdbc.sql("update judge_checks set config_path = ?, scorer = ?, cron = ?, webhook_url = ?, max_drop = ?, enabled = ?, counts_from = ? "
                        + "where tenant_id = ? and name = ?")
                .params(c.configPath(), c.scorer(), c.cron(), c.webhookUrl(), c.maxDrop(), c.enabled(), c.countsFrom(), c.tenant(), c.name()).update();
        if (updated == 0) {
            jdbc.sql("insert into judge_checks (tenant_id, name, config_path, scorer, cron, webhook_url, max_drop, enabled, counts_from, created_at) "
                            + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                    .params(c.tenant(), c.name(), c.configPath(), c.scorer(), c.cron(), c.webhookUrl(), c.maxDrop(), c.enabled(), c.countsFrom(),
                            new Timestamp(System.currentTimeMillis())).update();
        }
    }

    @Override
    public Optional<Check> find(String tenant, String name) {
        return jdbc.sql("select " + COLS + " from judge_checks where tenant_id = ? and name = ?").params(tenant, name)
                .query(JdbcJudgeCheckStore::row).optional();
    }

    @Override
    public List<Check> list(String tenant) {
        return jdbc.sql("select " + COLS + " from judge_checks where tenant_id = ? order by name").params(tenant).query(JdbcJudgeCheckStore::row).list();
    }

    @Override
    public List<Check> enabled() {
        return jdbc.sql("select " + COLS + " from judge_checks where enabled = ? order by tenant_id, name").params(true)
                .query(JdbcJudgeCheckStore::row).list();
    }

    @Override
    public boolean claim(String tenant, String name, Instant due, Instant at) {
        return jdbc.sql("update judge_checks set last_run_at = ?, last_kappa = null, last_error = null "
                        + "where tenant_id = ? and name = ? and enabled = true and (last_run_at is null or last_run_at < ?)")
                .params(Timestamp.from(at), tenant, name, Timestamp.from(due)).update() == 1;
    }

    @Override
    public void started(String tenant, String name, Instant at) {
        jdbc.sql("update judge_checks set last_run_at = ?, last_kappa = null, last_error = null where tenant_id = ? and name = ?")
                .params(Timestamp.from(at), tenant, name).update();
    }

    @Override
    public void finished(String tenant, String name, Double kappa, String error) {
        jdbc.sql("update judge_checks set last_kappa = ?, last_error = ? where tenant_id = ? and name = ?")
                .params(kappa, error == null ? null : error.length() > 1000 ? error.substring(0, 1000) : error, tenant, name).update();
    }

    @Override
    public boolean delete(String tenant, String name) {
        return jdbc.sql("delete from judge_checks where tenant_id = ? and name = ?").params(tenant, name).update() > 0;
    }

    private static Check row(ResultSet rs, int i) throws SQLException {
        double k = rs.getDouble("last_kappa");
        Double kappa = rs.wasNull() ? null : k;
        return new Check(rs.getString("tenant_id"), rs.getString("name"), rs.getString("config_path"), rs.getString("scorer"), rs.getString("cron"),
                rs.getString("webhook_url"), rs.getDouble("max_drop"), rs.getBoolean("enabled"), rs.getTimestamp("created_at"),
                rs.getTimestamp("counts_from"), rs.getTimestamp("last_run_at"), kappa, rs.getString("last_error"));
    }
}
