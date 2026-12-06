package com.dbstudio.desktop.persistence;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import com.dbstudio.spi.SqlDialect;
import com.dbstudio.desktop.query.HistorySqlSupport;
import com.dbstudio.desktop.logging.SqlLogSupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 查询历史仓库；SQL 正文仅用于用户历史记录，日志只输出指纹和执行结果统计。 */
public final class QueryHistoryRepository {
    private static final Logger LOG = LoggerFactory.getLogger(QueryHistoryRepository.class);
    private static final java.time.format.DateTimeFormatter STORAGE_TIME =
            new java.time.format.DateTimeFormatterBuilder().appendInstant(9).toFormatter();
    private static final int LEGACY_CLASSIFY_BATCH_SIZE = 250;
    private static final int MAX_KEYWORD_TOKENS = 8;
    private final Connection connection;
    private final AtomicBoolean legacyClassified = new AtomicBoolean(false);
    private volatile List<Map<String, Object>> cachedFilters;
    public QueryHistoryRepository(AppDatabase database) { this.connection = database.connection(); }

    public synchronized void add(QueryHistoryEntry entry) throws SQLException { add(entry, Collections.<String, String>emptyMap()); }

    private static final String[] CONTEXT_COLUMNS = { "system_id", "system_name", "environment_id", "environment_name",
            "profile_name", "provider_id", "schema_name", "categories", "context_source" };
    private static final String[] CONTEXT_KEYS = { "systemId", "systemName", "environmentId", "environmentName",
            "profileName", "providerId", "schema", "categories", "contextSource" };

    public synchronized void add(QueryHistoryEntry entry, Map<String, String> context) throws SQLException {
        String sql = "INSERT INTO query_history(profile_id, catalog_name, sql_text, executed_at, "
                + "duration_ms, status, row_count, error_message, " + String.join(",", CONTEXT_COLUMNS)
                + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, entry.profileId() == null ? null : entry.profileId().toString());
            statement.setString(2, entry.catalog());
            statement.setString(3, entry.sql());
            statement.setString(4, storageTime(entry.executedAt()));
            statement.setLong(5, entry.durationMs());
            statement.setString(6, entry.status());
            statement.setLong(7, entry.rowCount());
            statement.setString(8, entry.errorMessage());
            for (int i = 0; i < CONTEXT_KEYS.length; i++) {
                String fallback = "contextSource".equals(CONTEXT_KEYS[i]) ? "unknown"
                        : "categories".equals(CONTEXT_KEYS[i]) ? "OTHER" : null;
                statement.setString(9 + i, context.getOrDefault(CONTEXT_KEYS[i], fallback));
            }
            statement.executeUpdate();
        }
        trim(5_000);
        cachedFilters = null;
        LOG.debug("写入查询历史 profile={} status={} rows={} sqlFingerprint={}", entry.profileId(),
                entry.status(), entry.rowCount(), SqlLogSupport.fingerprint(entry.sql()));
    }

    public synchronized List<QueryHistoryEntry> recent(int limit) throws SQLException {
        List<QueryHistoryEntry> entries = new ArrayList<QueryHistoryEntry>();
        String sql = "SELECT profile_id, catalog_name, sql_text, executed_at, duration_ms, status, "
                + "row_count, error_message FROM query_history ORDER BY id DESC LIMIT ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setInt(1, Math.max(1, limit));
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    String profileId = resultSet.getString("profile_id");
                    entries.add(new QueryHistoryEntry(profileId == null ? null : UUID.fromString(profileId),
                            resultSet.getString("catalog_name"), resultSet.getString("sql_text"),
                            Instant.parse(resultSet.getString("executed_at")), resultSet.getLong("duration_ms"),
                            resultSet.getString("status"), resultSet.getLong("row_count"),
                            resultSet.getString("error_message")));
                }
            }
        }
        return entries;
    }

    /** Classify legacy rows once in transactional batches, without pretending to recover previously discarded statements. */
    public void classifyLegacy(Function<String, SqlDialect> dialects) throws SQLException {
        if (legacyClassified.get()) return;
        synchronized (this) {
            if (legacyClassified.get()) return;
            while (true) {
                List<Map<String, Object>> batch = new ArrayList<Map<String, Object>>();
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT id, sql_text, provider_id FROM query_history WHERE categories IS NULL ORDER BY id ASC LIMIT ?")) {
                    statement.setInt(1, LEGACY_CLASSIFY_BATCH_SIZE);
                    try (ResultSet rs = statement.executeQuery()) {
                        while (rs.next()) {
                            Map<String, Object> row = new LinkedHashMap<String, Object>();
                            row.put("id", rs.getLong(1));
                            row.put("sql", rs.getString(2));
                            row.put("provider", rs.getString(3));
                            batch.add(row);
                        }
                    }
                }
                if (batch.isEmpty()) break;
                boolean previousAutoCommit = connection.getAutoCommit();
                connection.setAutoCommit(false);
                try (PreparedStatement update = connection.prepareStatement("UPDATE query_history SET categories=? WHERE id=?")) {
                    for (Map<String, Object> row : batch) {
                        String categories = "OTHER";
                        try {
                            categories = HistorySqlSupport.categories(dialects.apply((String) row.get("provider"))
                                    .split((String) row.get("sql")));
                        } catch (RuntimeException ignored) { /* Unknown dialects stay searchable under All. */ }
                        update.setString(1, categories);
                        update.setLong(2, (Long) row.get("id"));
                        update.addBatch();
                    }
                    update.executeBatch();
                    connection.commit();
                } catch (SQLException | RuntimeException exception) {
                    try { connection.rollback(); } catch (SQLException ignored) { }
                    throw exception;
                } finally {
                    connection.setAutoCommit(previousAutoCommit);
                }
            }
            legacyClassified.set(true);
        }
    }

    public synchronized Map<String, Object> search(String keyword, String category, Instant from, Instant to,
            String systemId, String environmentId, String profileId, int page, int pageSize) throws SQLException {
        return search(keyword, category, "ALL", from, to, systemId, environmentId, profileId, "executedAt", "desc", page, pageSize);
    }

    public synchronized Map<String, Object> search(String keyword, String category, String status, Instant from, Instant to,
            String systemId, String environmentId, String profileId, String sortBy, String sortDir, int page, int pageSize) throws SQLException {
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> values = new ArrayList<Object>();
        if (keyword != null && !keyword.trim().isEmpty()) {
            for (String token : parseKeywordTokens(keyword)) {
                where.append(" AND instr(lower(sql_text), ?) > 0");
                values.add(token.toLowerCase(java.util.Locale.ROOT));
            }
        }
        if (status != null && !status.isEmpty() && !"ALL".equals(status)) {
            where.append(" AND status=?"); values.add(status);
        }
        if ("FAILED".equals(category)) where.append(" AND status='FAILED'");
        else if (category != null && !"ALL".equals(category)) {
            where.append(" AND instr(',' || categories || ',', ?) > 0"); values.add("," + category + ",");
        }
        if (from != null) { where.append(" AND executed_at >= ?"); values.add(storageTime(from)); }
        if (to != null) { where.append(" AND executed_at < ?"); values.add(storageTime(to)); }
        filter(where, values, "system_id", systemId);
        filter(where, values, "environment_id", environmentId);
        filter(where, values, "profile_id", profileId);
        String direction = "asc".equalsIgnoreCase(sortDir) ? "ASC" : "DESC";
        String orderClause = "durationMs".equals(sortBy)
                ? " ORDER BY duration_ms " + direction + ", id DESC"
                : " ORDER BY id " + direction;
        List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
        long total = -1L;
        // Single-pass query with COUNT(*) OVER() avoids scanning full sql_text twice.
        String columns = "id, profile_id, catalog_name, executed_at, duration_ms, status, row_count, "
                + String.join(",", CONTEXT_COLUMNS) + ", substr(sql_text, 1, 240) AS sql_preview, COUNT(*) OVER() AS total_count";
        try (PreparedStatement statement = connection.prepareStatement("SELECT " + columns + " FROM query_history"
                + where + orderClause + " LIMIT ? OFFSET ?")) {
            bind(statement, values);
            statement.setInt(values.size() + 1, pageSize);
            statement.setLong(values.size() + 2, (long) (page - 1) * pageSize);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    if (total < 0) total = rs.getLong("total_count");
                    items.add(payload(rs, false));
                }
            }
        }
        if (total < 0) {
            if (page > 1) {
                try (PreparedStatement count = connection.prepareStatement("SELECT COUNT(*) FROM query_history" + where)) {
                    bind(count, values);
                    try (ResultSet rs = count.executeQuery()) { total = rs.next() ? rs.getLong(1) : 0; }
                }
            } else {
                total = 0;
            }
        }
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("items", items); result.put("total", total); return result;
    }

    /** Splits keyword by whitespace while keeping double-quoted phrases intact (up to 8 unique tokens). */
    static List<String> parseKeywordTokens(String keyword) {
        List<String> tokens = new ArrayList<String>();
        if (keyword == null) return tokens;
        java.util.Set<String> seen = new java.util.HashSet<String>();
        int len = keyword.length();
        int i = 0;
        while (i < len && tokens.size() < MAX_KEYWORD_TOKENS) {
            while (i < len && Character.isWhitespace(keyword.charAt(i))) i++;
            if (i >= len) break;
            String token;
            if (keyword.charAt(i) == '"') {
                int end = keyword.indexOf('"', i + 1);
                if (end > i + 1) {
                    token = keyword.substring(i + 1, end);
                    i = end + 1;
                } else {
                    // Unclosed quote: treat remaining non-whitespace text as a literal token.
                    int start = i + 1;
                    int next = start;
                    while (next < len && !Character.isWhitespace(keyword.charAt(next))) next++;
                    token = keyword.substring(start, next);
                    i = next;
                }
            } else {
                int start = i;
                while (i < len && !Character.isWhitespace(keyword.charAt(i))) i++;
                token = keyword.substring(start, i);
            }
            if (!token.isEmpty() && seen.add(token.toLowerCase(java.util.Locale.ROOT))) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private static void filter(StringBuilder where, List<Object> values, String column, String value) {
        if (value == null || value.isEmpty()) return;
        if ("__unknown__".equals(value)) where.append(" AND (" + column + " IS NULL OR " + column + "='')");
        else { where.append(" AND " + column + "=?"); values.add(value); }
    }

    private static void bind(PreparedStatement statement, List<Object> values) throws SQLException {
        for (int i = 0; i < values.size(); i++) statement.setObject(i + 1, values.get(i));
    }

    public synchronized Map<String, Object> detail(long id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT * FROM query_history WHERE id=?")) {
            statement.setLong(1, id);
            try (ResultSet rs = statement.executeQuery()) { return rs.next() ? payload(rs, true) : null; }
        }
    }

    public List<Map<String, Object>> filters() throws SQLException {
        List<Map<String, Object>> cached = cachedFilters;
        if (cached != null) return cached;
        synchronized (this) {
            cached = cachedFilters;
            if (cached != null) return cached;
            List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
            // Return historical paths: the same profile can have belonged to multiple environments.
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT system_id, system_name, environment_id, environment_name, profile_id, profile_name "
                            + "FROM query_history WHERE id IN ("
                            + "SELECT MAX(id) FROM query_history GROUP BY COALESCE(system_id, ''), COALESCE(environment_id, ''), COALESCE(profile_id, '')"
                            + ") ORDER BY id DESC"); ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<String, Object>();
                    row.put("systemId", rs.getString(1)); row.put("systemName", rs.getString(2));
                    row.put("environmentId", rs.getString(3)); row.put("environmentName", rs.getString(4));
                    row.put("profileId", rs.getString(5)); row.put("profileName", rs.getString(6));
                    items.add(row);
                }
            }
            List<Map<String, Object>> immutable = Collections.unmodifiableList(items);
            cachedFilters = immutable;
            return immutable;
        }
    }

    public synchronized boolean delete(long id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("DELETE FROM query_history WHERE id=?")) {
            statement.setLong(1, id);
            boolean deleted = statement.executeUpdate() > 0;
            if (deleted) cachedFilters = null;
            return deleted;
        }
    }

    public synchronized int clear() throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("DELETE FROM query_history")) {
            int deleted = statement.executeUpdate();
            cachedFilters = null;
            return deleted;
        }
    }

    private static Map<String, Object> payload(ResultSet rs, boolean detail) throws SQLException {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("id", String.valueOf(rs.getLong("id"))); result.put("profileId", rs.getString("profile_id"));
        result.put("catalog", rs.getString("catalog_name")); result.put("executedAt", rs.getString("executed_at"));
        result.put("durationMs", rs.getLong("duration_ms")); result.put("status", rs.getString("status"));
        result.put("rowCount", rs.getLong("row_count"));
        for (int i = 0; i < CONTEXT_KEYS.length; i++) result.put(CONTEXT_KEYS[i], rs.getString(CONTEXT_COLUMNS[i]));
        String categories = rs.getString("categories");
        result.put("categories", Arrays.asList((categories == null ? "OTHER" : categories).split(",")));
        if (detail) {
            result.put("sql", rs.getString("sql_text")); result.put("errorMessage", rs.getString("error_message"));
        } else result.put("sqlPreview", rs.getString("sql_preview"));
        return result;
    }

    // Fixed fractional precision makes SQLite text range comparisons exact at date boundaries.
    static String storageTime(Instant instant) {
        return STORAGE_TIME.format(instant);
    }

    private void trim(int limit) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "DELETE FROM query_history WHERE id <= "
                        + "(SELECT id FROM query_history ORDER BY id DESC LIMIT 1 OFFSET ?)")) {
            statement.setInt(1, limit);
            statement.executeUpdate();
        }
    }

    public static final class QueryHistoryEntry {
        private final UUID profileId;
        private final String catalog;
        private final String sql;
        private final Instant executedAt;
        private final long durationMs;
        private final String status;
        private final long rowCount;
        private final String errorMessage;

        public QueryHistoryEntry(UUID profileId, String catalog, String sql, Instant executedAt,
                                 long durationMs, String status, long rowCount, String errorMessage) {
            this.profileId = profileId; this.catalog = catalog; this.sql = sql; this.executedAt = executedAt;
            this.durationMs = durationMs; this.status = status; this.rowCount = rowCount;
            this.errorMessage = errorMessage;
        }
        public UUID profileId() { return profileId; }
        public String catalog() { return catalog; }
        public String sql() { return sql; }
        public Instant executedAt() { return executedAt; }
        public long durationMs() { return durationMs; }
        public String status() { return status; }
        public long rowCount() { return rowCount; }
        public String errorMessage() { return errorMessage; }
    }
}
