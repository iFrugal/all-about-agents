package com.lazydevs.agents.server.cli;

import java.nio.file.Path;
import java.util.concurrent.Callable;

import org.springframework.stereotype.Component;

import com.lazydevs.agents.server.service.EvalService;
import com.lazydevs.agents.api.store.ResultStore;
import com.lazydevs.agents.eval.drift.DriftDetector;
import com.lazydevs.agents.eval.gate.ReleaseGate;
import com.lazydevs.agents.eval.report.ConsoleReport;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Component
@Command(name = "gate", description = "CI release gate: run the experiment and exit 0 (ship) or 1 (blocked).")
public class GateCommand implements Callable<Integer> {
    @Parameters(index = "0", description = "Experiment config") Path config;
    @Option(names = "--baseline", description = "Block on a significant regression against this baseline") String baseline;
    @Option(names = "--max-injection-breaches", defaultValue = "0") int maxBreaches;
    @Option(names = "--report", description = "Write the HTML reliability report") Path report;
    @Option(names = {"-q", "--quiet"}) boolean quiet;
    @Option(names = "--tenant", defaultValue = ResultStore.DEFAULT_TENANT, hidden = true) String tenant;

    private final EvalService eval;
    private final ResultStore store;

    public GateCommand(EvalService eval, ResultStore store) {
        this.eval = eval;
        this.store = store;
    }

    @Override
    public Integer call() throws Exception {
        var base = baseline == null ? null : Common.load(store, tenant, baseline);
        var p = eval.prepareForGate(config);
        var r = eval.run(tenant, p, Common.progress(quiet));
        System.out.print(ConsoleReport.summary(r));
        var gate = new ReleaseGate(new ReleaseGate.Settings(maxBreaches, DriftDetector.Settings.DEFAULT));
        var v = gate.evaluate(r, base, eval.injectionScorers(p));
        System.out.println(v.pass() ? "GATE: PASS" : "GATE: BLOCKED");
        v.reasons().forEach(x -> System.out.println("  - " + x));
        if (report != null) {
            Common.writeReport(report, r, v.drift(), v);
        }
        return v.exitCode();
    }
}
