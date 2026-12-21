package dev.agentrel.app.platform;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import dev.agentrel.app.tenancy.PlatformAudit;

/**
 * Deletes old data on a schedule. Imported traces default to 30 days, since they come from production and may
 * hold personal data even after redaction. Experiments are kept by default; when a limit is set, experiments
 * pinned as baselines or holding human-labeled review items are always kept, so canaries and judge
 * calibration keep working. The audit log is never purged. Each purge is itself audited.
 */
@Service
public class Retention {

    private final JdbcClient jdbc;
    private final PlatformAudit audit;
    private final int traceDays;
    private final int experimentDays;

    public Retention(JdbcClient jdbc, PlatformAudit audit, @Value("${aeval.retention.trace-days:30}") int traceDays,
                     @Value("${aeval.retention.experiment-days:0}") int experimentDays) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.traceDays = traceDays;
        this.experimentDays = experimentDays;
    }

    public record Plan(String tenant, int traces, int experiments) {}

    /** What a purge would delete now, without deleting it. */
    public Plan plan(String tenant, Instant now) {
        int t = traceDays <= 0 ? 0 : jdbc.sql("select count(*) from traces where tenant_id = ? and received_at < ?")
                .params(tenant, ts(now, traceDays)).query(Integer.class).single();
        int e = experimentDays <= 0 ? 0 : jdbc.sql("select count(*) from experiments e where " + EXPERIMENT_FILTER)
                .params(tenant, ts(now, experimentDays)).query(Integer.class).single();
        return new Plan(tenant, t, e);
    }

    private static final String EXPERIMENT_FILTER = """
            e.tenant_id = ? and e.created_at < ?
              and not exists (select 1 from baselines b where b.tenant_id = e.tenant_id and b.experiment_id = e.id)
              and not exists (select 1 from review_items r join labels l on l.item_id = r.id
                              where r.tenant_id = e.tenant_id and r.experiment_id = e.id)""";

    @Transactional
    public Plan purge(String tenant, String actor, Instant now) {
        int t = traceDays <= 0 ? 0 : jdbc.sql("delete from traces where tenant_id = ? and received_at < ?")
                .params(tenant, ts(now, traceDays)).update();
        int e = 0;
        if (experimentDays > 0) {
            Timestamp cut = ts(now, experimentDays);
            jdbc.sql("delete from review_items r where r.tenant_id = ? and r.experiment_id in (select e.id from experiments e where "
                    + EXPERIMENT_FILTER + ")").params(tenant, tenant, cut).update();
            e = jdbc.sql("delete from experiments e where " + EXPERIMENT_FILTER).params(tenant, cut).update();
        }
        if (t + e > 0) {
            audit.record(tenant, actor, "retention.purge", tenant,
                    dev.agentrel.core.json.Json.object().put("traces", t).put("experiments", e));
        }
        return new Plan(tenant, t, e);
    }

    /** Daily at 03:15 server time, in the server process only. */
    @Scheduled(cron = "${aeval.retention.cron:0 15 3 * * *}")
    public void nightly() {
        for (String tenant : tenants()) {
            purge(tenant, "system:retention", Instant.now());
        }
    }

    List<String> tenants() {
        return jdbc.sql("select distinct tenant_id from experiments union select distinct tenant_id from traces").query(String.class).list();
    }

    public Map<String, Object> settings() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("traceDays", traceDays);
        m.put("experimentDays", experimentDays);
        return m;
    }

    private static Timestamp ts(Instant now, int days) {
        return Timestamp.from(now.minus(Duration.ofDays(days)));
    }
}
