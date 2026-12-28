package com.lazydevs.agents.api.store;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Scheduled judge drift checks: on each cron time an LLM judge scores its human-labeled items again, and a drop in
 * agreement raises an alert. Scoped by tenant.
 */
public interface JudgeCheckStore {

    /**
     * {@code maxDrop} is the largest fall in Cohen's kappa against the previous calibration that is not an alert.
     * {@code countsFrom} is when the check was created, turned on or given a new cron: it is due at its first cron time after
     * that and after {@code lastRunAt}, the start of its last attempt. {@code lastKappa} or {@code lastError} says how that
     * ended; both are null while it runs, or when its server stopped before the end.
     */
    record Check(String tenant, String name, String configPath, String scorer, String cron, String webhookUrl, double maxDrop, boolean enabled,
                 Timestamp createdAt, Timestamp countsFrom, Timestamp lastRunAt, Double lastKappa, String lastError) {}

    /** Creates or replaces the check with this tenant and name. A replaced check keeps its creation time and last run. */
    void put(Check check);

    Optional<Check> find(String tenant, String name);

    List<Check> list(String tenant);

    /** Enabled checks of every tenant. */
    List<Check> enabled();

    /**
     * Takes the cron time {@code due} for one attempt: records that it started at {@code at} and returns true, unless the
     * check is off or an attempt has started since {@code due}. Atomic, so of several servers only one gets true.
     */
    boolean claim(String tenant, String name, Instant due, Instant at);

    /** Records the start of an attempt that no cron time asked for. */
    void started(String tenant, String name, Instant at);

    /** Records how the last attempt ended, whether it worked ({@code kappa}) or not ({@code error}, short and without secrets). */
    void finished(String tenant, String name, Double kappa, String error);

    boolean delete(String tenant, String name);
}
