package com.lazydevs.agents.store.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** On in-memory H2, and on real Postgres when AGENTS_TEST_PG_URL is set, like {@link JdbcStoresContractTest}. */
@Timeout(60)
class JdbcHealthCheckTest {

    final DataSource db = JdbcStoresContractTest.freshDataSource();
    final JdbcHealthCheck check = new JdbcHealthCheck(new JdbcTemplate(db));

    @Test
    void passesOnAMigratedDatabase() {
        assertThat(check.name()).isEqualTo("database");
        assertThatCode(check::check).doesNotThrowAnyException();
    }

    @Test
    void failsWithoutThePlatformsTables() {
        new JdbcTemplate(db).execute("alter table agents rename to agents_away");
        assertThatThrownBy(check::check).isInstanceOf(DataAccessException.class);
        new JdbcTemplate(db).execute("alter table agents_away rename to agents");
        assertThatCode(check::check).doesNotThrowAnyException();
    }

    /** The connection goes back to a pool that other queries use, so the check's short timeouts must not stay on it. */
    @Test
    void leavesTheConnectionAsItWas() throws Exception {
        try (Connection con = db.getConnection(); Statement before = con.createStatement()) {
            int network = con.getNetworkTimeout();
            int query = before.getQueryTimeout();
            new JdbcHealthCheck(new JdbcTemplate(new SingleConnectionDataSource(con, true))).check();
            assertThat(con.getNetworkTimeout()).isEqualTo(network);
            try (Statement after = con.createStatement()) {
                assertThat(after.getQueryTimeout()).isEqualTo(query);
            }
        }
    }

    /** A query that waits for a table lock ends by itself, so checks do not pile up in the database. */
    @Test
    void endsWhenTheTableIsLocked() throws Exception {
        try (Connection con = db.getConnection(); Statement st = con.createStatement()) {
            con.setAutoCommit(false);
            boolean postgres = con.getMetaData().getDatabaseProductName().equals("PostgreSQL");
            assumeTrue(postgres, "H2 readers do not wait for table locks");
            st.execute("lock table agents in access exclusive mode");
            long start = System.nanoTime();
            assertThatThrownBy(check::check).isInstanceOf(DataAccessException.class);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofSeconds(1), Duration.ofSeconds(4));
            con.rollback();
        }
        assertThatCode(check::check).doesNotThrowAnyException();
    }

    /**
     * A server that vanished without closing the connection, as after a failover: the read is given up, if only after the
     * driver has tried for 10 seconds to cancel the query at the same silent address.
     */
    @Test
    void endsWhenTheServerGoesSilent() throws Exception {
        String url = JdbcStoresContractTest.PG_URL;
        assumeTrue(url != null && !url.isBlank(), "needs a network connection to Postgres");
        var target = URI.create(url.substring("jdbc:".length()));
        try (var proxy = new SilenceableProxy(target.getHost(), target.getPort() < 0 ? 5432 : target.getPort())) {
            var ds = JdbcStoresContractTest.pg(((PGSimpleDataSource) db).getCurrentSchema());
            ds.setServerNames(new String[] {"127.0.0.1"});
            ds.setPortNumbers(new int[] {proxy.port()});
            try (Connection con = ds.getConnection()) {
                var throughProxy = new JdbcHealthCheck(new JdbcTemplate(new SingleConnectionDataSource(con, true)));
                throughProxy.check();
                proxy.silent = true;
                long start = System.nanoTime();
                assertThatThrownBy(throughProxy::check).isInstanceOf(DataAccessException.class);
                assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofSeconds(4), Duration.ofSeconds(20));
            }
        }
    }

    /** Forwards bytes both ways until told to swallow them, with the connections left open. */
    static final class SilenceableProxy implements AutoCloseable {

        final ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        final List<Socket> sockets = new CopyOnWriteArrayList<>();
        volatile boolean silent;

        SilenceableProxy(String host, int port) throws IOException {
            Thread.startVirtualThread(() -> {
                try {
                    while (true) {
                        var in = server.accept();
                        var out = new Socket(host, port);
                        sockets.add(in);
                        sockets.add(out);
                        Thread.startVirtualThread(() -> copy(in, out));
                        Thread.startVirtualThread(() -> copy(out, in));
                    }
                } catch (IOException e) {
                    // closed
                }
            });
        }

        int port() {
            return server.getLocalPort();
        }

        private void copy(Socket from, Socket to) {
            var buffer = new byte[8192];
            try {
                for (int n; (n = from.getInputStream().read(buffer)) >= 0; ) {
                    if (!silent) to.getOutputStream().write(buffer, 0, n);
                }
            } catch (IOException e) {
                // closed
            }
        }

        @Override
        public void close() throws IOException {
            server.close();
            for (var s : sockets) s.close();
        }
    }
}
