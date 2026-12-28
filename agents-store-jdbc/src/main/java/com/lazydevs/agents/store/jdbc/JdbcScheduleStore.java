package com.lazydevs.agents.store.jdbc;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import com.lazydevs.agents.api.store.ScheduleStore;

public class JdbcScheduleStore implements ScheduleStore {

    private static final String COLS = "tenant_id as tenant, name, config_path, baseline, cron, webhook_url, enabled, counts_from, last_run_at, last_outcome, last_error";
    private static final String ALERT = "id, tenant_id as tenant, schedule_name, experiment_id, baseline_id, label, headline, detail_json, created_at, delivery, delivery_detail";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public JdbcScheduleStore(JdbcClient jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    @Override
    public void put(Schedule s) {
        tx.executeWithoutResult(t -> {
            int known = jdbc.sql("update canary_schedules set config_path = ?, baseline = ?, cron = ?, webhook_url = ?, enabled = ?, counts_from = ? where tenant_id = ? and name = ?")
                    .params(s.configPath(), s.baseline(), s.cron(), s.webhookUrl(), s.enabled(), s.countsFrom(), s.tenant(), s.name()).update();
            if (known > 0) return;
            jdbc.sql("insert into canary_schedules (tenant_id, name, config_path, baseline, cron, webhook_url, enabled, counts_from, last_run_at, last_outcome, last_error) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                    .params(s.tenant(), s.name(), s.configPath(), s.baseline(), s.cron(), s.webhookUrl(), s.enabled(), s.countsFrom(), s.lastRunAt(),
                            s.lastOutcome(), s.lastError()).update();
        });
    }

    @Override
    public List<Schedule> list(String tenant) {
        return jdbc.sql("select " + COLS + " from canary_schedules where tenant_id = ? order by name").param(tenant).query(Schedule.class).list();
    }

    @Override
    public List<Schedule> enabled() {
        return jdbc.sql("select " + COLS + " from canary_schedules where enabled = true order by tenant_id, name").query(Schedule.class).list();
    }

    @Override
    public boolean claim(String tenant, String name, Instant due, Instant at) {
        return jdbc.sql("update canary_schedules set last_run_at = ?, last_outcome = 'STARTED', last_error = null where tenant_id = ? and name = ? and enabled = true and (last_run_at is null or last_run_at < ?)")
                .params(Timestamp.from(at), tenant, name, Timestamp.from(due)).update() == 1;
    }

    @Override
    public void started(String tenant, String name, Instant at) {
        jdbc.sql("update canary_schedules set last_run_at = ?, last_outcome = 'STARTED', last_error = null where tenant_id = ? and name = ?")
                .params(Timestamp.from(at), tenant, name).update();
    }

    @Override
    public void finished(String tenant, String name, String outcome, String error) {
        jdbc.sql("update canary_schedules set last_outcome = ?, last_error = ? where tenant_id = ? and name = ?").params(outcome, error, tenant, name).update();
    }

    @Override
    public void delivered(String tenant, String alertId, String delivery, String detail) {
        jdbc.sql("update alerts set delivery = ?, delivery_detail = ? where tenant_id = ? and id = ?").params(delivery, detail, tenant, alertId).update();
    }

    @Override
    public void saveAlert(Alert a) {
        jdbc.sql("insert into alerts (id, tenant_id, schedule_name, experiment_id, baseline_id, label, headline, detail_json) values (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(a.id(), a.tenant(), a.scheduleName(), a.experimentId(), a.baselineId(), a.label(), a.headline(), a.detailJson()).update();
    }

    @Override
    public List<Alert> alerts(String tenant, int limit) {
        return jdbc.sql("select " + ALERT + " from alerts where tenant_id = ? order by created_at desc, id desc limit ?")
                .params(tenant, limit).query(Alert.class).list();
    }
}
