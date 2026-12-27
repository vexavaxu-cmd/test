package com.dhcp.db;

import com.dhcp.config.ServerConfig;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/**
 * Lightweight pure-JDBC connection helper for MySQL.
 * Opens scoped connections per operation/transaction with strict rollback handling.
 */
public final class DatabaseManager {

    @FunctionalInterface
    public interface SqlWork<T> {
        T execute(Connection connection) throws SQLException;
    }

    private final String jdbcUrl;
    private final String username;
    private final String password;

    public DatabaseManager(ServerConfig config) {
        this.jdbcUrl = config.getDbUrl();
        this.username = config.getDbUsername();
        this.password = config.getDbPassword();
        try {
            Class.forName("com.mysql.cj.jdbc.Driver");
        } catch (ClassNotFoundException ignored) {
            // Fall back to JDBC ServiceLoader discovery (e.g., older driver class name)
        }
    }

    public Connection openConnection() throws SQLException {
        return DriverManager.getConnection(jdbcUrl, username, password);
    }

    public <T> T inTransaction(SqlWork<T> work) throws SQLException {
        try (Connection conn = openConnection()) {
            boolean originalAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                T result = work.execute(conn);
                conn.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                try {
                    conn.rollback();
                } catch (SQLException suppressed) {
                    e.addSuppressed(suppressed);
                }
                throw e;
            } finally {
                try {
                    conn.setAutoCommit(originalAutoCommit);
                } catch (SQLException ignored) {
                    // Connection is closing via try-with-resources
                }
            }
        }
    }

    public void verifyConnectivity() throws SQLException {
        try (Connection conn = openConnection()) {
            if (!conn.isValid(5)) {
                throw new SQLException("MySQL connection validation failed for URL: " + jdbcUrl);
            }
        }
    }
}
