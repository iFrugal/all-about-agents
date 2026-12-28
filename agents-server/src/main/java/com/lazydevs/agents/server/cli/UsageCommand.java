package com.lazydevs.agents.server.cli;

import java.util.concurrent.Callable;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.server.platform.Metering;
import com.lazydevs.agents.api.store.ResultStore;
import com.lazydevs.agents.eval.model.Usage;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

@Component
@Command(name = "usage", description = "Usage per day: eval runs, case runs, agent calls outside evals, agent tokens and cost, with the daily limits.")
public class UsageCommand implements Callable<Integer> {
    @Option(names = "--days", defaultValue = "14") int days;
    @Option(names = "--tenant", defaultValue = ResultStore.DEFAULT_TENANT, hidden = true) String tenant;

    private final Metering metering;

    public UsageCommand(Metering metering) {
        this.metering = metering;
    }

    @Override
    public Integer call() {
        System.out.printf("%-12s %10s %10s %12s %12s %12s  %s%n", "DAY", "EVAL RUNS", "CASE RUNS", "AGENT CALLS", "IN TOKENS", "OUT TOKENS", "COST");
        metering.recent(tenant, days).forEach(d -> System.out.printf("%-12s %10d %10d %12d %12d %12d  %s%n", d.usageDay(), d.runs(), d.caseRuns(), d.agentCalls(),
                d.inputTokens(), d.outputTokens(), Usage.cost(d.costUsd(), d.costUnknown())));
        System.out.println("limits: " + metering.limits() + " (0 means no limit)");
        return 0;
    }
}
