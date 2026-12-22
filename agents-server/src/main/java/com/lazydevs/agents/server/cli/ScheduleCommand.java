package com.lazydevs.agents.server.cli;

import java.util.concurrent.Callable;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.server.canary.CanaryService;
import com.lazydevs.agents.api.store.ResultStore;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Component
@Command(name = "schedule", description = "Add or list scheduled canaries (they run inside 'agents serve').")
public class ScheduleCommand implements Callable<Integer> {
    @Parameters(index = "0", arity = "0..1", description = "Schedule name; omit to list") String name;
    @Option(names = "--config", description = "Canary config, relative to the workspace") String config;
    @Option(names = "--baseline") String baseline;
    @Option(names = "--cron", defaultValue = "0 0 6 * * *", description = "Spring cron (sec min hour day month weekday), default daily 06:00 UTC") String cron;
    @Option(names = "--webhook", description = "Gets each alert; without it a stored one is kept, and an empty one removes it") String webhook;
    @Option(names = "--tenant", defaultValue = ResultStore.DEFAULT_TENANT, hidden = true) String tenant;

    private final CanaryService canaries;

    public ScheduleCommand(CanaryService canaries) {
        this.canaries = canaries;
    }

    @Override
    public Integer call() throws Exception {
        if (name == null) {
            canaries.list(tenant).forEach(s -> System.out.printf("%-20s %-28s baseline=%-16s cron='%s' last=%s next=%s%s%n",
                    s.name(), s.configPath(), s.baseline(), s.cron(), s.lastRunAt() == null ? "never" : s.lastRunAt() + " " + s.lastOutcome(),
                    s.nextRunAt() == null ? "off" : s.nextRunAt(), s.lastError() == null ? "" : " error: " + s.lastError()));
            return 0;
        }
        if (config == null || baseline == null) {
            throw new IllegalArgumentException("--config and --baseline are required");
        }
        canaries.upsert(tenant, new CanaryService.Settings(name, config, baseline, cron, webhook, true));
        System.out.println("scheduled " + name);
        return 0;
    }
}
