package com.lazydevs.agents.server.platform;

import java.sql.Date;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.ExperimentResult;

/**
 * Usage per tenant per day (UTC): runs, case runs, agent tokens and cost. Optional daily quotas stop a runaway
 * schedule or a leaked key from running up cost: a run that would exceed the case-run quota is refused before
 * any agent or judge is called.
 */
@Service
public class Metering {

    public static final class QuotaExceeded extends RuntimeException {
        public QuotaExceeded(String m) {
            super(m);
        }
    }

    public record Day(LocalDate usageDay, int runs, int caseRuns, long inputTokens, long outputTokens, double costUsd) {}

    private final JdbcClient jdbc;
    private final int maxCaseRunsPerDay;
    private final double maxCostPerDay;

    public Metering(JdbcClient jdbc, @Value("${agents.limits.case-runs-per-day:0}") int maxCaseRunsPerDay,
                    @Value("${agents.limits.cost-usd-per-day:0}") double maxCostPerDay) {
        this.jdbc = jdbc;
        this.maxCaseRunsPerDay = maxCaseRunsPerDay;
        this.maxCostPerDay = maxCostPerDay;
    }

    static LocalDate today() {
        return LocalDate.now(ZoneOffset.UTC);
    }

    /** Throws QuotaExceeded if running {@code planned} more case runs today would pass a limit. */
    public void check(String tenant, int planned) {
        Day d = day(tenant, today());
        if (maxCaseRunsPerDay > 0 && d.caseRuns() + planned > maxCaseRunsPerDay) {
            throw new QuotaExceeded("daily case-run quota reached for tenant " + tenant + " (" + d.caseRuns() + " used, "
                    + planned + " planned, limit " + maxCaseRunsPerDay + ")");
        }
        if (maxCostPerDay > 0 && d.costUsd() >= maxCostPerDay) {
            throw new QuotaExceeded("daily cost limit reached for tenant " + tenant);
        }
    }

    @Transactional
    public void record(String tenant, ExperimentResult r) {
        long in = 0, out = 0;
        double cost = 0;
        for (CaseResult c : r.results()) {
            in += c.trace().usage().inputTokens();
            out += c.trace().usage().outputTokens();
            cost += c.trace().usage().costUsd();
        }
        add(tenant, 1, r.results().size(), new com.lazydevs.agents.eval.model.Usage(in, out, cost));
    }

    /** Agent calls served by the harness count as one run and one case run each. */
    @Transactional
    public void recordAgentCall(String tenant, com.lazydevs.agents.eval.model.Usage u) {
        add(tenant, 1, 1, u);
    }

    private synchronized void add(String tenant, int runs, int caseRuns, com.lazydevs.agents.eval.model.Usage u) {
        Date day = Date.valueOf(today());
        int n = jdbc.sql("update usage_daily set runs = runs + ?, case_runs = case_runs + ?, input_tokens = input_tokens + ?, "
                        + "output_tokens = output_tokens + ?, cost_usd = cost_usd + ? where tenant_id = ? and usage_day = ?")
                .params(runs, caseRuns, u.inputTokens(), u.outputTokens(), u.costUsd(), tenant, day).update();
        if (n == 0) {
            jdbc.sql("insert into usage_daily (tenant_id, usage_day, runs, case_runs, input_tokens, output_tokens, cost_usd) values (?, ?, ?, ?, ?, ?, ?)")
                    .params(tenant, day, runs, caseRuns, u.inputTokens(), u.outputTokens(), u.costUsd()).update();
        }
    }

    public Day day(String tenant, LocalDate day) {
        return jdbc.sql("select usage_day, runs, case_runs, input_tokens, output_tokens, cost_usd from usage_daily where tenant_id = ? and usage_day = ?")
                .params(tenant, Date.valueOf(day)).query(Day.class).optional().orElse(new Day(day, 0, 0, 0, 0, 0));
    }

    public List<Day> recent(String tenant, int days) {
        return jdbc.sql("select usage_day, runs, case_runs, input_tokens, output_tokens, cost_usd from usage_daily where tenant_id = ? and usage_day >= ? order by usage_day desc")
                .params(tenant, Date.valueOf(today().minusDays(days))).query(Day.class).list();
    }

    /** Daily limits per tenant; 0 means no limit. */
    public record Limits(int caseRunsPerDay, double costUsdPerDay) {}

    public Limits limits() {
        return new Limits(maxCaseRunsPerDay, maxCostPerDay);
    }
}
