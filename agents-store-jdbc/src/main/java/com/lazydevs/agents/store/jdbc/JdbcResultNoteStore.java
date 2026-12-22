package com.lazydevs.agents.store.jdbc;

import java.sql.Timestamp;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;

import com.lazydevs.agents.api.store.ResultNoteStore;

public class JdbcResultNoteStore implements ResultNoteStore {

    private final JdbcClient jdbc;

    public JdbcResultNoteStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Note add(String tenant, Note n) {
        var keys = new GeneratedKeyHolder();
        Timestamp now = new Timestamp(System.currentTimeMillis());
        jdbc.sql("insert into result_notes (tenant_id, experiment_id, case_id, trial, outcome, comment, actor, created_at) values (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(tenant, n.experimentId(), n.caseId(), n.trial(), n.outcome(), n.comment(), n.actor(), now).update(keys, "seq");
        return new Note(keys.getKey().longValue(), n.experimentId(), n.caseId(), n.trial(), n.outcome(), n.comment(), n.actor(), now);
    }

    @Override
    public List<Note> list(String tenant, String experimentId) {
        return jdbc.sql("select seq, experiment_id, case_id, trial, outcome, comment, actor, created_at from result_notes "
                        + "where tenant_id = ? and experiment_id = ? order by seq")
                .params(tenant, experimentId)
                .query((rs, i) -> new Note(rs.getLong("seq"), rs.getString("experiment_id"), rs.getString("case_id"), rs.getInt("trial"),
                        rs.getString("outcome"), rs.getString("comment"), rs.getString("actor"), rs.getTimestamp("created_at")))
                .list();
    }
}
