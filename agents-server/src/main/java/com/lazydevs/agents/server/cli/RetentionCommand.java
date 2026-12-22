package com.lazydevs.agents.server.cli;

import java.time.Instant;
import java.util.concurrent.Callable;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.server.platform.Retention;
import com.lazydevs.agents.server.store.ResultStore;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

@Component
@Command(name = "retention", description = "Show what the retention policy would delete; --apply deletes it (audited).")
public class RetentionCommand implements Callable<Integer> {
    @Option(names = "--apply") boolean apply;
    @Option(names = "--tenant", defaultValue = ResultStore.DEFAULT_TENANT, hidden = true) String tenant;

    private final Retention retention;

    public RetentionCommand(Retention retention) {
        this.retention = retention;
    }

    @Override
    public Integer call() {
        System.out.println("policy: " + retention.settings() + " (0 means keep forever)");
        var plan = apply ? retention.purge(tenant, ReviewCommand.actor(), Instant.now()) : retention.plan(tenant, Instant.now());
        System.out.printf("%s %d trace(s) and %d experiment(s)%n", apply ? "deleted" : "would delete", plan.traces(), plan.experiments());
        return 0;
    }
}
