package com.lazydevs.agents.api.store;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

/** The human review queue, reviewers' labels and judge calibrations. Scoped by tenant. */
public interface ReviewStore {

    /** Lifecycle of a review item. Stored as the lower-case name. */
    enum Status {
        OPEN, LABELED;

        public String value() {
            return name().toLowerCase();
        }

        public static Status of(String value) {
            return valueOf(value.toUpperCase());
        }
    }

    record Item(String id, String experimentId, String caseId, int trial, String scorer, String judgeKey, boolean judgePass,
                Double judgeValue, String reason, Status status) {}

    record Label(String actor, boolean humanPass, String comment, Timestamp createdAt) {}

    record Calibration(String judgeKey, int n, double accuracy, double kappa, boolean canGate, String kind, String detailJson,
                       Timestamp createdAt) {}

    /** Adds an open item unless the same case, trial and scorer of the experiment is already queued. */
    boolean enqueue(String tenant, Item item);

    Optional<Item> find(String tenant, String id);

    /** Oldest first; {@code status} null means every status. */
    List<Item> list(String tenant, Status status, int limit);

    /** Records a reviewer's label, replacing their earlier one, and marks the item labeled. False when no such item. */
    boolean label(String tenant, String itemId, String labelId, String actor, boolean humanPass, String comment);

    List<Label> labels(String tenant, String itemId);

    /** Labels of every item of a judge, as (item id, human pass). */
    List<java.util.Map.Entry<String, Boolean>> labelsForJudge(String tenant, String judgeKey);

    void saveCalibration(String tenant, String id, Calibration c);

    Optional<Calibration> latestCalibration(String tenant, String judgeKey);

    /** Newest first. */
    List<Calibration> calibrations(String tenant, int limit);
}
