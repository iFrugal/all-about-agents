package com.lazydevs.agents.api.store;

import java.time.Instant;
import java.util.List;

/**
 * Deletes old data. Experiments pinned as a baseline or holding human-labeled review items are never deleted, so
 * canaries and judge calibration keep working; deleting an experiment deletes its unlabeled review items.
 */
public interface RetentionStore {

    int countTraces(String tenant, Instant before);

    int purgeTraces(String tenant, Instant before);

    int countExperiments(String tenant, Instant before);

    int purgeExperiments(String tenant, Instant before);

    /** Tenants that have experiments or traces. */
    List<String> tenants();
}
