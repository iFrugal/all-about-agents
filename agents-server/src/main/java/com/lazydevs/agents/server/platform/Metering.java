package com.lazydevs.agents.server.platform;

import com.lazydevs.agents.api.store.UsageStore;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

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

    private final UsageStore usage;
    private final int maxCaseRunsPerDay;
    private final double maxCostPerDay;

    public Metering(UsageStore usage, @Value("${agents.limits.case-runs-per-day:0}") int maxCaseRunsPerDay,
                    @Value("${agents.limits.cost-usd-per-day:0}") double maxCostPerDay) {
        this.usage = usage;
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
    public void recordAgentCall(String tenant, com.lazydevs.agents.eval.model.Usage u) {
        add(tenant, 1, 1, u);
    }

    private void add(String tenant, int runs, int caseRuns, com.lazydevs.agents.eval.model.Usage u) {
        usage.add(tenant, today(), runs, caseRuns, u.inputTokens(), u.outputTokens(), u.costUsd());
    }

    public Day day(String tenant, LocalDate day) {
        return usage.find(tenant, day).map(Metering::of).orElse(new Day(day, 0, 0, 0, 0, 0));
    }

    public List<Day> recent(String tenant, int days) {
        return usage.since(tenant, today().minusDays(days)).stream().map(Metering::of).toList();
    }

    private static Day of(UsageStore.Day d) {
        return new Day(d.usageDay(), d.runs(), d.caseRuns(), d.inputTokens(), d.outputTokens(), d.costUsd());
    }

    /** Daily limits per tenant; 0 means no limit. */
    public record Limits(int caseRunsPerDay, double costUsdPerDay) {}

    public Limits limits() {
        return new Limits(maxCaseRunsPerDay, maxCostPerDay);
    }
}
