package com.dbstudio.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.dbstudio.mysql.MySqlDatabaseProvider;
import com.dbstudio.spi.DatabaseProvider;
import com.dbstudio.sqlite.SqliteDatabaseProvider;
import org.junit.jupiter.api.Test;

class McpReadOnlyGuardTest {
    private final DatabaseProvider mysql = new MySqlDatabaseProvider();
    private final DatabaseProvider sqlite = new SqliteDatabaseProvider();

    @Test
    void allowsSafeReadOnlyQueries() {
        assertTrue(McpReadOnlyGuard.inspect(mysql, "SELECT * FROM users WHERE id = 1").allowed());
        assertTrue(McpReadOnlyGuard.inspect(mysql, "/* comment */\nSELECT REPLACE(name, 'a', 'b') FROM users").allowed());
        assertTrue(McpReadOnlyGuard.inspect(mysql, "WITH cte AS (SELECT id FROM users) SELECT * FROM cte").allowed());
        assertTrue(McpReadOnlyGuard.inspect(mysql, "SHOW TABLES").allowed());
        assertTrue(McpReadOnlyGuard.inspect(mysql, "DESCRIBE users").allowed());
        assertTrue(McpReadOnlyGuard.inspect(sqlite, "PRAGMA table_info('users')").allowed());
        assertTrue(McpReadOnlyGuard.inspect(mysql, "SELECT 'DELETE FROM users' AS label").allowed());
    }

    @Test
    void rejectsDmlDdlMultiStatementLockingAndExports() {
        assertRejected(mysql, "", "EMPTY_SQL");
        assertRejected(mysql, "INSERT INTO users(name) VALUES ('a')", "NON_QUERY_FORBIDDEN");
        assertRejected(mysql, "UPDATE users SET name = 'a' WHERE id = 1", "NON_QUERY_FORBIDDEN");
        assertRejected(mysql, "DELETE FROM users WHERE id = 1", "NON_QUERY_FORBIDDEN");
        assertRejected(mysql, "DROP TABLE users", "NON_QUERY_FORBIDDEN");
        assertRejected(mysql, "CREATE TABLE t (id INT)", "NON_QUERY_FORBIDDEN");
        assertRejected(mysql, "SELECT 1; DELETE FROM users", "MULTI_STATEMENT_FORBIDDEN");
        assertRejected(mysql, "SELECT * FROM users FOR UPDATE", "LOCKING_QUERY_FORBIDDEN");
        assertRejected(sqlite, "WITH d AS (SELECT 1) DELETE FROM users", "NON_QUERY_FORBIDDEN");
        assertRejected(mysql, "SELECT * FROM users INTO OUTFILE '/tmp/out.txt'", "FILE_EXPORT_FORBIDDEN");
        assertRejected(sqlite, "PRAGMA writable_schema = ON", "NON_QUERY_FORBIDDEN");
        assertRejected(mysql, "EXPLAIN ANALYZE SELECT * FROM users", "NON_QUERY_FORBIDDEN");
    }

    @Test
    void reportsSyntaxErrorsDistinctFromNonQueryForbidden() {
        McpReadOnlyGuard.ValidationResult mysqlSyntax = McpReadOnlyGuard.inspect(mysql, "selec * frm CUSTOMERS");
        assertFalse(mysqlSyntax.allowed());
        assertEquals("SQL_SYNTAX_ERROR", mysqlSyntax.rejectionCode());
        assertFalse(mysqlSyntax.diagnostics().isEmpty());

        McpReadOnlyGuard.ValidationResult sqliteSyntax = McpReadOnlyGuard.inspect(sqlite, "selec * frm CUSTOMERS");
        assertFalse(sqliteSyntax.allowed());
        assertEquals("SQL_SYNTAX_ERROR", sqliteSyntax.rejectionCode());
        assertFalse(sqliteSyntax.diagnostics().isEmpty());
    }

    @Test
    void populatesStructuredDetailsOnRejection() {
        McpToolException updateEx = assertThrows(McpToolException.class,
                () -> McpReadOnlyGuard.requireReadOnlyQuery(mysql, "UPDATE users SET name = 'a'"));
        assertEquals("NON_QUERY_FORBIDDEN", updateEx.code());
        assertEquals("NON_QUERY_FORBIDDEN", updateEx.details().get("rejectionCode"));
        assertEquals("UPDATE", updateEx.details().get("firstKeyword"));
        assertEquals(Integer.valueOf(1), updateEx.details().get("statementCount"));
        assertTrue(updateEx.details().containsKey("statementType"));

        McpToolException multiEx = assertThrows(McpToolException.class,
                () -> McpReadOnlyGuard.requireReadOnlyQuery(sqlite, "SELECT 1; SELECT 2"));
        assertEquals("MULTI_STATEMENT_FORBIDDEN", multiEx.code());
        assertEquals(Integer.valueOf(2), multiEx.details().get("statementCount"));
    }

    private static void assertRejected(DatabaseProvider provider, String sql, String expectedCode) {
        McpReadOnlyGuard.ValidationResult result = McpReadOnlyGuard.inspect(provider, sql);
        assertFalse(result.allowed(), "Expected rejection for: " + sql);
        assertEquals(expectedCode, result.rejectionCode());
    }
}
