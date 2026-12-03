package com.dbstudio.spi;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SqlTextFormatterTest {
    @Test void preservesOracleCommentsLiteralsHintsAndCase() {
        String sql = "-- header\nselect /*+ INDEX(t idx) */ q'[it's  -- text]' as Mixed, "
                + "nq'{it's  text}' as N, \"Quoted Name\" from dual t where 1=1; -- after semicolon\n/* final block */";
        String expected = "-- header\nselect /*+ INDEX(t idx) */ q'[it's  -- text]' as Mixed,\n"
                + "       nq'{it's  text}' as N,\n"
                + "       \"Quoted Name\"\nfrom dual t\nwhere 1 = 1;\n-- after semicolon\n/* final block */";
        String formatted = SqlTextFormatter.format(sql, false);
        assertEquals(expected, formatted);
        assertEquals(formatted, SqlTextFormatter.format(formatted, false));
    }

    @Test void preservesMysqlStringsIdentifiersAndLineComments() {
        String sql = "select `Mixed Name`, 'a\\ b', \"two  words\" from t # keep -- text\nwhere id=1;";
        String expected = "select `Mixed Name`,\n"
                + "       'a\\ b',\n"
                + "       \"two  words\"\nfrom t # keep -- text\nwhere id = 1;";
        String formatted = SqlTextFormatter.format(sql, true);
        assertEquals(expected, formatted);
        assertEquals(formatted, SqlTextFormatter.format(formatted, true));
    }

    @Test void keepsMultipleStatementsAndCommentBoundaries() {
        String sql = "select 1 /* one */, 2 /* two */ from dual; -- tail\n/* final */\nselect 2 from dual";
        String expected = "select 1 /* one */,\n       2 /* two */\nfrom dual;\n-- tail\n/* final */\nselect 2\nfrom dual";
        String formatted = SqlTextFormatter.format(sql, false);
        assertEquals(expected, formatted);
        assertEquals(formatted, SqlTextFormatter.format(formatted, false));
    }

    @Test void doesNotSplitMysqlHashCommentsAdjacentToIdentifiers() {
        String source = "select id# keep from where text\nfrom t";
        assertEquals("select id# keep from where text\nfrom t", SqlTextFormatter.format(source, true));
        String controlComment = "select id --\u0001keep from where text\nfrom t";
        assertEquals(controlComment, SqlTextFormatter.format(controlComment, true));
    }

    @Test void refusesUnclosedStringsAndComments() {
        assertThrows(IllegalArgumentException.class, () -> SqlTextFormatter.format("select 'broken from dual", false));
        assertThrows(IllegalArgumentException.class, () -> SqlTextFormatter.format("select q'[broken' from dual", false));
        assertThrows(IllegalArgumentException.class, () -> SqlTextFormatter.format("select /* broken", true));
        assertThrows(IllegalArgumentException.class, () -> SqlTextFormatter.format("select 'a\\'b' from t", true));
    }

    @Test void formatsSqliteBracketIdentifiersAndBackslashLiteralsSafely() {
        String sql = "select [Mixed Name], `Back Col`, \"Double Col\", 'C:\\temp\\' from [orders] where id=1; --note\n/* end */";
        String expected = "select [Mixed Name],\n"
                + "       `Back Col`,\n"
                + "       \"Double Col\",\n"
                + "       'C:\\temp\\'\nfrom [orders]\nwhere id = 1;\n--note\n/* end */";
        String formatted = SqlTextFormatter.format(sql, SqlCommentSupport.Dialect.SQLITE);
        assertEquals(expected, formatted);
        assertEquals(formatted, SqlTextFormatter.format(formatted, SqlCommentSupport.Dialect.SQLITE));
        assertThrows(IllegalArgumentException.class, () ->
                SqlTextFormatter.format("select [unclosed from orders", SqlCommentSupport.Dialect.SQLITE));
    }

    @Test void formatsCompoundJoinsWithoutBreakingModifiersOrFunctionCalls() {
        String sql = "SELECT LEFT(u.name, 3), RIGHT(u.code, 2), EXTRACT(YEAR FROM u.created_at), TRIM(BOTH ' ' FROM u.name) "
                + "FROM users u LEFT JOIN orders o ON o.user_id=u.id AND o.status='PAID' "
                + "LEFT OUTER JOIN payments p ON p.order_id=o.id "
                + "INNER JOIN tenants t ON t.id=u.tenant_id "
                + "WHERE u.active=1 AND u.age BETWEEN 18 AND 65 AND (u.role='ADMIN' OR u.role='USER') "
                + "GROUP BY u.id, u.name HAVING COUNT(*)>1 ORDER BY u.name ASC, u.id DESC;";
        String expected = "SELECT LEFT(u.name, 3),\n"
                + "       RIGHT(u.code, 2),\n"
                + "       EXTRACT(YEAR FROM u.created_at),\n"
                + "       TRIM(BOTH ' ' FROM u.name)\n"
                + "FROM users u\n"
                + "LEFT JOIN orders o\n"
                + "  ON o.user_id = u.id\n"
                + "  AND o.status = 'PAID'\n"
                + "LEFT OUTER JOIN payments p\n"
                + "  ON p.order_id = o.id\n"
                + "INNER JOIN tenants t\n"
                + "  ON t.id = u.tenant_id\n"
                + "WHERE u.active = 1\n"
                + "  AND u.age BETWEEN 18 AND 65\n"
                + "  AND (u.role = 'ADMIN' OR u.role = 'USER')\n"
                + "GROUP BY u.id,\n"
                + "         u.name\n"
                + "HAVING COUNT(*) > 1\n"
                + "ORDER BY u.name ASC,\n"
                + "         u.id DESC;";
        String formatted = SqlTextFormatter.format(sql, false);
        assertEquals(expected, formatted);
        assertEquals(formatted, SqlTextFormatter.format(formatted, false));
    }

    @Test void normalizesMessyNewlinesAndSpaces() {
        String messy = "SELECT\n a\n,\n b\nFROM\n t\nLEFT\n JOIN\n u\nON\n t.id=u.id\nWHERE\n t.x<>1\nAND\n t.y>=2";
        String expected = "SELECT a,\n"
                + "       b\n"
                + "FROM t\n"
                + "LEFT JOIN u\n"
                + "  ON t.id = u.id\n"
                + "WHERE t.x <> 1\n"
                + "  AND t.y >= 2";
        String formatted = SqlTextFormatter.format(messy, false);
        assertEquals(expected, formatted);
        assertEquals(formatted, SqlTextFormatter.format(formatted, false));
    }

    @Test void formatsSubqueriesCtesAndSetOperators() {
        String sql = "WITH active_users AS (SELECT id, name FROM users WHERE active=1), "
                + "recent_orders AS (SELECT user_id, total FROM orders WHERE total>=100) "
                + "SELECT u.id, u.name, o.total FROM active_users u JOIN recent_orders o ON o.user_id=u.id "
                + "WHERE u.id IN (SELECT user_id FROM vip_users WHERE level>2) "
                + "UNION ALL SELECT id, name, 0 FROM archive_users;";
        String expected = "WITH active_users AS (\n"
                + "  SELECT id,\n"
                + "         name\n"
                + "  FROM users\n"
                + "  WHERE active = 1\n"
                + "),\n"
                + "recent_orders AS (\n"
                + "  SELECT user_id,\n"
                + "         total\n"
                + "  FROM orders\n"
                + "  WHERE total >= 100\n"
                + ")\n"
                + "SELECT u.id,\n"
                + "       u.name,\n"
                + "       o.total\n"
                + "FROM active_users u\n"
                + "JOIN recent_orders o\n"
                + "  ON o.user_id = u.id\n"
                + "WHERE u.id IN (\n"
                + "  SELECT user_id\n"
                + "  FROM vip_users\n"
                + "  WHERE level > 2\n"
                + ")\n"
                + "UNION ALL\n"
                + "SELECT id,\n"
                + "       name,\n"
                + "       0\n"
                + "FROM archive_users;";
        String formatted = SqlTextFormatter.format(sql, false);
        assertEquals(expected, formatted);
        assertEquals(formatted, SqlTextFormatter.format(formatted, false));
    }

    @Test void formatsDmlStatementsAndKeepsDeleteFromTogether() {
        String deleteSql = "DELETE FROM orders WHERE status='CANCELLED' AND created_at<DATE '2020-01-01';";
        String deleteExpected = "DELETE FROM orders\nWHERE status = 'CANCELLED'\n  AND created_at < DATE '2020-01-01';";
        assertEquals(deleteExpected, SqlTextFormatter.format(deleteSql, false));
        assertEquals(deleteExpected, SqlTextFormatter.format(deleteExpected, false));

        String updateSql = "UPDATE orders SET status='SHIPPED', updated_at=SYSDATE WHERE id=:id AND version=1;";
        String updateExpected = "UPDATE orders\nSET status = 'SHIPPED',\n    updated_at = SYSDATE\nWHERE id = :id\n  AND version = 1;";
        assertEquals(updateExpected, SqlTextFormatter.format(updateSql, false));
        assertEquals(updateExpected, SqlTextFormatter.format(updateExpected, false));

        String insertSql = "INSERT INTO orders (id, status, total) VALUES (1, 'NEW', 100);";
        String insertExpected = "INSERT INTO orders(id, status, total)\nVALUES (1, 'NEW', 100);";
        assertEquals(insertExpected, SqlTextFormatter.format(insertSql, false));
        assertEquals(insertExpected, SqlTextFormatter.format(insertExpected, false));
    }

    @Test void formatsCaseExpressionsInlineWhenShortAndBlockWhenLong() {
        String shortCase = "SELECT CASE WHEN a=1 THEN 'Y' ELSE 'N' END AS flag FROM t;";
        String shortExpected = "SELECT CASE WHEN a = 1 THEN 'Y' ELSE 'N' END AS flag\nFROM t;";
        assertEquals(shortExpected, SqlTextFormatter.format(shortCase, false));
        assertEquals(shortExpected, SqlTextFormatter.format(shortExpected, false));

        String longCase = "SELECT id, CASE WHEN status='A' THEN 'Active' WHEN status='I' THEN 'Inactive' ELSE 'Unknown' END AS status_label FROM t;";
        String longExpected = "SELECT id,\n"
                + "       CASE\n"
                + "         WHEN status = 'A' THEN 'Active'\n"
                + "         WHEN status = 'I' THEN 'Inactive'\n"
                + "         ELSE 'Unknown'\n"
                + "       END AS status_label\n"
                + "FROM t;";
        String formatted = SqlTextFormatter.format(longCase, false);
        assertEquals(longExpected, formatted);
        assertEquals(formatted, SqlTextFormatter.format(formatted, false));
    }

    @Test void formatsOracleOuterJoinDdlAndPlsql() {
        String oracleJoin = "SELECT a.id, b.name FROM t1 a, t2 b WHERE a.id=b.id(+) AND a.flag=1 FETCH FIRST 10 ROWS ONLY;";
        String oracleExpected = "SELECT a.id,\n"
                + "       b.name\n"
                + "FROM t1 a,\n"
                + "     t2 b\n"
                + "WHERE a.id = b.id(+)\n"
                + "  AND a.flag = 1\n"
                + "FETCH FIRST 10 ROWS ONLY;";
        assertEquals(oracleExpected, SqlTextFormatter.format(oracleJoin, false));
        assertEquals(oracleExpected, SqlTextFormatter.format(oracleExpected, false));

        String ddl = "CREATE TABLE demo (id NUMBER(10, 0) NOT NULL, name VARCHAR2(100), CONSTRAINT pk_demo PRIMARY KEY (id));";
        String ddlExpected = "CREATE TABLE demo(\n"
                + "  id NUMBER(10, 0) NOT NULL,\n"
                + "  name VARCHAR2(100),\n"
                + "  CONSTRAINT pk_demo PRIMARY KEY(id)\n"
                + ");";
        assertEquals(ddlExpected, SqlTextFormatter.format(ddl, false));
        assertEquals(ddlExpected, SqlTextFormatter.format(ddlExpected, false));

        String plsql = "BEGIN UPDATE orders SET status='DONE' WHERE id=1; COMMIT; END;\n/";
        String plsqlExpected = "BEGIN\n"
                + "  UPDATE orders\n"
                + "  SET status = 'DONE'\n"
                + "  WHERE id = 1;\n"
                + "  COMMIT;\n"
                + "END;\n/";
        assertEquals(plsqlExpected, SqlTextFormatter.format(plsql, false));
        assertEquals(plsqlExpected, SqlTextFormatter.format(plsqlExpected, false));
    }
}
