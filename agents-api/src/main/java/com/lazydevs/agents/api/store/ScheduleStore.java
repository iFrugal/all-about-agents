package com.lazydevs.agents.api.store;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

/** Canary schedules and the drift alerts they raise. Scoped by tenant. */
public interface ScheduleStore {

    record Schedule(String tenant, String name, String configPath, String baseline, String cron, String webhookUrl, boolean enabled,
                    Timestamp lastRunAt) {}

    record Alert(String id, String tenant, String scheduleName, String experimentId, String baselineId, String label, String headline,
                 String detailJson, Timestamp createdAt) {}

    /** Creates or replaces the schedule with this tenant and name. */
    void put(Schedule s);

    /** By name. */
    List<Schedule> list(String tenant);

    /** Enabled schedules of every tenant, for the scheduler. */
    List<Schedule> enabled();

    void ran(String tenant, String name, Instant at);

    void saveAlert(Alert a);

    /** Newest first. */
    List<Alert> alerts(String tenant, int limit);
}
