package com.lazydevs.agents.eval.config;

import java.util.List;
import java.util.Map;

/**
 * An experiment as a reviewable file: dataset, target, scorers and thresholds.
 * It runs the same way from the CLI, from CI and from the canary scheduler.
 */
public record ExperimentConfig(String name, String dataset, TargetSpec target, List<ScorerSpec> scorers,
                               JudgeSpec judge, Integer trials, Integer concurrency, Double passThreshold,
                               Double experimentThreshold, Map<String, String> toolVersions,
                               List<String> tags) {
    public ExperimentConfig {
        scorers = scorers == null ? List.of() : List.copyOf(scorers);
        toolVersions = toolVersions == null ? Map.of() : Map.copyOf(toolVersions);
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    /** The same experiment against another target, for example an agent pinned to one version. */
    public ExperimentConfig withTarget(TargetSpec t) {
        return new ExperimentConfig(name, dataset, t, scorers, judge, trials, concurrency, passThreshold, experimentThreshold,
                toolVersions, tags);
    }

    public int trialsOrDefault() {
        return trials == null ? 1 : Math.max(1, trials);
    }

    public int concurrencyOrDefault() {
        return concurrency == null ? 8 : Math.max(1, concurrency);
    }

    public double passThresholdOrDefault() {
        return passThreshold == null ? 1.0 : passThreshold;
    }

    public double experimentThresholdOrDefault() {
        return experimentThreshold == null ? 0.8 : experimentThreshold;
    }

    public JudgeSpec judgeOrDefault() {
        return judge == null ? JudgeSpec.OFFLINE : judge;
    }
}
