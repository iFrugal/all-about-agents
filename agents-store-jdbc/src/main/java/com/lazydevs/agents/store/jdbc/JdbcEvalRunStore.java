package com.lazydevs.agents.store.jdbc;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.lazydevs.agents.api.store.EvalRunStore;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.CaseResult;

public class JdbcEvalRunStore implements EvalRunStore {

    private static final String COLS = "id, tenant_id, config_path, config_hash, dataset_hash, status, done, total, experiment_id, pass_rate, scorer_errors, error, "
            + "actor, owner, started_at, heartbeat_at";

    private final JdbcClient jdbc;

    public JdbcEvalRunStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void create(EvalRun r) {
        jdbc.sql("insert into eval_runs (" + COLS + ") values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(r.id(), r.tenant(), r.configPath(), r.configHash(), r.datasetHash(), r.status().value(), r.done(), r.total(), r.experimentId(),
                        r.passRate(), r.scorerErrors(), r.error(), r.actor(), r.owner(), r.startedAt(), r.heartbeatAt())
                .update();
    }

    @Override
    public Optional<EvalRun> find(String tenant, String id) {
        return jdbc.sql("select " + COLS + " from eval_runs where tenant_id = ? and id = ?").params(tenant, id).query(JdbcEvalRunStore::row).optional();
    }

    @Override
    public List<EvalRun> list(String tenant, int limit) {
        return jdbc.sql("select " + COLS + " from eval_runs where tenant_id = ? order by started_at desc, id desc limit ?")
                .params(tenant, Math.max(1, limit)).query(JdbcEvalRunStore::row).list();
    }

    @Override
    public boolean progress(String tenant, String id, String owner, int done, Timestamp at) {
        return jdbc.sql("update eval_runs set done = ?, heartbeat_at = ? where tenant_id = ? and id = ? and owner = ? and status = ?")
                .params(done, at, tenant, id, owner, Status.RUNNING.value()).update() == 1;
    }

    @Override
    public boolean saveCase(String tenant, String id, String owner, CaseResult result) {
        try {
            return jdbc.sql("insert into eval_run_cases (run_id, tenant_id, case_id, trial, result) select ?, ?, ?, ?, ? from eval_runs "
                            + "where tenant_id = ? and id = ? and owner = ? and status = ?")
                    .params(id, tenant, result.caseId(), result.trial(), Json.write(result), tenant, id, owner, Status.RUNNING.value()).update() == 1;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    @Override
    public boolean replaceCase(String tenant, String id, String owner, CaseResult result) {
        return jdbc.sql("update eval_run_cases set result = ? where run_id = ? and tenant_id = ? and case_id = ? and trial = ? "
                        + "and exists (select 1 from eval_runs where tenant_id = ? and id = ? and owner = ? and status = ?)")
                .params(Json.write(result), id, tenant, result.caseId(), result.trial(), tenant, id, owner, Status.RUNNING.value()).update() == 1;
    }

    @Override
    public List<CaseResult> cases(String tenant, String id) {
        return jdbc.sql("select result from eval_run_cases where tenant_id = ? and run_id = ? order by case_id, trial").params(tenant, id)
                .query(String.class).list().stream().map(j -> Json.MAPPER.readValue(j, CaseResult.class)).toList();
    }

    @Override
    public boolean finish(String tenant, String id, String owner, Status status, String experimentId, Double passRate, Integer scorerErrors, String error,
                          Timestamp at) {
        return jdbc.sql("update eval_runs set status = ?, experiment_id = ?, pass_rate = ?, scorer_errors = ?, error = ?, heartbeat_at = ? "
                        + "where tenant_id = ? and id = ? and owner = ? and status = ?")
                .params(status.value(), experimentId, passRate, scorerErrors, error == null || error.length() <= 1000 ? error : error.substring(0, 1000), at,
                        tenant, id, owner, Status.RUNNING.value())
                .update() == 1;
    }

    @Override
    public boolean claim(String tenant, String id, String newOwner, Timestamp staleBefore, Timestamp at) {
        return jdbc.sql("update eval_runs set owner = ?, status = ?, error = null, heartbeat_at = ? where tenant_id = ? and id = ? "
                        + "and (status = ? or (status = ? and heartbeat_at < ?))")
                .params(newOwner, Status.RUNNING.value(), at, tenant, id, Status.FAILED.value(), Status.RUNNING.value(), staleBefore).update() == 1;
    }

    private static EvalRun row(ResultSet rs, int i) throws SQLException {
        double pr = rs.getDouble("pass_rate");
        Double passRate = rs.wasNull() ? null : pr;
        return new EvalRun(rs.getString("id"), rs.getString("tenant_id"), rs.getString("config_path"), rs.getString("config_hash"),
                rs.getString("dataset_hash"), Status.of(rs.getString("status")), rs.getInt("done"), rs.getInt("total"), rs.getString("experiment_id"),
                passRate, rs.getObject("scorer_errors", Integer.class), rs.getString("error"), rs.getString("actor"), rs.getString("owner"), rs.getTimestamp("started_at"), rs.getTimestamp("heartbeat_at"));
    }
}
