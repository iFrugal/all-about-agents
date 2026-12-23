package com.lazydevs.agents.store.jdbc;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.lazydevs.agents.api.store.ReviewAssignmentStore;

public class JdbcReviewAssignmentStore implements ReviewAssignmentStore {

    private final JdbcClient jdbc;

    public JdbcReviewAssignmentStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean assign(String tenant, String itemId, String reviewer, String assignedBy) {
        try {
            return jdbc.sql("insert into review_assignments (tenant_id, item_id, reviewer, assigned_by) values (?, ?, ?, ?)")
                    .params(tenant, itemId, reviewer, assignedBy).update() == 1;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    @Override
    public List<String> forReviewer(String tenant, String reviewer, int limit) {
        return jdbc.sql("select item_id from review_assignments where tenant_id = ? and reviewer = ? order by seq limit ?")
                .params(tenant, reviewer, limit).query(String.class).list();
    }

    @Override
    public Map<String, List<String>> forItems(String tenant, List<String> itemIds) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        if (itemIds.isEmpty()) return out;
        for (int from = 0; from < itemIds.size(); from += 500) {
            List<String> part = itemIds.subList(from, Math.min(itemIds.size(), from + 500));
            List<Object> params = new ArrayList<>();
            params.add(tenant);
            params.addAll(part);
            jdbc.sql("select item_id, reviewer from review_assignments where tenant_id = ? and item_id in ("
                            + String.join(", ", Collections.nCopies(part.size(), "?")) + ") order by seq")
                    .params(params)
                    .query(rs -> {
                        out.computeIfAbsent(rs.getString("item_id"), k -> new ArrayList<>()).add(rs.getString("reviewer"));
                    });
        }
        return out;
    }

    @Override
    public Map<String, Integer> load(String tenant) {
        Map<String, Integer> out = new LinkedHashMap<>();
        jdbc.sql("select reviewer, count(*) as n from review_assignments where tenant_id = ? group by reviewer order by reviewer")
                .params(tenant).query(rs -> {
                    out.put(rs.getString("reviewer"), rs.getInt("n"));
                });
        return out;
    }
}
