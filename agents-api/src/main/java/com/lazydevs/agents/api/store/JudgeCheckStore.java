package com.lazydevs.agents.api.store;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

/**
 * Scheduled judge drift checks: on each cron time an LLM judge scores its human-labeled items again, and a drop in
 * agreement raises an alert. Scoped by tenant.
 */
public interface JudgeCheckStore {

    /**
     * {@code maxDrop} is the largest fall in Cohen's kappa against the previous calibration that is not an alert.
     * {@code lastKappa} and {@code lastError} describe the newest run.
     */
    record Check(String tenant, String name, String configPath, String scorer, String cron, String webhookUrl, double maxDrop, boolean enabled,
                 Timestamp createdAt, Timestamp lastRunAt, Double lastKappa, String lastError) {}

    /** Creates or replaces the check with this tenant and name. A replaced check keeps its creation time and last run. */
    void put(Check check);

    Optional<Check> find(String tenant, String name);

    List<Check> list(String tenant);

    /** Enabled checks of every tenant. */
    List<Check> enabled();

    /** Records a run, whether it worked ({@code kappa}) or not ({@code error}). */
    void ran(String tenant, String name, Timestamp at, Double kappa, String error);

    boolean delete(String tenant, String name);
}
