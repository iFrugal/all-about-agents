package com.lazydevs.agents.tools.readeasy;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

import javax.sql.DataSource;

import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * Hands out connections for one tool: read-only, inside a transaction so the database enforces it, and with a time and
 * row limit on every statement. The pool must have auto-commit off, and rolls back when the connection is returned.
 */
final class ReadOnlyDataSource extends DelegatingDataSource {

    private final int timeoutSeconds;
    private final int maxRows;

    ReadOnlyDataSource(DataSource pool, int timeoutSeconds, int maxRows) {
        super(pool);
        this.timeoutSeconds = timeoutSeconds;
        this.maxRows = maxRows;
    }

    @Override
    public Connection getConnection() throws SQLException {
        Connection c = super.getConnection();
        try {
            // PostgreSQL only enforces read-only inside an explicit transaction.
            c.setAutoCommit(false);
            c.setReadOnly(true);
        } catch (SQLException e) {
            c.close();
            throw e;
        }
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
            if (method.getName().equals("setReadOnly") || method.getName().equals("setAutoCommit")) {
                throw new SQLException("this connection stays read-only");
            }
            try {
                Object result = method.invoke(c, args);
                if (result instanceof Statement s) {
                    s.setQueryTimeout(timeoutSeconds);
                    s.setMaxRows(maxRows);
                }
                return result;
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        });
    }
}
