package com.lazydevs.agents.server.cli;

import java.nio.file.Path;
import java.util.concurrent.Callable;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.server.store.ResultStore;
import com.lazydevs.agents.eval.drift.DriftDetector;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Component
@Command(name = "report", description = "Export the HTML reliability report for an experiment.")
public class ReportCommand implements Callable<Integer> {
    @Parameters(index = "0", description = "Experiment id or baseline name") String id;
    @Option(names = {"-o", "--out"}, required = true) Path out;
    @Option(names = "--baseline", description = "Include drift against this baseline") String baseline;
    @Option(names = "--tenant", defaultValue = ResultStore.DEFAULT_TENANT, hidden = true) String tenant;

    private final ResultStore store;

    public ReportCommand(ResultStore store) {
        this.store = store;
    }

    @Override
    public Integer call() throws Exception {
        var r = Common.load(store, tenant, id);
        var drift = baseline == null ? null : new DriftDetector(DriftDetector.Settings.DEFAULT).compare(Common.load(store, tenant, baseline), r);
        Common.writeReport(out, r, drift, null);
        return 0;
    }
}
