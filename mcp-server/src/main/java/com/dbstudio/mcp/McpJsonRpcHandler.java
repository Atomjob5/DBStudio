package com.dbstudio.mcp;

import com.dbstudio.desktop.logging.SqlLogSupport;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * MCP JSON-RPC 2.0 协议分发器。
 *
 * <p>兼容 MCP 2024-11-05 / 2025-03-26 / 2025-06-18 版本协议握手，负责工具清单生成、
 * 工具调用路由、资源读取和标准错误包装。</p>
 */
public final class McpJsonRpcHandler {
    private static final Logger LOG = LoggerFactory.getLogger(McpJsonRpcHandler.class);
    public static final String LATEST_PROTOCOL_VERSION = "2025-03-26";
    private static final List<String> SUPPORTED_VERSIONS = Collections.unmodifiableList(Arrays.asList(
            "2025-06-18", "2025-03-26", "2024-11-05"));

    private final McpDatabaseService service;
    private final ObjectMapper mapper;
    private final String serverVersion;

    public McpJsonRpcHandler(McpDatabaseService service, ObjectMapper mapper, String serverVersion) {
        this.service = service;
        this.mapper = mapper;
        this.serverVersion = serverVersion == null || serverVersion.trim().isEmpty() ? "1.5.4" : serverVersion;
    }

    public DispatchResult handle(JsonNode request) {
        if (request == null || !request.isObject()) {
            return DispatchResult.response(errorPayload(null, -32600, "Invalid JSON-RPC request", null), false, "");
        }
        JsonNode idNode = request.get("id");
        boolean isNotification = idNode == null || idNode.isNull();
        String method = request.has("method") && request.get("method").isTextual()
                ? request.get("method").asText() : "";
        JsonNode params = request.get("params");

        if (method.isEmpty()) {
            return DispatchResult.response(errorPayload(idNode, -32600, "Missing JSON-RPC method", null), false, "");
        }

        if ("notifications/initialized".equals(method) || "notifications/cancelled".equals(method)) {
            return DispatchResult.accepted();
        }
        if (isNotification && method.startsWith("notifications/")) {
            return DispatchResult.accepted();
        }
        if (isNotification) {
            return DispatchResult.accepted();
        }

        try {
            if ("initialize".equals(method)) {
                String clientVersion = params != null && params.has("protocolVersion")
                        ? params.get("protocolVersion").asText("") : "";
                String negotiated = negotiateProtocolVersion(clientVersion);
                String infoName = "";
                String infoVersion = "";
                if (params != null && params.has("clientInfo") && params.get("clientInfo").isObject()) {
                    JsonNode clientInfo = params.get("clientInfo");
                    infoName = clientInfo.has("name") ? clientInfo.get("name").asText("") : "";
                    infoVersion = clientInfo.has("version") ? clientInfo.get("version").asText("") : "";
                }
                Map<String, Object> result = map(
                        "protocolVersion", negotiated,
                        "capabilities", map(
                                "tools", map("listChanged", true),
                                "resources", map("subscribe", false, "listChanged", true)),
                        "serverInfo", map("name", "dbstudio-mcp", "title", "DBStudio MCP Server",
                                "version", serverVersion),
                        "instructions", "使用 DBStudio MCP 浏览已授权数据库的元信息、验证 SQL 语法、查看执行计划与运行只读查询。"
                                + "所有库操作均为只读；如需修改数据或执行脚本，可使用 open_sql_in_editor 将 SQL 发送至 DBStudio 编辑器由人工确认执行。");
                return DispatchResult.initializeResponse(resultPayload(idNode, result), negotiated, infoName, infoVersion);
            }
            if ("ping".equals(method)) {
                return DispatchResult.response(resultPayload(idNode, Collections.<String, Object>emptyMap()), false, "");
            }
            if ("tools/list".equals(method)) {
                return DispatchResult.response(resultPayload(idNode, map("tools", buildToolDefinitions())), false, "");
            }
            if ("tools/call".equals(method)) {
                return DispatchResult.response(resultPayload(idNode, callTool(params)), false, "");
            }
            if ("resources/list".equals(method)) {
                return DispatchResult.response(resultPayload(idNode, map("resources", buildStaticResources())), false, "");
            }
            if ("resources/templates/list".equals(method)) {
                return DispatchResult.response(
                        resultPayload(idNode, map("resourceTemplates", buildResourceTemplates())), false, "");
            }
            if ("resources/read".equals(method)) {
                return DispatchResult.response(resultPayload(idNode, readResource(params)), false, "");
            }
            return DispatchResult.response(errorPayload(idNode, -32601, "Method not found: " + method, null), false, "");
        } catch (McpToolException toolError) {
            return DispatchResult.response(errorPayload(idNode, -32000, toolError.getMessage(),
                    map("code", toolError.code(), "details", toolError.details())), false, "");
        } catch (Exception exception) {
            LOG.warn("处理 MCP 请求异常 method={}", method, exception);
            return DispatchResult.response(errorPayload(idNode, -32603,
                    SqlLogSupport.sanitizeMessage(exception.getMessage()), null), false, "");
        }
    }

    public String listChangedNotificationsJson() {
        try {
            return mapper.writeValueAsString(map("jsonrpc", "2.0", "method", "notifications/tools/list_changed"));
        } catch (Exception exception) {
            return "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/tools/list_changed\"}";
        }
    }

    public String resourcesChangedNotificationJson() {
        try {
            return mapper.writeValueAsString(map("jsonrpc", "2.0", "method", "notifications/resources/list_changed"));
        } catch (Exception exception) {
            return "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/resources/list_changed\"}";
        }
    }

    private Map<String, Object> callTool(JsonNode params) {
        String name = params != null && params.has("name") ? params.get("name").asText("") : "";
        JsonNode args = params != null && params.has("arguments") ? params.get("arguments") : mapper.createObjectNode();
        if (name.isEmpty()) {
            throw new McpToolException("INVALID_ARGUMENTS", "缺少工具名称 name");
        }
        long startedNanos = System.nanoTime();
        try {
            McpConfig config = service.currentConfig();
            if (McpConfig.ALL_TOOL_NAMES.contains(name) && !config.isToolEnabled(name)) {
                throw new McpToolException("TOOL_DISABLED", "工具已被禁用: " + name);
            }
            Map<String, Object> data;
            if ("list_connections".equals(name)) {
                data = service.listConnections();
            } else if ("list_namespaces".equals(name)) {
                data = service.listNamespaces(args);
            } else if ("search_objects".equals(name)) {
                data = service.searchObjects(args);
            } else if ("describe_object".equals(name)) {
                data = service.describeObject(args);
            } else if ("get_object_ddl".equals(name)) {
                data = service.getObjectDdl(args);
            } else if ("validate_sql".equals(name)) {
                data = service.validateSql(args);
            } else if ("explain_sql".equals(name)) {
                data = service.explainSql(args);
            } else if ("execute_query".equals(name)) {
                data = service.executeQuery(args);
            } else if ("open_sql_in_editor".equals(name)) {
                data = service.openSqlInEditor(args);
            } else if ("get_active_editor_context".equals(name)) {
                data = service.getActiveEditorContext();
            } else {
                throw new McpToolException("UNKNOWN_TOOL", "未知工具: " + name);
            }
            if (!data.containsKey("elapsedMs")) {
                Map<String, Object> enriched = new LinkedHashMap<String, Object>(data);
                enriched.put("elapsedMs", Long.valueOf((System.nanoTime() - startedNanos) / 1_000_000L));
                data = enriched;
            }
            String text = mapper.writeValueAsString(data);
            return map(
                    "content", Collections.singletonList(map("type", "text", "text", text)),
                    "structuredContent", data,
                    "isError", false);
        } catch (McpToolException toolException) {
            return toolErrorResult(toolException.code(), toolException.getMessage(), toolException.details());
        } catch (Exception exception) {
            LOG.warn("执行 MCP 工具失败 tool={}", name, exception);
            return toolErrorResult("EXECUTION_FAILED", SqlLogSupport.sanitizeMessage(exception.getMessage()),
                    buildFailureDetails(exception));
        }
    }

    private static Map<String, Object> buildFailureDetails(Throwable failure) {
        SQLException sqlEx = findSqlException(failure);
        if (sqlEx != null) {
            return McpDatabaseService.sqlExceptionDetails(sqlEx, "");
        }
        Map<String, Object> details = new LinkedHashMap<String, Object>();
        if (failure != null) {
            details.put("errorClass", failure.getClass().getSimpleName());
        }
        return details;
    }

    private static SQLException findSqlException(Throwable failure) {
        Throwable cursor = failure;
        int depth = 0;
        while (cursor != null && depth < 8) {
            if (cursor instanceof SQLException) {
                return (SQLException) cursor;
            }
            cursor = cursor.getCause();
            depth++;
        }
        return null;
    }

    private Map<String, Object> toolErrorResult(String code, String message, Map<String, Object> details) {
        Map<String, Object> payload = map("code", code, "message", message, "details", details);
        String text;
        try {
            text = mapper.writeValueAsString(payload);
        } catch (Exception ignored) {
            text = code + ": " + message;
        }
        return map(
                "content", Collections.singletonList(map("type", "text", "text", text)),
                "isError", true);
    }

    private List<Map<String, Object>> buildToolDefinitions() {
        McpConfig config;
        try {
            config = service.currentConfig();
        } catch (Exception ignored) {
            config = McpConfig.defaults();
        }

        List<Map<String, Object>> enabled = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> def : allToolDefinitions(config)) {
            String name = String.valueOf(def.get("name"));
            if (config.isToolEnabled(name)) {
                enabled.add(def);
            }
        }
        return enabled;
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> toolCatalog() {
        List<Map<String, Object>> all = allToolDefinitions();
        List<Map<String, Object>> catalog = new ArrayList<Map<String, Object>>(all.size());
        for (Map<String, Object> def : all) {
            String name = String.valueOf(def.get("name"));
            String description = String.valueOf(def.get("description"));
            Map<String, Object> inputSchema = (Map<String, Object>) def.get("inputSchema");
            Map<String, Object> properties = inputSchema == null ? null
                    : (Map<String, Object>) inputSchema.get("properties");
            List<String> requiredList = inputSchema == null ? null
                    : (List<String>) inputSchema.get("required");

            List<Map<String, Object>> parameters = new ArrayList<Map<String, Object>>();
            if (properties != null) {
                for (Map.Entry<String, Object> entry : properties.entrySet()) {
                    String paramName = entry.getKey();
                    Map<String, Object> propMap = (Map<String, Object>) entry.getValue();
                    String rawType = propMap != null && propMap.get("type") != null
                            ? String.valueOf(propMap.get("type")) : "string";
                    String displayType = rawType;
                    if ("array".equals(rawType) && propMap != null && propMap.get("items") instanceof Map) {
                        Object itemType = ((Map<String, Object>) propMap.get("items")).get("type");
                        if (itemType != null && !String.valueOf(itemType).isEmpty()) {
                            displayType = String.valueOf(itemType) + "[]";
                        }
                    }
                    String paramDesc = propMap != null && propMap.get("description") != null
                            ? String.valueOf(propMap.get("description")) : "";
                    boolean required = requiredList != null && requiredList.contains(paramName);
                    parameters.add(map(
                            "name", paramName,
                            "type", displayType,
                            "description", paramDesc,
                            "required", Boolean.valueOf(required)));
                }
            }
            catalog.add(map(
                    "name", name,
                    "description", description,
                    "parameters", parameters));
        }
        return catalog;
    }

    public List<Map<String, Object>> allToolDefinitions() {
        return allToolDefinitions(null);
    }

    private List<Map<String, Object>> allToolDefinitions(McpConfig config) {
        List<Map<String, Object>> tools = new ArrayList<Map<String, Object>>();
        tools.add(toolDef(
                McpConfig.TOOL_LIST_CONNECTIONS,
                "列出当前被授权给 MCP 使用的数据库连接（包含所属系统、环境、数据库类型和连接ID）",
                schema(Collections.<String, Object>emptyMap(), Collections.<String>emptyList()),
                readOnlyAnnotations()));

        tools.add(toolDef(
                McpConfig.TOOL_LIST_NAMESPACES,
                "列出指定连接下可见的数据库或 Schema 命名空间列表",
                schema(map("connectionId", prop("string", "由 list_connections 返回的连接 ID")),
                        Collections.singletonList("connectionId")),
                readOnlyAnnotations()));

        tools.add(toolDef(
                McpConfig.TOOL_SEARCH_OBJECTS,
                "在指定连接和命名空间中按关键字与对象类型分页检索表、视图、存储过程等数据库对象",
                schema(map(
                        "connectionId", prop("string", "连接 ID"),
                        "namespace", prop("string", "可选，目标数据库或 Schema 名称，默认当前命名空间"),
                        "objectTypes", arrayProp("可选对象类型列表，如 TABLE、VIEW、PROCEDURE、FUNCTION、PACKAGE、TRIGGER、SEQUENCE"),
                        "keyword", prop("string", "可选，按名称或备注模糊过滤"),
                        "limit", intProp("可选，每页最大返回条数（1-200，默认50）"),
                        "offset", intProp("可选，分页偏移量（默认0）"),
                        "compact", prop("boolean", "可选，轻量模式，仅返回 type 与 name，减少大 Schema 上下文体积（默认 false）")),
                        Collections.singletonList("connectionId")),
                readOnlyAnnotations()));

        tools.add(toolDef(
                McpConfig.TOOL_DESCRIBE_OBJECT,
                "一次返回指定表或视图的字段列表、主键/唯一键、索引以及可选分区信息",
                schema(map(
                        "connectionId", prop("string", "连接 ID"),
                        "namespace", prop("string", "可选，数据库或 Schema 名称"),
                        "objectName", prop("string", "表或视图名称"),
                        "includePartitions", prop("boolean", "可选，是否附带分区概览（默认 false）")),
                        Arrays.asList("connectionId", "objectName")),
                readOnlyAnnotations()));

        tools.add(toolDef(
                McpConfig.TOOL_GET_OBJECT_DDL,
                "获取指定表、视图、存储过程、函数、包或触发器的定义 DDL 源码",
                schema(map(
                        "connectionId", prop("string", "连接 ID"),
                        "namespace", prop("string", "可选，数据库或 Schema 名称"),
                        "objectName", prop("string", "对象名称"),
                        "objectType", prop("string", "可选，对象类型，如 TABLE、VIEW、PROCEDURE、FUNCTION、TRIGGER")),
                        Arrays.asList("connectionId", "objectName")),
                readOnlyAnnotations()));

        tools.add(toolDef(
                McpConfig.TOOL_VALIDATE_SQL,
                "按目标数据库方言校验 SQL 语法、拆分语句并检查只读与高危 DML 风险（requiresWhereConfirmation 面向交由编辑器人工执行前的风险提示）；开启 checkSchema=true 时可通过只读连接做不执行的表/列存在性校验",
                schema(map(
                        "connectionId", prop("string", "连接 ID"),
                        "sql", prop("string", "待校验的 SQL 脚本或单条语句"),
                        "checkSchema", prop("boolean", "可选，是否连库做不执行的表/列语义校验（默认 false，仅支持单条只读查询）"),
                        "namespace", prop("string", "可选，checkSchema=true 时使用的目标数据库或 Schema")),
                        Arrays.asList("connectionId", "sql")),
                readOnlyAnnotations()));

        tools.add(toolDef(
                McpConfig.TOOL_EXPLAIN_SQL,
                "获取单条 SQL 的数据库估算执行计划（不实际执行目标语句）",
                schema(map(
                        "connectionId", prop("string", "连接 ID"),
                        "sql", prop("string", "待分析的单条 SQL"),
                        "namespace", prop("string", "可选，执行计划使用的当前数据库或 Schema")),
                        Arrays.asList("connectionId", "sql")),
                readOnlyAnnotations()));

        String maxRowsDesc = config != null
                ? "可选，最大返回行数（当前全局上限 " + config.limits().maxRows() + "，默认 " + config.limits().maxRows() + "）"
                : "可选，最大返回行数（受全局上限约束，默认100）";
        tools.add(toolDef(
                McpConfig.TOOL_EXECUTE_QUERY,
                "执行单条只读 SQL 查询（SELECT / WITH SELECT / SHOW / DESCRIBE / EXPLAIN），强制超时、行数上限与字段截断；支持 offset 分页与 valueFormat=\"typed\" 类型化输出",
                schema(map(
                        "connectionId", prop("string", "连接 ID"),
                        "sql", prop("string", "单条只读查询语句"),
                        "namespace", prop("string", "可选，执行查询前切换的数据库或 Schema"),
                        "maxRows", intProp(maxRowsDesc),
                        "offset", intProp("可选，分页跳过行数（默认 0，上限 10000）"),
                        "valueFormat", prop("string", "可选，结果值格式：\"string\"（默认，兼容全字符串）或 \"typed\"（按列返回数字/布尔/ISO时间/null）")),
                        Arrays.asList("connectionId", "sql")),
                readOnlyAnnotations()));

        tools.add(toolDef(
                McpConfig.TOOL_OPEN_SQL_IN_EDITOR,
                "将 SQL 发送到 DBStudio 工作台编辑器并回执目标 editorId 与标题；支持 mode=\"new_tab\"（默认新建未保存草稿页）或 mode=\"replace_active\"（更新当前激活标签并自动打开独立 Diff 对比标签支持一键恢复原稿），绝不自动执行",
                schema(map(
                        "sql", prop("string", "要写入编辑器的 SQL 内容"),
                        "connectionId", prop("string", "可选，自动绑定到标签页的已授权连接 ID"),
                        "namespace", prop("string", "可选，提示性的命名空间名称"),
                        "title", prop("string", "可选，新建标签页标题"),
                        "mode", prop("string", "可选，写入模式：\"new_tab\"（默认，新建草稿页，不弹 Diff）或 \"replace_active\"（更新当前激活标签并弹出独立 Diff 标签页）")),
                        Collections.singletonList("sql")),
                map("readOnlyHint", false, "destructiveHint", false, "idempotentHint", false, "openWorldHint", false)));

        tools.add(toolDef(
                McpConfig.TOOL_GET_ACTIVE_EDITOR_CONTEXT,
                "获取 DBStudio 当前激活 SQL 标签页中的完整 SQL、鼠标选区文本、光标所在当前语句及绑定连接",
                schema(Collections.<String, Object>emptyMap(), Collections.<String>emptyList()),
                readOnlyAnnotations()));

        return tools;
    }

    private List<Map<String, Object>> buildStaticResources() {
        return Collections.singletonList(map(
                "uri", "dbstudio://connections",
                "name", "DBStudio Authorized Connections",
                "description", "当前被授权给 MCP 访问的 DBStudio 数据库连接列表",
                "mimeType", "application/json"));
    }

    private List<Map<String, Object>> buildResourceTemplates() {
        return Collections.singletonList(map(
                "uriTemplate", "dbstudio://connections/{connectionId}/namespaces/{namespace}/objects/{objectName}",
                "name", "DBStudio Object Structure",
                "description", "读取指定数据库表或视图的字段、主键和索引结构快照",
                "mimeType", "application/json"));
    }

    private Map<String, Object> readResource(JsonNode params) throws Exception {
        String uri = params != null && params.has("uri") ? params.get("uri").asText("") : "";
        if (uri.isEmpty()) {
            throw new McpToolException("INVALID_ARGUMENTS", "缺少资源 URI");
        }
        String text;
        if ("dbstudio://connections".equals(uri)) {
            text = mapper.writeValueAsString(service.listConnections());
        } else if (uri.startsWith("dbstudio://connections/")) {
            String rest = uri.substring("dbstudio://connections/".length());
            String[] parts = rest.split("/", -1);
            if (parts.length != 5 || !"namespaces".equals(parts[1]) || !"objects".equals(parts[3])) {
                throw new McpToolException("RESOURCE_NOT_FOUND", "无法识别的资源 URI: " + uri);
            }
            Map<String, Object> argMap = map(
                    "connectionId", urlDecode(parts[0]),
                    "namespace", urlDecode(parts[2]),
                    "objectName", urlDecode(parts[4]));
            text = mapper.writeValueAsString(service.describeObject(mapper.valueToTree(argMap)));
        } else {
            throw new McpToolException("RESOURCE_NOT_FOUND", "资源不存在: " + uri);
        }
        return map("contents", Collections.singletonList(map(
                "uri", uri,
                "mimeType", "application/json",
                "text", text)));
    }

    private static String urlDecode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8.name());
        } catch (Exception ignored) {
            return value;
        }
    }

    private static String negotiateProtocolVersion(String clientVersion) {
        if (clientVersion != null && SUPPORTED_VERSIONS.contains(clientVersion.trim())) {
            return clientVersion.trim();
        }
        return LATEST_PROTOCOL_VERSION;
    }

    private static Map<String, Object> toolDef(String name, String description,
                                               Map<String, Object> inputSchema,
                                               Map<String, Object> annotations) {
        return map(
                "name", name,
                "description", description,
                "inputSchema", inputSchema,
                "annotations", annotations);
    }

    private static Map<String, Object> readOnlyAnnotations() {
        return map("readOnlyHint", true, "destructiveHint", false, "idempotentHint", true, "openWorldHint", false);
    }

    private static Map<String, Object> schema(Map<String, Object> properties, List<String> required) {
        Map<String, Object> out = map("type", "object", "properties", properties);
        if (required != null && !required.isEmpty()) {
            out.put("required", required);
        }
        return out;
    }

    private static Map<String, Object> prop(String type, String description) {
        return map("type", type, "description", description);
    }

    private static Map<String, Object> intProp(String description) {
        return map("type", "integer", "description", description);
    }

    private static Map<String, Object> arrayProp(String description) {
        return map("type", "array", "items", map("type", "string"), "description", description);
    }

    private static Map<String, Object> resultPayload(JsonNode id, Object result) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("jsonrpc", "2.0");
        payload.put("id", id);
        payload.put("result", result);
        return payload;
    }

    private static Map<String, Object> errorPayload(JsonNode id, int code, String message, Object data) {
        Map<String, Object> error = new LinkedHashMap<String, Object>();
        error.put("code", code);
        error.put("message", message);
        if (data != null) error.put("data", data);
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("jsonrpc", "2.0");
        payload.put("id", id);
        payload.put("error", error);
        return payload;
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            result.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return result;
    }

    public static final class DispatchResult {
        private final boolean acceptedOnly;
        private final boolean initialize;
        private final String negotiatedProtocolVersion;
        private final String clientName;
        private final String clientVersion;
        private final Map<String, Object> payload;

        private DispatchResult(boolean acceptedOnly, boolean initialize,
                               String negotiatedProtocolVersion, String clientName,
                               String clientVersion, Map<String, Object> payload) {
            this.acceptedOnly = acceptedOnly;
            this.initialize = initialize;
            this.negotiatedProtocolVersion = negotiatedProtocolVersion;
            this.clientName = clientName == null ? "" : clientName;
            this.clientVersion = clientVersion == null ? "" : clientVersion;
            this.payload = payload;
        }

        public static DispatchResult accepted() {
            return new DispatchResult(true, false, "", "", "", null);
        }

        public static DispatchResult response(Map<String, Object> payload, boolean initialize, String protocolVersion) {
            return new DispatchResult(false, initialize, protocolVersion == null ? "" : protocolVersion, "", "", payload);
        }

        public static DispatchResult initializeResponse(Map<String, Object> payload, String protocolVersion,
                                                        String clientName, String clientVersion) {
            return new DispatchResult(false, true, protocolVersion == null ? "" : protocolVersion,
                    clientName, clientVersion, payload);
        }

        public boolean isAcceptedOnly() { return acceptedOnly; }
        public boolean isInitialize() { return initialize; }
        public String negotiatedProtocolVersion() { return negotiatedProtocolVersion; }
        public String clientName() { return clientName; }
        public String clientVersion() { return clientVersion; }
        public Map<String, Object> payload() { return payload; }
    }
}
