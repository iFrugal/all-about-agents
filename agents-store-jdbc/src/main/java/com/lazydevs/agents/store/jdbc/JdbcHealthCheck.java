package com.lazydevs.agents.store.jdbc;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import com.lazydevs.agents.api.health.HealthCheck;

/**
 * The database answers and has the platform's tables. Reads a real table without returning rows, so a wrong schema or
 * missing migrations count as down too, not only a dead connection.
 */
public final class JdbcHealthCheck implements HealthCheck {

    private static final String SQL = "select 1 from agents where 1 = 0";
    /** Ends a query that waits on the server, such as for a table lock. */
    private static final int QUERY_TIMEOUT_SECONDS = 2;
    /**
     * Gives up on a connection whose server is gone without closing it, which a query timeout cannot end. On Postgres that
     * takes about 12 seconds in all, because the driver first tries to cancel the query. Without it, a check could hang for
     * as long as TCP does, and the server would be reported down long after the database is back.
     */
    private static final int NETWORK_TIMEOUT_MS = 5_000;

    private final JdbcTemplate jdbc;

    public JdbcHealthCheck(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String name() {
        return "database";
    }

    @Override
    public void check() {
        jdbc.execute((ConnectionCallback<Void>) con -> {
            int before = con.getNetworkTimeout();
            con.setNetworkTimeout(Runnable::run, NETWORK_TIMEOUT_MS);
            try {
                query(con);
            } finally {
                restore(() -> con.setNetworkTimeout(Runnable::run, before));
            }
            return null;
        });
    }

    private static void query(Connection con) throws SQLException {
        try (Statement st = con.createStatement()) {
            // H2 keeps a query timeout on the connection, which goes back to the pool: put the old one back.
            int before = st.getQueryTimeout();
            st.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            try {
                st.executeQuery(SQL).close();
            } finally {
                restore(() -> st.setQueryTimeout(before));
            }
        }
    }

    private interface Reset {
        void run() throws SQLException;
    }

    /** A connection that failed is closed and dropped by the pool; the reason it failed is the one worth reporting. */
    private static void restore(Reset reset) {
        try {
            reset.run();
        } catch (SQLException e) {
            // Nothing to put back on a closed connection.
        }
    }
}
