package com.lazydevs.agents.store.jdbc;

import java.util.UUID;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Nested;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.lazydevs.agents.api.contract.AgentRunStoreContract;
import com.lazydevs.agents.api.contract.ApprovalStoreContract;
import com.lazydevs.agents.api.contract.ResultStoreContract;
import com.lazydevs.agents.api.contract.TraceStoreContract;
import com.lazydevs.agents.api.store.AgentRunStore;
import com.lazydevs.agents.api.store.ApprovalStore;
import com.lazydevs.agents.api.store.ResultStore;
import com.lazydevs.agents.api.store.TraceStore;

/**
 * The JDBC stores against the contracts, each test on a fresh database migrated by the real Flyway scripts: in-memory
 * H2 in Postgres mode by default, and real Postgres when AGENTS_TEST_PG_URL is set (each test gets its own schema).
 */
class JdbcStoresContractTest {

    static final String PG_URL = System.getenv("AGENTS_TEST_PG_URL");

    static JdbcClient freshDatabase() {
        DataSource ds = PG_URL == null || PG_URL.isBlank() ? h2() : postgres();
        Flyway.configure().dataSource(ds).load().migrate();
        return JdbcClient.create(ds);
    }

    static DataSource h2() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
        return ds;
    }

    static DataSource postgres() {
        String schema = "t_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        PGSimpleDataSource admin = pg(null);
        JdbcClient.create(admin).sql("create schema " + schema).update();
        return pg(schema);
    }

    static PGSimpleDataSource pg(String schema) {
        PGSimpleDataSource ds = new PGSimpleDataSource();
        ds.setUrl(PG_URL);
        String user = System.getenv("AGENTS_TEST_PG_USER");
        if (user != null) ds.setUser(user);
        String password = System.getenv("AGENTS_TEST_PG_PASSWORD");
        if (password != null) ds.setPassword(password);
        if (schema != null) ds.setCurrentSchema(schema);
        return ds;
    }

    @Nested
    class Results extends ResultStoreContract {
        @Override protected ResultStore newStore() { return new JdbcResultStore(freshDatabase()); }
    }

    @Nested
    class Traces extends TraceStoreContract {
        @Override protected TraceStore newStore() { return new JdbcTraceStore(freshDatabase(), true); }
    }

    @Nested
    class Approvals extends ApprovalStoreContract {
        @Override protected ApprovalStore newStore() { return new JdbcApprovalStore(freshDatabase()); }
    }

    @Nested
    class Runs extends AgentRunStoreContract {
        @Override protected AgentRunStore newStore() { return new JdbcAgentRunStore(freshDatabase()); }
    }
}
