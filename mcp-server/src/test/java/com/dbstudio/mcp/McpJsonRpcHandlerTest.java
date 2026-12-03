package com.dbstudio.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.dbstudio.desktop.ProviderRegistry;
import com.dbstudio.desktop.persistence.AppDatabase;
import com.dbstudio.desktop.persistence.ConnectionCatalogRepository;
import com.dbstudio.desktop.persistence.ConnectionCatalogRepository.EnvironmentEntry;
import com.dbstudio.desktop.persistence.ConnectionCatalogRepository.SystemEntry;
import com.dbstudio.desktop.persistence.ConnectionProfileRepository;
import com.dbstudio.desktop.persistence.SettingsRepository;
import com.dbstudio.desktop.security.MemorySecretStore;
import com.dbstudio.spi.ConnectionProfile;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class McpJsonRpcHandlerTest {

    @Test
    void handlesLifecycleMetadataReadOnlyQueriesAndEditorBridge(@TempDir Path tempDir) throws Exception {
        Path sqliteDb = tempDir.resolve("orders.db");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + sqliteDb);
             Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE orders (id INTEGER PRIMARY KEY, customer TEXT NOT NULL, amount INTEGER)");
            stmt.execute("INSERT INTO orders(id, customer, amount) VALUES (1, 'Alice', 100), (2, 'Bob', 250), (3, 'Carol', 300)");
        }

        ObjectMapper mapper = new ObjectMapper();
        try (AppDatabase appDb = new AppDatabase(tempDir.resolve("app"));
             McpJdbcPool pool = new McpJdbcPool(new MemorySecretStore())) {
            MemorySecretStore secrets = new MemorySecretStore();
            SettingsRepository settings = new SettingsRepository(appDb);
            ConnectionCatalogRepository catalog = new ConnectionCatalogRepository(appDb);
            ConnectionProfileRepository profiles = new ConnectionProfileRepository(appDb, mapper);
            ProviderRegistry providers = new ProviderRegistry();

            SystemEntry sys = catalog.createSystem("核心系统");
            EnvironmentEntry env = catalog.createEnvironment(sys.id(), "本地测试");
            UUID sqliteId = UUID.randomUUID();
            Map<String, String> connSettings = new LinkedHashMap<String, String>();
            connSettings.put("filePath", sqliteDb.toString());
            connSettings.put("timeoutSeconds", "10");
            profiles.save(new ConnectionProfile(sqliteId, "sqlite", "订单库", connSettings, null),
                    false, env.id());

            McpConfigService configService = new McpConfigService(settings, secrets, mapper);
            configService.saveConfig(new McpConfig(
                    Boolean.TRUE, Boolean.TRUE,
                    new McpConfig.Scope(Collections.singletonList(sys.id()),
                            Collections.<String>emptyList(), Collections.<String>emptyList()),
                    new McpConfig.Limits(2, 30, 500, 65536),
                    new McpConfig.EditorBridgeConfig(Boolean.TRUE, Boolean.TRUE)));

            AtomicReference<String> openedSql = new AtomicReference<String>("");
            McpEditorBridge bridge = new McpEditorBridge() {
                @Override public OpenSqlResult openSqlInEditor(String connectionId, String namespace, String title, String sql) {
                    openedSql.set(sql);
                    return new OpenSqlResult(true, "ws-1", "默认工作区", "ok");
                }
                @Override public EditorContextSnapshot captureActiveEditorContext() {
                    return new EditorContextSnapshot(true, "live_editor", "ws-1", "ed-1", "查询1",
                            sqliteId.toString(), "main", "SELECT * FROM orders;", "SELECT * FROM orders",
                            "SELECT * FROM orders", 5, "");
                }
            };

            McpAccessPolicy policy = new McpAccessPolicy(catalog, profiles, providers, secrets);
            McpDatabaseService service = new McpDatabaseService(configService, policy, pool, bridge);
            McpJsonRpcHandler handler = new McpJsonRpcHandler(service, mapper, "1.5.2");

            // 1. initialize
            McpJsonRpcHandler.DispatchResult init = handler.handle(mapper.readTree(
                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-03-26\",\"clientInfo\":{\"name\":\"codex\",\"version\":\"1.2.0\"}}}"));
            assertTrue(init.isInitialize());
            assertEquals("2025-03-26", init.negotiatedProtocolVersion());
            assertEquals("codex", init.clientName());
            assertEquals("1.2.0", init.clientVersion());

            // 2. tools/list
            McpJsonRpcHandler.DispatchResult listTools = handler.handle(mapper.readTree(
                    "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}"));
            JsonNode tools = mapper.valueToTree(listTools.payload()).get("result").get("tools");
            assertEquals(10, tools.size());
            JsonNode execTool = null;
            for (JsonNode tool : tools) {
                if ("execute_query".equals(tool.get("name").asText())) {
                    execTool = tool;
                    break;
                }
            }
            assertNotNull(execTool);
            String maxRowsDesc = execTool.path("inputSchema").path("properties").path("maxRows").path("description").asText();
            assertTrue(maxRowsDesc.contains("2"), "Expected maxRows description to reflect active limit 2: " + maxRowsDesc);

            // 3. list_connections
            JsonNode conns = callTool(handler, mapper, 3, "list_connections", "{}");
            assertEquals(1, conns.get("total").asInt());
            assertEquals(sqliteId.toString(), conns.get("connections").get(0).get("connectionId").asText());

            // 3b. search_objects default vs compact mode
            JsonNode searchDefault = callTool(handler, mapper, 301, "search_objects",
                    "{\"connectionId\":\"" + sqliteId + "\"}");
            assertFalse(searchDefault.get("compact").asBoolean());
            assertFalse(searchDefault.get("truncated").asBoolean());
            assertEquals("", searchDefault.get("truncationReason").asText());
            JsonNode defaultItem = searchDefault.get("items").get(0);
            assertEquals("orders", defaultItem.get("name").asText());
            assertFalse(defaultItem.has("remarks"));
            assertFalse(defaultItem.has("catalog"));

            JsonNode searchCompact = callTool(handler, mapper, 302, "search_objects",
                    "{\"connectionId\":\"" + sqliteId + "\",\"compact\":true}");
            assertTrue(searchCompact.get("compact").asBoolean());
            JsonNode compactItem = searchCompact.get("items").get(0);
            assertEquals(2, compactItem.size());
            assertEquals("TABLE", compactItem.get("type").asText());
            assertEquals("orders", compactItem.get("name").asText());

            // 4. describe_object
            JsonNode desc = callTool(handler, mapper, 4, "describe_object",
                    "{\"connectionId\":\"" + sqliteId + "\",\"objectName\":\"orders\"}");
            assertEquals(3, desc.get("columns").size());

            // 5. execute_query with maxRows=1000 clamps transparently to globalMaxRows=2
            JsonNode queryResult = callTool(handler, mapper, 5, "execute_query",
                    "{\"connectionId\":\"" + sqliteId + "\",\"sql\":\"SELECT id, customer FROM orders ORDER BY id\",\"maxRows\":1000}");
            assertEquals(2, queryResult.get("rowCount").asInt());
            assertEquals(2, queryResult.get("effectiveMaxRows").asInt());
            assertEquals(2, queryResult.get("globalMaxRows").asInt());
            assertTrue(queryResult.get("maxRowsClamped").asBoolean());
            assertTrue(queryResult.get("warning").asText().contains("1000"));
            assertTrue(queryResult.get("warning").asText().contains("2"));
            assertTrue(queryResult.get("truncated").asBoolean());
            assertEquals("maxRows", queryResult.get("truncationReason").asText());

            // 6. execute_query rejects DELETE
            McpJsonRpcHandler.DispatchResult deleteAttempt = handler.handle(mapper.readTree(
                    "{\"jsonrpc\":\"2.0\",\"id\":6,\"method\":\"tools/call\",\"params\":{\"name\":\"execute_query\",\"arguments\":{\"connectionId\":\""
                            + sqliteId + "\",\"sql\":\"DELETE FROM orders\"}}}"));
            JsonNode deleteResult = mapper.valueToTree(deleteAttempt.payload()).get("result");
            assertTrue(deleteResult.get("isError").asBoolean());
            assertTrue(deleteResult.get("content").get(0).get("text").asText().contains("NON_QUERY_FORBIDDEN"));

            // 7. validate_sql offline
            JsonNode valid = callTool(handler, mapper, 7, "validate_sql",
                    "{\"connectionId\":\"" + sqliteId + "\",\"sql\":\"UPDATE orders SET amount = 1\"}");
            assertFalse(valid.get("readOnlyAllowed").asBoolean());
            assertTrue(valid.get("statements").get(0).get("requiresWhereConfirmation").asBoolean());

            // 8. open_sql_in_editor
            JsonNode opened = callTool(handler, mapper, 8, "open_sql_in_editor",
                    "{\"connectionId\":\"" + sqliteId + "\",\"title\":\"AI 优化\",\"sql\":\"SELECT id FROM orders\"}");
            assertTrue(opened.get("opened").asBoolean());
            assertFalse(opened.get("autoExecuted").asBoolean());
            assertEquals("SELECT id FROM orders", openedSql.get());

            // 9. get_active_editor_context
            JsonNode ctx = callTool(handler, mapper, 9, "get_active_editor_context", "{}");
            assertTrue(ctx.get("available").asBoolean());
            assertTrue(ctx.get("connectionAuthorized").asBoolean());
            assertEquals("SELECT * FROM orders", ctx.get("selectedSql").asText());

            // 10. resources/read
            McpJsonRpcHandler.DispatchResult resRead = handler.handle(mapper.readTree(
                    "{\"jsonrpc\":\"2.0\",\"id\":10,\"method\":\"resources/read\",\"params\":{\"uri\":\"dbstudio://connections/"
                            + sqliteId + "/namespaces/main/objects/orders\"}}"));
            JsonNode contents = mapper.valueToTree(resRead.payload()).get("result").get("contents");
            assertNotNull(contents);
            assertTrue(contents.get(0).get("text").asText().contains("customer"));

            // 11. disabledTools hides tool from tools/list and returns TOOL_DISABLED on tools/call
            configService.saveConfig(new McpConfig(
                    Boolean.TRUE, Boolean.TRUE,
                    new McpConfig.Scope(Collections.singletonList(sys.id()),
                            Collections.<String>emptyList(), Collections.<String>emptyList()),
                    new McpConfig.Limits(2, 30, 500, 65536, 5),
                    new McpConfig.EditorBridgeConfig(Boolean.TRUE, Boolean.TRUE),
                    Arrays.asList("explain_sql", "get_active_editor_context")));
            McpJsonRpcHandler.DispatchResult filteredTools = handler.handle(mapper.readTree(
                    "{\"jsonrpc\":\"2.0\",\"id\":11,\"method\":\"tools/list\"}"));
            JsonNode filteredToolsNode = mapper.valueToTree(filteredTools.payload()).get("result").get("tools");
            assertEquals(8, filteredToolsNode.size());

            McpJsonRpcHandler.DispatchResult disabledCall = handler.handle(mapper.readTree(
                    "{\"jsonrpc\":\"2.0\",\"id\":12,\"method\":\"tools/call\",\"params\":{\"name\":\"explain_sql\",\"arguments\":{\"connectionId\":\""
                            + sqliteId + "\",\"sql\":\"SELECT 1\"}}}"));
            JsonNode disabledResult = mapper.valueToTree(disabledCall.payload()).get("result");
            assertTrue(disabledResult.get("isError").asBoolean());
            assertTrue(disabledResult.get("content").get(0).get("text").asText().contains("TOOL_DISABLED"));
        }
    }

    private static JsonNode callTool(McpJsonRpcHandler handler, ObjectMapper mapper, int id,
                                     String name, String argsJson) throws Exception {
        String req = "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/call\",\"params\":{\"name\":\""
                + name + "\",\"arguments\":" + argsJson + "}}";
        McpJsonRpcHandler.DispatchResult res = handler.handle(mapper.readTree(req));
        JsonNode resultNode = mapper.valueToTree(res.payload()).get("result");
        assertFalse(resultNode.get("isError").asBoolean(), "Tool failed: " + resultNode.toString());
        return resultNode.get("structuredContent");
    }
}
