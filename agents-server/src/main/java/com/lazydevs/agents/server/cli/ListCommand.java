package com.lazydevs.agents.server.cli;

import java.util.concurrent.Callable;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.api.store.ResultStore;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

@Component
@Command(name = "list", description = "List recent experiments.")
public class ListCommand implements Callable<Integer> {
    @Option(names = "--name", description = "Only experiments with this name") String name;
    @Option(names = "--limit", defaultValue = "20") int limit;
    @Option(names = "--tenant", defaultValue = ResultStore.DEFAULT_TENANT, hidden = true) String tenant;

    private final ResultStore store;

    public ListCommand(ResultStore store) {
        this.store = store;
    }

    @Override
    public Integer call() {
        System.out.printf("%-32s %-18s %-20s %-8s %s%n", "id", "name", "started", "pass", "agent");
        for (var row : store.list(tenant, name, limit)) {
            System.out.printf("%-32s %-18s %-20s %-8s %s%n", row.id(), row.name(),
                    row.startedAt().toInstant().toString().substring(0, 19), String.format("%.1f%%", row.passRate() * 100), row.agentVersion()
                            + (row.scorerErrors() > 0 ? "  (scorer failures: " + row.scorerErrors() + ")" : ""));
        }
        return 0;
    }
}
