package com.lazydevs.agents.store.jdbc;

import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Nested;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.lazydevs.agents.api.contract.AgentRunStoreContract;
import com.lazydevs.agents.api.contract.ApiKeyStoreContract;
import com.lazydevs.agents.api.contract.AuditStoreContract;
import com.lazydevs.agents.api.contract.JobLockStoreContract;
import com.lazydevs.agents.api.contract.McpServerStoreContract;
import com.lazydevs.agents.api.contract.MonitorStoreContract;
import com.lazydevs.agents.api.contract.EvalRunStoreContract;
import com.lazydevs.agents.api.contract.JudgeCheckStoreContract;
import com.lazydevs.agents.api.contract.ResultNoteStoreContract;
import com.lazydevs.agents.api.contract.CaseProposalStoreContract;
import com.lazydevs.agents.api.contract.ReviewAssignmentStoreContract;
import com.lazydevs.agents.api.contract.EmbeddingCacheStoreContract;
import com.lazydevs.agents.api.store.EmbeddingCacheStore;
import com.lazydevs.agents.api.store.ReviewAssignmentStore;
import com.lazydevs.agents.api.store.CaseProposalStore;
import com.lazydevs.agents.api.contract.SecretStoreContract;
import com.lazydevs.agents.api.contract.ReleaseStoreContract;
import com.lazydevs.agents.api.contract.ReviewStoreContract;
import com.lazydevs.agents.api.contract.ScheduleStoreContract;
import com.lazydevs.agents.api.contract.UsageStoreContract;
import com.lazydevs.agents.api.store.ApiKeyStore;
import com.lazydevs.agents.api.store.AuditStore;
import com.lazydevs.agents.api.store.JobLockStore;
import com.lazydevs.agents.api.store.McpServerStore;
import com.lazydevs.agents.api.store.MonitorStore;
import com.lazydevs.agents.api.store.EvalRunStore;
import com.lazydevs.agents.api.store.JudgeCheckStore;
import com.lazydevs.agents.api.store.ResultNoteStore;
import com.lazydevs.agents.api.store.SecretStore;
import com.lazydevs.agents.api.store.ReleaseStore;
import com.lazydevs.agents.api.store.ReviewStore;
import com.lazydevs.agents.api.store.ScheduleStore;
import com.lazydevs.agents.api.store.UsageStore;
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
        return JdbcClient.create(freshDataSource());
    }

    static DataSource freshDataSource() {
        DataSource ds = PG_URL == null || PG_URL.isBlank() ? h2() : postgres();
        Flyway.configure().dataSource(ds).load().migrate();
        return ds;
    }

    static TransactionTemplate tx(DataSource ds) {
        return new TransactionTemplate(new DataSourceTransactionManager(ds));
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

    @Nested
    class Usage extends UsageStoreContract {
        @Override protected UsageStore newStore() { return new JdbcUsageStore(freshDatabase()); }
    }

    @Nested
    class Audit extends AuditStoreContract {
        @Override protected AuditStore newStore() { return new JdbcAuditStore(freshDatabase()); }
    }

    @Nested
    class ApiKeys extends ApiKeyStoreContract {
        @Override protected ApiKeyStore newStore() { return new JdbcApiKeyStore(freshDatabase()); }
    }

    @Nested
    class Reviews extends ReviewStoreContract {
        @Override protected ReviewStore newStore() {
            DataSource ds = freshDataSource();
            return new JdbcReviewStore(JdbcClient.create(ds), tx(ds));
        }
    }

    @Nested
    class Schedules extends ScheduleStoreContract {
        @Override protected ScheduleStore newStore() {
            DataSource ds = freshDataSource();
            return new JdbcScheduleStore(JdbcClient.create(ds), tx(ds));
        }
    }

    @Nested
    class Releases extends ReleaseStoreContract {
        @Override protected ReleaseStore newStore() { return new JdbcReleaseStore(freshDatabase()); }
    }

    @Nested
    class McpServers extends McpServerStoreContract {
        @Override protected McpServerStore newStore() { return new JdbcMcpServerStore(freshDatabase()); }
    }

    @Nested
    class JobLocks extends JobLockStoreContract {
        @Override protected List<JobLockStore> twoServers() {
            JdbcClient db = freshDatabase();
            return List.of(new JdbcJobLockStore(db), new JdbcJobLockStore(db));
        }
    }

    @Nested
    class Secrets extends SecretStoreContract {
        @Override protected SecretStore newStore() { return new JdbcSecretStore(freshDatabase()); }
    }

    @Nested
    class Monitors extends MonitorStoreContract {
        @Override protected MonitorStore newStore() { return new JdbcMonitorStore(freshDatabase()); }
    }

    @Nested
    class ResultNotes extends ResultNoteStoreContract {
        @Override protected ResultNoteStore newStore() { return new JdbcResultNoteStore(freshDatabase()); }
    }

    @Nested
    class EmbeddingCache extends EmbeddingCacheStoreContract {
        @Override protected EmbeddingCacheStore newStore() { return new JdbcEmbeddingCacheStore(freshDatabase()); }
    }

    @Nested
    class ReviewAssignments extends ReviewAssignmentStoreContract {
        @Override protected ReviewAssignmentStore newStore() { return new JdbcReviewAssignmentStore(freshDatabase()); }
    }

    @Nested
    class CaseProposals extends CaseProposalStoreContract {
        @Override protected CaseProposalStore newStore() { return new JdbcCaseProposalStore(freshDatabase()); }
    }

    @Nested
    class JudgeChecks extends JudgeCheckStoreContract {
        @Override protected JudgeCheckStore newStore() { return new JdbcJudgeCheckStore(freshDatabase()); }
    }

    @Nested
    class EvalRuns extends EvalRunStoreContract {
        @Override protected EvalRunStore newStore() { return new JdbcEvalRunStore(freshDatabase()); }
    }
}
