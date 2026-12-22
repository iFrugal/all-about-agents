package com.lazydevs.agents.store.jdbc;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;

import com.lazydevs.agents.api.store.CaseProposalStore;

public class JdbcCaseProposalStore implements CaseProposalStore {

    private static final String COLUMNS = "id, dataset, case_json, status, source, guidance, actor, created_at, decided_by, decided_at, note";

    private final JdbcClient jdbc;

    public JdbcCaseProposalStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void add(String tenant, Proposal p) {
        jdbc.sql("insert into case_proposals (tenant_id, " + COLUMNS + ") values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(tenant, p.id(), p.dataset(), p.caseJson(), p.status(), p.source(), p.guidance(), p.actor(),
                        p.createdAt() == null ? new Timestamp(System.currentTimeMillis()) : p.createdAt(), p.decidedBy(), p.decidedAt(), p.note())
                .update();
    }

    @Override
    public Optional<Proposal> find(String tenant, String id) {
        return jdbc.sql("select " + COLUMNS + " from case_proposals where tenant_id = ? and id = ?").params(tenant, id)
                .query(JdbcCaseProposalStore::row).optional();
    }

    @Override
    public List<Proposal> list(String tenant, String dataset, String status, int limit) {
        StringBuilder sql = new StringBuilder("select " + COLUMNS + " from case_proposals where tenant_id = ?");
        List<Object> params = new ArrayList<>(List.of(tenant));
        if (dataset != null) {
            sql.append(" and dataset = ?");
            params.add(dataset);
        }
        if (status != null) {
            sql.append(" and status = ?");
            params.add(status);
        }
        sql.append(" order by created_at desc, id desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString()).params(params).query(JdbcCaseProposalStore::row).list();
    }

    @Override
    public boolean decide(String tenant, String id, String status, String caseJson, String decidedBy, String note) {
        return jdbc.sql("update case_proposals set status = ?, case_json = coalesce(?, case_json), decided_by = ?, decided_at = ?, note = ? "
                        + "where tenant_id = ? and id = ? and status = ?")
                .params(status, caseJson, decidedBy, new Timestamp(System.currentTimeMillis()), note, tenant, id, PENDING)
                .update() == 1;
    }

    private static Proposal row(ResultSet rs, int i) throws SQLException {
        return new Proposal(rs.getString("id"), rs.getString("dataset"), rs.getString("case_json"), rs.getString("status"),
                rs.getString("source"), rs.getString("guidance"), rs.getString("actor"), rs.getTimestamp("created_at"),
                rs.getString("decided_by"), rs.getTimestamp("decided_at"), rs.getString("note"));
    }
}
