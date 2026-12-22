package com.lazydevs.agents.store.jdbc;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import com.lazydevs.agents.api.store.ReviewStore;

public class JdbcReviewStore implements ReviewStore {

    private static final String ITEM = "id, experiment_id, case_id, trial, scorer, judge_key, judge_pass, judge_value, reason, status";
    private static final String CAL = "judge_key, n, accuracy, kappa, can_gate, kind, detail_json, created_at";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public JdbcReviewStore(JdbcClient jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    @Override
    public boolean enqueue(String tenant, Item i) {
        return jdbc.sql("""
                insert into review_items (id, tenant_id, experiment_id, case_id, trial, scorer, judge_key, judge_pass, judge_value, reason, status)
                select ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ? where not exists (select 1 from review_items
                  where tenant_id = ? and experiment_id = ? and case_id = ? and trial = ? and scorer = ?)""")
                .params(i.id(), tenant, i.experimentId(), i.caseId(), i.trial(), i.scorer(), i.judgeKey(), i.judgePass(), i.judgeValue(), i.reason(),
                        Status.OPEN.value(), tenant, i.experimentId(), i.caseId(), i.trial(), i.scorer())
                .update() > 0;
    }

    @Override
    public Optional<Item> find(String tenant, String id) {
        return jdbc.sql("select " + ITEM + " from review_items where tenant_id = ? and id = ?").params(tenant, id).query(JdbcReviewStore::item).optional();
    }

    @Override
    public List<Item> list(String tenant, Status status, int limit) {
        var q = jdbc.sql("select " + ITEM + " from review_items where tenant_id = ?" + (status == null ? "" : " and status = ?")
                + " order by created_at, id limit ?").param(tenant);
        if (status != null) q = q.param(status.value());
        return q.param(limit).query(JdbcReviewStore::item).list();
    }

    private static Item item(ResultSet rs, int n) throws SQLException {
        return new Item(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getString(5), rs.getString(6), rs.getBoolean(7),
                rs.getObject(8) == null ? null : rs.getDouble(8), rs.getString(9), Status.of(rs.getString(10)));
    }

    @Override
    public boolean label(String tenant, String itemId, String labelId, String actor, boolean humanPass, String comment) {
        Boolean done = tx.execute(s -> {
            if (find(tenant, itemId).isEmpty()) return false;
            jdbc.sql("delete from labels where tenant_id = ? and item_id = ? and actor = ?").params(tenant, itemId, actor).update();
            jdbc.sql("insert into labels (id, tenant_id, item_id, actor, human_pass, comment) values (?, ?, ?, ?, ?, ?)")
                    .params(labelId, tenant, itemId, actor, humanPass, comment).update();
            jdbc.sql("update review_items set status = ? where tenant_id = ? and id = ?").params(Status.LABELED.value(), tenant, itemId).update();
            return true;
        });
        return Boolean.TRUE.equals(done);
    }

    @Override
    public List<Label> labels(String tenant, String itemId) {
        return jdbc.sql("select actor, human_pass, comment, created_at from labels where tenant_id = ? and item_id = ? order by created_at, id")
                .params(tenant, itemId).query(Label.class).list();
    }

    @Override
    public List<Map.Entry<String, Boolean>> labelsForJudge(String tenant, String judgeKey) {
        return jdbc.sql("select l.item_id, l.human_pass from labels l join review_items r on r.id = l.item_id and r.tenant_id = l.tenant_id "
                        + "where l.tenant_id = ? and r.judge_key = ? order by l.item_id, l.id")
                .params(tenant, judgeKey).query((rs, i) -> Map.entry(rs.getString(1), rs.getBoolean(2))).list();
    }

    @Override
    public void saveCalibration(String tenant, String id, Calibration c) {
        jdbc.sql("insert into calibrations (id, tenant_id, judge_key, n, accuracy, kappa, can_gate, kind, detail_json) values (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(id, tenant, c.judgeKey(), c.n(), c.accuracy(), c.kappa(), c.canGate(), c.kind(), c.detailJson()).update();
    }

    @Override
    public Optional<Calibration> latestCalibration(String tenant, String judgeKey) {
        return jdbc.sql("select " + CAL + " from calibrations where tenant_id = ? and judge_key = ? order by created_at desc, id desc limit 1")
                .params(tenant, judgeKey).query(Calibration.class).optional();
    }

    @Override
    public List<Calibration> calibrations(String tenant, int limit) {
        return jdbc.sql("select " + CAL + " from calibrations where tenant_id = ? order by created_at desc, id desc limit ?")
                .params(tenant, limit).query(Calibration.class).list();
    }
}
