package com.dbstudio.oracle.common;

import com.dbstudio.spi.ColumnInfo;
import com.dbstudio.spi.DatabaseSession;
import com.dbstudio.spi.MetadataPage;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OracleImplicitInsertColumnsTest {
    private final OracleMetadataAdapter adapter = new OracleMetadataAdapter() {
        @Override public List<ColumnInfo> listColumns(DatabaseSession session, String catalog, String schema, String table) {
            return Arrays.asList(new ColumnInfo("ID", "NUMBER", 10, 0, false, null, true, 1),
                    new ColumnInfo("NAME", "VARCHAR2", 100, 0, true, null, false, 2));
        }
    };
    @Test void confirmsExactOwnerTableAndCompleteOrder() throws Exception {
        Jdbc jdbc = new Jdbc();
        MetadataPage<ColumnInfo> page = adapter.listImplicitInsertColumns(jdbc.session(), "", "APP", "USERS");
        assertTrue(page.supported()); assertEquals(2, page.items().size());
        assertEquals(Arrays.asList("APP", "USERS"), jdbc.parameters);
        assertTrue(jdbc.sql.contains("FROM ALL_TAB_COLS WHERE OWNER=? AND TABLE_NAME=?"));
    }
    @Test void refusesHiddenVirtualUnknownAndReorderedColumns() throws Exception {
        Jdbc jdbc = new Jdbc(); jdbc.hidden = "YES";
        assertFalse(adapter.listImplicitInsertColumns(jdbc.session(), "", "APP", "USERS").supported());
        jdbc = new Jdbc(); jdbc.virtual = "YES";
        assertFalse(adapter.listImplicitInsertColumns(jdbc.session(), "", "APP", "USERS").supported());
        jdbc = new Jdbc(); jdbc.hidden = null;
        assertFalse(adapter.listImplicitInsertColumns(jdbc.session(), "", "APP", "USERS").supported());
        jdbc = new Jdbc(); jdbc.names = new String[] { "NAME", "ID" };
        assertFalse(adapter.listImplicitInsertColumns(jdbc.session(), "", "APP", "USERS").supported());
        jdbc = new Jdbc(); jdbc.names = new String[] { "ID" };
        assertFalse(adapter.listImplicitInsertColumns(jdbc.session(), "", "APP", "USERS").supported());
    }
    @Test void propagatesDictionaryFailureRatherThanGuessing() {
        Jdbc jdbc = new Jdbc(); jdbc.fail = true;
        assertThrows(SQLException.class, () -> adapter.listImplicitInsertColumns(jdbc.session(), "", "APP", "USERS"));
    }
    private static final class Jdbc {
        String hidden = "NO", virtual = "NO", sql; boolean fail;
        String[] names = { "ID", "NAME" };
        final List<String> parameters = new ArrayList<String>();
        DatabaseSession session() {
            Connection connection = proxy(Connection.class, (object, method, args) -> {
                if (method.getName().equals("prepareStatement")) {
                    sql = (String) args[0];
                    return proxy(PreparedStatement.class, (p, m, a) -> {
                        if (m.getName().equals("setString")) { parameters.add((String) a[1]); return null; }
                        if (m.getName().equals("executeQuery")) {
                            if (fail) throw new SQLException("denied");
                            int[] row = { -1 };
                            return proxy(ResultSet.class, (r, rm, ra) -> {
                                if (rm.getName().equals("next")) return ++row[0] < names.length;
                                if (rm.getName().equals("getString")) return ((Integer) ra[0]) == 1 ? names[row[0]] : ((Integer) ra[0]) == 2 ? hidden : virtual;
                                return primitive(rm.getReturnType());
                            });
                        }
                        return primitive(m.getReturnType());
                    });
                }
                return primitive(method.getReturnType());
            });
            return new DatabaseSession() {
                public Connection jdbcConnection() { return connection; }
                public String currentCatalog() { return ""; }
                public String currentSchema() { return "APP"; }
                public void close() { }
            };
        }
    }
    @SuppressWarnings("unchecked") private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler);
    }
    private static Object primitive(Class<?> type) { return type == boolean.class ? false : type == int.class ? 0 : null; }
}
