package com.lazydevs.agents.store.jdbc;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.api.store.ResultStore;

/** JDBC (H2 or Postgres) implementation of {@link ResultStore}. */
public class JdbcResultStore implements ResultStore {

    private final JdbcClient jdbc;

    public JdbcResultStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void save(String tenant, ExperimentResult r) {
        jdbc.sql("""
                insert into experiments (id, tenant_id, name, started_at, finished_at, pass_rate, passed, agent_version,
                                         config_hash, dataset_hash, scorer_errors, result_json)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(r.id(), tenant, r.name(), Timestamp.from(r.startedAt()), Timestamp.from(r.finishedAt()),
                        r.summary().passRate(), r.passed(), r.stamp().agentVersion(), r.stamp().configHash(),
                        r.stamp().datasetHash(), r.summary().scorerErrorCount(), Json.write(r))
                .update();
        for (CaseResult c : r.results()) {
            jdbc.sql("insert into case_results (experiment_id, tenant_id, case_id, trial, outcome, weighted_score) values (?, ?, ?, ?, ?, ?)")
                    .params(r.id(), tenant, c.caseId(), c.trial(), c.outcome(), c.weightedScore())
                    .update();
        }
    }

    @Override
    public Optional<ExperimentResult> find(String tenant, String id) {
        return jdbc.sql("select result_json from experiments where tenant_id = ? and id = ?")
                .params(tenant, id)
                .query(String.class)
                .optional()
                .map(json -> Json.MAPPER.readValue(json, ExperimentResult.class));
    }

    @Override
    public List<ExperimentRow> list(String tenant, String name, int limit) {
        String sql = "select id, name, started_at, pass_rate, passed, agent_version, scorer_errors from experiments where tenant_id = ?"
                + (name == null ? "" : " and name = ?") + " order by started_at desc limit ?";
        var spec = jdbc.sql(sql).param(tenant);
        if (name != null) {
            spec = spec.param(name);
        }
        return spec.param(limit).query((rs, i) -> new ExperimentRow(rs.getString(1), rs.getString(2), rs.getTimestamp(3),
                rs.getDouble(4), rs.getBoolean(5), rs.getString(6), rs.getInt(7))).list();
    }

    @Override
    @Transactional
    public void setBaseline(String tenant, String name, String experimentId) {
        if (find(tenant, experimentId).isEmpty()) {
            throw new IllegalArgumentException("no experiment " + experimentId);
        }
        jdbc.sql("delete from baselines where tenant_id = ? and name = ?").params(tenant, name).update();
        jdbc.sql("insert into baselines (tenant_id, name, experiment_id) values (?, ?, ?)").params(tenant, name, experimentId).update();
    }

    @Override
    public Optional<String> baseline(String tenant, String name) {
        return jdbc.sql("select experiment_id from baselines where tenant_id = ? and name = ?")
                .params(tenant, name).query(String.class).optional();
    }

    @Override
    public List<BaselineRow> baselines(String tenant) {
        return jdbc.sql("select name, experiment_id, set_at from baselines where tenant_id = ? order by name")
                .param(tenant).query(BaselineRow.class).list();
    }
}
