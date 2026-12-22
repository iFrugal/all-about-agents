package com.lazydevs.agents.server.platform;

import java.time.Instant;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.lazydevs.agents.api.store.RetentionStore;
import com.lazydevs.agents.server.tenancy.PlatformAudit;

/**
 * Deletes old data on a schedule. Imported traces default to 30 days, since they come from production and may
 * hold personal data even after redaction. Experiments are kept by default; when a limit is set, experiments
 * pinned as baselines or holding human-labeled review items are always kept, so canaries and judge
 * calibration keep working. The audit log is never purged. Each purge is itself audited.
 */
@Service
public class Retention {

    private final RetentionStore store;
    private final PlatformAudit audit;
    private final int traceDays;
    private final int experimentDays;

    public Retention(RetentionStore store, PlatformAudit audit, @Value("${agents.retention.trace-days:30}") int traceDays,
                     @Value("${agents.retention.experiment-days:0}") int experimentDays) {
        this.store = store;
        this.audit = audit;
        this.traceDays = traceDays;
        this.experimentDays = experimentDays;
    }

    public record Plan(String tenant, int traces, int experiments) {}

    /** What a purge would delete now, without deleting it. */
    public Plan plan(String tenant, Instant now) {
        int t = traceDays <= 0 ? 0 : store.countTraces(tenant, cut(now, traceDays));
        int e = experimentDays <= 0 ? 0 : store.countExperiments(tenant, cut(now, experimentDays));
        return new Plan(tenant, t, e);
    }

    public Plan purge(String tenant, String actor, Instant now) {
        int t = traceDays <= 0 ? 0 : store.purgeTraces(tenant, cut(now, traceDays));
        int e = experimentDays <= 0 ? 0 : store.purgeExperiments(tenant, cut(now, experimentDays));
        if (t + e > 0) {
            audit.record(tenant, actor, "retention.purge", tenant,
                    com.lazydevs.agents.eval.json.Json.object().put("traces", t).put("experiments", e));
        }
        return new Plan(tenant, t, e);
    }

    private static Instant cut(Instant now, int days) {
        return now.minus(java.time.Duration.ofDays(days));
    }

    /** Daily at 03:15 server time, in the server process only. */
    @Scheduled(cron = "${agents.retention.cron:0 15 3 * * *}")
    public void nightly() {
        for (String tenant : tenants()) {
            purge(tenant, "system:retention", Instant.now());
        }
    }

    List<String> tenants() {
        return store.tenants();
    }

    /** Days to keep data; 0 means keep forever. */
    public record Settings(int traceDays, int experimentDays) {}

    public Settings settings() {
        return new Settings(traceDays, experimentDays);
    }
}
