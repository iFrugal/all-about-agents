package com.lazydevs.agents.eval.model;

import java.util.Map;
import java.util.Set;

/**
 * Everything a result depends on. Two runs with equal "internal" fields were produced by the same
 * team-side setup, so any change in their scores came from outside (the model provider, a dependency).
 */
public record VersionStamp(String platformVersion, String datasetHash, String configHash, String agentVersion,
                           Map<String, String> scorerVersions, String judgeModel, String judgePromptVersion,
                           Map<String, String> toolVersions, Set<String> observedModels) {
    public VersionStamp {
        scorerVersions = scorerVersions == null ? Map.of() : Map.copyOf(scorerVersions);
        toolVersions = toolVersions == null ? Map.of() : Map.copyOf(toolVersions);
        observedModels = observedModels == null ? Set.of() : Set.copyOf(observedModels);
    }

    public VersionStamp withObservedModels(Set<String> models) {
        return new VersionStamp(platformVersion, datasetHash, configHash, agentVersion, scorerVersions,
                judgeModel, judgePromptVersion, toolVersions, models);
    }
}
