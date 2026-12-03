package com.dbstudio.sqlite;

import com.dbstudio.spi.DatabaseObject;
import com.dbstudio.spi.DatabaseObjectType;
import com.dbstudio.spi.ResultEditPlan;
import com.dbstudio.spi.ResultMutationSource;
import com.dbstudio.spi.SqlDialect;
import com.dbstudio.spi.SqlDiagnostic;
import com.dbstudio.spi.SqlStatement;
import com.dbstudio.spi.StatementType;
import com.dbstudio.spi.TransactionEffect;
import java.sql.Types;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteDialectTest {
    private final SqliteDialect dialect = new SqliteDialect();

    @Test
    void splitsStatementsIncludingCreateTriggerWithInnerSemicolonsAndCase() {
        String script = "CREATE TABLE audit(id INT);\n"
                + "CREATE TRIGGER trg_items AFTER INSERT ON items BEGIN\n"
                + "  INSERT INTO audit(id) VALUES (CASE WHEN NEW.id > 0 THEN NEW.id ELSE 0 END);\n"
                + "  UPDATE items SET name = 'done;' WHERE id = NEW.id;\n"
                + "END;\n"
                + "BEGIN TRANSACTION; INSERT INTO audit VALUES (1); COMMIT;\n"
                + "PRAGMA table_info([items]);";
        List<SqlStatement> statements = dialect.split(script);
        assertEquals(6, statements.size());
        assertEquals(StatementType.DDL, statements.get(0).type());
        assertEquals(StatementType.DDL, statements.get(1).type());
        assertTrue(statements.get(1).text().startsWith("CREATE TRIGGER trg_items"));
        assertTrue(statements.get(1).text().endsWith("END"));
        assertEquals(StatementType.TRANSACTION, statements.get(2).type());
        assertEquals(StatementType.INSERT, statements.get(3).type());
        assertEquals(StatementType.TRANSACTION, statements.get(4).type());
        assertEquals(StatementType.QUERY, statements.get(5).type());
    }

    @Test
    void handlesCommentsCurrentStatementAndFormatting() {
        String script = "--note\nSELECT [Mixed Col], \"Quoted\", 'C:\\temp\\' FROM [orders] WHERE id = 1;\n/* block */";
        assertEquals(1, dialect.split(script).size());
        assertTrue(dialect.currentStatement(script, script.indexOf("note")).isEmpty());
        assertTrue(dialect.currentStatement(script, script.indexOf("orders")).isPresent());

        String formatted = dialect.format("select [Mixed Col], 'C:\\temp\\' from [orders] where id = 1;");
        assertEquals("select [Mixed Col],\n       'C:\\temp\\'\nfrom [orders]\nwhere id = 1;", formatted);
        assertEquals(formatted, dialect.format(formatted));

        String compacted = dialect.compact("PRAGMA table_info('items'); -- keep\nSELECT 1;");
        assertTrue(compacted.contains("PRAGMA table_info('items'); -- keep\nSELECT 1;"));
        assertTrue(dialect.compact("select id,\nname\nfrom orders").indexOf('\n') < 0);
    }

    @Test
    void avoidsFalseSyntaxDiagnosticsOnValidSqliteSyntaxAndReportsRealSyntaxErrors() {
        for (String valid : Arrays.asList(
                "PRAGMA table_info('orders')",
                "VACUUM",
                "ATTACH DATABASE '/tmp/other.db' AS aux",
                "INSERT OR IGNORE INTO orders (id, name) VALUES (1, 'a') ON CONFLICT(id) DO NOTHING RETURNING id",
                "CREATE TABLE t (id INTEGER PRIMARY KEY AUTOINCREMENT, v INT) STRICT",
                "CREATE TRIGGER tr AFTER INSERT ON t BEGIN INSERT INTO log VALUES (NEW.id); END",
                "SELECT [id] FROM [orders] WHERE name GLOB 'a*'",
                "WITH c AS (SELECT 1 AS id) SELECT id FROM c LIMIT 10 OFFSET 0")) {
            List<SqlDiagnostic> diagnostics = dialect.syntaxDiagnostics(valid);
            assertTrue(diagnostics.isEmpty(), "Expected no diagnostic for: " + valid + " got " + diagnostics);
        }

        String invalid = "SELECT '中文😀' AS note;\nSELECT ( FROM orders";
        List<SqlDiagnostic> diagnostics = dialect.syntaxDiagnostics(invalid);
        assertEquals(1, diagnostics.size());
        assertEquals("SQL_SYNTAX_ERROR", diagnostics.get(0).code());
        assertTrue(diagnostics.get(0).startOffset() >= invalid.indexOf("SELECT ("));
    }

    @Test
    void checksDmlWhereRiskAndTransactionalDdlEffect() {
        SqlStatement risky = new SqlStatement("UPDATE [where] SET status = 'x'", 0, 30, StatementType.UPDATE);
        assertTrue(dialect.requiresWhereClauseConfirmation(risky));
        SqlStatement safe = new SqlStatement("UPDATE t SET path = 'C:\\' WHERE id = 1", 0, 38, StatementType.UPDATE);
        assertFalse(dialect.requiresWhereClauseConfirmation(safe));

        SqlStatement createTable = new SqlStatement("CREATE TABLE t (id INT)", 0, 23, StatementType.DDL);
        assertEquals(TransactionEffect.DIRTY, dialect.transactionEffect(createTable, false));
        SqlStatement vacuum = new SqlStatement("VACUUM", 0, 6, StatementType.DDL);
        assertEquals(TransactionEffect.NONE, dialect.transactionEffect(vacuum, false));
        SqlStatement rollbackTo = new SqlStatement("ROLLBACK TO sp1", 0, 15, StatementType.TRANSACTION);
        assertEquals(TransactionEffect.DIRTY, dialect.transactionEffect(rollbackTo, false));
        SqlStatement commit = new SqlStatement("COMMIT", 0, 6, StatementType.TRANSACTION);
        assertEquals(TransactionEffect.END, dialect.transactionEffect(commit, false));
    }

    @Test
    void plansNativePagingAndReadOnlyResultMetadata() {
        SqlDialect.PagePlan page = dialect.pageQuery(
                "SELECT id FROM orders ORDER BY id LIMIT 10 OFFSET 5", 2, 3);
        assertTrue(page.nativePaging());
        assertTrue(page.sql().toUpperCase().contains("LIMIT 4 OFFSET 7"), page.sql());
        assertEquals(0, page.skipOffset());

        SqlDialect.PagePlan empty = dialect.pageQuery("SELECT id FROM orders LIMIT 5", 5, 2);
        assertTrue(empty.empty());

        ResultEditPlan plan = dialect.resultEditPlan("SELECT o.id AS item_id, o.name FROM main.orders o");
        assertFalse(plan.editableCandidate());
        assertEquals("FOR_UPDATE_UNSUPPORTED", plan.reasonCode());
        assertTrue(plan.source().isPresent());
        ResultMutationSource source = plan.source().get();
        assertEquals("main", source.catalog());
        assertEquals("orders", source.table());
        assertEquals("o", source.alias());

        assertEquals(Arrays.asList("id", "", "", ""),
                dialect.resultColumnNames("SELECT o.id AS item_id, o.* FROM orders o", 4));
        assertEquals("X'deadbeef'", dialect.sqlLiteral("0xdeadbeef", Types.BLOB));
        assertEquals("'it''s\\ok'", dialect.sqlLiteral("it's\\ok", Types.VARCHAR));
        assertEquals("SELECT *\nFROM \"main\".\"orders\"\nLIMIT 100;",
                dialect.previewQuery(new DatabaseObject(DatabaseObjectType.TABLE, "main", "", "orders", "",
                        Collections.<String, String>emptyMap()), 100));
    }
}
