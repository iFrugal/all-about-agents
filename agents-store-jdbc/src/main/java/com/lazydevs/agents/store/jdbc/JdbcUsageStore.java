package com.lazydevs.agents.store.jdbc;

import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.lazydevs.agents.api.store.UsageStore;

public class JdbcUsageStore implements UsageStore {

    private static final String COLS = "usage_day, runs, case_runs, agent_calls, input_tokens, output_tokens, cost_usd, cost_unknown";

    private final JdbcClient jdbc;

    public JdbcUsageStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void add(String tenant, Day d) {
        if (increment(tenant, d)) return;
        try {
            jdbc.sql("insert into usage_daily (tenant_id, " + COLS + ") values (?, ?, ?, ?, ?, ?, ?, ?, ?)")
                    .params(tenant, Date.valueOf(d.usageDay()), d.runs(), d.caseRuns(), d.agentCalls(), d.inputTokens(), d.outputTokens(),
                            d.costUsd(), d.costUnknown()).update();
        } catch (DuplicateKeyException e) {
            // Another call (or server) created the day first: add to it.
            increment(tenant, d);
        }
    }

    private boolean increment(String tenant, Day d) {
        return jdbc.sql("update usage_daily set runs = runs + ?, case_runs = case_runs + ?, agent_calls = agent_calls + ?, "
                        + "input_tokens = input_tokens + ?, output_tokens = output_tokens + ?, cost_usd = cost_usd + ?, cost_unknown = (cost_unknown or ?) "
                        + "where tenant_id = ? and usage_day = ?")
                .params(d.runs(), d.caseRuns(), d.agentCalls(), d.inputTokens(), d.outputTokens(), d.costUsd(), d.costUnknown(), tenant, Date.valueOf(d.usageDay()))
                .update() > 0;
    }

    @Override
    public Optional<Day> find(String tenant, LocalDate day) {
        return jdbc.sql("select " + COLS + " from usage_daily where tenant_id = ? and usage_day = ?")
                .params(tenant, Date.valueOf(day)).query(Day.class).optional();
    }

    @Override
    public List<Day> since(String tenant, LocalDate from) {
        return jdbc.sql("select " + COLS + " from usage_daily where tenant_id = ? and usage_day >= ? order by usage_day desc")
                .params(tenant, Date.valueOf(from)).query(Day.class).list();
    }
}
