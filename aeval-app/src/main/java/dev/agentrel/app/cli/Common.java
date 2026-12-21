package dev.agentrel.app.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import dev.agentrel.app.store.ResultStore;
import dev.agentrel.core.drift.DriftDetector;
import dev.agentrel.core.gate.ReleaseGate;
import dev.agentrel.core.model.ExperimentResult;
import dev.agentrel.core.report.ReliabilityReport;
import dev.agentrel.core.run.Runner;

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
