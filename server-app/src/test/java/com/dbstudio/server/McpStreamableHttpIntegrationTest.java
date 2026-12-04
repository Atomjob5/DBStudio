package com.dbstudio.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "dbstudio.open-browser=false",
        "dbstudio.local-access-token.enabled=true",
        "dbstudio.secret-store=memory",
        "dbstudio.data-directory=${java.io.tmpdir}/dbstudio-mcp-test-${random.uuid}"
})
class McpStreamableHttpIntegrationTest {
    @TempDir Path tempDir;

    @LocalServerPort int port;
    @Autowired TestRestTemplate http;
    @Autowired LocalAccessToken token;
    @Autowired ObjectMapper mapper;

    private String clientId;

    @Test
    @SuppressWarnings("unchecked")
    void endToEndMcpStreamableHttpToolsResourcesSseAndEditorBridge() throws Exception {
        Path dbFile = tempDir.toRealPath().resolve("mcp-demo.sqlite");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE users (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, email TEXT)");
            statement.execute("INSERT INTO users(name, email) VALUES ('Alice', 'alice@example.com'), ('Bob', 'bob@example.com')");
        }

        // 1. Disabled MCP returns 503; cross-site Origin returns 403
        ResponseEntity<String> disabledResp = postMcp(null, null, null,
                jsonRpc(1, "initialize", Collections.singletonMap("protocolVersion", "2025-03-26")));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, disabledResp.getStatusCode());
        assertTrue(disabledResp.getBody().contains("MCP_DISABLED"));

        String pingPayload = jsonRpc(1, "ping", Collections.<String, Object>emptyMap());
        String crossSiteRawResponse = sendRawHttpPost(port, "/mcp", "http://evil.example.com", pingPayload);
        assertTrue(crossSiteRawResponse.startsWith("HTTP/1.1 403"), crossSiteRawResponse);
        assertTrue(crossSiteRawResponse.contains("LOCAL_ACCESS_REQUIRED"), crossSiteRawResponse);

        // 2. Authenticate browser session, create workspace & SQLite connection profile
        String cookie = authenticate();
        String workspaceId = UUID.randomUUID().toString();
        adminExchange(HttpMethod.PUT, "/api/v1/workspaces/" + workspaceId, Collections.<String, Object>emptyMap(), cookie);
        openWorkspace(workspaceId, cookie);

        Map<String, Object> bootstrap = adminExchange(
                HttpMethod.GET, "/api/v1/bootstrap?workspaceId=" + workspaceId, null, cookie);
        String environmentId = String.valueOf(((Map<String, Object>)
                ((List<Object>) bootstrap.get("environments")).get(0)).get("id"));

        Map<String, Object> profileBody = new LinkedHashMap<String, Object>();
        profileBody.put("providerId", "sqlite");
        profileBody.put("name", "MCP SQLite Demo");
        profileBody.put("environmentId", environmentId);
        profileBody.put("settings", map("filePath", dbFile.toString(), "timeoutSeconds", "10"));
        profileBody.put("rememberPassword", false);
        Map<String, Object> savedProfile = adminExchange(
                HttpMethod.POST, "/api/v1/workspaces/" + workspaceId + "/connection-profiles", profileBody, cookie);
        String profileId = String.valueOf(savedProfile.get("id"));

        // 3. Configure MCP enabled + authorize profileId + enable both editor bridge flags
        Map<String, Object> initialMcpStatus = adminExchange(HttpMethod.GET, "/api/v1/mcp/config", null, cookie);
        assertEquals(Boolean.FALSE, ((Map<String, Object>) initialMcpStatus.get("config")).get("enabled"));
        List<Map<String, Object>> catalogTools = (List<Map<String, Object>>) initialMcpStatus.get("tools");
        assertNotNull(catalogTools);
        assertEquals(10, catalogTools.size());
        Map<String, Object> catalogSearchTool = catalogTools.stream()
                .filter(item -> "search_objects".equals(item.get("name")))
                .findFirst()
                .orElseThrow(AssertionError::new);
        List<Map<String, Object>> searchParams = (List<Map<String, Object>>) catalogSearchTool.get("parameters");
        assertTrue(searchParams.stream().anyMatch(p ->
                "connectionId".equals(p.get("name"))
                        && "string".equals(p.get("type"))
                        && Boolean.TRUE.equals(p.get("required"))));
        assertTrue(searchParams.stream().anyMatch(p ->
                "objectTypes".equals(p.get("name")) && "string[]".equals(p.get("type"))));

        Map<String, Object> updateBody = buildMcpConfigPayload(
                true, true, Collections.singletonList(profileId), true, true);
        Map<String, Object> updatedStatus = adminExchange(HttpMethod.PUT, "/api/v1/mcp/config", updateBody, cookie);
        assertEquals(Boolean.TRUE, ((Map<String, Object>) updatedStatus.get("config")).get("enabled"));
        assertEquals(Boolean.TRUE, updatedStatus.get("tokenConfigured"));
        assertEquals(1, ((Number) ((Map<String, Object>) updatedStatus.get("summary")).get("connectionCount")).intValue());

        // 4. Missing/wrong Bearer token -> 401 with WWW-Authenticate
        ResponseEntity<String> missingAuth = postMcp(null, null, null,
                jsonRpc(1, "initialize", Collections.singletonMap("protocolVersion", "2025-03-26")));
        assertEquals(HttpStatus.UNAUTHORIZED, missingAuth.getStatusCode());
        assertEquals("Bearer realm=\"dbstudio-mcp\"", missingAuth.getHeaders().getFirst("WWW-Authenticate"));

        ResponseEntity<String> wrongAuth = postMcp("wrong-token", null, null,
                jsonRpc(1, "initialize", Collections.singletonMap("protocolVersion", "2025-03-26")));
        assertEquals(HttpStatus.UNAUTHORIZED, wrongAuth.getStatusCode());

        // 5. Reveal token, initialize session, and send notifications/initialized
        Map<String, Object> revealed = adminExchange(
                HttpMethod.POST, "/api/v1/mcp/token/reveal", Collections.<String, Object>emptyMap(), cookie);
        String bearerToken = String.valueOf(revealed.get("token"));
        assertTrue(bearerToken.startsWith("dbst_"));

        ResponseEntity<String> initResp = postMcp(bearerToken, null, null,
                jsonRpc(1, "initialize", Collections.singletonMap("protocolVersion", "2025-03-26")));
        assertEquals(HttpStatus.OK, initResp.getStatusCode());
        String sessionId = initResp.getHeaders().getFirst(McpHttpController.HEADER_SESSION_ID);
        assertNotNull(sessionId);
        assertEquals("2025-03-26", initResp.getHeaders().getFirst(McpHttpController.HEADER_PROTOCOL_VERSION));

        JsonNode initJson = mapper.readTree(initResp.getBody());
        assertEquals("dbstudio-mcp", initJson.path("result").path("serverInfo").path("name").asText());

        String initializedNotif = mapper.writeValueAsString(map("jsonrpc", "2.0", "method", "notifications/initialized"));
        ResponseEntity<String> notifResp = postMcp(bearerToken, sessionId, null, initializedNotif);
        assertEquals(HttpStatus.ACCEPTED, notifResp.getStatusCode());

        // 6. Missing sessionId -> 400; unknown sessionId -> 404
        ResponseEntity<String> missingSessionResp = postMcp(
                bearerToken, null, null, jsonRpc(2, "tools/list", Collections.<String, Object>emptyMap()));
        assertEquals(HttpStatus.BAD_REQUEST, missingSessionResp.getStatusCode());

        ResponseEntity<String> invalidSessionResp = postMcp(
                bearerToken, "non-existent-session", null,
                jsonRpc(3, "tools/list", Collections.<String, Object>emptyMap()));
        assertEquals(HttpStatus.NOT_FOUND, invalidSessionResp.getStatusCode());

        // 7. GET /mcp with Accept: text/event-stream: invalid session -> 404 (not 406)
        HttpURLConnection badSse = (HttpURLConnection) new URL(url("/mcp")).openConnection();
        badSse.setRequestMethod("GET");
        badSse.setRequestProperty("Accept", "text/event-stream");
        badSse.setRequestProperty("Authorization", "Bearer " + bearerToken);
        badSse.setRequestProperty(McpHttpController.HEADER_SESSION_ID, "non-existent-session");
        try {
            assertEquals(404, badSse.getResponseCode());
        } finally {
            badSse.disconnect();
        }

        // Valid SSE stream receives notifications/tools/list_changed on config update
        HttpURLConnection sseConn = (HttpURLConnection) new URL(url("/mcp")).openConnection();
        sseConn.setRequestMethod("GET");
        sseConn.setRequestProperty("Accept", "text/event-stream");
        sseConn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        sseConn.setRequestProperty(McpHttpController.HEADER_SESSION_ID, sessionId);
        sseConn.setReadTimeout(10_000);
        try {
            assertEquals(200, sseConn.getResponseCode());
            assertTrue(sseConn.getContentType().startsWith("text/event-stream"));
            BufferedReader sseReader = new BufferedReader(
                    new InputStreamReader(sseConn.getInputStream(), StandardCharsets.UTF_8));
            String commentLine = sseReader.readLine();
            assertEquals(":connected", commentLine);
            sseReader.readLine();

            adminExchange(HttpMethod.PUT, "/api/v1/mcp/config", updateBody, cookie);

            boolean sawListChanged = false;
            long deadline = System.currentTimeMillis() + 5000L;
            while (System.currentTimeMillis() < deadline) {
                String line = sseReader.readLine();
                if (line == null) break;
                if (line.contains("notifications/tools/list_changed")) {
                    sawListChanged = true;
                    break;
                }
            }
            assertTrue(sawListChanged, "Expected SSE stream to receive notifications/tools/list_changed");
        } finally {
            sseConn.disconnect();
        }

        // 8. Tool calls & resource reads
        JsonNode connectionsTool = callTool(bearerToken, sessionId, 10, "list_connections",
                Collections.<String, Object>emptyMap());
        assertEquals(1, connectionsTool.path("structuredContent").path("total").asInt());
        assertEquals(profileId,
                connectionsTool.path("structuredContent").path("connections").get(0).path("connectionId").asText());

        JsonNode namespacesTool = callTool(bearerToken, sessionId, 11, "list_namespaces",
                Collections.<String, Object>singletonMap("connectionId", profileId));
        assertTrue(namespacesTool.path("structuredContent").path("namespaces").size() >= 1);

        JsonNode searchTool = callTool(bearerToken, sessionId, 12, "search_objects",
                map("connectionId", profileId, "keyword", "user"));
        assertEquals(1, searchTool.path("structuredContent").path("total").asInt());
        assertEquals("users", searchTool.path("structuredContent").path("items").get(0).path("name").asText());

        JsonNode describeTool = callTool(bearerToken, sessionId, 13, "describe_object",
                map("connectionId", profileId, "objectName", "users"));
        assertEquals(3, describeTool.path("structuredContent").path("columns").size());

        JsonNode ddlTool = callTool(bearerToken, sessionId, 14, "get_object_ddl",
                map("connectionId", profileId, "objectName", "users"));
        assertTrue(ddlTool.path("structuredContent").path("ddl").asText().toUpperCase().contains("CREATE TABLE"));

        JsonNode validateTool = callTool(bearerToken, sessionId, 15, "validate_sql",
                map("connectionId", profileId, "sql", "DELETE FROM users"));
        assertEquals(Boolean.FALSE, validateTool.path("structuredContent").path("readOnlyAllowed").asBoolean());

        JsonNode explainTool = callTool(bearerToken, sessionId, 16, "explain_sql",
                map("connectionId", profileId, "sql", "SELECT * FROM users"));
        assertTrue(explainTool.path("isError").asBoolean());
        assertTrue(explainTool.path("content").get(0).path("text").asText().contains("EXPLAIN_UNSUPPORTED"));

        JsonNode selectTool = callTool(bearerToken, sessionId, 17, "execute_query",
                map("connectionId", profileId, "sql", "SELECT id, name FROM users ORDER BY id"));
        assertFalse(selectTool.path("isError").asBoolean());
        assertEquals(2, selectTool.path("structuredContent").path("rowCount").asInt());
        assertEquals("Alice", selectTool.path("structuredContent").path("rows").get(0).get(1).asText());

        JsonNode dmlRejectedTool = callTool(bearerToken, sessionId, 18, "execute_query",
                map("connectionId", profileId, "sql", "DELETE FROM users WHERE id = 1"));
        assertTrue(dmlRejectedTool.path("isError").asBoolean());

        ResponseEntity<String> readConnRes = postMcp(bearerToken, sessionId, null,
                jsonRpc(19, "resources/read", Collections.singletonMap("uri", "dbstudio://connections")));
        assertEquals(HttpStatus.OK, readConnRes.getStatusCode());
        JsonNode connResJson = mapper.readTree(readConnRes.getBody());
        assertTrue(connResJson.path("result").path("contents").get(0).path("text").asText().contains(profileId));

        ResponseEntity<String> readObjRes = postMcp(bearerToken, sessionId, null,
                jsonRpc(20, "resources/read", Collections.singletonMap(
                        "uri", "dbstudio://connections/" + profileId + "/namespaces/main/objects/users")));
        assertEquals(HttpStatus.OK, readObjRes.getStatusCode());
        JsonNode objResJson = mapper.readTree(readObjRes.getBody());
        assertTrue(objResJson.path("result").path("contents").get(0).path("text").asText().contains("email"));

        // 9. Live WebSocket editor bridge (open_sql_in_editor + get_active_editor_context)
        final BlockingQueue<Map<String, Object>> wsEvents = new LinkedBlockingQueue<Map<String, Object>>();
        WebSocketHttpHeaders socketHeaders = new WebSocketHttpHeaders();
        socketHeaders.setOrigin(origin());
        socketHeaders.add(HttpHeaders.COOKIE, cookie);
        WebSocketSession socket = new StandardWebSocketClient().doHandshake(new TextWebSocketHandler() {
            @Override protected void handleTextMessage(WebSocketSession wsSession, TextMessage message)
                    throws Exception {
                Map<String, Object> msg = mapper.readValue(
                        message.getPayload(), new TypeReference<Map<String, Object>>() { });
                wsEvents.add(msg);
                if ("mcp.editor.openSql".equals(msg.get("type"))) {
                    Map<String, Object> payload = (Map<String, Object>) msg.get("payload");
                    String openReqId = String.valueOf(payload.get("requestId"));
                    String openMode = String.valueOf(payload.get("mode"));
                    String openTitle = String.valueOf(payload.get("title"));
                    Map<String, Object> reply = new LinkedHashMap<String, Object>();
                    reply.put("requestId", openReqId);
                    reply.put("opened", true);
                    reply.put("action", "replace_active".equals(openMode) ? "replaced_active_tab" : "created_draft_tab");
                    reply.put("editorId", "replace_active".equals(openMode) ? "editor-live-1" : "editor-draft-99");
                    reply.put("title", "replace_active".equals(openMode) ? "Live Tab" : openTitle);
                    reply.put("message", "ok");
                    adminExchange(HttpMethod.POST,
                            "/api/v1/workspaces/" + workspaceId + "/mcp/editor-open-result", reply, cookie);
                }
                if ("mcp.editor.captureRequest".equals(msg.get("type"))) {
                    Map<String, Object> payload = (Map<String, Object>) msg.get("payload");
                    String captureReqId = String.valueOf(payload.get("requestId"));
                    Map<String, Object> reply = new LinkedHashMap<String, Object>();
                    reply.put("requestId", captureReqId);
                    reply.put("available", true);
                    reply.put("editorId", "editor-live-1");
                    reply.put("title", "Live Tab");
                    reply.put("connectionId", profileId);
                    reply.put("namespace", "main");
                    reply.put("fullSql", "SELECT 1;\nSELECT id, name FROM users;");
                    reply.put("selectedSql", "SELECT id, name FROM users");
                    reply.put("currentStatementSql", "SELECT id, name FROM users");
                    reply.put("cursorOffset", 20);
                    adminExchange(HttpMethod.POST,
                            "/api/v1/workspaces/" + workspaceId + "/mcp/editor-context", reply, cookie);
                }
            }
        }, socketHeaders, URI.create("ws://127.0.0.1:" + port + "/api/v1/events?workspaceId="
                + workspaceId + "&clientId=" + clientId)).get(10, TimeUnit.SECONDS);

        try {
            awaitEvent(wsEvents, "workspace.ready", 10);

            JsonNode openSqlTool = callTool(bearerToken, sessionId, 21, "open_sql_in_editor",
                    map("connectionId", profileId, "namespace", "main", "title", "AI Draft", "sql",
                            "SELECT * FROM users"));
            assertTrue(openSqlTool.path("structuredContent").path("opened").asBoolean());
            assertFalse(openSqlTool.path("structuredContent").path("autoExecuted").asBoolean());
            assertEquals("created_draft_tab", openSqlTool.path("structuredContent").path("action").asText());
            assertEquals("editor-draft-99", openSqlTool.path("structuredContent").path("editorId").asText());
            assertEquals("AI Draft", openSqlTool.path("structuredContent").path("title").asText());

            Map<String, Object> openSqlEvent = awaitEvent(wsEvents, "mcp.editor.openSql", 10);
            Map<String, Object> openSqlPayload = (Map<String, Object>) openSqlEvent.get("payload");
            assertEquals("AI Draft", openSqlPayload.get("title"));
            assertEquals("SELECT * FROM users", openSqlPayload.get("sql"));
            assertEquals("new_tab", openSqlPayload.get("mode"));

            JsonNode replaceSqlTool = callTool(bearerToken, sessionId, 210, "open_sql_in_editor",
                    map("connectionId", profileId, "mode", "replace_active", "sql",
                            "-- annotated\nSELECT * FROM users"));
            assertTrue(replaceSqlTool.path("structuredContent").path("opened").asBoolean());
            assertEquals("replaced_active_tab", replaceSqlTool.path("structuredContent").path("action").asText());
            assertEquals("editor-live-1", replaceSqlTool.path("structuredContent").path("editorId").asText());
            assertEquals("Live Tab", replaceSqlTool.path("structuredContent").path("title").asText());

            JsonNode captureTool = callTool(bearerToken, sessionId, 22, "get_active_editor_context",
                    Collections.<String, Object>emptyMap());
            JsonNode captureContent = captureTool.path("structuredContent");
            assertTrue(captureContent.path("available").asBoolean());
            assertEquals("live_editor", captureContent.path("source").asText());
            assertEquals("SELECT id, name FROM users", captureContent.path("currentStatementSql").asText());
            assertEquals(profileId, captureContent.path("connectionId").asText());
        } finally {
            if (socket.isOpen()) socket.close();
        }

        // 10. Rotate token -> old token fails (401), new token with old session fails (404)
        Map<String, Object> rotated = adminExchange(
                HttpMethod.POST, "/api/v1/mcp/token/rotate", Collections.<String, Object>emptyMap(), cookie);
        String newToken = String.valueOf(rotated.get("token"));
        assertFalse(bearerToken.equals(newToken));

        ResponseEntity<String> oldTokenResp = postMcp(bearerToken, sessionId, null,
                jsonRpc(23, "ping", Collections.<String, Object>emptyMap()));
        assertEquals(HttpStatus.UNAUTHORIZED, oldTokenResp.getStatusCode());

        ResponseEntity<String> staleSessionResp = postMcp(newToken, sessionId, null,
                jsonRpc(24, "ping", Collections.<String, Object>emptyMap()));
        assertEquals(HttpStatus.NOT_FOUND, staleSessionResp.getStatusCode());

        // 11. New session -> DELETE /mcp -> 204 and subsequent call -> 404
        ResponseEntity<String> init2 = postMcp(newToken, null, null,
                jsonRpc(25, "initialize", Collections.singletonMap("protocolVersion", "2025-03-26")));
        String session2 = init2.getHeaders().getFirst(McpHttpController.HEADER_SESSION_ID);
        assertNotNull(session2);

        HttpHeaders delHeaders = new HttpHeaders();
        delHeaders.setOrigin(origin());
        delHeaders.setBearerAuth(newToken);
        delHeaders.set(McpHttpController.HEADER_SESSION_ID, session2);
        ResponseEntity<String> delResp = http.exchange(
                url("/mcp"), HttpMethod.DELETE, new HttpEntity<String>(delHeaders), String.class);
        assertEquals(HttpStatus.NO_CONTENT, delResp.getStatusCode());

        ResponseEntity<String> afterDeleteResp = postMcp(newToken, session2, null,
                jsonRpc(26, "ping", Collections.<String, Object>emptyMap()));
        assertEquals(HttpStatus.NOT_FOUND, afterDeleteResp.getStatusCode());

        // 12. maxSessions cap + GET /api/v1/mcp/sessions + DELETE /api/v1/mcp/sessions/{id}
        Map<String, Object> cappedConfig = buildMcpConfigPayload(
                true, true, Collections.singletonList(profileId), true, false);
        @SuppressWarnings("unchecked")
        Map<String, Object> cappedLimits = (Map<String, Object>) cappedConfig.get("limits");
        cappedLimits.put("maxSessions", 1);
        adminExchange(HttpMethod.PUT, "/api/v1/mcp/config", cappedConfig, cookie);

        Map<String, Object> initParams = new LinkedHashMap<String, Object>();
        initParams.put("protocolVersion", "2025-03-26");
        Map<String, Object> clientInfo = new LinkedHashMap<String, Object>();
        clientInfo.put("name", "integration-client");
        clientInfo.put("version", "2.1.0");
        initParams.put("clientInfo", clientInfo);

        ResponseEntity<String> firstSessionResp = postMcp(newToken, null, null,
                jsonRpc(27, "initialize", initParams));
        assertEquals(HttpStatus.OK, firstSessionResp.getStatusCode());
        String firstSessionId = firstSessionResp.getHeaders().getFirst(McpHttpController.HEADER_SESSION_ID);
        assertNotNull(firstSessionId);

        Map<String, Object> listed = adminExchange(HttpMethod.GET, "/api/v1/mcp/sessions", null, cookie);
        assertEquals(1, ((Number) listed.get("activeSessions")).intValue());
        assertEquals(1, ((Number) listed.get("maxSessions")).intValue());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sessionRows = (List<Map<String, Object>>) listed.get("sessions");
        assertEquals(1, sessionRows.size());
        assertEquals("integration-client", sessionRows.get(0).get("clientName"));
        assertEquals("2.1.0", sessionRows.get(0).get("clientVersion"));

        // Within handshake grace window, 2nd initialize is deterministically rejected with 429 (-32002)
        // and does NOT silently destroy firstSessionId.
        ResponseEntity<String> cappedResp = postMcp(newToken, null, null,
                jsonRpc(28, "initialize", initParams));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, cappedResp.getStatusCode());
        assertTrue(cappedResp.getBody().contains("-32002"), String.valueOf(cappedResp.getBody()));

        ResponseEntity<String> stillAlivePingResp = postMcp(newToken, firstSessionId, null,
                jsonRpc(29, "ping", Collections.<String, Object>emptyMap()));
        assertEquals(HttpStatus.OK, stillAlivePingResp.getStatusCode());

        Map<String, Object> removed = adminExchange(
                HttpMethod.DELETE, "/api/v1/mcp/sessions/" + firstSessionId, null, cookie);
        assertEquals(Boolean.TRUE, removed.get("removed"));
        assertEquals(0, ((Number) removed.get("activeSessions")).intValue());
    }

    @Test
    @SuppressWarnings("unchecked")
    void reclaimsAbnormallyDisconnectedAndIdleSseSessionsInModeAAndModeB() throws Exception {
        String cookie = authenticate();
        Map<String, Object> previousStatus = adminExchange(HttpMethod.GET, "/api/v1/mcp/config", null, cookie);
        Object previousConfig = previousStatus.get("config");
        List<Socket> keptOpenSockets = new ArrayList<Socket>();
        try {
            Map<String, Object> cappedConfig = buildMcpConfigPayload(
                    true, true, Collections.<String>emptyList(), true, false);
            Map<String, Object> cappedLimits = (Map<String, Object>) cappedConfig.get("limits");
            cappedLimits.put("maxSessions", 2);
            adminExchange(HttpMethod.PUT, "/api/v1/mcp/config", cappedConfig, cookie);
            adminExchange(HttpMethod.DELETE, "/api/v1/mcp/sessions", null, cookie);

            Map<String, Object> revealed = adminExchange(
                    HttpMethod.POST, "/api/v1/mcp/token/reveal", Collections.<String, Object>emptyMap(), cookie);
            String bearerToken = String.valueOf(revealed.get("token"));

            Map<String, Object> reproInitParams = new LinkedHashMap<String, Object>();
            reproInitParams.put("protocolVersion", "2025-03-26");
            Map<String, Object> reproClientInfo = new LinkedHashMap<String, Object>();
            reproClientInfo.put("name", "copilot-repro");
            reproClientInfo.put("version", "1.0.0");
            reproInitParams.put("clientInfo", reproClientInfo);

            // Mode B: initialize + GET /mcp (:connected) + SO_LINGER(1,0) RST close
            for (int i = 0; i < 3; i++) {
                ResponseEntity<String> initResp = postMcp(bearerToken, null, null,
                        jsonRpc(100 + i, "initialize", reproInitParams));
                assertEquals(HttpStatus.OK, initResp.getStatusCode());
                String sid = initResp.getHeaders().getFirst(McpHttpController.HEADER_SESSION_ID);
                assertNotNull(sid);

                Socket rawSocket = openSseSocket(bearerToken, sid);
                rawSocket.setSoLinger(true, 0);
                rawSocket.close();
            }

            Thread.sleep(150L);

            Map<String, Object> afterModeB = adminExchange(HttpMethod.GET, "/api/v1/mcp/sessions", null, cookie);
            assertEquals(0, ((Number) afterModeB.get("activeSessions")).intValue(),
                    "Uninitialized RST-closed SSE sessions should be removed immediately: " + afterModeB);

            // Mode A: 1 active initialized client ("dbstudio") + 5 open idle "copilot-repro" SSE streams
            Map<String, Object> dbstudioInitParams = new LinkedHashMap<String, Object>();
            dbstudioInitParams.put("protocolVersion", "2025-03-26");
            Map<String, Object> dbstudioClientInfo = new LinkedHashMap<String, Object>();
            dbstudioClientInfo.put("name", "dbstudio");
            dbstudioClientInfo.put("version", "1.5.4");
            dbstudioInitParams.put("clientInfo", dbstudioClientInfo);

            ResponseEntity<String> dbstudioInit = postMcp(bearerToken, null, null,
                    jsonRpc(200, "initialize", dbstudioInitParams));
            assertEquals(HttpStatus.OK, dbstudioInit.getStatusCode());
            String dbstudioSessionId = dbstudioInit.getHeaders().getFirst(McpHttpController.HEADER_SESSION_ID);
            assertNotNull(dbstudioSessionId);

            // Call tools/list so dbstudio session is marked initialized
            ResponseEntity<String> dbstudioTools = postMcp(bearerToken, dbstudioSessionId, null,
                    jsonRpc(201, "tools/list", Collections.<String, Object>emptyMap()));
            assertEquals(HttpStatus.OK, dbstudioTools.getStatusCode());
            keptOpenSockets.add(openSseSocket(bearerToken, dbstudioSessionId));

            // Mode A: 1 active initialized client ("dbstudio") + 1 open "copilot-repro" SSE fills maxSessions=2.
            // A 3rd concurrent initialize within active/handshake protection must get 429 (-32002)
            // rather than silently kicking active sessions or mid-handshake sessions.
            ResponseEntity<String> reproInit1 = postMcp(bearerToken, null, null,
                    jsonRpc(210, "initialize", reproInitParams));
            assertEquals(HttpStatus.OK, reproInit1.getStatusCode());
            String reproSid1 = reproInit1.getHeaders().getFirst(McpHttpController.HEADER_SESSION_ID);
            assertNotNull(reproSid1);
            keptOpenSockets.add(openSseSocket(bearerToken, reproSid1));

            ResponseEntity<String> reproInit2 = postMcp(bearerToken, null, null,
                    jsonRpc(211, "initialize", reproInitParams));
            assertEquals(HttpStatus.TOO_MANY_REQUESTS, reproInit2.getStatusCode(),
                    "Active & handshaking sessions must be protected with 429: " + reproInit2.getBody());
            assertTrue(reproInit2.getBody().contains("-32002"), String.valueOf(reproInit2.getBody()));

            Map<String, Object> afterModeA = adminExchange(HttpMethod.GET, "/api/v1/mcp/sessions", null, cookie);
            assertEquals(2, ((Number) afterModeA.get("activeSessions")).intValue());

            ResponseEntity<String> dbstudioPing = postMcp(bearerToken, dbstudioSessionId, null,
                    jsonRpc(220, "ping", Collections.<String, Object>emptyMap()));
            assertEquals(HttpStatus.OK, dbstudioPing.getStatusCode());

            // Admin clear all removes every session
            Map<String, Object> cleared = adminExchange(HttpMethod.DELETE, "/api/v1/mcp/sessions", null, cookie);
            assertEquals(Boolean.TRUE, cleared.get("cleared"));
            assertEquals(0, ((Number) cleared.get("activeSessions")).intValue());

            Map<String, Object> afterClear = adminExchange(HttpMethod.GET, "/api/v1/mcp/sessions", null, cookie);
            assertEquals(0, ((Number) afterClear.get("activeSessions")).intValue());
        } finally {
            for (Socket socket : keptOpenSockets) {
                try {
                    socket.close();
                } catch (Exception ignored) {
                }
            }
            adminExchange(HttpMethod.DELETE, "/api/v1/mcp/sessions", null, cookie);
            if (previousConfig != null) {
                adminExchange(HttpMethod.PUT, "/api/v1/mcp/config", previousConfig, cookie);
            }
        }
    }

    private Socket openSseSocket(String bearerToken, String sessionId) throws Exception {
        Socket rawSocket = new Socket("127.0.0.1", port);
        rawSocket.setSoTimeout(5000);
        OutputStream out = rawSocket.getOutputStream();
        String getReq = "GET /mcp HTTP/1.1\r\n"
                + "Host: 127.0.0.1:" + port + "\r\n"
                + "Origin: " + origin() + "\r\n"
                + "Authorization: Bearer " + bearerToken + "\r\n"
                + "Accept: text/event-stream\r\n"
                + McpHttpController.HEADER_SESSION_ID + ": " + sessionId + "\r\n\r\n";
        out.write(getReq.getBytes(StandardCharsets.UTF_8));
        out.flush();

        BufferedReader reader = new BufferedReader(
                new InputStreamReader(rawSocket.getInputStream(), StandardCharsets.UTF_8));
        String line;
        boolean sawConnected = false;
        while ((line = reader.readLine()) != null) {
            if (line.contains(":connected")) {
                sawConnected = true;
                break;
            }
        }
        assertTrue(sawConnected, "Expected :connected SSE frame");
        return rawSocket;
    }

    private JsonNode callTool(String bearerToken, String sessionId, int id, String name, Map<String, Object> arguments)
            throws Exception {
        Map<String, Object> params = new LinkedHashMap<String, Object>();
        params.put("name", name);
        params.put("arguments", arguments);
        ResponseEntity<String> response = postMcp(bearerToken, sessionId, null,
                jsonRpc(id, "tools/call", params));
        assertEquals(HttpStatus.OK, response.getStatusCode(), String.valueOf(response.getBody()));
        JsonNode root = mapper.readTree(response.getBody());
        assertFalse(root.has("error"), String.valueOf(root));
        return root.path("result");
    }

    private ResponseEntity<String> postMcp(String bearerToken, String sessionId, String originOverride, String body)
            throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url("/mcp")).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("Origin", originOverride != null ? originOverride : origin());
        if (bearerToken != null) conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        if (sessionId != null) conn.setRequestProperty(McpHttpController.HEADER_SESSION_ID, sessionId);
        try (OutputStream out = conn.getOutputStream()) {
            out.write(body.getBytes(StandardCharsets.UTF_8));
        }
        int status = conn.getResponseCode();
        HttpHeaders responseHeaders = new HttpHeaders();
        for (Map.Entry<String, List<String>> entry : conn.getHeaderFields().entrySet()) {
            if (entry.getKey() != null) {
                responseHeaders.put(entry.getKey(), entry.getValue());
            }
        }
        InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String responseBody = "";
        if (stream != null) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int read;
            while ((read = stream.read(chunk)) != -1) {
                buffer.write(chunk, 0, read);
            }
            stream.close();
            responseBody = new String(buffer.toByteArray(), StandardCharsets.UTF_8);
        }
        conn.disconnect();
        return new ResponseEntity<String>(responseBody, responseHeaders, HttpStatus.valueOf(status));
    }

    private String jsonRpc(int id, String method, Object params) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("jsonrpc", "2.0");
        payload.put("id", id);
        payload.put("method", method);
        payload.put("params", params);
        return mapper.writeValueAsString(payload);
    }

    private static Map<String, Object> buildMcpConfigPayload(boolean enabled, boolean requireAuth,
                                                             List<String> profileIds, boolean allowOpenSql,
                                                             boolean allowReadActiveEditor) {
        Map<String, Object> scope = new LinkedHashMap<String, Object>();
        scope.put("systemIds", Collections.<String>emptyList());
        scope.put("environmentIds", Collections.<String>emptyList());
        scope.put("profileIds", profileIds);

        Map<String, Object> limits = new LinkedHashMap<String, Object>();
        limits.put("maxRows", 100);
        limits.put("queryTimeoutSeconds", 30);
        limits.put("maxCellChars", 2000);
        limits.put("maxPayloadBytes", 262144);

        Map<String, Object> bridge = new LinkedHashMap<String, Object>();
        bridge.put("allowOpenSql", allowOpenSql);
        bridge.put("allowReadActiveEditor", allowReadActiveEditor);

        Map<String, Object> config = new LinkedHashMap<String, Object>();
        config.put("enabled", enabled);
        config.put("requireAuth", requireAuth);
        config.put("scope", scope);
        config.put("limits", limits);
        config.put("editorBridge", bridge);
        return config;
    }

    private String authenticate() {
        Map<String, String> body = new HashMap<String, String>();
        body.put("token", token.launchValue());
        HttpHeaders headers = new HttpHeaders();
        headers.setOrigin(origin());
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<String> response = http.exchange(url("/api/v1/auth/exchange"), HttpMethod.POST,
                new HttpEntity<Map<String, String>>(body, headers), String.class);
        String setCookie = response.getHeaders().getFirst(HttpHeaders.SET_COOKIE);
        return setCookie.substring(0, setCookie.indexOf(';'));
    }

    private void openWorkspace(String workspaceId, String cookie) {
        clientId = UUID.randomUUID().toString();
        adminExchange(HttpMethod.POST, "/api/v1/workspaces/" + workspaceId + "/open",
                Collections.singletonMap("clientId", clientId), cookie);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> adminExchange(HttpMethod method, String path, Object body, String cookie) {
        HttpHeaders headers = new HttpHeaders();
        headers.setOrigin(origin());
        headers.add(HttpHeaders.COOKIE, cookie);
        if (clientId != null) headers.add("X-DBStudio-Client-Id", clientId);
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<Object> entity = body == null
                ? new HttpEntity<Object>(headers)
                : new HttpEntity<Object>(body, headers);
        ResponseEntity<Map> response = http.exchange(url(path), method, entity, Map.class);
        assertTrue(response.getStatusCode().is2xxSuccessful(), String.valueOf(response.getBody()));
        return response.getBody();
    }

    private Map<String, Object> awaitEvent(BlockingQueue<Map<String, Object>> events,
                                           String type, int seconds) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline) {
            Map<String, Object> event = events.poll(1, TimeUnit.SECONDS);
            if (event != null && type.equals(event.get("type"))) return event;
        }
        throw new AssertionError("Timed out waiting for event type: " + type);
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            out.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return out;
    }

    private static String sendRawHttpPost(int port, String path, String originHeader, String body) throws Exception {
        byte[] bodyBytes = body.getBytes(StandardCharsets.UTF_8);
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            String request = "POST " + path + " HTTP/1.1\r\n"
                    + "Host: 127.0.0.1:" + port + "\r\n"
                    + "Origin: " + originHeader + "\r\n"
                    + "Content-Type: application/json\r\n"
                    + "Content-Length: " + bodyBytes.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(request.getBytes(StandardCharsets.UTF_8));
            out.write(bodyBytes);
            out.flush();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        }
    }

    private String origin() { return "http://127.0.0.1:" + port; }
    private String url(String path) { return origin() + path; }
}
