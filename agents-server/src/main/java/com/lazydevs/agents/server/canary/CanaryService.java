package com.lazydevs.agents.server.canary;

import com.lazydevs.agents.api.store.JobLockStore;
import com.lazydevs.agents.api.store.ScheduleStore;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;

import com.lazydevs.agents.server.service.EvalService;
import com.lazydevs.agents.server.service.Workspace;
import com.lazydevs.agents.api.store.ResultStore;
import com.lazydevs.agents.eval.drift.DriftDetector;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.run.Runner;

/**
 * Scheduled canaries: each schedule reruns a canary config on its cron against a pinned agent version and
 * compares it with its baseline. A drift alert is recorded, labelled internal, judge or external, and sent.
 * The scheduler goes through the same service as every other client.
 */
@Service
public class CanaryService {

    private static final Logger log = LoggerFactory.getLogger(CanaryService.class);

    public record Schedule(String name, String configPath, String baseline, String cron, String webhookUrl,
                           boolean enabled, Timestamp lastRunAt) {}

    public record Outcome(ExperimentResult result, DriftDetector.Report report, String alertId) {}

    private final ScheduleStore schedules;
    private final EvalService eval;
    private final ResultStore store;
    private final AlertSink alerts;
    private final Workspace workspace;
    private final JobLockStore locks;
    private final java.time.Duration lockAtMost;
    /** Names this server in the lock table. */
    private final String owner = hostName() + "/" + java.util.UUID.randomUUID().toString().substring(0, 8);

    public CanaryService(ScheduleStore schedules, EvalService eval, ResultStore store, AlertSink alerts, Workspace workspace,
                         JobLockStore locks, @Value("${agents.canary.lock-at-most:PT2H}") java.time.Duration lockAtMost) {
        this.locks = locks;
        this.lockAtMost = lockAtMost;
        this.schedules = schedules;
        this.eval = eval;
        this.store = store;
        this.alerts = alerts;
        this.workspace = workspace;
    }

    public void upsert(String tenant, Schedule s) throws java.io.IOException {
        CronExpression.parse(s.cron());
        workspace.resolve(s.configPath());
        schedules.put(new ScheduleStore.Schedule(tenant, s.name(), s.configPath(), s.baseline(), s.cron(), s.webhookUrl(), s.enabled(), null));
    }

    public List<Schedule> list(String tenant) {
        return schedules.list(tenant).stream().map(CanaryService::of).toList();
    }

    public Outcome runOnce(String tenant, Schedule s) throws java.io.IOException {
        String baselineId = store.baseline(tenant, s.baseline())
                .orElseThrow(() -> new IllegalStateException("no baseline named " + s.baseline()));
        ExperimentResult base = store.find(tenant, baselineId).orElseThrow();
        ExperimentResult r = eval.run(tenant, eval.prepare(workspace.resolve(s.configPath())), Runner.Listener.NONE);
        DriftDetector.Report rep = new DriftDetector(DriftDetector.Settings.DEFAULT).compare(base, r);
        schedules.ran(tenant, s.name(), Instant.now());
        String alertId = rep.alert() ? alerts.record(tenant, s.name(), r.id(), baselineId, rep, s.webhookUrl()) : null;
        log.info("canary {}: {}", s.name(), rep.headline());
        return new Outcome(r, rep, alertId);
    }

    private static Schedule of(ScheduleStore.Schedule s) {
        return new Schedule(s.name(), s.configPath(), s.baseline(), s.cron(), s.webhookUrl(), s.enabled(), s.lastRunAt());
    }

    /** Ticks every 30 seconds; runs each enabled schedule of every tenant whose next cron time has passed. */
    @Scheduled(fixedDelayString = "${agents.canary.tick-ms:30000}", initialDelay = 10000)
    public void tick() {
        for (ScheduleStore.Schedule stored : schedules.enabled()) {
            Schedule s = of(stored);
            try {
                var last = (s.lastRunAt() == null ? Instant.now().minusSeconds(86_400 * 7) : s.lastRunAt().toInstant()).atZone(ZoneOffset.UTC);
                var next = CronExpression.parse(s.cron()).next(last);
                if (next != null && !next.toInstant().isAfter(Instant.now())) {
                    runLocked(stored);
                }
            } catch (Exception e) {
                log.warn("canary {} failed: {}", s.name(), e.getMessage());
            }
        }
    }

    /**
     * Runs a due schedule on this server only: every server sharing the database ticks, and the first to take the
     * schedule's lock runs it. The schedule is read again under the lock, so a run another server has just finished
     * is not repeated.
     */
    private void runLocked(ScheduleStore.Schedule due) throws java.io.IOException {
        var lease = locks.tryLock("canary:" + due.tenant() + ":" + due.name(), owner, Instant.now(), lockAtMost);
        if (lease.isEmpty()) return;
        try {
            var fresh = schedules.list(due.tenant()).stream().filter(x -> x.name().equals(due.name())).findFirst();
            if (fresh.isEmpty() || !fresh.get().enabled() || !java.util.Objects.equals(fresh.get().lastRunAt(), due.lastRunAt())) return;
            runOnce(due.tenant(), of(fresh.get()));
        } finally {
            locks.unlock(lease.get(), Instant.now());
        }
    }

    private static String hostName() {
        try {
            return java.net.InetAddress.getLocalHost().getHostName();
        } catch (java.io.IOException e) {
            return "server";
        }
    }

    public List<AlertSink.AlertRow> alerts(String tenant, int limit) {
        return alerts.recent(tenant, limit);
    }
}
