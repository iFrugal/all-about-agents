package com.lazydevs.agents.store.jdbc;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;

import com.lazydevs.agents.api.store.ApprovalStore;

public class JdbcApprovalStore implements ApprovalStore {

    private static final String COLS = "id, tenant_id, run_id, agent, tool, arguments, side_effect, reason, status, requested_by, "
            + "requested_at, expires_at, decided_by, decided_at, note";

    private final JdbcClient jdbc;

    public JdbcApprovalStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void create(Approval a) {
        jdbc.sql("insert into approvals (" + COLS + ") values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(a.id(), a.tenant(), a.runId(), a.agent(), a.tool(), a.arguments(), a.sideEffect(), a.reason(), a.status().value(),
                        a.requestedBy(), ts(a.requestedAt()), ts(a.expiresAt()), a.decidedBy(), ts(a.decidedAt()), a.note())
                .update();
    }

    @Override
    public boolean decide(String tenant, String id, Status decision, String actor, String note, Instant at) {
        if (decision == Status.PENDING) throw new IllegalArgumentException("a decision cannot be pending");
        return jdbc.sql("update approvals set status = ?, decided_by = ?, decided_at = ?, note = ? where tenant_id = ? and id = ? and status = 'pending'")
                .params(decision.value(), actor, ts(at), note, tenant, id).update() == 1;
    }

    @Override
    public Optional<Approval> find(String tenant, String id) {
        return jdbc.sql("select " + COLS + " from approvals where tenant_id = ? and id = ?").params(tenant, id).query(JdbcApprovalStore::row).optional();
    }

    @Override
    public List<Approval> list(String tenant, Status status, int limit) {
        var q = jdbc.sql("select " + COLS + " from approvals where tenant_id = ?" + (status == null ? "" : " and status = ?")
                + " order by requested_at desc, id desc limit ?").param(tenant);
        if (status != null) q = q.param(status.value());
        return q.param(limit).query(JdbcApprovalStore::row).list();
    }

    @Override
    public int expire(Instant now) {
        return jdbc.sql("update approvals set status = 'expired', decided_at = ? where status = 'pending' and expires_at <= ?")
                .params(ts(now), ts(now)).update();
    }

    private static Approval row(ResultSet rs, int n) throws SQLException {
        return new Approval(rs.getString("id"), rs.getString("tenant_id"), rs.getString("run_id"), rs.getString("agent"), rs.getString("tool"),
                rs.getString("arguments"), rs.getString("side_effect"), rs.getString("reason"), Status.of(rs.getString("status")),
                rs.getString("requested_by"), instant(rs.getTimestamp("requested_at")), instant(rs.getTimestamp("expires_at")),
                rs.getString("decided_by"), instant(rs.getTimestamp("decided_at")), rs.getString("note"));
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
