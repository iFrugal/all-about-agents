package com.lazydevs.agents.tools.readeasy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * The same contract on a real PostgreSQL, plus what only it can show: read-only transactions, row-level security and
 * the time limit. Runs when AGENTS_TEST_PG_URL (with AGENTS_TEST_PG_USER and AGENTS_TEST_PG_PASSWORD) names a server
 * where the user may create roles and schemas. It only touches its own schema.
 */
@EnabledIfEnvironmentVariable(named = "AGENTS_TEST_PG_URL", matches = "jdbc:postgresql:.+")
class PostgresDatabaseToolsTest extends DatabaseToolsContract {

    static final String SCHEMA = "read_easy_tools_test";
    static final String ADMIN_URL = adminUrl();

    static String adminUrl() {
        String url = System.getenv("AGENTS_TEST_PG_URL");
        if (url == null) return null;
        return url + (url.contains("?") ? "&" : "?") + "currentSchema=" + SCHEMA + "&user=" + env("AGENTS_TEST_PG_USER") + "&password=" + env("AGENTS_TEST_PG_PASSWORD");
    }

    private static String env(String name) {
        return URLEncoder.encode(System.getenv().getOrDefault(name, ""), StandardCharsets.UTF_8);
    }

    @Override
    String url() {
        // Tools log in as an ordinary role that may write, so only the read-only transaction stops a write.
        // The password is a test server's; ReadEasyToolProvider refuses one in the URL, so connections get it separately.
        return ADMIN_URL.replaceFirst("&password=.*$", "") + "&options=-c%20role%3Dagents_tools_test";
    }

    @Override
    String user() {
        return null;
    }

    @Override
    String passwordEnv() {
        return System.getenv("AGENTS_TEST_PG_PASSWORD") == null ? null : "AGENTS_TEST_PG_PASSWORD";
    }

    @Override
    Connection admin() throws SQLException {
        return DriverManager.getConnection(ADMIN_URL);
    }

    @BeforeAll
    static void role() throws SQLException {
        try (Connection c = DriverManager.getConnection(ADMIN_URL); var s = c.createStatement()) {
            s.execute("CREATE SCHEMA IF NOT EXISTS " + SCHEMA);
            s.execute("DO $$ BEGIN CREATE ROLE agents_tools_test; EXCEPTION WHEN duplicate_object THEN NULL; END $$");
            s.execute("GRANT USAGE ON SCHEMA " + SCHEMA + " TO agents_tools_test");
        }
    }

    @Override
    @BeforeEach
    void setUp() throws SQLException {
        super.setUp();
        sql("GRANT ALL ON orders TO agents_tools_test");
    }

    @Test
    void theDatabaseItselfRefusesWrites() throws Exception {
        PGSimpleDataSource pool = new PGSimpleDataSource();
        pool.setUrl(url());
        pool.setPassword(System.getenv("AGENTS_TEST_PG_PASSWORD"));
        try (Connection c = new ReadOnlyDataSource(pool, 5, 10).getConnection(); var s = c.createStatement()) {
            assertThatThrownBy(() -> s.execute("DELETE FROM orders")).hasMessageContaining("read-only transaction");
            c.rollback();
            assertThatThrownBy(() -> c.setReadOnly(false)).hasMessageContaining("stays read-only");
        }
        assertThat(count()).isEqualTo(4);
    }

    @Test
    void rowLevelSecuritySeparatesTenantsUnderConcurrentUse() throws Exception {
        sql("ALTER TABLE orders ENABLE ROW LEVEL SECURITY",
                "CREATE POLICY by_tenant ON orders USING (tenant_id = nullif(current_setting('app.tenant_id', true), ''))");
        provider.close();
        // The query has no tenant filter and shared-data is not set: only the policy separates the rows.
        provider = provider(new ReadEasyProperties.Connection(url(), null, passwordEnv(), "app.tenant_id", 2),
                List.of(tool("everything", "orders.everything", Map.of(), 10, null)));
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<Void>> calls = new java.util.ArrayList<>();
            for (int i = 0; i < 100; i++) {
                boolean acme = i % 2 == 0;
                calls.add(() -> {
                    assertThat(ids(call(acme ? "acme" : "globex", "everything", "{}"))).containsExactlyElementsOf(acme ? List.of(1, 2, 3) : List.of(4));
                    return null;
                });
            }
            for (var f : threads.invokeAll(calls)) f.get();
        }
    }

    @Test
    void aSlowQueryIsStopped() throws Exception {
        PGSimpleDataSource pool = new PGSimpleDataSource();
        pool.setUrl(url());
        pool.setPassword(System.getenv("AGENTS_TEST_PG_PASSWORD"));
        long start = System.nanoTime();
        try (Connection c = new ReadOnlyDataSource(pool, 1, 10).getConnection(); var s = c.prepareStatement("SELECT pg_sleep(20)")) {
            assertThatThrownBy(s::executeQuery).hasMessageContaining("canceling statement");
        }
        assertThat(System.nanoTime() - start).isLessThan(10_000_000_000L);
    }
}
