package com.lazydevs.agents.server.contract;

import java.util.UUID;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Nested;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.lazydevs.agents.server.store.ResultStore;
import com.lazydevs.agents.server.store.TraceStore;
import com.lazydevs.agents.server.store.jdbc.JdbcResultStore;
import com.lazydevs.agents.server.store.jdbc.JdbcTraceStore;

/** The JDBC stores against the contracts, on a fresh H2 database migrated by the real Flyway scripts. */
class JdbcStoresContractTest {

    static JdbcClient freshDatabase() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
        Flyway.configure().dataSource((DataSource) ds).load().migrate();
        return JdbcClient.create(ds);
    }

    @Nested
    class Results extends ResultStoreContract {
        @Override protected ResultStore newStore() { return new JdbcResultStore(freshDatabase()); }
    }

    @Nested
    class Traces extends TraceStoreContract {
        @Override protected TraceStore newStore() { return new JdbcTraceStore(freshDatabase(), true); }
    }
}
