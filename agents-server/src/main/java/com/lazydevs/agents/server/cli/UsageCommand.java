package com.lazydevs.agents.server.cli;

import java.util.concurrent.Callable;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.server.platform.Metering;
import com.lazydevs.agents.server.store.ResultStore;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

@Component
@Command(name = "usage", description = "Usage per day: runs, case runs, agent tokens and cost, with the daily limits.")
public class UsageCommand implements Callable<Integer> {
    @Option(names = "--days", defaultValue = "14") int days;
    @Option(names = "--tenant", defaultValue = ResultStore.DEFAULT_TENANT, hidden = true) String tenant;

    private final Metering metering;

    public UsageCommand(Metering metering) {
        this.metering = metering;
    }

    @Override
    public Integer call() {
        System.out.printf("%-12s %6s %10s %12s %12s %10s%n", "DAY", "RUNS", "CASE RUNS", "IN TOKENS", "OUT TOKENS", "COST USD");
        metering.recent(tenant, days).forEach(d -> System.out.printf("%-12s %6d %10d %12d %12d %10.4f%n", d.usageDay(), d.runs(), d.caseRuns(),
                d.inputTokens(), d.outputTokens(), d.costUsd()));
        System.out.println("limits: " + metering.limits() + " (0 means no limit)");
        return 0;
    }
}
