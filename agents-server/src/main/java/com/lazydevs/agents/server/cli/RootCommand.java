package com.lazydevs.agents.server.cli;

import org.springframework.stereotype.Component;

import picocli.CommandLine.Command;

@Component
@Command(name = "agents", mixinStandardHelpOptions = true, version = "agents 0.1.0",
        description = "Evals, drift detection and release gates for AI agents.",
        subcommands = {RunCommand.class, ResultsCommand.class, ListCommand.class, CompareCommand.class,
                BaselineCommand.class, CanaryCommand.class, GateCommand.class, ReportCommand.class,
                AuditCommand.class, DemoCommand.class, IngestCommand.class, PairwiseCommand.class,
                DatasetDiffCommand.class, ScheduleCommand.class, ReviewCommand.class, CalibrateCommand.class,
                PromoteCommand.class, UsageCommand.class, RetentionCommand.class, ProvidersCommand.class})
public class RootCommand implements Runnable {
    @Override
    public void run() {
        new picocli.CommandLine(this).usage(System.out);
    }
}
