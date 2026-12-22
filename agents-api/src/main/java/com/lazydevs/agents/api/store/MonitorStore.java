package com.lazydevs.agents.api.store;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

import com.lazydevs.agents.eval.config.JudgeSpec;
import com.lazydevs.agents.eval.config.ScorerSpec;
import tools.jackson.databind.JsonNode;

/** Online evals: which production calls of an agent to score, and the scores. */
public interface MonitorStore {

    /** {@code rate} is the share of calls scored, 0 to 1. */
    record Monitor(String agent, double rate, List<ScorerSpec> scorers, JudgeSpec judge, Double passThreshold, boolean enabled,
                   String updatedBy, Timestamp updatedAt) {
        public Monitor {
            scorers = scorers == null ? List.of() : List.copyOf(scorers);
        }
    }

    /** One scored call. {@code scores} maps scorer name to its result; {@code outcome} is pass, fail or error. */
    record OnlineScore(long seq, String agent, String version, String traceId, String outcome, double score, String gateFailed,
                       JsonNode scores, Timestamp createdAt) {}

    void put(String tenant, Monitor monitor);

    Optional<Monitor> find(String tenant, String agent);

    OnlineScore record(String tenant, OnlineScore score);

    /** Newest first. */
    List<OnlineScore> recent(String tenant, String agent, int limit);
}
