package com.lazydevs.agents.server.cli;

import java.util.concurrent.Callable;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.server.store.ResultStore;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.report.ConsoleReport;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Component
@Command(name = "results", description = "Show the results table of an experiment.")
public class ResultsCommand implements Callable<Integer> {
    @Parameters(index = "0", description = "Experiment id or baseline name") String id;
    @Option(names = "--failed", description = "Only failing and errored runs") boolean failed;
    @Option(names = "--passed", description = "Only passing runs") boolean passed;
    @Option(names = "--tag", description = "Only cases with this tag") String tag;
    @Option(names = "--tenant", defaultValue = ResultStore.DEFAULT_TENANT, hidden = true) String tenant;

    private final ResultStore store;

    public ResultsCommand(ResultStore store) {
        this.store = store;
    }

    @Override
    public Integer call() {
        var r = Common.load(store, tenant, id);
        System.out.print(ConsoleReport.summary(r));
        System.out.print(ConsoleReport.results(r, (CaseResult c) ->
                (!failed || !c.passed()) && (!passed || c.passed()) && (tag == null || c.tags().contains(tag))));
        return 0;
    }
}
