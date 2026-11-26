package com.dbstudio.sqlite;

import com.dbstudio.spi.ConnectionProfile;
import com.dbstudio.spi.ConnectionTestResult;
import com.dbstudio.spi.DatabaseSession;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteConnectionAdapterTest {
    private final SqliteConnectionAdapter adapter = new SqliteConnectionAdapter();

    @Test
    void testsAndConnectsExistingSqliteDatabaseAndKeepsMetadataAutoCommit(@TempDir Path tempDir) throws Exception {
        Path dbFile = tempDir.resolve("sample.db");
        try (Connection seed = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
             Statement statement = seed.createStatement()) {
            statement.execute("CREATE TABLE items (id INTEGER PRIMARY KEY, name TEXT)");
        }

        ConnectionProfile profile = profile(dbFile.toString());
        ConnectionTestResult result = adapter.test(profile, new char[0]);
        assertTrue(result.success());
        assertTrue(result.serverVersion().startsWith("SQLite "));

        try (DatabaseSession editor = adapter.connect(profile, new char[0]);
             DatabaseSession metadata = adapter.connectMetadata(profile, new char[0])) {
            assertFalse(editor.jdbcConnection().getAutoCommit());
            assertTrue(metadata.jdbcConnection().getAutoCommit());
            assertEquals("main", editor.currentCatalog());
            assertEquals("", editor.currentSchema());

            // 元数据会话执行查询后不应残留 SHARED 读锁阻塞编辑器写提交
            try (Statement metaQuery = metadata.jdbcConnection().createStatement()) {
                metaQuery.executeQuery("SELECT name FROM sqlite_master").close();
            }
            try (Statement write = editor.jdbcConnection().createStatement()) {
                write.executeUpdate("INSERT INTO items (id, name) VALUES (1, 'alpha')");
            }
            editor.commit();

            // resetSession 回滚未提交写入并确保连接仍可继续使用，不调用 setReadOnly(false)
            try (Statement write = editor.jdbcConnection().createStatement()) {
                write.executeUpdate("INSERT INTO items (id, name) VALUES (2, 'beta')");
            }
            adapter.resetSession(editor, profile);
            assertFalse(editor.jdbcConnection().getAutoCommit());
            try (Statement check = editor.jdbcConnection().createStatement();
                 java.sql.ResultSet rs = check.executeQuery("SELECT COUNT(*) FROM items")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1));
            }
        }
    }

    @Test
    void acceptsZeroByteEmptyFileAndRejectsInvalidPathsOrHeaders(@TempDir Path tempDir) throws Exception {
        Path emptyFile = tempDir.resolve("empty.sqlite");
        Files.createFile(emptyFile);
        assertTrue(adapter.test(profile(emptyFile.toString()), new char[0]).success());

        Path missing = tempDir.resolve("missing.db");
        ConnectionTestResult missingResult = adapter.test(profile(missing.toString()), new char[0]);
        assertFalse(missingResult.success());
        assertTrue(missingResult.message().contains("不存在"));
        assertFalse(Files.exists(missing));

        ConnectionTestResult directoryResult = adapter.test(profile(tempDir.toString()), new char[0]);
        assertFalse(directoryResult.success());
        assertTrue(directoryResult.message().contains("目录"));

        Path textFile = tempDir.resolve("not_sqlite.db");
        Files.write(textFile, "plain text content".getBytes(StandardCharsets.UTF_8));
        ConnectionTestResult invalidHeader = adapter.test(profile(textFile.toString()), new char[0]);
        assertFalse(invalidHeader.success());
        assertTrue(invalidHeader.message().contains("有效的 SQLite 3"));

        assertThrows(IllegalArgumentException.class,
                () -> adapter.connect(profile(":memory:"), new char[0]));
        assertThrows(IllegalArgumentException.class,
                () -> adapter.connect(profile("file:test.db"), new char[0]));
        assertThrows(IllegalArgumentException.class,
                () -> adapter.connect(profile("relative/sample.db"), new char[0]));
    }

    @Test
    void abortClosesUnderlyingSqliteConnection(@TempDir Path tempDir) throws Exception {
        Path dbFile = tempDir.resolve("abort.db");
        Files.createFile(dbFile);
        DatabaseSession session = adapter.connect(profile(dbFile.toString()), new char[0]);
        assertFalse(session.isClosed());
        session.jdbcConnection().abort(Executors.newSingleThreadExecutor());
        assertTrue(session.isClosed());
    }

    private static ConnectionProfile profile(String filePath) {
        Map<String, String> settings = new LinkedHashMap<String, String>();
        settings.put("filePath", filePath);
        settings.put("timeoutSeconds", "5");
        return new ConnectionProfile(UUID.randomUUID(), "sqlite", "SQLite Test",
                Collections.unmodifiableMap(settings), "");
    }
}
