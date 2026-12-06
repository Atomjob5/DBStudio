package com.dbstudio.desktop.persistence;

import com.dbstudio.desktop.persistence.QueryHistoryRepository.QueryHistoryEntry;
import com.dbstudio.mysql.MySqlDialect;
import com.dbstudio.spi.ConnectionProfile;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class QueryHistoryRepositoryTest {
    @TempDir Path directory;
    private final UUID profileId = UUID.randomUUID();

    private Map<String, String> context(String categories) {
        Map<String, String> context = new LinkedHashMap<String, String>();
        context.put("systemId", "system"); context.put("systemName", "订单系统");
        context.put("environmentId", "env"); context.put("environmentName", "DEV");
        context.put("profileName", "开发库"); context.put("providerId", "mysql");
        context.put("schema", ""); context.put("categories", categories); context.put("contextSource", "snapshot");
        return context;
    }
    private void add(QueryHistoryRepository repository, String sql, String time, String status, String categories) throws Exception {
        repository.add(new QueryHistoryEntry(profileId, "orders", sql, Instant.parse(time), 32, status, 7,
                "FAILED".equals(status) ? "syntax error" : null), context(categories));
    }
    private Map<String, Object> search(QueryHistoryRepository repository, String category) throws Exception {
        return repository.search("", category, null, null, "", "", "", 1, 50);
    }
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> items(Map<String, Object> page) { return (List<Map<String, Object>>) page.get("items"); }

    @Test void searchesWholeRetentionAndKeepsLiteralKeywordsAndDetailsSeparate() throws Exception {
        try (AppDatabase database = new AppDatabase(directory)) {
            QueryHistoryRepository repository = new QueryHistoryRepository(database);
            for (int i = 0; i < 1005; i++) add(repository, "select " + i, "2026-10-14T06:00:00Z", "SUCCESS", "QUERY");
            add(repository, "select '%_needle'\n" + String.join("", Collections.nCopies(300, "x")),
                    "2026-10-14T07:00:00Z", "FAILED", "QUERY");
            assertEquals(1006L, search(repository, "ALL").get("total"));
            assertEquals(6, items(repository.search("", "ALL", null, null, "", "", "", 21, 50)).size());
            // Exact phrase with double quotes matches only "select 0" (not select 10 / 100 / 1000).
            assertEquals(1L, repository.search("\"select 0\"", "ALL", null, null, "", "", "", 1, 50).get("total"));
            // Whitespace-separated multi-term AND matches order-independently in sql_text.
            assertEquals(1L, repository.search("1004 sel", "ALL", null, null, "", "", "", 1, 50).get("total"));
            Map<String, Object> row = items(repository.search("%_NEEDLE", "ALL", null, null, "", "", "", 1, 50)).get(0);
            assertFalse(row.containsKey("sql")); assertFalse(row.containsKey("errorMessage"));
            assertEquals(240, ((String) row.get("sqlPreview")).length());
            Map<String, Object> detail = repository.detail(Long.parseLong((String) row.get("id")));
            assertTrue(((String) detail.get("sql")).length() > 240);
            assertEquals("syntax error", detail.get("errorMessage"));
        }
    }

    @Test void combinesCategoriesContextAndBeijingHalfOpenDates() throws Exception {
        try (AppDatabase database = new AppDatabase(directory)) {
            QueryHistoryRepository repository = new QueryHistoryRepository(database);
            add(repository, "select 1; update orders set n=2", "2026-10-13T16:00:00Z", "FAILED", "QUERY,DATA_CHANGE");
            add(repository, "select 2", "2026-10-14T15:59:59.999999Z", "CANCELLED", "QUERY");
            add(repository, "create table t(n int)", "2026-10-14T16:00:00Z", "SUCCESS", "STRUCTURE_CHANGE");
            assertEquals(2L, search(repository, "QUERY").get("total"));
            assertEquals(1L, search(repository, "DATA_CHANGE").get("total"));
            assertEquals(1L, search(repository, "FAILED").get("total"));
            Map<String, Object> day = repository.search("", "ALL", Instant.parse("2026-10-13T16:00:00Z"),
                    Instant.parse("2026-10-14T16:00:00Z"), "system", "env", profileId.toString(), 1, 50);
            assertEquals(2L, day.get("total"));
            assertEquals(0L, repository.search("", "ALL", null, null, "other", "env", "", 1, 50).get("total"));
        }
    }

    @Test void retainsSnapshotsAndHistoricalPathsAfterProfileMovesOrDisappears() throws Exception {
        try (AppDatabase database = new AppDatabase(directory)) {
            QueryHistoryRepository repository = new QueryHistoryRepository(database);
            add(repository, "select 1", "2026-10-14T06:00:00Z", "SUCCESS", "QUERY");
            Map<String, String> moved = context("QUERY"); moved.put("systemId", "system2"); moved.put("environmentId", "env2");
            moved.put("profileName", "新名称");
            repository.add(new QueryHistoryEntry(profileId, "orders", "select 2", Instant.now(), 1, "SUCCESS", 1, null), moved);
            assertEquals(2, repository.filters().size());
            assertEquals("开发库", repository.detail(1).get("profileName"));
            assertEquals("env", repository.detail(1).get("environmentId"));
            assertEquals(1L, repository.search("", "ALL", null, null, "system", "env", profileId.toString(), 1, 50).get("total"));
        }
    }

    @Test void migratesVersionFourAndCanReopenWithoutLosingUnknownRecords() throws Exception {
        String environmentId;
        try (AppDatabase database = new AppDatabase(directory)) {
            ConnectionCatalogRepository catalog = new ConnectionCatalogRepository(database);
            environmentId = catalog.defaultEnvironmentId();
            ConnectionProfileRepository profiles = new ConnectionProfileRepository(database, new ObjectMapper());
            Map<String, String> settings = new LinkedHashMap<String, String>(); settings.put("schema", "old_schema");
            profiles.save(new ConnectionProfile(profileId, "mysql", "旧链接", settings, "ref"), false, environmentId);
            try (Statement statement = database.connection().createStatement()) {
                statement.execute("DROP TABLE query_history");
                statement.execute("CREATE TABLE query_history(id INTEGER PRIMARY KEY AUTOINCREMENT, profile_id TEXT, catalog_name TEXT, "
                        + "sql_text TEXT NOT NULL, executed_at TEXT NOT NULL, duration_ms INTEGER NOT NULL, status TEXT NOT NULL, "
                        + "row_count INTEGER NOT NULL DEFAULT 0, error_message TEXT)");
                statement.execute("DELETE FROM schema_version WHERE version>=5");
                statement.execute("DROP TABLE workspace_file_record");
                statement.execute("ALTER TABLE workspace_editor_recovery DROP COLUMN file_reference");
                statement.execute("ALTER TABLE workspace_editor_checkpoint DROP COLUMN file_reference");
            }
            try (PreparedStatement insert = database.connection().prepareStatement(
                    "INSERT INTO query_history(profile_id,sql_text,executed_at,duration_ms,status) VALUES (?, ?, ?, 2, 'SUCCESS')")) {
                for (String id : new String[] { profileId.toString(), UUID.randomUUID().toString() }) {
                    insert.setString(1, id); insert.setString(2, "select 1"); insert.setString(3, "2026-10-14T06:00:00Z"); insert.executeUpdate();
                }
            }
        }
        for (int run = 0; run < 2; run++) try (AppDatabase database = new AppDatabase(directory)) {
            QueryHistoryRepository repository = new QueryHistoryRepository(database);
            repository.classifyLegacy(id -> new MySqlDialect());
            assertEquals("reconstructed", repository.detail(1).get("contextSource"));
            assertEquals("旧链接", repository.detail(1).get("profileName"));
            assertEquals(environmentId, repository.detail(1).get("environmentId"));
            assertEquals("old_schema", repository.detail(1).get("schema"));
            assertEquals("unknown", repository.detail(2).get("contextSource"));
            assertEquals(2L, search(repository, "QUERY").get("total"));
            assertEquals(1L, repository.search("", "ALL", null, null, "__unknown__", "", "", 1, 50).get("total"));
        }
    }

    @Test void keepsOnlyNewestFiveThousandAndHandlesExpiredDetail() throws Exception {
        try (AppDatabase database = new AppDatabase(directory)) {
            try (PreparedStatement insert = database.connection().prepareStatement(
                    "INSERT INTO query_history(sql_text,executed_at,duration_ms,status) VALUES ('select 1', '2026-10-14T06:00:00Z', 1, 'SUCCESS')")) {
                for (int i = 0; i < 5000; i++) insert.addBatch(); insert.executeBatch();
            }
            QueryHistoryRepository repository = new QueryHistoryRepository(database);
            add(repository, "select 2", "2026-10-14T07:00:00Z", "SUCCESS", "QUERY");
            assertEquals(5000L, search(repository, "ALL").get("total")); assertNull(repository.detail(1));
            assertNotNull(repository.detail(5001));
        }
    }

    @Test void classifiesLargeLegacyBacklogInBatchesAndSupportsStatusSortAndDelete() throws Exception {
        try (AppDatabase database = new AppDatabase(directory)) {
            database.connection().setAutoCommit(false);
            try (PreparedStatement insert = database.connection().prepareStatement(
                    "INSERT INTO query_history(profile_id,catalog_name,sql_text,executed_at,duration_ms,status,error_message) VALUES (?, ?, ?, ?, ?, ?, ?)")) {
                for (int i = 0; i < 600; i++) {
                    insert.setString(1, profileId.toString());
                    insert.setString(2, i == 599 ? "billing_db" : "orders");
                    insert.setString(3, i % 2 == 0 ? "select " + i : "update t set n=" + i);
                    insert.setString(4, "2026-10-14T06:00:00.000000000Z");
                    insert.setLong(5, i == 0 ? 9500L : 10L);
                    insert.setString(6, i == 0 ? "CANCELLED" : (i == 1 ? "FAILED" : "SUCCESS"));
                    insert.setString(7, i == 1 ? "ORA-01031 insufficient privileges" : null);
                    insert.addBatch();
                }
                insert.executeBatch();
                database.connection().commit();
            } finally {
                database.connection().setAutoCommit(true);
            }
            QueryHistoryRepository repository = new QueryHistoryRepository(database);
            repository.classifyLegacy(id -> new MySqlDialect());
            // Second call returns immediately via in-memory flag.
            repository.classifyLegacy(id -> { throw new AssertionError("should not re-run"); });
            assertEquals(300L, search(repository, "QUERY").get("total"));
            assertEquals(300L, search(repository, "DATA_CHANGE").get("total"));
            assertEquals(1L, repository.search("", "ALL", "CANCELLED", null, null, "", "", "", "executedAt", "desc", 1, 50).get("total"));
            assertEquals(1L, repository.search("update 599", "ALL", "ALL", null, null, "", "", "", "executedAt", "desc", 1, 50).get("total"));
            assertEquals(0L, repository.search("ORA-01031", "ALL", "ALL", null, null, "", "", "", "executedAt", "desc", 1, 50).get("total"));
            assertEquals(0L, repository.search("billing_db", "ALL", "ALL", null, null, "", "", "", "executedAt", "desc", 1, 50).get("total"));
            Map<String, Object> slowest = items(repository.search("", "ALL", "ALL", null, null, "", "", "", "durationMs", "desc", 1, 50)).get(0);
            assertEquals(9500L, slowest.get("durationMs"));
            assertTrue(repository.delete(Long.parseLong((String) slowest.get("id"))));
            assertEquals(599L, search(repository, "ALL").get("total"));
            assertEquals(599, repository.clear());
            assertEquals(0L, search(repository, "ALL").get("total"));
            assertTrue(repository.filters().isEmpty());
        }
    }
}
