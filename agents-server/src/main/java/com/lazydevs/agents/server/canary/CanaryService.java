package com.lazydevs.agents.server.canary;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;

import com.lazydevs.agents.server.service.EvalService;
import com.lazydevs.agents.server.service.Workspace;
import com.lazydevs.agents.server.store.ResultStore;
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

    private final JdbcClient jdbc;
    private final EvalService eval;
    private final ResultStore store;
    private final AlertSink alerts;
    private final Workspace workspace;

    public CanaryService(JdbcClient jdbc, EvalService eval, ResultStore store, AlertSink alerts, Workspace workspace) {
        this.jdbc = jdbc;
        this.eval = eval;
        this.store = store;
        this.alerts = alerts;
        this.workspace = workspace;
    }

    public void upsert(String tenant, Schedule s) throws java.io.IOException {
        CronExpression.parse(s.cron());
        workspace.resolve(s.configPath());
        jdbc.sql("delete from canary_schedules where tenant_id = ? and name = ?").params(tenant, s.name()).update();
        jdbc.sql("insert into canary_schedules (tenant_id, name, config_path, baseline, cron, webhook_url, enabled) values (?, ?, ?, ?, ?, ?, ?)")
                .params(tenant, s.name(), s.configPath(), s.baseline(), s.cron(), s.webhookUrl(), s.enabled()).update();
    }

    public List<Schedule> list(String tenant) {
        return jdbc.sql("select name, config_path, baseline, cron, webhook_url, enabled, last_run_at from canary_schedules where tenant_id = ? order by name")
                .param(tenant)
                .query((rs, i) -> new Schedule(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getBoolean(6), rs.getTimestamp(7)))
                .list();
    }

    public Outcome runOnce(String tenant, Schedule s) throws java.io.IOException {
        String baselineId = store.baseline(tenant, s.baseline())
                .orElseThrow(() -> new IllegalStateException("no baseline named " + s.baseline()));
        ExperimentResult base = store.find(tenant, baselineId).orElseThrow();
        ExperimentResult r = eval.run(tenant, eval.prepare(workspace.resolve(s.configPath())), Runner.Listener.NONE);
        DriftDetector.Report rep = new DriftDetector(DriftDetector.Settings.DEFAULT).compare(base, r);
        jdbc.sql("update canary_schedules set last_run_at = ? where tenant_id = ? and name = ?")
                .params(Timestamp.from(Instant.now()), tenant, s.name()).update();
        String alertId = rep.alert() ? alerts.record(tenant, s.name(), r.id(), baselineId, rep, s.webhookUrl()) : null;
        log.info("canary {}: {}", s.name(), rep.headline());
        return new Outcome(r, rep, alertId);
    }

    /** Ticks every 30 seconds; runs each enabled schedule whose next cron time has passed. */
    @Scheduled(fixedDelayString = "${agents.canary.tick-ms:30000}", initialDelay = 10000)
    public void tick() {
        for (Schedule s : list(ResultStore.DEFAULT_TENANT)) {
            if (!s.enabled()) {
                continue;
            }
            try {
                var last = (s.lastRunAt() == null ? Instant.now().minusSeconds(86_400 * 7) : s.lastRunAt().toInstant()).atZone(ZoneOffset.UTC);
                var next = CronExpression.parse(s.cron()).next(last);
                if (next != null && !next.toInstant().isAfter(Instant.now())) {
                    runOnce(ResultStore.DEFAULT_TENANT, s);
                }
            } catch (Exception e) {
                log.warn("canary {} failed: {}", s.name(), e.getMessage());
            }
        }
    }

    public List<AlertSink.AlertRow> alerts(String tenant, int limit) {
        return alerts.recent(tenant, limit);
    }
}
