package com.dbstudio.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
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
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "dbstudio.open-browser=false",
        "dbstudio.local-access-token.enabled=true",
        "dbstudio.data-directory=${java.io.tmpdir}/dbstudio-sqlite-e2e-${random.uuid}"
})
class SqliteEndToEndApiTest {
    @TempDir Path tempDir;

    @LocalServerPort int port;
    @Autowired TestRestTemplate http;
    @Autowired LocalAccessToken token;
    @Autowired ObjectMapper mapper;
    private String clientId;

    @Test
    @SuppressWarnings("unchecked")
    void supportsFullSqliteLifecycleAcrossBrowseConnectQueryMetadataCompletionExportAndImport() throws Exception {
        Path realFolder = tempDir.toRealPath();
        Path dbFile = realFolder.resolve("sample.sqlite");
        Files.write(realFolder.resolve("notes.txt"), "ignored".getBytes(StandardCharsets.UTF_8));
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE users (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, email TEXT UNIQUE, raw_bin BLOB)");
            statement.execute("CREATE INDEX idx_users_name ON users(name)");
            statement.execute("CREATE VIEW active_users AS SELECT id, name FROM users");
            statement.execute("CREATE TRIGGER trg_users_insert AFTER INSERT ON users BEGIN SELECT 1; END");
            statement.execute("INSERT INTO users(name, email, raw_bin) VALUES ('Alice', 'a@example.com', X'ABCD'), ('Bob', 'b@example.com', X'0102')");
        }

        String cookie = authenticate();
        String workspaceId = UUID.randomUUID().toString();
        exchange(HttpMethod.PUT, "/api/v1/workspaces/" + workspaceId, new HashMap<String, Object>(), cookie);
        openWorkspace(workspaceId, cookie);

        // 1. Local file browsing filters extensions
        Map<String, Object> browseBody = new HashMap<String, Object>();
        browseBody.put("path", realFolder.toString());
        browseBody.put("showHidden", false);
        browseBody.put("extensions", Arrays.asList(".sqlite", ".db"));
        Map<String, Object> browseResult = exchange(HttpMethod.POST,
                "/api/v1/workspaces/" + workspaceId + "/files/browseFiles", browseBody, cookie);
        List<Map<String, Object>> entries = (List<Map<String, Object>>) browseResult.get("entries");
        assertEquals(1, entries.size());
        assertEquals("sample.sqlite", entries.get(0).get("name"));
        assertEquals("file", entries.get(0).get("kind"));
        assertEquals(Boolean.TRUE, entries.get(0).get("selectable"));

        // 2. Test connection: existing succeeds, missing fails without creating file on disk
        Path missingDb = realFolder.resolve("missing.sqlite");
        Map<String, Object> okTest = new HashMap<String, Object>();
        okTest.put("providerId", "sqlite");
        okTest.put("name", "Test");
        okTest.put("settings", map("filePath", dbFile.toString(), "timeoutSeconds", "10"));
        Map<String, Object> okResult = exchange(HttpMethod.POST, "/api/v1/connections/test", okTest, cookie);
        assertEquals(Boolean.TRUE, okResult.get("success"));
        assertTrue(String.valueOf(okResult.get("serverVersion")).contains("SQLite"));

        Map<String, Object> missingTest = new HashMap<String, Object>();
        missingTest.put("providerId", "sqlite");
        missingTest.put("name", "Missing");
        missingTest.put("settings", map("filePath", missingDb.toString(), "timeoutSeconds", "10"));
        Map<String, Object> missingResult = exchange(HttpMethod.POST, "/api/v1/connections/test", missingTest, cookie);
        assertEquals(Boolean.FALSE, missingResult.get("success"));
        assertFalse(Files.exists(missingDb));

        // 3. Save profile without password and verify rememberPassword is normalized false
        Map<String, Object> bootstrap = exchange(HttpMethod.GET, "/api/v1/bootstrap?workspaceId=" + workspaceId,
                null, cookie);
        List<Map<String, Object>> providersList = (List<Map<String, Object>>) bootstrap.get("providers");
        assertTrue(providersList.stream().anyMatch(item -> "sqlite".equals(item.get("id"))));
        String environmentId = String.valueOf(((Map<String, Object>)
                ((List<Object>) bootstrap.get("environments")).get(0)).get("id"));

        Map<String, Object> saveBody = new HashMap<String, Object>();
        saveBody.put("providerId", "sqlite");
        saveBody.put("name", "本地 SQLite");
        saveBody.put("environmentId", environmentId);
        saveBody.put("settings", map("filePath", dbFile.toString(), "timeoutSeconds", "10"));
        saveBody.put("rememberPassword", true);
        Map<String, Object> savedProfile = exchange(HttpMethod.POST,
                "/api/v1/workspaces/" + workspaceId + "/connection-profiles", saveBody, cookie);
        String profileId = String.valueOf(savedProfile.get("id"));
        assertEquals(Boolean.FALSE, savedProfile.get("rememberPassword"));

        // 4. Bind editor without password & connect WebSocket
        Map<String, Object> editorBody = Collections.<String, Object>singletonMap("profileId", profileId);
        String editorId = String.valueOf(exchange(HttpMethod.POST,
                "/api/v1/workspaces/" + workspaceId + "/editors", editorBody, cookie).get("id"));

        final BlockingQueue<Map<String, Object>> events = new LinkedBlockingQueue<Map<String, Object>>();
        WebSocketHttpHeaders socketHeaders = new WebSocketHttpHeaders();
        socketHeaders.setOrigin(origin());
        socketHeaders.add(HttpHeaders.COOKIE, cookie);
        WebSocketSession socket = new StandardWebSocketClient().doHandshake(new TextWebSocketHandler() {
            @Override protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
                events.add(mapper.readValue(message.getPayload(), new TypeReference<Map<String, Object>>() { }));
            }
        }, socketHeaders, URI.create("ws://127.0.0.1:" + port + "/api/v1/events?workspaceId=" + workspaceId
                + "&clientId=" + clientId)).get(10, TimeUnit.SECONDS);

        try {
            awaitType(events, "workspace.ready", 10);

            // 5. Execute SELECT query
            Map<String, Object> execBody = new HashMap<String, Object>();
            execBody.put("text", "SELECT id, name, raw_bin FROM users ORDER BY id");
            execBody.put("scope", "script");
            Map<String, Object> started = exchange(HttpMethod.POST,
                    "/api/v1/workspaces/" + workspaceId + "/editors/" + editorId + "/executions",
                    execBody, cookie);
            String executionId = String.valueOf(started.get("executionId"));
            List<Map<String, Object>> collected = collectUntilExecutionComplete(events, 10);

            Map<String, Object> resultMeta = findEventPayload(collected, "query.resultMeta");
            Map<String, Object> target = (Map<String, Object>) resultMeta.get("mutationTarget");
            assertNotNull(target);
            assertEquals(Boolean.FALSE, target.get("editableForUpdate"));
            assertEquals("FOR_UPDATE_UNSUPPORTED", target.get("reasonCode"));
            List<Map<String, Object>> keys = (List<Map<String, Object>>) target.get("uniqueKeys");
            assertFalse(keys.isEmpty());

            Map<String, Object> rowsPayload = findEventPayload(collected, "query.rows");
            List<List<String>> rows = (List<List<String>>) rowsPayload.get("rows");
            assertEquals(2, rows.size());
            assertEquals("Alice", rows.get(0).get(1));

            // 6. Explain plan is explicitly unsupported
            Map<String, Object> explainBody = new HashMap<String, Object>();
            explainBody.put("text", "SELECT * FROM users");
            explainBody.put("cursorOffset", 0);
            ResponseEntity<Map> explainResponse = exchangeRaw(HttpMethod.POST,
                    "/api/v1/workspaces/" + workspaceId + "/editors/" + editorId + "/explain",
                    explainBody, cookie, Map.class);
            assertEquals(HttpStatus.BAD_REQUEST, explainResponse.getStatusCode());
            assertEquals("EXPLAIN_UNSUPPORTED", explainResponse.getBody().get("code"));

            // 7. Result SQL export works despite readOnly FOR_UPDATE_UNSUPPORTED and renders X'ABCD'
            Map<String, Object> exportResultBody = new HashMap<String, Object>();
            exportResultBody.put("editorId", editorId);
            exportResultBody.put("executionId", executionId);
            exportResultBody.put("resultIndex", 0);
            exportResultBody.put("format", "sql");
            exportResultBody.put("scope", "visible");
            exportResultBody.put("rowIndices", Collections.singletonList(0));
            exportResultBody.put("columnIndices", Arrays.asList(0, 1, 2));
            ResponseEntity<String> exportedSql = exchangeRaw(HttpMethod.POST,
                    "/api/v1/workspaces/" + workspaceId + "/result-exports",
                    exportResultBody, cookie, String.class);
            assertEquals(HttpStatus.OK, exportedSql.getStatusCode());
            assertTrue(exportedSql.getBody().contains("X'abcd'"), exportedSql.getBody());

            // 7b. Multi-result CSV export with headerOptions and columnRemarks returns a ZIP archive
            Map<String, Object> exec2 = new HashMap<String, Object>();
            exec2.put("text", "SELECT id, name FROM users; SELECT count(*) AS total FROM users");
            exec2.put("scope", "script");
            Map<String, Object> started2 = exchange(HttpMethod.POST,
                    "/api/v1/workspaces/" + workspaceId + "/editors/" + editorId + "/executions", exec2, cookie);
            String execId2 = String.valueOf(started2.get("executionId"));
            collectUntilExecutionComplete(events, 10);

            Map<String, Object> target1 = new HashMap<String, Object>();
            target1.put("executionId", execId2);
            target1.put("resultIndex", 0);
            target1.put("title", "用户明细");
            target1.put("rowIndices", Collections.singletonList(0));
            target1.put("columnIndices", Arrays.asList(0, 1));
            target1.put("columnRemarks", Arrays.asList("编号", "姓名"));

            Map<String, Object> target2 = new HashMap<String, Object>();
            target2.put("executionId", execId2);
            target2.put("resultIndex", 1);
            target2.put("title", "总数");
            target2.put("rowIndices", Collections.singletonList(0));
            target2.put("columnIndices", Collections.singletonList(0));
            target2.put("columnRemarks", Collections.singletonList("用户总数"));

            Map<String, Object> hdrOpts = new HashMap<String, Object>();
            hdrOpts.put("mode", "name_comment");
            hdrOpts.put("longCommentPolicy", "smart");

            Map<String, Object> multiExportBody = new HashMap<String, Object>();
            multiExportBody.put("editorId", editorId);
            multiExportBody.put("format", "csv");
            multiExportBody.put("scope", "visible");
            multiExportBody.put("targets", Arrays.asList(target1, target2));
            multiExportBody.put("headerOptions", hdrOpts);

            ResponseEntity<byte[]> exportedZip = exchangeRaw(HttpMethod.POST,
                    "/api/v1/workspaces/" + workspaceId + "/result-exports",
                    multiExportBody, cookie, byte[].class);
            assertEquals(HttpStatus.OK, exportedZip.getStatusCode());
            assertTrue(String.valueOf(exportedZip.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
                    .contains(".zip"));
            try (java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(
                    new java.io.ByteArrayInputStream(exportedZip.getBody()))) {
                assertTrue(zip.getNextEntry() != null);
                assertTrue(zip.getNextEntry() != null);
            }

            // 8. Metadata tree browsing & DDL
            Map<String, Object> nsRequest = new HashMap<String, Object>();
            nsRequest.put("editorId", editorId);
            nsRequest.put("kind", "root");
            List<Map<String, Object>> namespaces = exchangeList(
                    "/api/v1/workspaces/" + workspaceId + "/metadata/children", nsRequest, cookie);
            assertTrue(namespaces.stream().anyMatch(item -> "main".equals(item.get("label"))));

            Map<String, Object> groupRequest = new HashMap<String, Object>();
            groupRequest.put("editorId", editorId);
            groupRequest.put("kind", "group");
            groupRequest.put("catalog", "main");
            groupRequest.put("schema", "");
            groupRequest.put("objectType", "TRIGGER");
            List<Map<String, Object>> triggers = exchangeList(
                    "/api/v1/workspaces/" + workspaceId + "/metadata/children", groupRequest, cookie);
            assertTrue(triggers.stream().anyMatch(item -> "trg_users_insert".equals(item.get("name"))));

            Map<String, Object> ddlRequest = new HashMap<String, Object>();
            ddlRequest.put("editorId", editorId);
            ddlRequest.put("catalog", "main");
            ddlRequest.put("schema", "");
            ddlRequest.put("objectType", "TABLE");
            ddlRequest.put("name", "users");
            Map<String, Object> ddl = exchange(HttpMethod.POST,
                    "/api/v1/workspaces/" + workspaceId + "/metadata/definition", ddlRequest, cookie);
            assertTrue(String.valueOf(ddl.get("definition")).contains("CREATE TABLE users"));

            // 9. Completion namespaces & snapshot without password
            Map<String, Object> compNs = exchange(HttpMethod.POST,
                    "/api/v1/workspaces/" + workspaceId + "/metadata/completion-namespaces",
                    Collections.singletonMap("profileId", profileId), cookie);
            assertEquals("sqlite", compNs.get("providerId"));
            List<Map<String, Object>> compNsList = (List<Map<String, Object>>) compNs.get("namespaces");
            assertTrue(compNsList.stream().anyMatch(item -> "main".equals(item.get("catalog"))));

            Map<String, Object> snapReq = new HashMap<String, Object>();
            snapReq.put("profileId", profileId);
            snapReq.put("loadId", UUID.randomUUID().toString());
            snapReq.put("selectedNamespaces", Collections.singletonList(map("catalog", "main", "schema", "")));
            Map<String, Object> snap = exchange(HttpMethod.POST,
                    "/api/v1/workspaces/" + workspaceId + "/metadata/completion-snapshot", snapReq, cookie);
            assertNotNull(snap.get("namespaces"));

            // 10. Query history records SQLite file basename and providerId
            Map<String, Object> historyPage = exchange(HttpMethod.GET,
                    "/api/v1/history/search?profileId=" + profileId, null, cookie);
            List<Map<String, Object>> items = (List<Map<String, Object>>) historyPage.get("items");
            assertFalse(items.isEmpty());
            assertEquals("sample.sqlite", items.get(0).get("catalog"));
            assertEquals("sqlite", items.get(0).get("providerId"));

            // 11. Connection Excel export & re-import preview/commit without password
            Map<String, Object> connExportReq = new HashMap<String, Object>();
            connExportReq.put("scope", "selected");
            connExportReq.put("profileIds", Collections.singletonList(profileId));
            ResponseEntity<byte[]> workbookBytes = exchangeRaw(HttpMethod.POST,
                    "/api/v1/workspaces/" + workspaceId + "/connection-exports",
                    connExportReq, cookie, byte[].class);
            assertEquals(HttpStatus.OK, workbookBytes.getStatusCode());

            MultiValueMap<String, Object> multipart = new LinkedMultiValueMap<String, Object>();
            multipart.add("file", new ByteArrayResource(workbookBytes.getBody()) {
                @Override public String getFilename() { return "sqlite-connections.xlsx"; }
            });
            HttpHeaders multipartHeaders = new HttpHeaders();
            multipartHeaders.setOrigin(origin());
            multipartHeaders.add(HttpHeaders.COOKIE, cookie);
            if (clientId != null) multipartHeaders.add("X-DBStudio-Client-Id", clientId);
            multipartHeaders.setContentType(MediaType.MULTIPART_FORM_DATA);
            ResponseEntity<Map> importPreviewResp = http.exchange(
                    url("/api/v1/workspaces/" + workspaceId + "/connection-imports/preview"),
                    HttpMethod.POST, new HttpEntity<MultiValueMap<String, Object>>(multipart, multipartHeaders),
                    Map.class);
            assertEquals(HttpStatus.OK, importPreviewResp.getStatusCode());
            List<Map<String, Object>> importRows = (List<Map<String, Object>>) importPreviewResp.getBody().get("rows");
            assertEquals(1, importRows.size());
            assertEquals("sqlite", importRows.get(0).get("providerId"));
            assertEquals("none", importRows.get(0).get("credentialStatus"));
            assertEquals(Boolean.FALSE, importRows.get(0).get("rememberPassword"));
            assertEquals(Collections.emptyList(), importRows.get(0).get("errors"));

            Map<String, Object> commitResult = exchange(HttpMethod.POST,
                    "/api/v1/workspaces/" + workspaceId + "/connection-imports",
                    Collections.singletonMap("rows", importRows), cookie);
            assertEquals(1, commitResult.get("updatedProfiles"));
        } finally {
            socket.close();
        }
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

    private Map<String, Object> openWorkspace(String workspaceId, String cookie) {
        clientId = UUID.randomUUID().toString();
        return exchange(HttpMethod.POST, "/api/v1/workspaces/" + workspaceId + "/open",
                Collections.singletonMap("clientId", clientId), cookie);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> exchange(HttpMethod method, String path, Object body, String cookie) {
        ResponseEntity<Map> response = exchangeRaw(method, path, body, cookie, Map.class);
        assertTrue(response.getStatusCode().is2xxSuccessful(), String.valueOf(response.getBody()));
        return response.getBody();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> exchangeList(String path, Object body, String cookie) {
        ResponseEntity<List> response = exchangeRaw(HttpMethod.POST, path, body, cookie, List.class);
        assertTrue(response.getStatusCode().is2xxSuccessful());
        return response.getBody();
    }

    private <T> ResponseEntity<T> exchangeRaw(HttpMethod method, String path, Object body,
                                              String cookie, Class<T> type) {
        HttpHeaders headers = new HttpHeaders();
        headers.setOrigin(origin());
        headers.add(HttpHeaders.COOKIE, cookie);
        if (clientId != null) headers.add("X-DBStudio-Client-Id", clientId);
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<Object> entity = body == null ? new HttpEntity<Object>(headers) : new HttpEntity<Object>(body, headers);
        return http.exchange(url(path), method, entity, type);
    }

    private Map<String, Object> awaitType(BlockingQueue<Map<String, Object>> events,
                                          String type, int seconds) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline) {
            Map<String, Object> event = events.poll(1, TimeUnit.SECONDS);
            if (event != null && type.equals(event.get("type"))) return event;
        }
        throw new AssertionError("Timed out waiting for " + type);
    }

    private List<Map<String, Object>> collectUntilExecutionComplete(
            BlockingQueue<Map<String, Object>> events, int seconds) throws Exception {
        List<Map<String, Object>> collected = new ArrayList<Map<String, Object>>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < deadline) {
            Map<String, Object> event = events.poll(1, TimeUnit.SECONDS);
            if (event == null) continue;
            collected.add(event);
            if ("query.executionComplete".equals(event.get("type"))) return collected;
        }
        throw new AssertionError("Timed out waiting for query.executionComplete; received=" + collected);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> findEventPayload(List<Map<String, Object>> events, String type) {
        for (Map<String, Object> event : events) {
            if (type.equals(event.get("type"))) return (Map<String, Object>) event.get("payload");
        }
        throw new AssertionError("Missing event type: " + type);
    }

    private static Map<String, String> map(String k1, String v1, String k2, String v2) {
        Map<String, String> result = new HashMap<String, String>();
        result.put(k1, v1);
        result.put(k2, v2);
        return result;
    }

    private String origin() { return "http://127.0.0.1:" + port; }
    private String url(String path) { return origin() + path; }
}
