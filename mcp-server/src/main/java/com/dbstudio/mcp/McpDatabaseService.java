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
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.JDBCType;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Time;
import java.sql.Timestamp;
import java.sql.Types;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
    private static final int MAX_QUERY_OFFSET = 10000;
    private static final long MAX_SAFE_JS_INTEGER = 9007199254740991L;
    private static final Pattern VENDOR_ERROR_CODE_PATTERN = Pattern.compile(
            "\\b(?:ORA|PLS|TNS|SP2|MYSQL|SQLITE)_[A-Z0-9_]+|\\b(?:ORA|PLS|TNS|SP2)-\\d{4,5}\\b");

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
        return map(
                "connections", items,
                "total", items.size(),
                "truncated", false,
                "truncationReason", "",
                "hasMore", false);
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
        return map(
                "connectionId", connectionId,
                "namespaces", namespaces,
                "total", namespaces.size(),
                "truncated", false,
                "truncationReason", "",
                "hasMore", false);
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
        boolean checkSchema = optionalBoolean(args, "checkSchema", false);
        String requestedNs = optionalText(args, "namespace");
        McpAccessPolicy.AuthorizedConnection target = accessPolicy.requireAuthorized(config, connectionId);
        DatabaseProvider provider = target.provider();
        SqlDialect dialect = provider.dialect();

        List<SqlStatement> statements = dialect.split(sql);
        List<SqlDiagnostic> diagnostics = dialect.syntaxDiagnostics(sql);
        McpReadOnlyGuard.ValidationResult readOnlyResult = McpReadOnlyGuard.inspect(provider, sql);

        boolean allReadOnly = !statements.isEmpty();
        List<Map<String, Object>> statementInfos = new ArrayList<Map<String, Object>>(statements.size());
        for (SqlStatement statement : statements) {
            boolean stmtReadOnly = McpReadOnlyGuard.isReadOnlyStatement(provider, statement);
            if (!stmtReadOnly) {
                allReadOnly = false;
            }
            boolean highRiskDml = dialect.requiresWhereClauseConfirmation(statement)
                    || SqlDmlRiskAnalyzer.requiresWhereClauseConfirmation(
                    statement.text(), "mysql".equalsIgnoreCase(provider.id()));
            String executionTarget = (stmtReadOnly && statements.size() == 1 && readOnlyResult.allowed())
                    ? "mcp_execute_query"
                    : "editor_manual_only";
            statementInfos.add(map(
                    "type", statement.type().name(),
                    "startOffset", statement.startOffset(),
                    "endOffset", statement.endOffset(),
                    "readOnly", Boolean.valueOf(stmtReadOnly),
                    "requiresWhereConfirmation", Boolean.valueOf(highRiskDml),
                    "dmlRiskLevel", highRiskDml ? "HIGH_RISK_NO_WHERE" : "NONE",
                    "executionTarget", executionTarget));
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

        boolean syntaxValid = diagList.isEmpty();
        String validationScope = "syntax_only";
        Boolean schemaValid = null;
        String warning = "";

        if (checkSchema) {
            if (!syntaxValid) {
                warning = "SQL 存在语法错误，已跳过在线语义与对象存在性校验";
            } else if (!readOnlyResult.allowed() || statements.size() != 1) {
                warning = "checkSchema 仅支持单条只读查询，已跳过在线语义校验";
            } else {
                validationScope = "syntax_and_schema";
                final String singleSql = statements.get(0).text();
                int timeoutSeconds = config.limits().queryTimeoutSeconds();
                try {
                    jdbcPool.withSession(target, requestedNs, true, timeoutSeconds,
                            new McpJdbcPool.SessionCallback<Void>() {
                                @Override public Void execute(DatabaseSession session, String resolvedNamespace)
                                        throws SQLException {
                                    ExecutionPlanAdapter adapter = provider.executionPlans();
                                    if (provider.capabilities().supports(DatabaseCapability.EXPLAIN_PLAN) && adapter != null) {
                                        adapter.explain(session, singleSql, new ExecutionPlanAdapter.Control() {
                                            @Override public void active(Statement statement) throws SQLException {
                                                applyQueryTimeout(statement, timeoutSeconds);
                                            }
                                            @Override public void checkCancelled() { }
                                            @Override public void cleanup() { }
                                        });
                                    } else {
                                        String probeSql = "sqlite".equalsIgnoreCase(provider.id())
                                                ? "EXPLAIN QUERY PLAN " + singleSql
                                                : singleSql;
                                        try (PreparedStatement ps = session.jdbcConnection().prepareStatement(probeSql)) {
                                            applyQueryTimeout(ps, timeoutSeconds);
                                        }
                                    }
                                    return null;
                                }
                            });
                    schemaValid = Boolean.TRUE;
                } catch (SQLException semanticFailure) {
                    schemaValid = Boolean.FALSE;
                    Map<String, Object> errDetails = sqlExceptionDetails(semanticFailure, provider.id());
                    String errCode = errDetails.containsKey("vendorErrorCode")
                            ? String.valueOf(errDetails.get("vendorErrorCode"))
                            : "SEMANTIC_ERROR";
                    Map<String, Object> semanticDiag = map(
                            "code", errCode,
                            "category", "SEMANTIC",
                            "severity", "ERROR",
                            "message", SqlLogSupport.sanitizeMessage(semanticFailure.getMessage()),
                            "startOffset", Integer.valueOf(0),
                            "endOffset", Integer.valueOf(sql.length()));
                    if (errDetails.containsKey("sqlState")) {
                        semanticDiag.put("sqlState", errDetails.get("sqlState"));
                    }
                    if (errDetails.containsKey("vendorCode")) {
                        semanticDiag.put("vendorCode", errDetails.get("vendorCode"));
                    }
                    diagList.add(semanticDiag);
                }
            }
        }

        boolean mcpExecutable = readOnlyResult.allowed() && syntaxValid
                && (schemaValid == null || schemaValid.booleanValue());

        AUDIT.info("mcp.tool=validate_sql connectionId={} scope={} {}", connectionId, validationScope, SqlLogSupport.summary(sql));
        Map<String, Object> response = map(
                "connectionId", connectionId,
                "providerId", provider.id(),
                "validationScope", validationScope,
                "statementCount", statements.size(),
                "statements", statementInfos,
                "syntaxValid", Boolean.valueOf(syntaxValid),
                "isReadOnlyScript", Boolean.valueOf(allReadOnly),
                "mcpExecutable", Boolean.valueOf(mcpExecutable),
                "diagnostics", diagList,
                "readOnlyAllowed", Boolean.valueOf(readOnlyResult.allowed()),
                "readOnlyRejectionCode", readOnlyResult.rejectionCode(),
                "readOnlyRejectionReason", readOnlyResult.rejectionReason(),
                "warning", warning);
        if (schemaValid != null) {
            response.put("schemaValid", schemaValid);
        }
        return response;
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
        int offset = clampInt(args, "offset", 0, 0, MAX_QUERY_OFFSET);
        String rawValueFormat = optionalText(args, "valueFormat");
        final boolean typedFormat = "typed".equalsIgnoreCase(rawValueFormat);
        final String valueFormat = typedFormat ? "typed" : "string";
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
                                jdbcStatement.setMaxRows(offset + maxRows + 1);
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
                                        "offset", Integer.valueOf(offset),
                                        "hasMore", Boolean.FALSE,
                                        "nextOffset", null,
                                        "valueFormat", valueFormat,
                                        "effectiveMaxRows", maxRows,
                                        "globalMaxRows", globalMaxRows,
                                        "maxRowsClamped", maxRowsClamped,
                                        "warning", warning,
                                        "truncated", false,
                                        "truncationReason", "",
                                        "cellTruncated", false);
                            }
                            try (ResultSet rs = jdbcStatement.getResultSet()) {
                                ResultSetMetaData md = rs.getMetaData();
                                int colCount = md.getColumnCount();
                                int[] sqlTypes = new int[colCount];
                                List<Map<String, Object>> columns = new ArrayList<Map<String, Object>>(colCount);
                                for (int i = 1; i <= colCount; i++) {
                                    String label = md.getColumnLabel(i);
                                    String name = md.getColumnName(i);
                                    String display = label == null || label.trim().isEmpty() ? name : label;
                                    int colType = md.getColumnType(i);
                                    sqlTypes[i - 1] = colType;
                                    String typeName = md.getColumnTypeName(i);
                                    columns.add(map(
                                            "name", display,
                                            "columnName", name,
                                            "typeName", typeName,
                                            "jdbcType", jdbcTypeName(colType),
                                            "jsonType", jsonTypeName(colType, typeName),
                                            "nullable", md.isNullable(i) != ResultSetMetaData.columnNoNulls));
                                }

                                int skipped = 0;
                                while (skipped < offset && rs.next()) {
                                    skipped++;
                                }

                                List<List<Object>> rows = new ArrayList<List<Object>>();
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
                                    List<Object> row = new ArrayList<Object>(colCount);
                                    int rowBytes = 8;
                                    for (int i = 1; i <= colCount; i++) {
                                        Object rawObj = rs.getObject(i);
                                        Object cellValue;
                                        if (typedFormat) {
                                            CellConversion converted = toTypedCell(rawObj, sqlTypes[i - 1], maxCellChars);
                                            cellValue = converted.value;
                                            if (converted.truncated) {
                                                anyCellTruncated = true;
                                            }
                                        } else {
                                            String raw = QueryRunner.displayValue(rawObj, maxCellChars + 1);
                                            if (raw != null && raw.length() > maxCellChars) {
                                                raw = raw.substring(0, maxCellChars) + "…[truncated]";
                                                anyCellTruncated = true;
                                            }
                                            cellValue = raw;
                                        }
                                        row.add(cellValue);
                                        rowBytes += cellValue == null ? 6
                                                : String.valueOf(cellValue).getBytes(StandardCharsets.UTF_8).length + 4;
                                    }
                                    if (!rows.isEmpty() && approximateBytes + rowBytes > maxPayloadBytes) {
                                        truncated = true;
                                        truncationReason = "maxPayloadBytes";
                                        break;
                                    }
                                    rows.add(row);
                                    approximateBytes += rowBytes;
                                }

                                Integer nextOffset = truncated ? Integer.valueOf(offset + rows.size()) : null;
                                return map(
                                        "connectionId", connectionId,
                                        "namespace", resolvedNamespace,
                                        "columns", columns,
                                        "rows", rows,
                                        "rowCount", rows.size(),
                                        "offset", Integer.valueOf(offset),
                                        "hasMore", Boolean.valueOf(truncated),
                                        "nextOffset", nextOffset,
                                        "valueFormat", valueFormat,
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
        String rawMode = optionalText(args, "mode");
        String mode = "replace_active".equalsIgnoreCase(rawMode) ? "replace_active" : "new_tab";
        if (!connectionId.isEmpty()) {
            accessPolicy.requireAuthorized(config, connectionId);
        }
        McpEditorBridge.OpenSqlResult opened = editorBridge.openSqlInEditor(connectionId, namespace, title, sql, mode);
        AUDIT.info("mcp.tool=open_sql_in_editor opened={} action={} editorId={} connectionId={} workspaceId={}",
                opened.opened(), opened.action(), opened.editorId(), connectionId, opened.workspaceId());
        return map(
                "opened", opened.opened(),
                "action", opened.action(),
                "workspaceId", opened.workspaceId(),
                "workspaceName", opened.workspaceName(),
                "editorId", opened.editorId(),
                "title", opened.title(),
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

    public static Map<String, Object> sqlExceptionDetails(SQLException exception, String providerId) {
        Map<String, Object> details = new LinkedHashMap<String, Object>();
        if (exception == null) {
            return details;
        }
        details.put("errorClass", exception.getClass().getSimpleName());
        if (providerId != null && !providerId.isEmpty()) {
            details.put("providerId", providerId);
        }
        String sqlState = exception.getSQLState();
        if (sqlState != null && !sqlState.trim().isEmpty()) {
            details.put("sqlState", sqlState.trim());
        }
        int vendorCode = exception.getErrorCode();
        if (vendorCode != 0) {
            details.put("vendorCode", Integer.valueOf(vendorCode));
        }
        String message = exception.getMessage();
        if (message != null && !message.isEmpty()) {
            Matcher matcher = VENDOR_ERROR_CODE_PATTERN.matcher(message);
            if (matcher.find()) {
                details.put("vendorErrorCode", matcher.group());
            }
        }
        return details;
    }

    private static String jdbcTypeName(int sqlType) {
        try {
            return JDBCType.valueOf(sqlType).getName();
        } catch (IllegalArgumentException ignored) {
            return String.valueOf(sqlType);
        }
    }

    private static String jsonTypeName(int sqlType, String rawTypeName) {
        String upper = rawTypeName == null ? "" : rawTypeName.toUpperCase(Locale.ROOT);
        switch (sqlType) {
            case Types.BIT:
            case Types.BOOLEAN:
                return "boolean";
            case Types.TINYINT:
            case Types.SMALLINT:
            case Types.INTEGER:
            case Types.BIGINT:
            case Types.FLOAT:
            case Types.REAL:
            case Types.DOUBLE:
            case Types.NUMERIC:
            case Types.DECIMAL:
                return "number";
            case Types.DATE:
            case Types.TIME:
            case Types.TIMESTAMP:
            case Types.TIME_WITH_TIMEZONE:
            case Types.TIMESTAMP_WITH_TIMEZONE:
                return "temporal";
            case Types.CLOB:
            case Types.NCLOB:
            case Types.LONGVARCHAR:
            case Types.LONGNVARCHAR:
                return "lob";
            case Types.BINARY:
            case Types.VARBINARY:
            case Types.LONGVARBINARY:
            case Types.BLOB:
                return "binary";
            default:
                if (upper.contains("CLOB") || upper.contains("TEXT")) return "lob";
                if (upper.contains("BLOB") || upper.contains("RAW") || upper.contains("BINARY")) return "binary";
                if (upper.contains("TIMESTAMP") || upper.contains("DATE") || upper.contains("TIME")) return "temporal";
                if (upper.contains("INT") || upper.contains("NUM") || upper.contains("DEC")
                        || upper.contains("FLOAT") || upper.contains("DOUBLE") || upper.contains("REAL")) {
                    return "number";
                }
                if (upper.contains("BOOL")) return "boolean";
                return "string";
        }
    }

    private static CellConversion toTypedCell(Object rawObj, int sqlType, int maxCellChars) throws SQLException {
        if (rawObj == null) {
            return new CellConversion(null, false);
        }
        if (rawObj instanceof Boolean) {
            return new CellConversion(rawObj, false);
        }
        if (rawObj instanceof Byte || rawObj instanceof Short || rawObj instanceof Integer) {
            return new CellConversion(Integer.valueOf(((Number) rawObj).intValue()), false);
        }
        if (rawObj instanceof Long) {
            long val = ((Long) rawObj).longValue();
            if (Math.abs(val) <= MAX_SAFE_JS_INTEGER) {
                return new CellConversion(Long.valueOf(val), false);
            }
            return new CellConversion(Long.toString(val), false);
        }
        if (rawObj instanceof Float || rawObj instanceof Double) {
            double val = ((Number) rawObj).doubleValue();
            if (Double.isFinite(val)) {
                return new CellConversion(Double.valueOf(val), false);
            }
            return new CellConversion(String.valueOf(rawObj), false);
        }
        if (rawObj instanceof BigDecimal) {
            BigDecimal bd = (BigDecimal) rawObj;
            if (bd.scale() <= 0) {
                try {
                    long exact = bd.longValueExact();
                    if (Math.abs(exact) <= MAX_SAFE_JS_INTEGER) {
                        return new CellConversion(Long.valueOf(exact), false);
                    }
                } catch (ArithmeticException ignored) {
                }
            } else if (bd.precision() <= 15) {
                double dbl = bd.doubleValue();
                if (Double.isFinite(dbl) && BigDecimal.valueOf(dbl).compareTo(bd) == 0) {
                    return new CellConversion(Double.valueOf(dbl), false);
                }
            }
            return new CellConversion(bd.toPlainString(), false);
        }
        if (rawObj instanceof Timestamp) {
            return new CellConversion(((Timestamp) rawObj).toLocalDateTime().toString(), false);
        }
        if (rawObj instanceof java.sql.Date) {
            return new CellConversion(((java.sql.Date) rawObj).toLocalDate().toString(), false);
        }
        if (rawObj instanceof Time) {
            return new CellConversion(((Time) rawObj).toLocalTime().toString(), false);
        }
        if (rawObj instanceof java.time.temporal.TemporalAccessor) {
            return new CellConversion(rawObj.toString(), false);
        }
        String display = QueryRunner.displayValue(rawObj, maxCellChars + 1);
        if (display != null && display.length() > maxCellChars) {
            return new CellConversion(display.substring(0, maxCellChars) + "…[truncated]", true);
        }
        return new CellConversion(display, false);
    }

    private static final class CellConversion {
        private final Object value;
        private final boolean truncated;

        private CellConversion(Object value, boolean truncated) {
            this.value = value;
            this.truncated = truncated;
        }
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
