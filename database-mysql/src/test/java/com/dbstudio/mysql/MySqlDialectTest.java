package com.dbstudio.mysql;

import com.dbstudio.spi.StatementType;
import com.dbstudio.spi.SqlDiagnostic;
import com.dbstudio.spi.SqlDmlRiskAnalyzer;
import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MySqlDialectTest {
    private final MySqlDialect dialect = new MySqlDialect();

    @Test void formatsWithoutChangingSqlFragments() {
        String source = "select `Mixed`, 'a  b' from t # keep\nwhere id=1; -- tail\n/* final */";
        String formatted = dialect.format(source);
        assertEquals("select `Mixed`,\n       'a  b'\nfrom t # keep\nwhere id = 1;\n-- tail\n/* final */", formatted);
        assertEquals(formatted, dialect.format(formatted));
    }

    @Test
    void resolvesPhysicalNamesForSimpleSelectAliases() {
        assertEquals(Arrays.asList("id", "amount", ""), new MySqlDialect().resultColumnNames(
                "SELECT t.id AS order_id, amount, amount + 1 AS calculated FROM orders t"));
    }

    @Test
    void ignoresSemicolonsInsideStringsAndComments() {
        java.util.List<com.dbstudio.spi.SqlStatement> statements = dialect.split("SELECT ';' AS value; -- keep ; here\nSELECT 2;");

        assertEquals(2, statements.size());
        assertTrue(statements.get(0).text().contains("';'"));
        assertEquals(StatementType.QUERY, statements.get(1).type());
    }

    @Test
    void ignoresCompleteCommentOnlyFragmentsInDiagnosticsAndExecution() {
        String script = "SELECT 1;\n-- asd\nSELECT 2; /* test */";

        assertEquals(2, dialect.split(script).size());
        assertTrue(dialect.syntaxDiagnostics(script).isEmpty());
        assertTrue(dialect.currentStatement(script, script.indexOf("asd")).isEmpty());
        assertTrue(dialect.currentStatement(script, script.indexOf("SELECT 2")).isPresent());
        assertTrue(dialect.currentStatement(script, script.indexOf("test")).get().text().contains("SELECT 2"));
        String inlineComment = "SELECT 1 /* 中文😀 */ FROM orders";
        assertTrue(dialect.currentStatement(inlineComment, inlineComment.indexOf("中文")).isPresent());
        String leadingComment = "-- leading\nSELECT 1";
        assertEquals(1, dialect.split(leadingComment).size());
        assertTrue(dialect.syntaxDiagnostics(leadingComment).isEmpty());
        assertTrue(dialect.split(leadingComment).get(0).text().startsWith("-- leading"));
        assertTrue(dialect.currentStatement(leadingComment, leadingComment.indexOf("leading")).isEmpty());

        assertTrue(dialect.split("-- only\n# only\n/* only */").isEmpty());
        assertTrue(dialect.syntaxDiagnostics("-- only\n# only\n/* only */").isEmpty());
    }

    @Test
    void selectsOnlyTheSqlAssociatedWithTheExecutableCursorLine() {
        String hint = "select /*+parallel(8)*/ * from CBSAC.APP_CONFIG a\nwhere a.ID=1 ;";
        assertTrue(dialect.currentStatement(hint, hint.indexOf("parallel") + 7).get().text()
                .startsWith("select /*+parallel(8)*/"));

        String trailing = "select * from CBSAC.APP_CONFIG a\nleft join CBSLN.APP_CONFIG b on a.ID=b.ID\n"
                + "where a.ID=1 ; /* test */";
        assertTrue(dialect.currentStatement(trailing, trailing.indexOf("test") + 2).get().text()
                .startsWith("select * from CBSAC.APP_CONFIG"));

        String between = "SELECT 1; /* between */ SELECT 2;";
        assertEquals("SELECT 1", dialect.currentStatement(between, between.indexOf("between") + 2).get().text());
        String secondHint = "SELECT 1; SELECT /*+ hint */ 2;";
        assertEquals("SELECT /*+ hint */ 2", dialect.currentStatement(
                secondHint, secondHint.indexOf("hint") + 2).get().text());

        String commentInsideStatement = "SELECT *\n-- comment only line\nFROM orders";
        assertTrue(dialect.currentStatement(commentInsideStatement,
                commentInsideStatement.indexOf("comment")).isEmpty());
        String blankBetweenStatements = "SELECT 1;\n\nSELECT 2;";
        assertTrue(dialect.currentStatement(blankBetweenStatements,
                blankBetweenStatements.indexOf("\n\n") + 1).isEmpty());
        String executableComment = "/*!40101 SET @OLD_SQL_MODE=@@SQL_MODE */";
        assertTrue(dialect.currentStatement(executableComment,
                executableComment.indexOf("OLD_SQL_MODE")).isPresent());
    }

    @Test
    void preservesMysqlCommentBoundariesAndExecutableComments() {
        assertEquals(1, dialect.split("SELECT '# not a comment', '/* not a comment */', `-- text`;").size());
        assertEquals(1, dialect.split("/*!40101 SET @OLD_SQL_MODE=@@SQL_MODE */").size());
        assertEquals(1, dialect.split("--not-a-comment").size());
        assertTrue(dialect.split("SELECT 1;\n# 注释😀\n/* 尾部 */").get(0).text().startsWith("SELECT 1"));
    }

    @Test
    void supportsDelimiterDirectivesForRoutines() {
        String script = "DELIMITER $$\nCREATE PROCEDURE p()\nBEGIN\n  SELECT 1;\nEND$$\n"
                + "DELIMITER ;\nCALL p();\n";

        java.util.List<com.dbstudio.spi.SqlStatement> statements = dialect.split(script);

        assertEquals(2, statements.size());
        assertTrue(statements.get(0).text().startsWith("CREATE PROCEDURE"));
        assertEquals("CALL p()", statements.get(1).text());
    }

    @Test
    void locatesCurrentStatementByCursor() {
        String script = "SELECT 1;\nSELECT 2;";
        com.dbstudio.spi.SqlStatement statement = dialect.currentStatement(script, script.indexOf('2')).get();
        assertEquals("SELECT 2", statement.text());
    }

    @Test
    void identifiesUpdateAndDeleteWithoutTopLevelWhereAsRisky() {
        assertTrue(dialect.requiresWhereClauseConfirmation(statement("UPDATE orders SET status = 'closed'")));
        assertTrue(dialect.requiresWhereClauseConfirmation(statement("DELETE FROM orders")));
        assertTrue(dialect.requiresWhereClauseConfirmation(statement(
                "UPDATE orders SET note = (SELECT 'WHERE') /* WHERE */")));
        assertFalse(dialect.requiresWhereClauseConfirmation(statement(
                "UPDATE orders SET note = 'WHERE' WHERE id = 1")));
        assertFalse(dialect.requiresWhereClauseConfirmation(statement("DELETE FROM orders WHERE id = 1")));
        assertFalse(dialect.requiresWhereClauseConfirmation(statement("SELECT 'UPDATE orders'")));
    }

    @Test
    void diagnosesMySqlSyntaxAcrossStatementsAndKeepsUtf16Offsets() {
        for (String valid : Arrays.asList(
                "WITH c AS (SELECT 1 id) SELECT `id` FROM c LIMIT 1",
                "SELECT JSON_EXTRACT('{\"name\":\"demo\"}', '$.name') # comment",
                "DELIMITER $$\nCREATE PROCEDURE p() BEGIN SELECT 1; END$$\nDELIMITER ;\nCALL p();")) {
            assertTrue(dialect.syntaxDiagnostics(valid).isEmpty(), valid);
        }

        String script = "SELECT '中文😀' AS value;\nSELECT ( FROM orders";
        java.util.List<SqlDiagnostic> diagnostics = dialect.syntaxDiagnostics(script);
        assertEquals(1, diagnostics.size());
        SqlDiagnostic diagnostic = diagnostics.get(0);
        assertEquals("SQL_SYNTAX_ERROR", diagnostic.code());
        assertTrue(diagnostic.startOffset() >= script.indexOf("SELECT ("));
        assertTrue(diagnostic.endOffset() <= script.length());
        assertFalse(diagnostic.message().contains(script));
        assertFalse(dialect.syntaxDiagnostics("SELECT ( FROM secret_orders").get(0).message()
                .contains("secret_orders"));
    }

    @Test
    void locatesRiskyMySqlKeywordWithoutCountingNestedWhere() {
        String sql = "/* 中文😀 */ WITH c AS (SELECT 1 WHERE 1=1) UPDATE orders SET status='x'";
        assertEquals(sql.indexOf("UPDATE"), SqlDmlRiskAnalyzer.riskyDmlKeywordOffset(sql));
        assertEquals(-1, SqlDmlRiskAnalyzer.riskyDmlKeywordOffset(sql + " WHERE id=1"));
    }

    @Test
    void compactsSqlWithoutChangingStringsOrDroppingComments() {
        String sql = "select /*+ MAX_EXECUTION_TIME(1000) */ id, 'a  b' as value /* keep block */\n"
                + "from demo -- keep line\nwhere id = 1;";

        String compact = dialect.compact(sql);

        assertTrue(compact.contains("/*+ MAX_EXECUTION_TIME(1000) */"));
        assertTrue(compact.contains("/* keep block */"));
        assertTrue(compact.contains("-- keep line"));
        assertTrue(compact.contains("'a  b'"));
        assertFalse(dialect.compact("select id,\nname\nfrom demo\nwhere id = 1").contains("\n"));
        assertEquals("", dialect.compact(null));
        assertEquals("   ", dialect.compact("   "));
    }

    @Test
    void plansNativePagesAndKeepsExistingLimitBounds() {
        com.dbstudio.spi.SqlDialect.PagePlan page = dialect.pageQuery(
                "/* keep */ SELECT id FROM orders ORDER BY id LIMIT 5, 10", 2, 2);
        assertTrue(page.nativePaging());
        assertTrue(page.sql().toUpperCase().contains("LIMIT 7, 3"));
        assertEquals(0, page.skipOffset());

        com.dbstudio.spi.SqlDialect.PagePlan empty = dialect.pageQuery(
                "SELECT id FROM orders LIMIT 5", 5, 2);
        assertTrue(empty.empty());
        assertFalse(dialect.pageQuery("WITH x AS (SELECT 1) SELECT * FROM x", 0, 2).nativePaging());
        assertFalse(dialect.pageQuery("SELECT id FROM orders UNION SELECT id FROM archive_orders", 0, 2).nativePaging());
        assertFalse(dialect.pageQuery("SELECT id FROM orders FOR UPDATE", 0, 2).nativePaging());
    }

    @Test
    void recognizesOnlySafeSingleTableMutationSources() {
        com.dbstudio.spi.ResultMutationSource source = dialect.resultMutationSource(
                "SELECT o.id AS order_id, o.amount FROM `eastwealthcrawler`.`orders` o WHERE o.id > 0").get();
        assertEquals("eastwealthcrawler", source.catalog());
        assertEquals("orders", source.table());
        assertFalse(source.editableForUpdate());
        assertTrue(dialect.resultMutationSource(
                "SELECT o.id, o.amount FROM orders o FOR UPDATE").get().editableForUpdate());
        assertTrue(dialect.resultMutationSource(
                "SELECT o.id FROM orders o FOR UPDATE NOWAIT").get().editableForUpdate());
        assertTrue(dialect.resultMutationSource(
                "SELECT o.id FROM orders o FOR UPDATE SKIP LOCKED").get().editableForUpdate());
        assertFalse(dialect.resultMutationSource(
                "SELECT id FROM orders FOR SHARE").get().editableForUpdate());
        assertFalse(dialect.resultMutationSource(
                "SELECT id FROM orders /* FOR UPDATE */").get().editableForUpdate());
        assertFalse(dialect.resultMutationSource("SELECT a.id FROM orders a JOIN items b ON b.order_id=a.id").isPresent());
        assertTrue(dialect.resultMutationSource("SELECT id, amount + 1 FROM orders").isPresent());
        assertFalse(dialect.resultMutationSource("WITH data AS (SELECT * FROM orders) SELECT * FROM data").isPresent());
        assertFalse(dialect.resultMutationSource("SELECT id FROM orders UNION SELECT id FROM archive_orders").isPresent());
        assertEquals("JOIN_NOT_SUPPORTED", dialect.resultEditPlan(
                "SELECT a.id FROM orders a JOIN items b ON b.order_id=a.id FOR UPDATE").reasonCode());
        assertEquals("CTE_NOT_SUPPORTED", dialect.resultEditPlan(
                "WITH data AS (SELECT * FROM orders) SELECT * FROM data FOR UPDATE").reasonCode());
        assertEquals("AGGREGATE_NOT_SUPPORTED", dialect.resultEditPlan(
                "SELECT COUNT(*) FROM orders FOR UPDATE").reasonCode());
        String rewritten = dialect.appendResultLocatorColumns(
                "SELECT o.name AS label FROM orders o WHERE o.id > 0 ORDER BY o.id LIMIT 10 FOR UPDATE",
                Collections.singletonList("o.`id`"), Collections.singletonList("__DBSTUDIO_LOCATOR_0"));
        assertTrue(rewritten.contains("__DBSTUDIO_LOCATOR_0"));
        assertTrue(rewritten.toUpperCase().contains("FOR UPDATE"));
        String refresh = dialect.appendResultLocatorPredicate(
                "SELECT o.id, o.amount * 2 AS doubled FROM orders o WHERE o.amount > 10 LIMIT 5 FOR UPDATE",
                Collections.singletonList("`id` = ?"));
        assertTrue(refresh.contains("`id` = ?"));
        assertTrue(refresh.toUpperCase().contains("AMOUNT > 10"));
        assertFalse(refresh.toUpperCase().contains("LIMIT"));
    }

    @Test void alignsMixedWildcardProjectionsAndQualifiesBareWildcards() {
        assertEquals(Arrays.asList("status", "", "", ""),
                dialect.resultColumnNames("SELECT a.status AS s1, a.* FROM orders a FOR UPDATE", 4));
        assertEquals(Arrays.asList("", "", "", "status"),
                dialect.resultColumnNames("SELECT a.*, a.status AS s2 FROM orders a FOR UPDATE", 4));
        assertTrue(dialect.resultColumnNames("SELECT a.status, a.* FROM orders a FOR UPDATE").isEmpty());

        String mixedRewritten = dialect.appendResultLocatorColumns(
                "SELECT a.status, a.* FROM orders a WHERE a.id = 1 FOR UPDATE",
                Collections.singletonList("a.`id`"), Collections.singletonList("__DBSTUDIO_LOCATOR_0"));
        assertTrue(mixedRewritten.contains("a.*"));
        assertTrue(mixedRewritten.contains("__DBSTUDIO_LOCATOR_0"));

        String bareRewritten = dialect.appendResultLocatorColumns(
                "SELECT * FROM orders a WHERE a.id = 1 FOR UPDATE",
                Collections.singletonList("a.`id`"), Collections.singletonList("__DBSTUDIO_LOCATOR_0"));
        assertTrue(bareRewritten.contains("a.*"));
        assertFalse(bareRewritten.matches("(?s).*SELECT\\s+\\*,.*"));
    }

    private com.dbstudio.spi.SqlStatement statement(String sql) {
        return new com.dbstudio.spi.SqlStatement(sql, 0, sql.length(), dialect.classify(sql));
    }
}
