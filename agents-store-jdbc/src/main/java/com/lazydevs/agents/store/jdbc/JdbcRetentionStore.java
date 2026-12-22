package com.lazydevs.agents.store.jdbc;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import com.lazydevs.agents.api.store.RetentionStore;

public class JdbcRetentionStore implements RetentionStore {

    private static final String PURGEABLE = """
            e.tenant_id = ? and e.created_at < ?
              and not exists (select 1 from baselines b where b.tenant_id = e.tenant_id and b.experiment_id = e.id)
              and not exists (select 1 from review_items r join labels l on l.item_id = r.id
                              where r.tenant_id = e.tenant_id and r.experiment_id = e.id)""";

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;

    public JdbcRetentionStore(JdbcClient jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    @Override
    public int countTraces(String tenant, Instant before) {
        return jdbc.sql("select count(*) from traces where tenant_id = ? and received_at < ?").params(tenant, Timestamp.from(before))
                .query(Integer.class).single();
    }

    @Override
    public int purgeTraces(String tenant, Instant before) {
        return jdbc.sql("delete from traces where tenant_id = ? and received_at < ?").params(tenant, Timestamp.from(before)).update();
    }

    @Override
    public int countExperiments(String tenant, Instant before) {
        return jdbc.sql("select count(*) from experiments e where " + PURGEABLE).params(tenant, Timestamp.from(before)).query(Integer.class).single();
    }

    @Override
    public int purgeExperiments(String tenant, Instant before) {
        Timestamp cut = Timestamp.from(before);
        Integer n = tx.execute(s -> {
            jdbc.sql("delete from review_items r where r.tenant_id = ? and r.experiment_id in (select e.id from experiments e where " + PURGEABLE + ")")
                    .params(tenant, tenant, cut).update();
            return jdbc.sql("delete from experiments e where " + PURGEABLE).params(tenant, cut).update();
        });
        return n == null ? 0 : n;
    }

    @Override
    public List<String> tenants() {
        return jdbc.sql("select distinct tenant_id from experiments union select distinct tenant_id from traces").query(String.class).list();
    }
}
