package com.lazydevs.agents.server.cli;

import java.nio.file.Path;
import java.util.concurrent.Callable;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.server.service.EvalService;
import com.lazydevs.agents.server.store.ResultStore;
import com.lazydevs.agents.eval.report.ConsoleReport;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Component
@Command(name = "run", description = "Run an experiment from a config file and store the result.")
public class RunCommand implements Callable<Integer> {
    @Parameters(index = "0", description = "Experiment config (YAML or JSON)") Path config;
    @Option(names = "--report", description = "Write an HTML reliability report here") Path report;
    @Option(names = {"-q", "--quiet"}) boolean quiet;
    @Option(names = "--tenant", defaultValue = ResultStore.DEFAULT_TENANT, hidden = true) String tenant;

    private final EvalService eval;

    public RunCommand(EvalService eval) {
        this.eval = eval;
    }

    @Override
    public Integer call() throws Exception {
        var p = eval.prepare(config);
        var r = eval.run(tenant, p, Common.progress(quiet));
        System.out.print(ConsoleReport.summary(r));
        if (report != null) {
            Common.writeReport(report, r, null, null);
        }
        return 0;
    }
}
