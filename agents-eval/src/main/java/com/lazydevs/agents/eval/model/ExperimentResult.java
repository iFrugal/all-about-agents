package com.lazydevs.agents.eval.model;

import java.time.Instant;
import java.util.List;

/** One run of a dataset against a target with a set of scorers. Immutable once written. */
public record ExperimentResult(String id, String name, Instant startedAt, Instant finishedAt, VersionStamp stamp,
                               int trials, double passThreshold, double experimentThreshold,
                               List<CaseResult> results, Summary summary) {
    public ExperimentResult {
        results = results == null ? List.of() : List.copyOf(results);
    }

    public boolean passed() {
        return summary.passRate() >= experimentThreshold;
    }
}
