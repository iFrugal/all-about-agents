package com.lazydevs.agents.api.store;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

/** Canary schedules and the drift alerts they raise. Scoped by tenant. */
public interface ScheduleStore {

    /**
     * {@code countsFrom} is when the schedule was created, turned on or given a new cron: it is due at its first cron time after
     * that and after {@code lastRunAt}, the start of its last attempt. {@code lastOutcome} and {@code lastError} say how that ended.
     */
    record Schedule(String tenant, String name, String configPath, String baseline, String cron, String webhookUrl, boolean enabled,
                    Timestamp countsFrom, Timestamp lastRunAt, String lastOutcome, String lastError) {}

    record Alert(String id, String tenant, String scheduleName, String experimentId, String baselineId, String label, String headline,
                 String detailJson, Timestamp createdAt, String delivery, String deliveryDetail) {}

    /**
     * Creates the schedule, or replaces the settings of the one with this tenant and name. What an existing schedule has
     * recorded about its attempts stays as it is, whatever {@code s} says.
     */
    void put(Schedule s);

    /** By name. */
    List<Schedule> list(String tenant);

    /** Enabled schedules of every tenant, for the scheduler. */
    List<Schedule> enabled();

    /**
     * Takes the cron time {@code due} for one attempt: records that it started at {@code at} and returns true, unless the
     * schedule is off or an attempt has started since {@code due}. Atomic, so of several servers only one gets true.
     */
    boolean claim(String tenant, String name, Instant due, Instant at);

    /** Records the start of an attempt that no cron time asked for. The outcome is "STARTED" until {@link #finished}. */
    void started(String tenant, String name, Instant at);

    /** Records how the last attempt ended. {@code error} is short and holds no secrets. */
    void finished(String tenant, String name, String outcome, String error);

    void saveAlert(Alert a);

    /** Records whether an alert was delivered. */
    void delivered(String tenant, String alertId, String delivery, String detail);

    /** Newest first. */
    List<Alert> alerts(String tenant, int limit);
}
