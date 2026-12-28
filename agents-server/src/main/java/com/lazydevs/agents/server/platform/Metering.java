package com.lazydevs.agents.server.platform;

import com.lazydevs.agents.api.store.UsageStore;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.model.Usage;

/**
 * Usage per tenant per day (UTC): eval runs, case runs, agent calls outside evals, agent tokens and cost. Each is counted once. Optional daily quotas stop a runaway
 * schedule or a leaked key from running up cost: a run that would exceed the case-run quota is refused before
 * any agent or judge is called.
 */
@Service
public class Metering {

    private static final Logger log = LoggerFactory.getLogger(Metering.class);

    public static final class QuotaExceeded extends RuntimeException {
        public QuotaExceeded(String m) {
            super(m);
        }
    }

    /**
     * {@code runs} are eval runs, {@code agentCalls} calls to agents outside evals. {@code costUnknown} says that
     * {@code costUsd} leaves out calls whose model has no configured price.
     */
    public record Day(LocalDate usageDay, int runs, int caseRuns, int agentCalls, long inputTokens, long outputTokens, double costUsd,
                      boolean costUnknown) {}

    private final UsageStore usage;
    private final int maxCaseRunsPerDay;
    private final double maxCostPerDay;
    /** The day of the last warning about calls without a price, so that it is logged once a day and not once a call. */
    private volatile LocalDate warnedOn;

    public Metering(UsageStore usage, @Value("${agents.limits.case-runs-per-day:0}") int maxCaseRunsPerDay,
                    @Value("${agents.limits.cost-usd-per-day:0}") double maxCostPerDay) {
        this.usage = usage;
        this.maxCaseRunsPerDay = maxCaseRunsPerDay;
        this.maxCostPerDay = maxCostPerDay;
    }

    static LocalDate today() {
        return LocalDate.now(ZoneOffset.UTC);
    }

    /**
     * Throws QuotaExceeded if running {@code planned} more case runs or agent calls today would pass a limit. An eval
     * checks all of its cases here before it starts; the agent calls it makes are then only held to the cost limit.
     */
    public void check(String tenant, int planned) {
        Day d = day(tenant, today());
        int used = d.caseRuns() + d.agentCalls();
        if (maxCaseRunsPerDay > 0 && planned > 0 && used + planned > maxCaseRunsPerDay) {
            throw new QuotaExceeded("daily case-run quota reached for tenant " + tenant + " (" + used + " used, "
                    + planned + " planned, limit " + maxCaseRunsPerDay + ")");
        }
        if (maxCostPerDay > 0 && d.costUsd() >= maxCostPerDay) {
            throw new QuotaExceeded("daily cost limit reached for tenant " + tenant);
        }
    }

    /**
     * Counts an eval run and its case runs. {@code tokensCounted} says that the target's calls were already counted as
     * they were made (see {@link com.lazydevs.agents.eval.target.Target#usageCounted}), so their tokens are not added again.
     */
    public void record(String tenant, ExperimentResult r, boolean tokensCounted) {
        Usage u = tokensCounted ? Usage.ZERO : r.results().stream().map(c -> c.trace().usage()).reduce(Usage.ZERO, Usage::plus);
        add(tenant, 1, r.results().size(), 0, u);
    }

    /** A call to an agent. One that an eval made adds only its tokens: the eval counts it as a case run. */
    public void recordAgentCall(String tenant, Usage u, boolean inEval) {
        add(tenant, 0, 0, inEval ? 0 : 1, u);
    }

    private void add(String tenant, int runs, int caseRuns, int agentCalls, Usage u) {
        LocalDate day = today();
        usage.add(tenant, new UsageStore.Day(day, runs, caseRuns, agentCalls, u.inputTokens(), u.outputTokens(), u.costUsd(), u.costUnknown()));
        if (maxCostPerDay > 0 && u.costUnknown() && !day.equals(warnedOn)) {
            warnedOn = day;
            log.warn("The daily cost limit of ${} does not count every call: tenant {} used a model that has no price. "
                    + "Add its price to the provider in providers.yaml.", maxCostPerDay, tenant);
        }
    }

    public Day day(String tenant, LocalDate day) {
        return usage.find(tenant, day).map(Metering::of).orElse(new Day(day, 0, 0, 0, 0, 0, 0, false));
    }

    public List<Day> recent(String tenant, int days) {
        return usage.since(tenant, today().minusDays(days)).stream().map(Metering::of).toList();
    }

    private static Day of(UsageStore.Day d) {
        return new Day(d.usageDay(), d.runs(), d.caseRuns(), d.agentCalls(), d.inputTokens(), d.outputTokens(), d.costUsd(), d.costUnknown());
    }

    /** Daily limits per tenant; 0 means no limit. The first is for case runs and agent calls together. */
    public record Limits(int caseRunsPerDay, double costUsdPerDay) {}

    public Limits limits() {
        return new Limits(maxCaseRunsPerDay, maxCostPerDay);
    }
}
