package com.dbstudio.sqlite;

import com.dbstudio.spi.DatabaseSession;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;

/** SQLite JDBC 会话封装，默认以 {@code main} 作为当前 Catalog。 */
final class SqliteJdbcSession implements DatabaseSession {
    private final Connection connection;

    SqliteJdbcSession(Connection connection) {
        this.connection = Objects.requireNonNull(connection, "connection");
    }

    @Override
    public Connection jdbcConnection() {
        return connection;
    }

    @Override
    public String currentCatalog() throws SQLException {
        return "main";
    }

    @Override
    public String currentSchema() throws SQLException {
        return "";
    }

    @Override
    public void close() throws SQLException {
        connection.close();
    }
}
