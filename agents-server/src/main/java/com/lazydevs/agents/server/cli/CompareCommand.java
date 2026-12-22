package com.lazydevs.agents.server.cli;

import java.util.concurrent.Callable;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.server.store.ResultStore;
import com.lazydevs.agents.eval.drift.DriftDetector;
import com.lazydevs.agents.eval.report.ConsoleReport;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Component
@Command(name = "compare", description = "Compare two runs: which cases regressed, improved or stayed the same, and whose change it was.")
public class CompareCommand implements Callable<Integer> {
    @Parameters(index = "0", description = "Baseline experiment id or baseline name") String baseline;
    @Parameters(index = "1", description = "Current experiment id") String current;
    @Option(names = "--tenant", defaultValue = ResultStore.DEFAULT_TENANT, hidden = true) String tenant;

    private final ResultStore store;

    public CompareCommand(ResultStore store) {
        this.store = store;
    }

    @Override
    public Integer call() {
        var b = Common.load(store, tenant, baseline);
        var c = Common.load(store, tenant, current);
        var rep = new DriftDetector(DriftDetector.Settings.DEFAULT).compare(b, c);
        System.out.println(rep.headline());
        System.out.println("attribution: " + rep.attribution().summary());
        System.out.print(ConsoleReport.comparison(rep.comparison()));
        var deps = com.lazydevs.agents.eval.drift.DependencyDrift.compare(b, c).stream().filter(d -> d.changedResults() > 0).toList();
        if (!deps.isEmpty()) {
            System.out.println("tool results that changed for identical calls (dependency drift):");
            deps.forEach(d -> System.out.printf("  %-28s %d of %d calls changed, e.g. %s%n", d.tool(), d.changedResults(), d.comparedCalls(),
                    d.examples().isEmpty() ? "" : d.examples().get(0)));
        }
        return 0;
    }
}
