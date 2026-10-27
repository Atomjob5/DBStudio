package com.dbstudio.mysql;

import com.dbstudio.spi.DatabaseSession;
import com.dbstudio.spi.MetadataPage;
import com.dbstudio.spi.ColumnInfo;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MySqlImplicitInsertColumnsTest {
    @Test void confirmsTheWholeDictionaryOrderAndBindsOnlyTheRequestedTable() throws Exception {
        Jdbc jdbc = new Jdbc();
        MetadataPage<ColumnInfo> page = new MySqlMetadataAdapter().listImplicitInsertColumns(jdbc.session(), "sales", "", "users");
        assertTrue(page.supported());
        assertEquals(Arrays.asList("id", "name"), Arrays.asList(page.items().get(0).name(), page.items().get(1).name()));
        assertEquals(Arrays.asList("sales", "users"), jdbc.parameters);
        assertTrue(jdbc.sql.contains("WHERE TABLE_SCHEMA=? AND TABLE_NAME=? ORDER BY ORDINAL_POSITION"));
    }
    @Test void refusesInvisibleGeneratedAndIncompleteMetadata() throws Exception {
        for (String extra : Arrays.asList("INVISIBLE", "VIRTUAL GENERATED", "STORED GENERATED")) {
            Jdbc jdbc = new Jdbc(); jdbc.extra = extra;
            assertFalse(new MySqlMetadataAdapter().listImplicitInsertColumns(jdbc.session(), "sales", "", "users").supported());
        }
        Jdbc jdbc = new Jdbc(); jdbc.dictionaryNames = new String[] { "name", "id" };
        assertFalse(new MySqlMetadataAdapter().listImplicitInsertColumns(jdbc.session(), "sales", "", "users").supported());
        jdbc.dictionaryNames = new String[] { "id" };
        assertFalse(new MySqlMetadataAdapter().listImplicitInsertColumns(jdbc.session(), "sales", "", "users").supported());
    }
    @Test void neverFallsBackToAnUnverifiedOrderOnDictionaryFailure() {
        Jdbc jdbc = new Jdbc(); jdbc.fail = true;
        assertThrows(SQLException.class, () -> new MySqlMetadataAdapter().listImplicitInsertColumns(jdbc.session(), "sales", "", "users"));
    }
    private static final class Jdbc {
        String extra = "", sql; boolean fail;
        String[] dictionaryNames = { "id", "name" };
        final List<String> parameters = new ArrayList<String>();
        DatabaseSession session() {
            DatabaseMetaData metadata = proxy(DatabaseMetaData.class, (object, method, args) -> {
                if (method.getName().equals("getPrimaryKeys")) return rows(new String[0], false);
                if (method.getName().equals("getColumns")) return rows(new String[] { "id", "name" }, false);
                return primitive(method.getReturnType());
            });
            Connection connection = proxy(Connection.class, (object, method, args) -> {
                if (method.getName().equals("getMetaData")) return metadata;
                if (method.getName().equals("prepareStatement")) {
                    sql = (String) args[0];
                    return proxy(PreparedStatement.class, (p, m, a) -> {
                        if (m.getName().equals("setString")) { parameters.add((String) a[1]); return null; }
                        if (m.getName().equals("executeQuery")) { if (fail) throw new SQLException("denied"); return rows(dictionaryNames, true); }
                        return primitive(m.getReturnType());
                    });
                }
                return primitive(method.getReturnType());
            });
            return new DatabaseSession() {
                public Connection jdbcConnection() { return connection; }
                public String currentCatalog() { return "sales"; }
                public String currentSchema() { return ""; }
                public void close() { }
            };
        }
        ResultSet rows(String[] names, boolean dictionary) {
            int[] row = { -1 };
            return proxy(ResultSet.class, (object, method, args) -> {
                if (method.getName().equals("next")) return ++row[0] < names.length;
                if (method.getName().equals("getString")) {
                    String key = String.valueOf(args[0]);
                    if (key.equals("COLUMN_NAME") || key.equals("1")) return names[row[0]];
                    if (dictionary && key.equals("2")) return extra;
                    if (key.equals("TYPE_NAME")) return "VARCHAR";
                    if (key.equals("IS_GENERATEDCOLUMN") || key.equals("IS_AUTOINCREMENT")) return "NO";
                    return "";
                }
                if (method.getName().equals("getInt")) return "ORDINAL_POSITION".equals(args[0]) ? row[0] + 1 : 0;
                return primitive(method.getReturnType());
            });
        }
    }
    @SuppressWarnings("unchecked") private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler);
    }
    private static Object primitive(Class<?> type) { return type == boolean.class ? false : type == int.class ? 0 : null; }
}
