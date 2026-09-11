package com.dbstudio.oceanbase.oracle;

import com.dbstudio.spi.ExecutionPlan;
import com.dbstudio.spi.DatabaseSession;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OceanBaseExecutionPlanAdapterTest {
    private final OceanBaseExecutionPlanAdapter adapter = new OceanBaseExecutionPlanAdapter();
    @Test void parsesIndentedOperatorsWithoutInventingMissingCosts() {
        String text = "|ID|OPERATOR        |NAME|EST.ROWS|EST.TIME(us)|\n"
                + "|0 |HASH JOIN       |    |10      |20          |\n"
                + "|1 | TABLE SCAN     |A   |100     |10          |\n"
                + "|2 | TABLE GET      |B   |1       |2           |\n"
                + "Outputs & filters:\n  0 - output([A.ID]), filter(nil)\n"
                + "  1 - output([A.ID]), filter([A.ID > 2])\n  2 - output([B.ID]), filter(nil)\n"
                + "Used Hint:\n  LEADING(@SEL$1 A B)\nOutline Data:\n  ignored\n";
        ExecutionPlan plan = adapter.parse("SELECT * FROM a JOIN b ON a.id=b.id", text);
        assertEquals(3, plan.getNodes().size());
        assertEquals("0", plan.getNodes().get(1).getParentId());
        assertEquals("0", plan.getNodes().get(2).getParentId());
        assertEquals("", plan.getNodes().get(1).getCost());
        assertEquals("10", plan.getNodes().get(1).getEstimatedTimeUs());
        assertEquals(text, plan.getRawText());
        assertEquals("[A.ID > 2]", plan.getNodes().get(1).getCondition());
        assertFalse(plan.getNodes().get(1).getDetails().get("算子附加信息").contains("LEADING"));
    }
    @Test void fallsBackWhenHierarchyCannotBeRead() {
        ExecutionPlan plan = adapter.parse("select 1", "|ID|OPERATOR|NAME|\n|0|JOIN||\n|1|SCAN|T|\n");
        assertEquals(2, plan.getNodes().size());
        assertNull(plan.getNodes().get(1).getParentId());
        assertTrue(plan.getWarning().contains("平面表格"));
    }

    @Test void parsesUnicodePrettyTreeConnectors() {
        String text = "|ID|OPERATOR|NAME|EST.ROWS|EST.TIME(us)|\n"
                + "|0|PX COORDINATOR||1|4|\n"
                + "|1|└─EXCHANGE OUT DISTR|:EX10000|1|3|\n"
                + "|2|│  └─TABLE FULL SCAN|A|1|2|\n"
                + "|3|└─TABLE FULL SCAN|B|1|1|\n";
        ExecutionPlan plan = adapter.parse("select 1", text);
        assertEquals(4, plan.getNodes().size());
        assertEquals("0", plan.getNodes().get(1).getParentId());
        assertEquals("1", plan.getNodes().get(2).getParentId());
        assertEquals("0", plan.getNodes().get(3).getParentId());
        assertEquals("TABLE FULL SCAN", plan.getNodes().get(2).getOperation());
    }

    @Test void parsesNestedJsonChildrenInNumericOrderAndKeepsUnknownFields() {
        String json = "{\"ID\":0,\"OPERATOR\":\"PX COORDINATOR\",\"EST.ROWS\":10,"
                + "\"EST.TIME(us)\":0,\"output\":{\"columns\":[\"A.ID\"]},"
                + "\"CHILD_2\":{\"ID\":2,\"OPERATOR\":\"TABLE FULL SCAN\",\"NAME\":\"B\"},"
                + "\"CHILD_1\":{\"ID\":1,\"OPERATOR\":\"HASH JOIN\",\"COST\":\"4\","
                + "\"CHILD_1\":{\"OPERATOR\":\"TABLE SCAN\",\"NAME\":\"A\"},"
                + "\"CHILD_2\":{}}}";
        ExecutionPlan plan = adapter.parseJson("select 1", json);
        assertEquals("", plan.getWarning());
        assertEquals(4, plan.getNodes().size());
        assertEquals("1", plan.getNodes().get(1).getId());
        assertEquals("1", plan.getNodes().get(2).getParentId());
        assertEquals("2", plan.getNodes().get(3).getId());
        assertEquals("0", plan.getNodes().get(0).getEstimatedTimeUs());
        assertEquals("{\"columns\":[\"A.ID\"]}", plan.getNodes().get(0).getDetails().get("output"));
    }

    @Test void usesJsonNodesForTheTableAndTraditionalTextForRawView() throws Exception {
        final List<String> statements = new ArrayList<String>();
        Connection connection = proxy(Connection.class, (p, method, args) -> {
            if (!method.getName().equals("createStatement")) return null;
            return proxy(Statement.class, (s, statementMethod, statementArgs) -> {
                if (!statementMethod.getName().equals("executeQuery")) return null;
                String sql = (String) statementArgs[0];
                statements.add(sql);
                if (sql.startsWith("EXPLAIN FORMAT = JSON")) {
                    return resultSet(new String[] {"{\"ID\":0,\"OPERATOR\":\"JSON ROOT\","
                            + "\"EST.TIME(us)\":9,\"CHILD_1\":{\"ID\":1,\"OPERATOR\":\"JSON SCAN\"}}"});
                }
                return resultSet(new String[] {"traditional plan"});
            });
        });
        DatabaseSession session = new DatabaseSession() {
            public Connection jdbcConnection() { return connection; }
            public String currentCatalog() { return ""; }
            public void close() { }
        };
        ControlFixture control = new ControlFixture();
        ExecutionPlan plan = adapter.explain(session, "SELECT 1 FROM DUAL", control);
        assertEquals(2, plan.getNodes().size());
        assertEquals("JSON ROOT", plan.getNodes().get(0).getOperation());
        assertEquals("JSON SCAN", plan.getNodes().get(1).getOperation());
        assertEquals("9", plan.getNodes().get(0).getEstimatedTimeUs());
        assertEquals("traditional plan\n", plan.getRawText());
        assertEquals("", plan.getWarning());
        assertTrue(control.cleaned);
        assertEquals(2, statements.size());
    }

    @Test void generatesPathIdsAndRejectsNonEmptyInvalidJsonNodes() {
        ExecutionPlan generated = adapter.parseJson("select 1",
                "{\"OPERATOR\":\"ROOT\",\"CHILD_1\":{\"OPERATOR\":\"SCAN\"}}");
        assertEquals("root", generated.getNodes().get(0).getId());
        assertEquals("root/CHILD_1", generated.getNodes().get(1).getId());
        assertEquals("root", generated.getNodes().get(1).getParentId());
        assertTrue(adapter.parseJson("select 1", "{\"ID\":1,\"OPERATOR\":\"ROOT\","
                + "\"CHILD_1\":{\"ID\":1,\"OPERATOR\":\"SCAN\"}}").getNodes().isEmpty());
        assertTrue(adapter.parseJson("select 1", "{\"ID\":1,\"NAME\":\"missing operator\"}")
                .getNodes().isEmpty());
    }

    @Test void keepsTraditionalTextWhenJsonExplainIsUnavailable() throws Exception {
        final List<String> statements = new ArrayList<String>();
        Connection connection = proxy(Connection.class, (p, method, args) -> {
            if (method.getName().equals("createStatement")) {
                return proxy(Statement.class, (s, statementMethod, statementArgs) -> {
                    if (statementMethod.getName().equals("executeQuery")) {
                        String sql = (String) statementArgs[0];
                        statements.add(sql);
                        if (sql.startsWith("EXPLAIN FORMAT = JSON")) throw new SQLException("syntax not supported");
                        return resultSet(new String[] {
                                "|ID|OPERATOR|NAME|EST.ROWS|EST.TIME(us)|",
                                "|0|└─TABLE FULL SCAN|T|1|2|"});
                    }
                    return null;
                });
            }
            return null;
        });
        DatabaseSession session = new DatabaseSession() {
            public Connection jdbcConnection() { return connection; }
            public String currentCatalog() { return ""; }
            public void close() { }
        };
        ExecutionPlan plan = adapter.explain(session, "SELECT 1 FROM DUAL", new ControlFixture());
        assertEquals(2, statements.size());
        assertTrue(statements.get(0).startsWith("EXPLAIN EXTENDED "));
        assertTrue(statements.get(1).startsWith("EXPLAIN FORMAT = JSON "));
        assertEquals(1, plan.getNodes().size());
        assertEquals("TABLE FULL SCAN", plan.getNodes().get(0).getOperation());
        assertTrue(plan.getWarning().contains("JSON 计划不可用"));
        assertTrue(plan.getRawText().contains("TABLE FULL SCAN"));
    }

    @Test void checksCancellationBeforeEitherExplain() {
        ControlFixture control = new ControlFixture() {
            @Override public void checkCancelled() throws SQLException { throw new SQLException("cancelled"); }
        };
        DatabaseSession session = new DatabaseSession() {
            public Connection jdbcConnection() { throw new AssertionError("JDBC must not be touched"); }
            public String currentCatalog() { return ""; }
            public void close() { }
        };
        assertThrows(SQLException.class, () -> adapter.explain(session, "SELECT 1 FROM DUAL", control));
        assertTrue(control.cleaned);
    }
    @Test void validatesOracleDmlAndRejectsScripts() throws Exception {
        adapter.validate("MERGE INTO t USING s ON (t.id=s.id) WHEN MATCHED THEN UPDATE SET t.name=s.name");
        assertThrows(SQLException.class, () -> adapter.validate("DELETE FROM t; COMMIT"));
        assertThrows(SQLException.class, () -> adapter.validate("TRUNCATE TABLE t"));
    }

    private static ResultSet resultSet(String[] values) {
        final int[] index = { 0 };
        return proxy(ResultSet.class, (p, method, args) -> {
            if (method.getName().equals("next")) return index[0]++ < values.length;
            if (method.getName().equals("getString")) return values[index[0] - 1];
            return null;
        });
    }

    private static class ControlFixture implements com.dbstudio.spi.ExecutionPlanAdapter.Control {
        boolean cleaned;
        public void active(Statement statement) { }
        public void checkCancelled() throws SQLException { }
        public void cleanup() { cleaned = true; }
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler);
    }
}
