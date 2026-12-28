package com.lazydevs.agents.server.cli;

import java.nio.file.Path;
import java.util.concurrent.Callable;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.server.service.EvalService;
import com.lazydevs.agents.api.store.ResultStore;
import com.lazydevs.agents.eval.drift.DriftDetector;
import com.lazydevs.agents.eval.report.ConsoleReport;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Component
@Command(name = "canary", description = "Run a canary against a pinned agent version and check it against its baseline. Exit 1 when results dropped or too many case runs errored to tell.")
public class CanaryCommand implements Callable<Integer> {
    @Parameters(index = "0", description = "Canary config") Path config;
    @Option(names = "--baseline", required = true, description = "Baseline name") String baseline;
    @Option(names = "--alpha", defaultValue = "0.05", description = "Significance level") double alpha;
    @Option(names = "--min-effect", defaultValue = "0.05", description = "Smallest pass-rate change worth an alert") double minEffect;
    @Option(names = "--report") Path report;
    @Option(names = {"-q", "--quiet"}) boolean quiet;
    @Option(names = "--tenant", defaultValue = ResultStore.DEFAULT_TENANT, hidden = true) String tenant;

    private final EvalService eval;
    private final ResultStore store;

    public CanaryCommand(EvalService eval, ResultStore store) {
        this.eval = eval;
        this.store = store;
    }

    @Override
    public Integer call() throws Exception {
        var base = Common.load(store, tenant, baseline);
        var r = eval.run(tenant, eval.prepare(config), Common.progress(quiet));
        System.out.print(ConsoleReport.summary(r));
        var rep = new DriftDetector(new DriftDetector.Settings(alpha, minEffect)).compare(base, r);
        System.out.println(rep.headline());
        System.out.println("attribution: " + rep.attribution().summary());
        if (rep.verdict() != DriftDetector.Verdict.NONE) {
            System.out.print(ConsoleReport.comparison(rep.comparison()));
        }
        if (report != null) {
            Common.writeReport(report, r, rep, null);
        }
        return rep.alert() || rep.verdict() == DriftDetector.Verdict.INCONCLUSIVE ? 1 : 0;
    }
}
