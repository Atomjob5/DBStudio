package com.dbstudio.sqlite;

import com.dbstudio.spi.ColumnInfo;
import com.dbstudio.spi.CompletionObjectInfo;
import com.dbstudio.spi.ConnectionProfile;
import com.dbstudio.spi.DatabaseNamespace;
import com.dbstudio.spi.DatabaseObject;
import com.dbstudio.spi.DatabaseObjectType;
import com.dbstudio.spi.DatabaseSession;
import com.dbstudio.spi.MetadataPage;
import com.dbstudio.spi.ObjectIndexInfo;
import com.dbstudio.spi.UniqueKeyInfo;
import java.io.StringWriter;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteMetadataAdapterTest {
    private final SqliteConnectionAdapter connections = new SqliteConnectionAdapter();
    private final SqliteMetadataAdapter metadata = new SqliteMetadataAdapter();

    @Test
    void inspectsSqliteDatabasesTablesColumnsIndexesTriggersAndDdl(@TempDir Path tempDir) throws Exception {
        Path mainDb = tempDir.resolve("main.db");
        Path auxDb = tempDir.resolve("aux.db");
        try (Connection auxConn = DriverManager.getConnection("jdbc:sqlite:" + auxDb.toAbsolutePath());
             Statement auxStmt = auxConn.createStatement()) {
            auxStmt.execute("CREATE TABLE ext_log (id INTEGER PRIMARY KEY, note TEXT)");
        }
        try (Connection mainConn = DriverManager.getConnection("jdbc:sqlite:" + mainDb.toAbsolutePath());
             Statement stmt = mainConn.createStatement()) {
            stmt.execute("CREATE TABLE orders ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                    + "code VARCHAR(32) NOT NULL DEFAULT 'NEW', "
                    + "amount DECIMAL(10, 2), "
                    + "code_upper TEXT GENERATED ALWAYS AS (upper(code)) VIRTUAL)");
            stmt.execute("CREATE TABLE plain_items (a INT, b TEXT, PRIMARY KEY (a, b))");
            stmt.execute("CREATE UNIQUE INDEX idx_orders_code ON orders(code DESC)");
            stmt.execute("CREATE UNIQUE INDEX idx_orders_partial ON orders(amount) WHERE amount > 0");
            stmt.execute("CREATE VIEW v_orders AS SELECT id, code FROM orders");
            stmt.execute("CREATE TRIGGER trg_orders AFTER INSERT ON orders BEGIN "
                    + "UPDATE orders SET code = upper(code) WHERE id = NEW.id; END");
        }

        Map<String, String> settings = new LinkedHashMap<String, String>();
        settings.put("filePath", mainDb.toString());
        settings.put("timeoutSeconds", "5");
        ConnectionProfile profile = new ConnectionProfile(UUID.randomUUID(), "sqlite", "Main",
                Collections.unmodifiableMap(settings), "");

        try (DatabaseSession session = connections.connectMetadata(profile, new char[0])) {
            try (Statement attach = session.jdbcConnection().createStatement()) {
                attach.execute("ATTACH DATABASE '" + auxDb.toAbsolutePath().toString().replace("'", "''") + "' AS aux");
            }

            List<DatabaseNamespace> namespaces = metadata.listNamespaces(session);
            assertEquals(2, namespaces.size());
            assertEquals("main", namespaces.get(0).catalog());
            assertTrue(namespaces.get(0).current());
            assertEquals("aux", namespaces.get(1).catalog());

            List<DatabaseNamespace> completionNamespaces = metadata.listCompletionNamespaces(session);
            assertTrue(completionNamespaces.stream().anyMatch(ns -> "temp".equals(ns.catalog()) && ns.system()));

            List<DatabaseObject> tables = metadata.listObjects(session, "main", DatabaseObjectType.TABLE);
            assertEquals(Arrays.asList("orders", "plain_items"),
                    Arrays.asList(tables.get(0).name(), tables.get(1).name()));
            assertFalse(tables.stream().anyMatch(obj -> obj.name().startsWith("sqlite_")));
            assertEquals(1, metadata.listObjects(session, "main", DatabaseObjectType.VIEW).size());
            assertEquals(2, metadata.listObjects(session, "main", DatabaseObjectType.INDEX).size());
            assertEquals(1, metadata.listObjects(session, "main", DatabaseObjectType.TRIGGER).size());
            assertEquals(1, metadata.listObjects(session, "aux", DatabaseObjectType.TABLE).size());

            List<ColumnInfo> orderColumns = metadata.listColumns(session, "main", "", "orders");
            assertEquals(4, orderColumns.size());
            assertTrue(orderColumns.get(0).primaryKey());
            assertTrue(orderColumns.get(0).autoIncrement());
            assertFalse(orderColumns.get(0).nullable());
            assertEquals("VARCHAR", orderColumns.get(1).typeName());
            assertEquals(32, orderColumns.get(1).size());
            assertEquals("DECIMAL", orderColumns.get(2).typeName());
            assertEquals(10, orderColumns.get(2).size());
            assertEquals(2, orderColumns.get(2).scale());
            assertTrue(orderColumns.get(3).generated());

            MetadataPage<ColumnInfo> generatedInsert = metadata.listImplicitInsertColumns(session, "main", "", "orders");
            assertFalse(generatedInsert.supported());
            MetadataPage<ColumnInfo> plainInsert = metadata.listImplicitInsertColumns(session, "main", "", "plain_items");
            assertTrue(plainInsert.supported());
            assertEquals(2, plainInsert.items().size());

            List<ObjectIndexInfo> indexes = metadata.listIndexes(session, "main", "", "orders");
            assertTrue(indexes.stream().anyMatch(idx -> idx.primary() && "PRIMARY".equals(idx.name())));
            assertTrue(indexes.stream().anyMatch(idx -> "idx_orders_code".equals(idx.name())
                    && "DESC".equals(idx.columns().get(0).direction())));

            List<UniqueKeyInfo> uniqueKeys = metadata.listUniqueKeys(session, "main", "", "orders");
            assertEquals(2, uniqueKeys.size());
            assertTrue(uniqueKeys.get(0).primary());
            assertEquals("idx_orders_code", uniqueKeys.get(1).name());

            assertFalse(metadata.listPartitions(session, "main", "", "orders", "", 50).supported());
            assertTrue(metadata.isBaseTable(session, "main", "", "orders"));
            assertFalse(metadata.isBaseTable(session, "main", "", "v_orders"));

            DatabaseObject ordersObject = metadata.findObject(session, "main", "", "orders");
            assertNotNull(ordersObject);
            StringWriter ddl = new StringWriter();
            metadata.writeRebuildDdl(session, ordersObject, ddl);
            String rebuild = ddl.toString();
            assertTrue(rebuild.contains("CREATE TABLE orders"));
            assertTrue(rebuild.contains("CREATE UNIQUE INDEX idx_orders_code"));
            assertTrue(rebuild.contains("CREATE TRIGGER trg_orders"));

            List<CompletionObjectInfo> completionObjects = metadata.listCompletionObjects(
                    session,
                    Collections.singletonList(DatabaseNamespace.catalog("main", true)),
                    EnumSet.of(DatabaseObjectType.TABLE, DatabaseObjectType.VIEW));
            assertEquals(3, completionObjects.size());
        }
    }
}
