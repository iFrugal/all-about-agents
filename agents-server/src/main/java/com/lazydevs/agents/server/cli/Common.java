package com.lazydevs.agents.server.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import com.lazydevs.agents.server.store.ResultStore;
import com.lazydevs.agents.eval.drift.DriftDetector;
import com.lazydevs.agents.eval.gate.ReleaseGate;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.report.ReliabilityReport;
import com.lazydevs.agents.eval.run.Runner;

final class Common {
    private Common() {}

    static Runner.Listener progress(boolean quiet) {
        if (quiet) {
            return Runner.Listener.NONE;
        }
        return (done, total, r) -> {
            if (done == total || done % Math.max(1, total / 20) == 0) {
                System.err.printf("\r  %d/%d runs", done, total);
                if (done == total) {
                    System.err.println();
                }
            }
        };
    }

    static ExperimentResult load(ResultStore store, String tenant, String idOrBaseline) {
        return store.find(tenant, idOrBaseline)
                .or(() -> store.baseline(tenant, idOrBaseline).flatMap(id -> store.find(tenant, id)))
                .orElseThrow(() -> new IllegalArgumentException("no experiment or baseline named '" + idOrBaseline + "'"));
    }

    static void writeReport(Path out, ExperimentResult r, DriftDetector.Report drift, ReleaseGate.Verdict gate) throws IOException {
        if (out.getParent() != null) {
            Files.createDirectories(out.getParent());
        }
        Files.writeString(out, ReliabilityReport.html(r, drift, gate));
        System.out.println("report: " + out.toAbsolutePath());
    }
}
