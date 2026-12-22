package com.lazydevs.agents.api.store;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

import com.lazydevs.agents.eval.model.ExperimentResult;

/**
 * Experiment results and named baselines. Contract for every implementation: experiments are immutable once written,
 * results are append-only, and every query is scoped by tenant, so one tenant can never read another's data.
 * {@code ResultStoreContract} in the tests checks this for any implementation.
 */
public interface ResultStore {

    String DEFAULT_TENANT = "default";

    /** {@code scorerErrors} is how many times a scorer failed in the run, over all its case runs. */
    record ExperimentRow(String id, String name, Timestamp startedAt, double passRate, boolean passed, String agentVersion,
                         int scorerErrors) {}

    void save(String tenant, ExperimentResult r);

    Optional<ExperimentResult> find(String tenant, String id);

    /** Newest first; {@code name} null means every experiment. */
    List<ExperimentRow> list(String tenant, String name, int limit);

    default Optional<String> latestId(String tenant, String name) {
        return list(tenant, name, 1).stream().map(ExperimentRow::id).findFirst();
    }

    /** Points {@code name}'s baseline at an existing experiment; refuses an unknown experiment. */
    void setBaseline(String tenant, String name, String experimentId);

    Optional<String> baseline(String tenant, String name);

    record BaselineRow(String name, String experimentId, Timestamp setAt) {}

    /** Every baseline of the tenant, ordered by name. */
    List<BaselineRow> baselines(String tenant);
}
