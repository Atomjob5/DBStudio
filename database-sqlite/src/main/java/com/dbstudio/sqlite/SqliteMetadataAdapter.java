package com.dbstudio.sqlite;

import com.dbstudio.spi.ColumnInfo;
import com.dbstudio.spi.CompletionObjectInfo;
import com.dbstudio.spi.DatabaseNamespace;
import com.dbstudio.spi.DatabaseObject;
import com.dbstudio.spi.DatabaseObjectType;
import com.dbstudio.spi.DatabaseSession;
import com.dbstudio.spi.MetadataAdapter;
import com.dbstudio.spi.MetadataPage;
import com.dbstudio.spi.ObjectIndexColumnInfo;
import com.dbstudio.spi.ObjectIndexInfo;
import com.dbstudio.spi.ObjectPartitionInfo;
import com.dbstudio.spi.UniqueKeyInfo;
import java.io.IOException;
import java.io.Writer;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** SQLite 数据字典与 PRAGMA 到统一 SPI 元数据模型的映射。 */
public final class SqliteMetadataAdapter implements MetadataAdapter {
    private static final Pattern TYPE_DIMENSIONS = Pattern.compile("\\(\\s*(\\d+)(?:\\s*,\\s*(\\d+))?\\s*\\)");

    @Override
    public List<String> listCatalogs(DatabaseSession session) throws SQLException {
        List<String> catalogs = new ArrayList<String>();
        for (String name : allDatabaseNames(session)) {
            if (!"temp".equalsIgnoreCase(name)) {
                catalogs.add(name);
            }
        }
        Collections.sort(catalogs, new Comparator<String>() {
            @Override
            public int compare(String left, String right) {
                if ("main".equalsIgnoreCase(left) && !"main".equalsIgnoreCase(right)) return -1;
                if (!"main".equalsIgnoreCase(left) && "main".equalsIgnoreCase(right)) return 1;
                return left.compareToIgnoreCase(right);
            }
        });
        return Collections.unmodifiableList(catalogs);
    }

    @Override
    public List<DatabaseNamespace> listNamespaces(DatabaseSession session) throws SQLException {
        List<DatabaseNamespace> namespaces = new ArrayList<DatabaseNamespace>();
        for (String catalog : listCatalogs(session)) {
            namespaces.add(DatabaseNamespace.catalog(catalog, "main".equalsIgnoreCase(catalog), false));
        }
        return Collections.unmodifiableList(namespaces);
    }

    @Override
    public List<DatabaseNamespace> listCompletionNamespaces(DatabaseSession session) throws SQLException {
        List<DatabaseNamespace> namespaces = new ArrayList<DatabaseNamespace>();
        for (String name : allDatabaseNames(session)) {
            if (!"temp".equalsIgnoreCase(name)) {
                namespaces.add(DatabaseNamespace.catalog(name, "main".equalsIgnoreCase(name), false));
            }
        }
        namespaces.add(DatabaseNamespace.catalog("temp", false, true));
        return Collections.unmodifiableList(namespaces);
    }

    @Override
    public List<DatabaseObject> listObjects(DatabaseSession session, String catalog, DatabaseObjectType type)
            throws SQLException {
        String db = resolveDatabase(session, catalog, "");
        String master = masterTable(db);
        switch (type) {
            case TABLE:
                return querySimpleObjects(session, db, DatabaseObjectType.TABLE,
                        "SELECT name FROM " + master
                                + " WHERE type = 'table' AND name NOT LIKE 'sqlite\\_%' ESCAPE '\\' "
                                + "ORDER BY name COLLATE NOCASE");
            case VIEW:
                return querySimpleObjects(session, db, DatabaseObjectType.VIEW,
                        "SELECT name FROM " + master + " WHERE type = 'view' ORDER BY name COLLATE NOCASE");
            case INDEX:
                return queryTableAttachedObjects(session, db, DatabaseObjectType.INDEX,
                        "SELECT name, tbl_name FROM " + master
                                + " WHERE type = 'index' AND sql IS NOT NULL "
                                + "ORDER BY tbl_name COLLATE NOCASE, name COLLATE NOCASE");
            case TRIGGER:
                return queryTableAttachedObjects(session, db, DatabaseObjectType.TRIGGER,
                        "SELECT name, tbl_name FROM " + master
                                + " WHERE type = 'trigger' ORDER BY name COLLATE NOCASE");
            default:
                return Collections.emptyList();
        }
    }

    @Override
    public List<CompletionObjectInfo> listCompletionObjects(DatabaseSession session,
                                                            List<DatabaseNamespace> namespaces,
                                                            Set<DatabaseObjectType> types) throws SQLException {
        return listCompletionObjects(session, namespaces, types, CompletionLoadListener.NONE);
    }

    @Override
    public List<CompletionObjectInfo> listCompletionObjects(DatabaseSession session,
                                                            List<DatabaseNamespace> namespaces,
                                                            Set<DatabaseObjectType> types,
                                                            CompletionLoadListener listener) throws SQLException {
        List<CompletionObjectInfo> result = new ArrayList<CompletionObjectInfo>();
        Set<String> seen = new LinkedHashSet<String>();
        for (DatabaseNamespace namespace : namespaces) {
            String rawDb = namespace.catalog().isEmpty() ? namespace.schema() : namespace.catalog();
            if (rawDb.isEmpty()) rawDb = "main";
            if (!seen.add(rawDb.toLowerCase(Locale.ROOT))) continue;
            String db = resolveDatabase(session, rawDb, "");
            if (types.contains(DatabaseObjectType.TABLE)) {
                for (DatabaseObject table : listObjects(session, db, DatabaseObjectType.TABLE)) {
                    List<ColumnInfo> cols = listCompletionColumns(session, db, "", table.name());
                    result.add(new CompletionObjectInfo(table, cols));
                }
            }
            if (types.contains(DatabaseObjectType.VIEW)) {
                for (DatabaseObject view : listObjects(session, db, DatabaseObjectType.VIEW)) {
                    List<ColumnInfo> cols = listCompletionColumns(session, db, "", view.name());
                    result.add(new CompletionObjectInfo(view, cols));
                }
            }
        }
        return Collections.unmodifiableList(result);
    }

    @Override
    public List<ColumnInfo> listColumns(DatabaseSession session, String catalog, String schema, String objectName)
            throws SQLException {
        return readColumns(session, catalog, schema, objectName, false).columns;
    }

    @Override
    public List<ColumnInfo> listCompletionColumns(DatabaseSession session, String catalog, String schema,
                                                  String objectName) throws SQLException {
        return readColumns(session, catalog, schema, objectName, true).columns;
    }

    @Override
    public MetadataPage<ColumnInfo> listImplicitInsertColumns(DatabaseSession session, String catalog,
                                                              String schema, String objectName) throws SQLException {
        ColumnScan scan = readColumns(session, catalog, schema, objectName, false);
        if (scan.hasHiddenOrGenerated) {
            return new MetadataPage<ColumnInfo>(Collections.<ColumnInfo>emptyList(), "", false,
                    "表包含隐藏列或生成列，请在 INSERT 中补充字段列表");
        }
        if (scan.columns.isEmpty()) {
            return MetadataAdapter.super.listImplicitInsertColumns(session, catalog, schema, objectName);
        }
        return new MetadataPage<ColumnInfo>(scan.columns, "", true, "");
    }

    @Override
    public boolean isBaseTable(DatabaseSession session, String catalog, String schema, String objectName)
            throws SQLException {
        if (objectName == null || objectName.trim().isEmpty()) return false;
        String db = resolveDatabase(session, catalog, schema);
        try (PreparedStatement statement = session.jdbcConnection().prepareStatement(
                "SELECT 1 FROM " + masterTable(db) + " WHERE type = 'table' AND lower(name) = lower(?)")) {
            statement.setString(1, objectName);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next();
            }
        }
    }

    @Override
    public DatabaseObject findObject(DatabaseSession session, String catalog, String schema, String objectName)
            throws SQLException {
        if (objectName == null || objectName.trim().isEmpty()) return null;
        String db = resolveDatabase(session, catalog, schema);
        try (PreparedStatement statement = session.jdbcConnection().prepareStatement(
                "SELECT name, type FROM " + masterTable(db)
                        + " WHERE type IN ('table', 'view') AND lower(name) = lower(?)")) {
            statement.setString(1, objectName);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                DatabaseObjectType type = "view".equalsIgnoreCase(rows.getString(2))
                        ? DatabaseObjectType.VIEW : DatabaseObjectType.TABLE;
                return new DatabaseObject(type, db, "", rows.getString(1), "",
                        Collections.<String, String>emptyMap());
            }
        }
    }

    @Override
    public List<ObjectIndexInfo> listIndexes(DatabaseSession session, String catalog, String schema,
                                             String objectName) throws SQLException {
        String db = resolveDatabase(session, catalog, schema);
        String exactName = resolveObjectName(session, db, objectName);
        List<RawIndex> rawIndexes = readIndexList(session, db, exactName);
        List<ObjectIndexInfo> result = new ArrayList<ObjectIndexInfo>();
        boolean hasPrimaryIndex = false;
        for (RawIndex raw : rawIndexes) {
            boolean primary = "pk".equalsIgnoreCase(raw.origin);
            if (primary) hasPrimaryIndex = true;
            List<ObjectIndexColumnInfo> keyColumns = readIndexColumns(session, db, raw.name, false);
            String kind = primary ? "PRIMARY KEY" : raw.partial ? "PARTIAL" : "BTREE";
            result.add(new ObjectIndexInfo(raw.name, primary, raw.unique, kind, "VALID", true, false, "",
                    keyColumns));
        }
        if (!hasPrimaryIndex) {
            TreeMap<Integer, String> pkColumns = readPrimaryKeyColumns(session, db, exactName);
            if (!pkColumns.isEmpty()) {
                List<ObjectIndexColumnInfo> columns = new ArrayList<ObjectIndexColumnInfo>();
                int ordinal = 1;
                for (String column : pkColumns.values()) {
                    columns.add(new ObjectIndexColumnInfo(column, "", "ASC", ordinal++));
                }
                result.add(0, new ObjectIndexInfo("PRIMARY", true, true, "INTEGER PRIMARY KEY",
                        "VALID", true, false, "", columns));
            }
        }
        return Collections.unmodifiableList(result);
    }

    @Override
    public MetadataPage<ObjectPartitionInfo> listPartitions(DatabaseSession session, String catalog, String schema,
                                                            String objectName, String pageToken, int pageSize)
            throws SQLException {
        return new MetadataPage<ObjectPartitionInfo>(Collections.<ObjectPartitionInfo>emptyList(), "", false,
                "SQLite 不支持表分区");
    }

    @Override
    public MetadataPage<ObjectPartitionInfo> listSubpartitions(DatabaseSession session, String catalog,
                                                               String schema, String objectName,
                                                               String parentPartition, String pageToken,
                                                               int pageSize) throws SQLException {
        return new MetadataPage<ObjectPartitionInfo>(Collections.<ObjectPartitionInfo>emptyList(), "", false,
                "SQLite 不支持表分区");
    }

    @Override
    public List<UniqueKeyInfo> listUniqueKeys(DatabaseSession session, String catalog, String schema,
                                              String objectName) throws SQLException {
        String db = resolveDatabase(session, catalog, schema);
        String exactName = resolveObjectName(session, db, objectName);
        List<UniqueKeyInfo> keys = new ArrayList<UniqueKeyInfo>();
        TreeMap<Integer, String> pkColumns = readPrimaryKeyColumns(session, db, exactName);
        if (!pkColumns.isEmpty()) {
            keys.add(new UniqueKeyInfo("PRIMARY", true, new ArrayList<String>(pkColumns.values())));
        }
        for (RawIndex raw : readIndexList(session, db, exactName)) {
            if (!raw.unique || "pk".equalsIgnoreCase(raw.origin) || raw.partial) continue;
            List<ObjectIndexColumnInfo> columns = readIndexColumns(session, db, raw.name, true);
            if (columns.isEmpty()) continue;
            List<String> names = new ArrayList<String>(columns.size());
            boolean validPhysicalOnly = true;
            for (ObjectIndexColumnInfo column : columns) {
                if (column.name().isEmpty()) {
                    validPhysicalOnly = false;
                    break;
                }
                names.add(column.name());
            }
            if (validPhysicalOnly) {
                keys.add(new UniqueKeyInfo(raw.name, false, names));
            }
        }
        return Collections.unmodifiableList(keys);
    }

    @Override
    public String definition(DatabaseSession session, DatabaseObject object) throws SQLException {
        String db = resolveDatabase(session, object.catalog(), object.schema());
        String sqliteType = masterType(object.type());
        try (PreparedStatement statement = session.jdbcConnection().prepareStatement(
                "SELECT sql FROM " + masterTable(db) + " WHERE type = ? AND lower(name) = lower(?)")) {
            statement.setString(1, sqliteType);
            statement.setString(2, object.name());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return "";
                String sql = rows.getString(1);
                return sql == null ? "" : sql;
            }
        }
    }

    @Override
    public void writeRebuildDdl(DatabaseSession session, DatabaseObject object, Writer writer)
            throws SQLException, IOException {
        String base = definition(session, object);
        if (base == null || base.trim().isEmpty()) return;
        writer.write(ensureSemicolon(base));
        if (object.type() != DatabaseObjectType.TABLE) return;
        String db = resolveDatabase(session, object.catalog(), object.schema());
        String master = masterTable(db);
        writeRelatedDdl(session, master, "index", object.name(), writer);
        writeRelatedDdl(session, master, "trigger", object.name(), writer);
    }

    private void writeRelatedDdl(DatabaseSession session, String master, String type, String tableName,
                                 Writer writer) throws SQLException, IOException {
        try (PreparedStatement statement = session.jdbcConnection().prepareStatement(
                "SELECT sql FROM " + master + " WHERE type = ? AND lower(tbl_name) = lower(?) "
                        + "AND sql IS NOT NULL ORDER BY name COLLATE NOCASE")) {
            statement.setString(1, type);
            statement.setString(2, tableName);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    String sql = rows.getString(1);
                    if (sql != null && !sql.trim().isEmpty()) {
                        writer.write("\n\n");
                        writer.write(ensureSemicolon(sql));
                    }
                }
            }
        }
    }

    private static String ensureSemicolon(String sql) {
        String trimmed = sql.trim();
        return trimmed.endsWith(";") ? trimmed : trimmed + ";";
    }

    private static String masterType(DatabaseObjectType type) throws SQLException {
        switch (type) {
            case TABLE: return "table";
            case VIEW: return "view";
            case INDEX: return "index";
            case TRIGGER: return "trigger";
            default: throw new SQLException("不支持查看 " + type.displayName() + " 的定义");
        }
    }

    private List<DatabaseObject> querySimpleObjects(DatabaseSession session, String db,
                                                    DatabaseObjectType type, String sql) throws SQLException {
        List<DatabaseObject> objects = new ArrayList<DatabaseObject>();
        try (Statement statement = session.jdbcConnection().createStatement();
             ResultSet rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                objects.add(new DatabaseObject(type, db, "", rows.getString(1), "",
                        Collections.<String, String>emptyMap()));
            }
        }
        return Collections.unmodifiableList(objects);
    }

    private List<DatabaseObject> queryTableAttachedObjects(DatabaseSession session, String db,
                                                           DatabaseObjectType type, String sql) throws SQLException {
        List<DatabaseObject> objects = new ArrayList<DatabaseObject>();
        try (Statement statement = session.jdbcConnection().createStatement();
             ResultSet rows = statement.executeQuery(sql)) {
            while (rows.next()) {
                objects.add(new DatabaseObject(type, db, "", rows.getString(1), "",
                        Collections.singletonMap("table", value(rows.getString(2)))));
            }
        }
        return Collections.unmodifiableList(objects);
    }

    private ColumnScan readColumns(DatabaseSession session, String catalog, String schema,
                                   String objectName, boolean exactCompletionType) throws SQLException {
        String db = resolveDatabase(session, catalog, schema);
        String exactName = resolveObjectName(session, db, objectName);
        String tableSql = readTableSql(session, db, exactName);
        List<RawColumn> rawColumns = new ArrayList<RawColumn>();
        boolean hasHiddenOrGenerated = false;
        int pkCount = 0;
        try (Statement statement = session.jdbcConnection().createStatement();
             ResultSet rows = statement.executeQuery(
                     "PRAGMA " + quote(db) + ".table_xinfo(" + quote(exactName) + ")")) {
            while (rows.next()) {
                int hidden = rows.getInt("hidden");
                if (hidden != 0) hasHiddenOrGenerated = true;
                if (hidden == 1) continue;
                String name = rows.getString("name");
                String declaredType = value(rows.getString("type")).trim();
                boolean notNull = rows.getInt("notnull") != 0;
                String defaultValue = rows.getString("dflt_value");
                int pk = rows.getInt("pk");
                if (pk > 0) pkCount++;
                rawColumns.add(new RawColumn(name, declaredType, notNull, defaultValue, pk, hidden == 2 || hidden == 3));
            }
        }
        List<ColumnInfo> columns = new ArrayList<ColumnInfo>(rawColumns.size());
        boolean tableHasAutoIncrement = pkCount == 1 && hasAutoIncrementKeyword(tableSql);
        int ordinal = 1;
        for (RawColumn raw : rawColumns) {
            TypeDescriptor descriptor = parseType(raw.declaredType);
            boolean primaryKey = raw.pk > 0;
            boolean integerPk = primaryKey && pkCount == 1 && "INTEGER".equalsIgnoreCase(descriptor.baseType);
            boolean autoIncrement = integerPk && tableHasAutoIncrement;
            boolean nullable = !raw.notNull && !integerPk;
            String typeName = exactCompletionType
                    ? (raw.declaredType.isEmpty() ? "" : raw.declaredType)
                    : (descriptor.baseType.isEmpty() ? raw.declaredType : descriptor.baseType);
            columns.add(new ColumnInfo(
                    raw.name,
                    typeName,
                    descriptor.size,
                    descriptor.scale,
                    nullable,
                    raw.defaultValue,
                    primaryKey,
                    ordinal++,
                    "",
                    autoIncrement,
                    raw.generated));
        }
        return new ColumnScan(Collections.unmodifiableList(columns), hasHiddenOrGenerated);
    }

    private String readTableSql(DatabaseSession session, String db, String objectName) throws SQLException {
        try (PreparedStatement statement = session.jdbcConnection().prepareStatement(
                "SELECT sql FROM " + masterTable(db)
                        + " WHERE type = 'table' AND lower(name) = lower(?)")) {
            statement.setString(1, objectName);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getString(1) : null;
            }
        }
    }

    private TreeMap<Integer, String> readPrimaryKeyColumns(DatabaseSession session, String db, String objectName)
            throws SQLException {
        TreeMap<Integer, String> pk = new TreeMap<Integer, String>();
        try (Statement statement = session.jdbcConnection().createStatement();
             ResultSet rows = statement.executeQuery(
                     "PRAGMA " + quote(db) + ".table_xinfo(" + quote(objectName) + ")")) {
            while (rows.next()) {
                int hidden = rows.getInt("hidden");
                int order = rows.getInt("pk");
                if (hidden != 1 && order > 0) {
                    pk.put(order, rows.getString("name"));
                }
            }
        }
        return pk;
    }

    private List<RawIndex> readIndexList(DatabaseSession session, String db, String tableName) throws SQLException {
        List<RawIndex> indexes = new ArrayList<RawIndex>();
        try (Statement statement = session.jdbcConnection().createStatement();
             ResultSet rows = statement.executeQuery(
                     "PRAGMA " + quote(db) + ".index_list(" + quote(tableName) + ")")) {
            while (rows.next()) {
                indexes.add(new RawIndex(
                        rows.getString("name"),
                        rows.getInt("unique") != 0,
                        value(rows.getString("origin")),
                        rows.getInt("partial") != 0));
            }
        }
        return indexes;
    }

    private List<ObjectIndexColumnInfo> readIndexColumns(DatabaseSession session, String db, String indexName,
                                                         boolean excludeExpressionColumns) throws SQLException {
        List<ObjectIndexColumnInfo> columns = new ArrayList<ObjectIndexColumnInfo>();
        try (Statement statement = session.jdbcConnection().createStatement();
             ResultSet rows = statement.executeQuery(
                     "PRAGMA " + quote(db) + ".index_xinfo(" + quote(indexName) + ")")) {
            while (rows.next()) {
                if (rows.getInt("key") == 0) continue;
                int cid = rows.getInt("cid");
                int seqno = rows.getInt("seqno");
                String name = rows.getString("name");
                boolean desc = rows.getInt("desc") != 0;
                String direction = desc ? "DESC" : "ASC";
                if (cid == -2 || name == null) {
                    if (excludeExpressionColumns) return Collections.emptyList();
                    columns.add(new ObjectIndexColumnInfo("", "<expr>", direction, seqno + 1));
                } else {
                    columns.add(new ObjectIndexColumnInfo(name, "", direction, seqno + 1));
                }
            }
        }
        return columns;
    }

    private List<String> allDatabaseNames(DatabaseSession session) throws SQLException {
        List<String> names = new ArrayList<String>();
        try (Statement statement = session.jdbcConnection().createStatement();
             ResultSet rows = statement.executeQuery("PRAGMA database_list")) {
            while (rows.next()) {
                String name = rows.getString("name");
                if (name != null && !name.trim().isEmpty()) {
                    names.add(name);
                }
            }
        }
        return names;
    }

    private String resolveDatabase(DatabaseSession session, String catalog, String schema) throws SQLException {
        String candidate = schema != null && !schema.trim().isEmpty() ? schema.trim()
                : catalog != null && !catalog.trim().isEmpty() ? catalog.trim() : session.currentCatalog();
        if (candidate == null || candidate.trim().isEmpty()) {
            candidate = "main";
        }
        if ("temp".equalsIgnoreCase(candidate)) {
            return "temp";
        }
        for (String available : allDatabaseNames(session)) {
            if (available.equalsIgnoreCase(candidate)) {
                return available;
            }
        }
        throw new SQLException("未找到 SQLite 数据库：" + candidate);
    }

    private String resolveObjectName(DatabaseSession session, String db, String objectName) throws SQLException {
        if (objectName == null || objectName.trim().isEmpty()) return "";
        try (PreparedStatement statement = session.jdbcConnection().prepareStatement(
                "SELECT name FROM " + masterTable(db)
                        + " WHERE type IN ('table', 'view') AND lower(name) = lower(?)")) {
            statement.setString(1, objectName);
            try (ResultSet rows = statement.executeQuery()) {
                if (rows.next()) return rows.getString(1);
            }
        }
        return objectName;
    }

    private static String masterTable(String db) {
        return "temp".equalsIgnoreCase(db) ? "sqlite_temp_master" : quote(db) + ".sqlite_master";
    }

    static String quote(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    private static String value(String value) {
        return value == null ? "" : value;
    }

    private static boolean hasAutoIncrementKeyword(String tableSql) {
        if (tableSql == null || tableSql.trim().isEmpty()) return false;
        StringBuilder unquoted = new StringBuilder(tableSql.length());
        for (int index = 0; index < tableSql.length(); index++) {
            char current = tableSql.charAt(index);
            char next = index + 1 < tableSql.length() ? tableSql.charAt(index + 1) : '\0';
            if (current == '-' && next == '-') {
                while (index < tableSql.length() && tableSql.charAt(index) != '\r'
                        && tableSql.charAt(index) != '\n') index++;
                continue;
            }
            if (current == '/' && next == '*') {
                int close = tableSql.indexOf("*/", index + 2);
                index = close < 0 ? tableSql.length() : close + 1;
                continue;
            }
            if (current == '\'' || current == '"' || current == '`') {
                index++;
                while (index < tableSql.length()) {
                    if (tableSql.charAt(index) == current) {
                        if (index + 1 < tableSql.length() && tableSql.charAt(index + 1) == current) {
                            index += 2;
                            continue;
                        }
                        break;
                    }
                    index++;
                }
                unquoted.append(' ');
                continue;
            }
            if (current == '[') {
                int close = tableSql.indexOf(']', index + 1);
                index = close < 0 ? tableSql.length() : close;
                unquoted.append(' ');
                continue;
            }
            unquoted.append(current);
        }
        return Pattern.compile("(?i)\\bAUTOINCREMENT\\b").matcher(unquoted.toString()).find();
    }

    private static TypeDescriptor parseType(String declaredType) {
        if (declaredType == null || declaredType.trim().isEmpty()) {
            return new TypeDescriptor("", 0, 0);
        }
        String trimmed = declaredType.trim();
        Matcher matcher = TYPE_DIMENSIONS.matcher(trimmed);
        if (!matcher.find()) {
            return new TypeDescriptor(trimmed, 0, 0);
        }
        String base = trimmed.substring(0, matcher.start()).trim();
        int size = parseIntSafe(matcher.group(1), 0);
        int scale = matcher.group(2) == null ? 0 : parseIntSafe(matcher.group(2), 0);
        return new TypeDescriptor(base, size, scale);
    }

    private static int parseIntSafe(String raw, int fallback) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static final class TypeDescriptor {
        private final String baseType;
        private final int size;
        private final int scale;

        private TypeDescriptor(String baseType, int size, int scale) {
            this.baseType = baseType;
            this.size = size;
            this.scale = scale;
        }
    }

    private static final class RawColumn {
        private final String name;
        private final String declaredType;
        private final boolean notNull;
        private final String defaultValue;
        private final int pk;
        private final boolean generated;

        private RawColumn(String name, String declaredType, boolean notNull, String defaultValue,
                          int pk, boolean generated) {
            this.name = name;
            this.declaredType = declaredType;
            this.notNull = notNull;
            this.defaultValue = defaultValue;
            this.pk = pk;
            this.generated = generated;
        }
    }

    private static final class ColumnScan {
        private final List<ColumnInfo> columns;
        private final boolean hasHiddenOrGenerated;

        private ColumnScan(List<ColumnInfo> columns, boolean hasHiddenOrGenerated) {
            this.columns = columns;
            this.hasHiddenOrGenerated = hasHiddenOrGenerated;
        }
    }

    private static final class RawIndex {
        private final String name;
        private final boolean unique;
        private final String origin;
        private final boolean partial;

        private RawIndex(String name, boolean unique, String origin, boolean partial) {
            this.name = name;
            this.unique = unique;
            this.origin = origin;
            this.partial = partial;
        }
    }
}
