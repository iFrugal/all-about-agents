package com.lazydevs.agents.store.jdbc;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Retention purges rows of other stores, so it is tested on the JDBC schema directly: old traces and experiments go,
 * except experiments that are a baseline or carry human labels.
 */
class JdbcRetentionStoreTest {

    static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    @Test
    void purgesOnlyOldUnprotectedRows() {
        DataSource ds = JdbcStoresContractTest.freshDataSource();
        JdbcClient jdbc = JdbcClient.create(ds);
        Timestamp old = Timestamp.from(NOW.minus(40, ChronoUnit.DAYS));
        Timestamp recent = Timestamp.from(NOW.minus(1, ChronoUnit.DAYS));
        for (String[] t : new String[][] {{"tr1", "t1"}, {"tr2", "t1"}, {"tr3", "t2"}}) {
            jdbc.sql("insert into traces (id, tenant_id, source, case_id, trace_json, received_at) values (?, ?, 'otel', 'c1', '{}', ?)")
                    .params(t[0], t[1], t[0].equals("tr2") ? recent : old).update();
        }
        for (String id : new String[] {"e_old", "e_base", "e_labeled", "e_new"}) {
            jdbc.sql("insert into experiments (id, tenant_id, name, result_json, created_at) values (?, 't1', 'x', '{}', ?)")
                    .params(id, id.equals("e_new") ? recent : old).update();
        }
        jdbc.sql("insert into baselines (tenant_id, name, experiment_id) values ('t1', 'main', 'e_base')").update();
        jdbc.sql("insert into review_items (id, tenant_id, experiment_id, case_id, trial, scorer, judge_key, judge_pass, reason, status) values ('r1', 't1', 'e_labeled', 'c1', 1, 's', 'j', true, 'why', 'labeled')").update();
        jdbc.sql("insert into review_items (id, tenant_id, experiment_id, case_id, trial, scorer, judge_key, judge_pass, reason, status) values ('r2', 't1', 'e_old', 'c1', 1, 's', 'j', true, 'why', 'open')").update();
        jdbc.sql("insert into labels (id, tenant_id, item_id, actor, human_pass) values ('l1', 't1', 'r1', 'alice', true)").update();

        JdbcRetentionStore s = new JdbcRetentionStore(jdbc, JdbcStoresContractTest.tx(ds));
        Instant cut = NOW.minus(30, ChronoUnit.DAYS);
        assertThat(s.tenants()).containsExactlyInAnyOrder("t1", "t2");
        assertThat(s.countTraces("t1", cut)).isEqualTo(1);
        assertThat(s.countExperiments("t1", cut)).isEqualTo(1);
        assertThat(s.purgeTraces("t1", cut)).isEqualTo(1);
        assertThat(s.purgeExperiments("t1", cut)).isEqualTo(1);
        assertThat(jdbc.sql("select id from experiments order by id").query(String.class).list()).containsExactly("e_base", "e_labeled", "e_new");
        assertThat(jdbc.sql("select id from review_items").query(String.class).list()).containsExactly("r1");
        assertThat(jdbc.sql("select count(*) from traces").query(Integer.class).single()).isEqualTo(2);
    }
}
