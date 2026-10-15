package com.dbstudio.desktop.query;

import com.dbstudio.mysql.MySqlDialect;
import com.dbstudio.oracle.common.OracleDialect;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HistorySqlSupportTest {
    @Test void classifiesMixedScriptsCommentsAndCteWritesWithoutLookingInsideBodies() {
        MySqlDialect dialect = new MySqlDialect();
        assertEquals("QUERY,DATA_CHANGE,STRUCTURE_CHANGE,OTHER", HistorySqlSupport.categories(dialect.split(
                "/* leading comment */ select 1; replace into t values(1); create table t(n int); commit;")));
        assertEquals("DATA_CHANGE", HistorySqlSupport.categories(dialect.split(
                "-- comment\nWITH c AS (SELECT 'select update' AS value) UPDATE t SET n=2")));
        assertEquals("QUERY", HistorySqlSupport.categories(dialect.split(
                "WITH `update` AS (SELECT 1), c AS (SELECT 2) SELECT * FROM c")));
        assertEquals("DATA_CHANGE", HistorySqlSupport.categories(dialect.split("# comment\nDELETE FROM t")));
    }
    @Test void classifiesOracleMergeAndPlSqlAsOther() {
        OracleDialect dialect = new OracleDialect();
        assertEquals("DATA_CHANGE", HistorySqlSupport.categories(dialect.split(
                "/* comment */ MERGE INTO target t USING source s ON (s.id=t.id) WHEN MATCHED THEN UPDATE SET t.n=s.n")));
        assertEquals("OTHER", HistorySqlSupport.categories(dialect.split("BEGIN NULL; END;\n/")));
    }
}
