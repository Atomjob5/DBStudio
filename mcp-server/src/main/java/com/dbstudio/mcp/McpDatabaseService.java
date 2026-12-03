package com.dbstudio.mcp;

import com.dbstudio.desktop.logging.SqlLogSupport;
import com.dbstudio.desktop.query.QueryRunner;
import com.dbstudio.desktop.security.SecretStoreException;
import com.dbstudio.spi.ColumnInfo;
import com.dbstudio.spi.DatabaseCapabilities;
import com.dbstudio.spi.DatabaseCapability;
import com.dbstudio.spi.DatabaseNamespace;
import com.dbstudio.spi.DatabaseObject;
import com.dbstudio.spi.DatabaseObjectType;
import com.dbstudio.spi.DatabaseProvider;
import com.dbstudio.spi.DatabaseSession;
import com.dbstudio.spi.ExecutionPlan;
import com.dbstudio.spi.ExecutionPlanAdapter;
import com.dbstudio.spi.MetadataAdapter;
import com.dbstudio.spi.MetadataPage;
import com.dbstudio.spi.ObjectIndexColumnInfo;
import com.dbstudio.spi.ObjectIndexInfo;
import com.dbstudio.spi.ObjectPartitionInfo;
import com.dbstudio.spi.SqlDiagnostic;
import com.dbstudio.spi.SqlDialect;
import com.dbstudio.spi.SqlDmlRiskAnalyzer;
import com.dbstudio.spi.SqlStatement;
import com.dbstudio.spi.UniqueKeyInfo;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * MCP 核心数据库与工作台能力服务。
 *
 * <p>提供只读数据库元数据浏览、SQL 方言校验、执行计划分析、只读查询以及工作台编辑器联动。
 * 所有操作均实时校验连接授权白名单并输出脱敏审计日志。</p>
 */
public final class McpDatabaseService {
    private static final Logger AUDIT = LoggerFactory.getLogger("com.dbstudio.mcp.audit");
    private static final int DEFAULT_SEARCH_LIMIT = 50;
    private static final int MAX_SEARCH_LIMIT = 200;
    private static final int MAX_SEARCH_REMARKS_CHARS = 200;

    private final McpConfigService configService;
    private final McpAccessPolicy accessPolicy;
    private final McpJdbcPool jdbcPool;
    private final McpEditorBridge editorBridge;

    public McpDatabaseService(McpConfigService configService, McpAccessPolicy accessPolicy,
                              McpJdbcPool jdbcPool, McpEditorBridge editorBridge) {
        this.configService = configService;
        this.accessPolicy = accessPolicy;
        this.jdbcPool = jdbcPool;
        this.editorBridge = editorBridge;
    }

    public McpConfig currentConfig() throws SQLException {
        return configService.loadConfig();
    }

    public Map<String, Object> listConnections() throws SQLException, SecretStoreException {
        McpConfig config = requireEnabledConfig();
        List<McpAccessPolicy.AuthorizedConnection> allowed = accessPolicy.resolveAllowedProfiles(config);
        List<Map<String, Object>> items = new ArrayList<Map<String, Object>>(allowed.size());
        for (McpAccessPolicy.AuthorizedConnection conn : allowed) {
            items.add(connectionMap(conn));
        }
        AUDIT.info("mcp.tool=list_connections count={}", items.size());
        return map("connections", items, "total", items.size());
    }

    public Map<String, Object> listNamespaces(JsonNode args) throws SQLException, SecretStoreException {
        McpConfig config = requireEnabledConfig();
        String connectionId = requiredText(args, "connectionId");
        McpAccessPolicy.AuthorizedConnection target = accessPolicy.requireAuthorized(config, connectionId);
        List<Map<String, Object>> namespaces = jdbcPool.withSession(target, null, false,
                config.limits().queryTimeoutSeconds(),
                new McpJdbcPool.SessionCallback<List<Map<String, Object>>>() {
                    @Override public List<Map<String, Object>> execute(DatabaseSession session, String ignored)
                            throws SQLException {
                        List<DatabaseNamespace> list = target.provider().metadata().listNamespaces(session);
                        jdbcPool.cacheNamespaces(target, list);
                        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>(list.size());
                        for (DatabaseNamespace ns : list) {
                            result.add(map(
                                    "label", ns.label(),
                                    "kind", ns.kind().name(),
                                    "catalog", ns.catalog(),
                                    "schema", ns.schema(),
                                    "current", ns.current(),
                                    "system", ns.system()));
                        }
                        return result;
                    }
                });
        AUDIT.info("mcp.tool=list_namespaces connectionId={} count={}", connectionId, namespaces.size());
        return map("connectionId", connectionId, "namespaces", namespaces);
    }

    public Map<String, Object> searchObjects(JsonNode args) throws SQLException, SecretStoreException {
        McpConfig config = requireEnabledConfig();
        String connectionId = requiredText(args, "connectionId");
        McpAccessPolicy.AuthorizedConnection target = accessPolicy.requireAuthorized(config, connectionId);
        String requestedNs = optionalText(args, "namespace");
        String keyword = optionalText(args, "keyword").toLowerCase(Locale.ROOT);
        int limit = clampInt(args, "limit", DEFAULT_SEARCH_LIMIT, 1, MAX_SEARCH_LIMIT);
        int offset = Math.max(0, optionalInt(args, "offset", 0));
        boolean compact = optionalBoolean(args, "compact", false);
        int maxPayloadBytes = Math.max(4096, config.limits().maxPayloadBytes() / 2);
        List<DatabaseObjectType> types = resolveObjectTypes(target.provider(), args.get("objectTypes"));

        Map<String, Object> response = jdbcPool.withSession(target, requestedNs, false,
                config.limits().queryTimeoutSeconds(),
                new McpJdbcPool.SessionCallback<Map<String, Object>>() {
                    @Override public Map<String, Object> execute(DatabaseSession session, String resolvedLabel)
                            throws SQLException {
                        DatabaseNamespace ns = jdbcPool.resolveTargetNamespace(target, session, requestedNs);
                        List<DatabaseObject> matched = new ArrayList<DatabaseObject>();
                        MetadataAdapter metadata = target.provider().metadata();
                        for (DatabaseObjectType type : types) {
                            List<DatabaseObject> objects = metadata.listObjects(session, ns, type);
                            for (DatabaseObject obj : objects) {
                                if (keyword.isEmpty()
                                        || obj.name().toLowerCase(Locale.ROOT).contains(keyword)
                                        || obj.remarks().toLowerCase(Locale.ROOT).contains(keyword)) {
                                    matched.add(obj);
                                }
                            }
                        }
                        Collections.sort(matched, new Comparator<DatabaseObject>() {
                            @Override public int compare(DatabaseObject a, DatabaseObject b) {
                                int cmp = a.name().compareToIgnoreCase(b.name());
                                return cmp != 0 ? cmp : a.type().name().compareTo(b.type().name());
                            }
                        });
                        int total = matched.size();
                        int from = Math.min(offset, total);
                        int to = Math.min(total, from + limit);
                        List<Map<String, Object>> pageItems = new ArrayList<Map<String, Object>>(to - from);
                        int approximateBytes = 256;
                        boolean truncated = false;
                        String truncationReason = "";
                        String nsLabel = ns.label();
                        for (int i = from; i < to; i++) {
                            DatabaseObject obj = matched.get(i);
                            Map<String, Object> item;
                            if (compact) {
                                item = map(
                                        "type", obj.type().name(),
                                        "name", obj.name());
                            } else {
                                item = new LinkedHashMap<String, Object>();
                                item.put("type", obj.type().name());
                                item.put("name", obj.name());
                                if (obj.catalog() != null && !obj.catalog().isEmpty()
                                        && !obj.catalog().equalsIgnoreCase(nsLabel)) {
                                    item.put("catalog", obj.catalog());
                                }
                                if (obj.schema() != null && !obj.schema().isEmpty()
                                        && !obj.schema().equalsIgnoreCase(nsLabel)) {
                                    item.put("schema", obj.schema());
                                }
                                if (obj.remarks() != null && !obj.remarks().isEmpty()) {
                                    item.put("remarks", truncateChars(obj.remarks(), MAX_SEARCH_REMARKS_CHARS));
                                }
                                item.put("qualifiedName", target.provider().dialect().qualifiedName(
                                        obj.catalog(), obj.schema(), obj.name()));
                            }
                            int itemBytes = estimateJsonMapBytes(item);
                            if (!pageItems.isEmpty() && approximateBytes + itemBytes > maxPayloadBytes) {
                                truncated = true;
                                truncationReason = "maxPayloadBytes";
                                break;
                            }
                            pageItems.add(item);
                            approximateBytes += itemBytes;
                        }
                        return map(
                                "connectionId", connectionId,
                                "namespace", nsLabel,
                                "total", total,
                                "offset", offset,
                                "limit", limit,
                                "hasMore", (from + pageItems.size()) < total,
                                "truncated", truncated,
                                "truncationReason", truncationReason,
                                "compact", compact,
                                "items", pageItems);
                    }
                });
        AUDIT.info("mcp.tool=search_objects connectionId={} total={}", connectionId, response.get("total"));
        return response;
    }

    public Map<String, Object> describeObject(JsonNode args) throws SQLException, SecretStoreException {
        McpConfig config = requireEnabledConfig();
        String connectionId = requiredText(args, "connectionId");
        String objectName = requiredText(args, "objectName");
        String requestedNs = optionalText(args, "namespace");
        boolean includePartitions = optionalBoolean(args, "includePartitions", false);
        McpAccessPolicy.AuthorizedConnection target = accessPolicy.requireAuthorized(config, connectionId);

        Map<String, Object> result = jdbcPool.withSession(target, requestedNs, false,
                config.limits().queryTimeoutSeconds(),
                new McpJdbcPool.SessionCallback<Map<String, Object>>() {
                    @Override public Map<String, Object> execute(DatabaseSession session, String ignored)
                            throws SQLException {
                        DatabaseNamespace ns = jdbcPool.resolveTargetNamespace(target, session, requestedNs);
                        MetadataAdapter metadata = target.provider().metadata();
                        DatabaseObject object = findObjectWithFallback(
                                target.provider(), metadata, session, ns, objectName);
                        if (object == null) {
                            throw new McpToolException("OBJECT_NOT_FOUND",
                                    "在命名空间「" + ns.label() + "」中未找到表或视图 " + objectName);
                        }

                        List<Map<String, Object>> columns = new ArrayList<Map<String, Object>>();
                        for (ColumnInfo col : metadata.listColumns(
                                session, object.catalog(), object.schema(), object.name())) {
                            columns.add(map(
                                    "name", col.name(),
                                    "typeName", col.typeName(),
                                    "size", col.size(),
                                    "scale", col.scale(),
                                    "nullable", col.nullable(),
                                    "defaultValue", col.defaultValue(),
                                    "primaryKey", col.primaryKey(),
                                    "autoIncrement", col.autoIncrement(),
                                    "generated", col.generated(),
                                    "remarks", col.remarks(),
                                    "ordinal", col.ordinal()));
                        }

                        List<Map<String, Object>> uniqueKeys = new ArrayList<Map<String, Object>>();
                        for (UniqueKeyInfo key : metadata.listUniqueKeys(
                                session, object.catalog(), object.schema(), object.name())) {
                            uniqueKeys.add(map(
                                    "name", key.name(),
                                    "primary", key.primary(),
                                    "columns", key.columns()));
                        }

                        List<Map<String, Object>> indexes = new ArrayList<Map<String, Object>>();
                        if (object.type() == DatabaseObjectType.TABLE) {
                            for (ObjectIndexInfo idx : metadata.listIndexes(
                                    session, object.catalog(), object.schema(), object.name())) {
                                List<Map<String, Object>> idxCols = new ArrayList<Map<String, Object>>();
                                for (ObjectIndexColumnInfo ic : idx.columns()) {
                                    idxCols.add(map(
                                            "name", ic.name(),
                                            "expression", ic.expression(),
                                            "direction", ic.direction(),
                                            "ordinal", ic.ordinal()));
                                }
                                indexes.add(map(
                                        "name", idx.name(),
                                        "primary", idx.primary(),
                                        "unique", idx.unique(),
                                        "type", idx.type(),
                                        "status", idx.status(),
                                        "visible", idx.visible(),
                                        "partitioned", idx.partitioned(),
                                        "tablespace", idx.tablespace(),
                                        "columns", idxCols));
                            }
                        }

                        Map<String, Object> out = new LinkedHashMap<String, Object>();
                        out.put("connectionId", connectionId);
                        out.put("object", map(
                                "type", object.type().name(),
                                "catalog", object.catalog(),
                                "schema", object.schema(),
                                "name", object.name(),
                                "remarks", object.remarks(),
                                "qualifiedName", target.provider().dialect().qualifiedName(
                                        object.catalog(), object.schema(), object.name())));
                        out.put("columns", columns);
                        out.put("uniqueKeys", uniqueKeys);
                        out.put("indexes", indexes);

                        if (includePartitions && object.type() == DatabaseObjectType.TABLE) {
                            MetadataPage<ObjectPartitionInfo> page = metadata.listPartitions(
                                    session, object.catalog(), object.schema(), object.name(), "", 50);
                            List<Map<String, Object>> partitions = new ArrayList<Map<String, Object>>();
                            for (ObjectPartitionInfo p : page.items()) {
                                partitions.add(map(
                                        "name", p.name(),
                                        "position", p.position(),
                                        "method", p.method(),
                                        "expression", p.expression(),
                                        "boundary", p.boundary(),
                                        "tablespace", p.tablespace(),
                                        "estimatedRows", p.estimatedRows(),
                                        "hasSubpartitions", p.hasSubpartitions()));
                            }
                            out.put("partitions", map(
                                    "supported", page.supported(),
                                    "warning", page.warning(),
                                    "items", partitions,
                                    "hasMore", !page.nextPageToken().isEmpty()));
                        }
                        return out;
                    }
                });
        AUDIT.info("mcp.tool=describe_object connectionId={} object={}", connectionId, objectName);
        return result;
    }

    public Map<String, Object> getObjectDdl(JsonNode args) throws SQLException, SecretStoreException {
        McpConfig config = requireEnabledConfig();
        String connectionId = requiredText(args, "connectionId");
        String objectName = requiredText(args, "objectName");
        String requestedNs = optionalText(args, "namespace");
        String rawType = optionalText(args, "objectType");
        McpAccessPolicy.AuthorizedConnection target = accessPolicy.requireAuthorized(config, connectionId);
        int maxBytes = config.limits().maxPayloadBytes();

        Map<String, Object> result = jdbcPool.withSession(target, requestedNs, false,
                config.limits().queryTimeoutSeconds(),
                new McpJdbcPool.SessionCallback<Map<String, Object>>() {
                    @Override public Map<String, Object> execute(DatabaseSession session, String ignored)
                            throws SQLException {
                        DatabaseNamespace ns = jdbcPool.resolveTargetNamespace(target, session, requestedNs);
                        MetadataAdapter metadata = target.provider().metadata();
                        DatabaseObject object = resolveObjectForDdl(
                                target.provider(), metadata, session, ns, objectName, rawType);
                        if (object == null) {
                            throw new McpToolException("OBJECT_NOT_FOUND",
                                    "在命名空间「" + ns.label() + "」中未找到对象 " + objectName);
                        }

                        BoundedUtf8Writer writer = new BoundedUtf8Writer(maxBytes);
                        try {
                            if (object.type() == DatabaseObjectType.TABLE
                                    || object.type() == DatabaseObjectType.VIEW) {
                                metadata.writeRebuildDdl(session, object, writer);
                            } else {
                                writer.write(metadata.definition(session, object));
                            }
                        } catch (IOException ioFailure) {
                            throw new SQLException("读取对象 DDL 失败", ioFailure);
                        }

                        return map(
                                "connectionId", connectionId,
                                "object", map(
                                        "type", object.type().name(),
                                        "catalog", object.catalog(),
                                        "schema", object.schema(),
                                        "name", object.name()),
                                "ddl", writer.text(),
                                "truncated", writer.truncated(),
                                "maxPayloadBytes", maxBytes);
                    }
                });
        AUDIT.info("mcp.tool=get_object_ddl connectionId={} object={}", connectionId, objectName);
        return result;
    }

    public Map<String, Object> validateSql(JsonNode args) throws SQLException, SecretStoreException {
        McpConfig config = requireEnabledConfig();
        String connectionId = requiredText(args, "connectionId");
        String sql = requiredText(args, "sql");
        McpAccessPolicy.AuthorizedConnection target = accessPolicy.requireAuthorized(config, connectionId);
        DatabaseProvider provider = target.provider();
        SqlDialect dialect = provider.dialect();

        List<SqlStatement> statements = dialect.split(sql);
        List<SqlDiagnostic> diagnostics = dialect.syntaxDiagnostics(sql);
        McpReadOnlyGuard.ValidationResult readOnlyResult = McpReadOnlyGuard.inspect(provider, sql);

        List<Map<String, Object>> statementInfos = new ArrayList<Map<String, Object>>(statements.size());
        for (SqlStatement statement : statements) {
            boolean highRiskDml = dialect.requiresWhereClauseConfirmation(statement)
                    || SqlDmlRiskAnalyzer.requiresWhereClauseConfirmation(
                    statement.text(), "mysql".equalsIgnoreCase(provider.id()));
            statementInfos.add(map(
                    "type", statement.type().name(),
                    "startOffset", statement.startOffset(),
                    "endOffset", statement.endOffset(),
                    "requiresWhereConfirmation", highRiskDml));
        }

        List<Map<String, Object>> diagList = new ArrayList<Map<String, Object>>(diagnostics.size());
        for (SqlDiagnostic d : diagnostics) {
            diagList.add(map(
                    "code", d.code(),
                    "category", d.category(),
                    "severity", d.severity(),
                    "message", d.message(),
                    "startOffset", d.startOffset(),
                    "endOffset", d.endOffset()));
        }

        AUDIT.info("mcp.tool=validate_sql connectionId={} {}", connectionId, SqlLogSupport.summary(sql));
        return map(
                "connectionId", connectionId,
                "providerId", provider.id(),
                "statementCount", statements.size(),
                "statements", statementInfos,
                "syntaxValid", diagList.isEmpty(),
                "diagnostics", diagList,
                "readOnlyAllowed", readOnlyResult.allowed(),
                "readOnlyRejectionCode", readOnlyResult.rejectionCode(),
                "readOnlyRejectionReason", readOnlyResult.rejectionReason());
    }

    public Map<String, Object> explainSql(JsonNode args) throws SQLException, SecretStoreException {
        McpConfig config = requireEnabledConfig();
        String connectionId = requiredText(args, "connectionId");
        String sql = requiredText(args, "sql");
        String requestedNs = optionalText(args, "namespace");
        McpAccessPolicy.AuthorizedConnection target = accessPolicy.requireAuthorized(config, connectionId);
        DatabaseProvider provider = target.provider();
        ExecutionPlanAdapter adapter = provider.executionPlans();
        if (!provider.capabilities().supports(DatabaseCapability.EXPLAIN_PLAN) || adapter == null) {
            throw new McpToolException("EXPLAIN_UNSUPPORTED",
                    provider.displayName() + " 暂不支持估算执行计划分析");
        }
        List<SqlStatement> statements = provider.dialect().split(sql);
        if (statements.size() != 1) {
            throw new McpToolException("EXPLAIN_SINGLE_STATEMENT", "explain_sql 每次仅支持分析一条 SQL 语句");
        }
        String singleSql = statements.get(0).text();
        try {
            adapter.validate(singleSql);
        } catch (SQLException validationFailure) {
            throw new McpToolException("INVALID_SQL", SqlLogSupport.sanitizeMessage(validationFailure.getMessage()),
                    validationFailure);
        }

        int timeoutSeconds = config.limits().queryTimeoutSeconds();
        long startedNanos = System.nanoTime();
        ExecutionPlan plan = jdbcPool.withSession(target, requestedNs, false, timeoutSeconds,
                new McpJdbcPool.SessionCallback<ExecutionPlan>() {
                    @Override public ExecutionPlan execute(DatabaseSession session, String ignored)
                            throws SQLException {
                        return adapter.explain(session, singleSql, new ExecutionPlanAdapter.Control() {
                            @Override public void active(Statement statement) throws SQLException {
                                applyQueryTimeout(statement, timeoutSeconds);
                            }
                            @Override public void checkCancelled() { }
                            @Override public void cleanup() { }
                        });
                    }
                });
        long elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L;

        List<Map<String, Object>> nodes = new ArrayList<Map<String, Object>>(plan.getNodes().size());
        for (ExecutionPlan.Node node : plan.getNodes()) {
            nodes.add(map(
                    "id", node.getId(),
                    "parentId", node.getParentId(),
                    "operation", node.getOperation(),
                    "object", node.getObject(),
                    "access", node.getAccess(),
                    "index", node.getIndex(),
                    "estimatedRows", node.getEstimatedRows(),
                    "cost", node.getCost(),
                    "estimatedTimeUs", node.getEstimatedTimeUs(),
                    "condition", node.getCondition(),
                    "details", node.getDetails()));
        }

        AUDIT.info("mcp.tool=explain_sql connectionId={} elapsedMs={} {}",
                connectionId, elapsedMs, SqlLogSupport.summary(singleSql));
        return map(
                "connectionId", connectionId,
                "providerId", provider.id(),
                "sql", plan.getSql(),
                "warning", plan.getWarning() == null ? "" : plan.getWarning(),
                "rawText", truncateChars(plan.getRawText(), config.limits().maxPayloadBytes() / 2),
                "nodes", nodes,
                "elapsedMs", elapsedMs);
    }

    public Map<String, Object> executeQuery(JsonNode args) throws SQLException, SecretStoreException {
        McpConfig config = requireEnabledConfig();
        String connectionId = requiredText(args, "connectionId");
        String sql = requiredText(args, "sql");
        String requestedNs = optionalText(args, "namespace");
        int globalMaxRows = config.limits().maxRows();
        boolean hasRequestedMaxRows = args != null && args.has("maxRows") && args.get("maxRows").isNumber();
        int requestedMaxRows = hasRequestedMaxRows ? args.get("maxRows").asInt(globalMaxRows) : globalMaxRows;
        int maxRows = Math.max(1, Math.min(globalMaxRows, requestedMaxRows));
        boolean maxRowsClamped = hasRequestedMaxRows && requestedMaxRows > globalMaxRows;
        String warning = maxRowsClamped
                ? ("请求的 maxRows(" + requestedMaxRows + ") 超过当前全局上限(" + globalMaxRows + ")，已按 " + globalMaxRows + " 行执行")
                : "";
        int timeoutSeconds = config.limits().queryTimeoutSeconds();
        int maxCellChars = config.limits().maxCellChars();
        int maxPayloadBytes = config.limits().maxPayloadBytes();

        McpAccessPolicy.AuthorizedConnection target = accessPolicy.requireAuthorized(config, connectionId);
        SqlStatement statement = McpReadOnlyGuard.requireReadOnlyQuery(target.provider(), sql);

        long startedNanos = System.nanoTime();
        Map<String, Object> result = jdbcPool.withSession(target, requestedNs, true, timeoutSeconds,
                new McpJdbcPool.SessionCallback<Map<String, Object>>() {
                    @Override public Map<String, Object> execute(DatabaseSession session, String resolvedNamespace)
                            throws SQLException {
                        try (Statement jdbcStatement = session.jdbcConnection().createStatement()) {
                            applyQueryTimeout(jdbcStatement, timeoutSeconds);
                            try {
                                jdbcStatement.setMaxRows(maxRows + 1);
                            } catch (SQLException ignored) {
                            }
                            boolean hasResult = jdbcStatement.execute(statement.text());
                            if (!hasResult) {
                                return map(
                                        "connectionId", connectionId,
                                        "namespace", resolvedNamespace,
                                        "columns", Collections.emptyList(),
                                        "rows", Collections.emptyList(),
                                        "rowCount", 0,
                                        "effectiveMaxRows", maxRows,
                                        "globalMaxRows", globalMaxRows,
                                        "maxRowsClamped", maxRowsClamped,
                                        "warning", warning,
                                        "truncated", false,
                                        "truncationReason", "");
                            }
                            try (ResultSet rs = jdbcStatement.getResultSet()) {
                                ResultSetMetaData md = rs.getMetaData();
                                int colCount = md.getColumnCount();
                                List<Map<String, Object>> columns = new ArrayList<Map<String, Object>>(colCount);
                                for (int i = 1; i <= colCount; i++) {
                                    String label = md.getColumnLabel(i);
                                    String name = md.getColumnName(i);
                                    String display = label == null || label.trim().isEmpty() ? name : label;
                                    columns.add(map(
                                            "name", display,
                                            "columnName", name,
                                            "typeName", md.getColumnTypeName(i),
                                            "nullable", md.isNullable(i) != ResultSetMetaData.columnNoNulls));
                                }

                                List<List<String>> rows = new ArrayList<List<String>>();
                                int approximateBytes = 512 + colCount * 64;
                                boolean truncated = false;
                                boolean anyCellTruncated = false;
                                String truncationReason = "";

                                while (rs.next()) {
                                    if (rows.size() >= maxRows) {
                                        truncated = true;
                                        truncationReason = "maxRows";
                                        break;
                                    }
                                    List<String> row = new ArrayList<String>(colCount);
                                    int rowBytes = 8;
                                    for (int i = 1; i <= colCount; i++) {
                                        String raw = QueryRunner.displayValue(rs.getObject(i), maxCellChars + 1);
                                        if (raw != null && raw.length() > maxCellChars) {
                                            raw = raw.substring(0, maxCellChars) + "…[truncated]";
                                            anyCellTruncated = true;
                                        }
                                        row.add(raw);
                                        rowBytes += raw == null ? 6 : raw.getBytes(StandardCharsets.UTF_8).length + 4;
                                    }
                                    if (!rows.isEmpty() && approximateBytes + rowBytes > maxPayloadBytes) {
                                        truncated = true;
                                        truncationReason = "maxPayloadBytes";
                                        break;
                                    }
                                    rows.add(row);
                                    approximateBytes += rowBytes;
                                }

                                return map(
                                        "connectionId", connectionId,
                                        "namespace", resolvedNamespace,
                                        "columns", columns,
                                        "rows", rows,
                                        "rowCount", rows.size(),
                                        "effectiveMaxRows", maxRows,
                                        "globalMaxRows", globalMaxRows,
                                        "maxRowsClamped", maxRowsClamped,
                                        "warning", warning,
                                        "truncated", truncated,
                                        "truncationReason", truncationReason,
                                        "cellTruncated", anyCellTruncated);
                            }
                        }
                    }
                });

        long elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L;
        result.put("elapsedMs", elapsedMs);
        AUDIT.info("mcp.tool=execute_query connectionId={} rows={} truncated={} elapsedMs={} {}",
                connectionId, result.get("rowCount"), result.get("truncated"), elapsedMs,
                SqlLogSupport.summary(statement.text()));
        return result;
    }

    public Map<String, Object> openSqlInEditor(JsonNode args) throws SQLException, SecretStoreException {
        McpConfig config = requireEnabledConfig();
        if (!config.editorBridge().allowOpenSql()) {
            throw new McpToolException("TOOL_DISABLED", "未允许 MCP 向编辑器发送 SQL，请在 DBStudio MCP 设置中开启");
        }
        String sql = requiredText(args, "sql");
        String connectionId = optionalText(args, "connectionId");
        String namespace = optionalText(args, "namespace");
        String title = optionalText(args, "title");
        if (!connectionId.isEmpty()) {
            accessPolicy.requireAuthorized(config, connectionId);
        }
        McpEditorBridge.OpenSqlResult opened = editorBridge.openSqlInEditor(connectionId, namespace, title, sql);
        AUDIT.info("mcp.tool=open_sql_in_editor opened={} connectionId={} workspaceId={}",
                opened.opened(), connectionId, opened.workspaceId());
        return map(
                "opened", opened.opened(),
                "workspaceId", opened.workspaceId(),
                "workspaceName", opened.workspaceName(),
                "message", opened.message(),
                "autoExecuted", false);
    }

    public Map<String, Object> getActiveEditorContext() throws SQLException, SecretStoreException {
        McpConfig config = requireEnabledConfig();
        if (!config.editorBridge().allowReadActiveEditor()) {
            throw new McpToolException("TOOL_DISABLED",
                    "未允许 MCP 读取编辑器内容，请在 DBStudio MCP 设置中开启“允许读取当前编辑器内容与选区”");
        }
        McpEditorBridge.EditorContextSnapshot snapshot = editorBridge.captureActiveEditorContext();
        String connectionId = snapshot.connectionId();
        boolean connectionAuthorized = !connectionId.isEmpty()
                && accessPolicy.isProfileAuthorized(config, connectionId);
        AUDIT.info("mcp.tool=get_active_editor_context available={} source={} workspaceId={}",
                snapshot.available(), snapshot.source(), snapshot.workspaceId());
        return map(
                "available", snapshot.available(),
                "source", snapshot.source(),
                "workspaceId", snapshot.workspaceId(),
                "editorId", snapshot.editorId(),
                "title", snapshot.title(),
                "connectionId", connectionAuthorized ? connectionId : "",
                "connectionAuthorized", connectionAuthorized,
                "namespace", connectionAuthorized ? snapshot.namespace() : "",
                "fullSql", truncateChars(snapshot.fullSql(), config.limits().maxPayloadBytes() / 2),
                "selectedSql", snapshot.selectedSql(),
                "currentStatementSql", snapshot.currentStatementSql(),
                "cursorOffset", snapshot.cursorOffset(),
                "message", snapshot.message());
    }

    private McpConfig requireEnabledConfig() throws SQLException {
        McpConfig config = configService.loadConfig();
        if (!config.enabled()) {
            throw new McpToolException("MCP_DISABLED", "DBStudio MCP 服务尚未启用");
        }
        return config;
    }

    private static DatabaseObject findObjectWithFallback(DatabaseProvider provider, MetadataAdapter metadata,
                                                         DatabaseSession session, DatabaseNamespace ns,
                                                         String objectName) throws SQLException {
        DatabaseObject found = metadata.findObject(session, ns.catalog(), ns.schema(), objectName);
        if (found != null) return found;
        String providerId = provider.id().toLowerCase(Locale.ROOT);
        if ("oracle".equals(providerId) || "oceanbase-oracle".equals(providerId)) {
            String upper = objectName.toUpperCase(Locale.ROOT);
            if (!upper.equals(objectName)) {
                found = metadata.findObject(session, ns.catalog(), ns.schema(), upper);
            }
        }
        return found;
    }

    private static DatabaseObject resolveObjectForDdl(DatabaseProvider provider, MetadataAdapter metadata,
                                                      DatabaseSession session, DatabaseNamespace ns,
                                                      String objectName, String rawType) throws SQLException {
        if (rawType.isEmpty() || "TABLE".equalsIgnoreCase(rawType) || "VIEW".equalsIgnoreCase(rawType)) {
            DatabaseObject tableOrView = findObjectWithFallback(provider, metadata, session, ns, objectName);
            if (tableOrView != null || !rawType.isEmpty()) {
                return tableOrView;
            }
        }
        List<DatabaseObjectType> types;
        if (!rawType.isEmpty()) {
            DatabaseObjectType explicit = parseObjectType(rawType);
            types = Collections.singletonList(explicit);
        } else {
            types = Arrays.asList(
                    DatabaseObjectType.PROCEDURE, DatabaseObjectType.FUNCTION,
                    DatabaseObjectType.PACKAGE, DatabaseObjectType.TRIGGER,
                    DatabaseObjectType.SEQUENCE, DatabaseObjectType.SYNONYM,
                    DatabaseObjectType.TYPE);
        }
        for (DatabaseObjectType type : types) {
            if (!supportsObjectType(provider.capabilities(), type)) continue;
            for (DatabaseObject candidate : metadata.listObjects(session, ns, type)) {
                if (objectName.equalsIgnoreCase(candidate.name())) {
                    return candidate;
                }
            }
        }
        return null;
    }

    private static List<DatabaseObjectType> resolveObjectTypes(DatabaseProvider provider, JsonNode node) {
        DatabaseCapabilities caps = provider.capabilities();
        List<DatabaseObjectType> result = new ArrayList<DatabaseObjectType>();
        if (node != null && node.isArray() && node.size() > 0) {
            Set<DatabaseObjectType> unique = new LinkedHashSet<DatabaseObjectType>();
            for (JsonNode entry : node) {
                if (!entry.isTextual()) continue;
                DatabaseObjectType type = parseObjectType(entry.asText());
                if (supportsObjectType(caps, type)) unique.add(type);
            }
            if (unique.isEmpty()) {
                throw new McpToolException("UNSUPPORTED_OBJECT_TYPE",
                        provider.displayName() + " 不支持所请求的对象类型");
            }
            result.addAll(unique);
            return result;
        }
        for (DatabaseObjectType type : Arrays.asList(DatabaseObjectType.TABLE, DatabaseObjectType.VIEW)) {
            if (supportsObjectType(caps, type)) result.add(type);
        }
        return result;
    }

    private static DatabaseObjectType parseObjectType(String raw) {
        try {
            return DatabaseObjectType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new McpToolException("INVALID_ARGUMENTS", "无效的 objectType: " + raw);
        }
    }

    private static boolean supportsObjectType(DatabaseCapabilities caps, DatabaseObjectType type) {
        switch (type) {
            case TABLE: return caps.supports(DatabaseCapability.TABLES);
            case VIEW: return caps.supports(DatabaseCapability.VIEWS);
            case INDEX: return caps.supports(DatabaseCapability.INDEXES);
            case CONSTRAINT: return caps.supports(DatabaseCapability.CONSTRAINTS);
            case TRIGGER: return caps.supports(DatabaseCapability.TRIGGERS);
            case PROCEDURE: return caps.supports(DatabaseCapability.PROCEDURES);
            case FUNCTION: return caps.supports(DatabaseCapability.FUNCTIONS);
            case PACKAGE: return caps.supports(DatabaseCapability.PACKAGES);
            case SEQUENCE: return caps.supports(DatabaseCapability.SEQUENCES);
            case SYNONYM: return caps.supports(DatabaseCapability.SYNONYMS);
            case TYPE: return caps.supports(DatabaseCapability.TYPES);
            default: return false;
        }
    }

    private static Map<String, Object> connectionMap(McpAccessPolicy.AuthorizedConnection conn) {
        return map(
                "connectionId", conn.saved().profile().id().toString(),
                "name", conn.saved().profile().name(),
                "systemId", conn.system().id(),
                "systemName", conn.system().name(),
                "environmentId", conn.environment().id(),
                "environmentName", conn.environment().name(),
                "providerId", conn.provider().id(),
                "providerName", conn.provider().displayName(),
                "database", profileDatabaseDisplay(conn.saved().profile()),
                "requiresPassword", conn.requiresPassword(),
                "hasSavedPassword", conn.hasSavedPassword());
    }

    private static String profileDatabaseDisplay(com.dbstudio.spi.ConnectionProfile profile) {
        if ("oracle".equals(profile.providerId()) || "oceanbase-oracle".equals(profile.providerId())) {
            String service = profile.setting("service");
            return service.isEmpty() ? profile.setting("sid") : service;
        }
        if ("sqlite".equals(profile.providerId())) {
            String path = profile.setting("filePath");
            if (path == null || path.isEmpty()) return "";
            Path name = Paths.get(path).getFileName();
            return name == null ? path : name.toString();
        }
        return profile.setting("database");
    }

    private static void applyQueryTimeout(Statement statement, int seconds) {
        try {
            statement.setQueryTimeout(seconds);
        } catch (SQLException ignored) {
        }
    }

    private static String requiredText(JsonNode args, String field) {
        String value = optionalText(args, field);
        if (value.isEmpty()) {
            throw new McpToolException("INVALID_ARGUMENTS", "缺少必需参数: " + field);
        }
        return value;
    }

    private static String optionalText(JsonNode args, String field) {
        if (args == null || !args.has(field) || args.get(field).isNull()) return "";
        return args.get(field).asText("").trim();
    }

    private static int optionalInt(JsonNode args, String field, int fallback) {
        if (args == null || !args.has(field) || !args.get(field).isNumber()) return fallback;
        return args.get(field).asInt(fallback);
    }

    private static int clampInt(JsonNode args, String field, int fallback, int min, int max) {
        return Math.max(min, Math.min(max, optionalInt(args, field, fallback)));
    }

    private static boolean optionalBoolean(JsonNode args, String field, boolean fallback) {
        if (args == null || !args.has(field) || args.get(field).isNull()) return fallback;
        return args.get(field).asBoolean(fallback);
    }

    private static String truncateChars(String value, int maxChars) {
        if (value == null) return "";
        if (value.length() <= maxChars) return value;
        return value.substring(0, maxChars) + "\n…[truncated]";
    }

    private static int estimateJsonMapBytes(Map<String, Object> item) {
        int bytes = 8;
        for (Map.Entry<String, Object> entry : item.entrySet()) {
            bytes += entry.getKey().length() + 6;
            Object val = entry.getValue();
            if (val != null) {
                bytes += String.valueOf(val).getBytes(StandardCharsets.UTF_8).length + 4;
            }
        }
        return bytes;
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            result.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return result;
    }

    private static final class BoundedUtf8Writer extends Writer {
        private final int maxBytes;
        private final StringBuilder buffer = new StringBuilder();
        private int currentBytes;
        private boolean truncated;

        private BoundedUtf8Writer(int maxBytes) {
            this.maxBytes = maxBytes;
        }

        @Override public void write(char[] cbuf, int off, int len) {
            if (truncated || len <= 0) return;
            for (int i = 0; i < len; i++) {
                char ch = cbuf[off + i];
                int charBytes = utf8Length(ch);
                if (currentBytes + charBytes > maxBytes) {
                    truncated = true;
                    return;
                }
                buffer.append(ch);
                currentBytes += charBytes;
            }
        }

        @Override public void flush() { }
        @Override public void close() { }

        private String text() { return buffer.toString(); }
        private boolean truncated() { return truncated; }

        private static int utf8Length(char c) {
            if (c < 0x80) return 1;
            if (c < 0x800) return 2;
            return 3;
        }
    }
}
