package com.dbstudio.server;

import com.dbstudio.desktop.DatabaseContext;
import com.dbstudio.desktop.ProviderRegistry;
import com.dbstudio.desktop.persistence.ConnectionCatalogRepository;
import com.dbstudio.desktop.persistence.ConnectionProfileRepository;
import com.dbstudio.desktop.persistence.QueryHistoryRepository;
import com.dbstudio.desktop.persistence.QueryHistoryRepository.QueryHistoryEntry;
import com.dbstudio.desktop.query.HistorySqlSupport;
import com.dbstudio.spi.ConnectionProfile;
import com.dbstudio.spi.DatabaseProvider;
import com.dbstudio.spi.SqlStatement;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.web.server.LocalServerPort;
import org.springframework.http.*;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "dbstudio.open-browser=false", "dbstudio.local-access-token.enabled=true",
        "dbstudio.data-directory=${java.io.tmpdir}/dbstudio-history-test-${random.uuid}"
})
class QueryHistoryApiTest {
    @LocalServerPort int port;
    @Autowired TestRestTemplate http;
    @Autowired LocalAccessToken token;
    @Autowired QueryHistoryRepository history;
    @Autowired DbStudioApiController controller;
    @Autowired ConnectionCatalogRepository catalog;
    @Autowired ConnectionProfileRepository profiles;
    @Autowired ProviderRegistry providers;
    @Autowired WorkspaceRegistry workspaces;

    private HttpHeaders headers() {
        ResponseEntity<String> response = http.postForEntity(url("/api/v1/auth/exchange"),
                Collections.singletonMap("token", token.launchValue()), String.class);
        String cookie = response.getHeaders().getFirst(HttpHeaders.SET_COOKIE);
        assertNotNull(cookie);
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.COOKIE, cookie.substring(0, cookie.indexOf(';')));
        headers.add(HttpHeaders.ORIGIN, "http://127.0.0.1:" + port);
        return headers;
    }
    private String url(String path) { return "http://127.0.0.1:" + port + path; }

    @Test @SuppressWarnings("unchecked")
    void authenticatesSearchFiltersAndDetailAndValidatesInvalidFilters() throws Exception {
        UUID profileId = UUID.randomUUID();
        Map<String, String> context = new LinkedHashMap<String, String>();
        context.put("categories", "QUERY,DATA_CHANGE"); context.put("contextSource", "snapshot");
        context.put("profileName", "历史链接"); context.put("systemId", "history-system");
        context.put("systemName", "订单系统"); context.put("environmentId", "history-dev"); context.put("environmentName", "DEV");
        String sql = "select 'api_marker'; update t set n=2;";
        history.add(new QueryHistoryEntry(profileId, "orders", sql, Instant.parse("2026-10-14T06:00:00Z"),
                20, "FAILED", 3, "syntax error"), context);
        HttpHeaders headers = headers();
        ResponseEntity<Map> response = http.exchange(url("/api/v1/history/search?keyword=api_marker&category=DATA_CHANGE&systemId=history-system&page=1&pageSize=50"),
                HttpMethod.GET, new HttpEntity<Void>(headers), Map.class);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(1, response.getBody().get("total"));
        Map<String, Object> row = ((List<Map<String, Object>>) response.getBody().get("items")).get(0);
        assertFalse(row.containsKey("sql")); assertFalse(row.containsKey("errorMessage"));
        Map<String, Object> detail = http.exchange(url("/api/v1/history/" + row.get("id")), HttpMethod.GET,
                new HttpEntity<Void>(headers), Map.class).getBody();
        assertEquals(sql, detail.get("sql")); assertEquals("syntax error", detail.get("errorMessage"));
        assertEquals(profileId.toString(), detail.get("profileId"));
        List<Map<String, Object>> options = http.exchange(url("/api/v1/history/filters"), HttpMethod.GET,
                new HttpEntity<Void>(headers), List.class).getBody();
        assertTrue(options.stream().anyMatch(item -> "history-system".equals(item.get("systemId"))));
        for (String filter : Arrays.asList("category=INVALID", "status=INVALID", "sortBy=bad", "sortDir=sideways", "page=0", "pageSize=101", "from=bad-date",
                "from=2026-10-15T00:00:00Z&to=2026-10-14T00:00:00Z")) {
            ResponseEntity<String> invalid = http.exchange(url("/api/v1/history/search?" + filter), HttpMethod.GET,
                    new HttpEntity<Void>(headers), String.class);
            assertEquals(HttpStatus.BAD_REQUEST, invalid.getStatusCode()); assertTrue(invalid.getBody().contains("INVALID_HISTORY_FILTER"));
        }
        ResponseEntity<Map> deleted = http.exchange(url("/api/v1/history/" + row.get("id")), HttpMethod.DELETE,
                new HttpEntity<Void>(headers), Map.class);
        assertEquals(HttpStatus.OK, deleted.getStatusCode());
        assertEquals(Boolean.TRUE, deleted.getBody().get("deleted"));
        ResponseEntity<String> missing = http.exchange(url("/api/v1/history/999999"), HttpMethod.GET, new HttpEntity<Void>(headers), String.class);
        assertTrue(missing.getBody().contains("HISTORY_NOT_FOUND"));
        assertEquals(HttpStatus.UNAUTHORIZED, http.getForEntity(url("/api/v1/history/search"), String.class).getStatusCode());
        assertEquals(HttpStatus.OK, http.exchange(url("/api/v1/history?limit=5"), HttpMethod.GET, new HttpEntity<Void>(headers), List.class).getStatusCode());
    }

    @Test @SuppressWarnings("unchecked")
    void capturesSubmittedScriptAndContextBeforeNamesMove() throws Exception {
        DatabaseProvider provider = providers.require("mysql");
        String sql = "-- leading comment\nselect 1;\nselect 2; -- final comment";
        Map<String, Object> body = new HashMap<String, Object>(); body.put("text", sql); body.put("scope", "script");
        List<SqlStatement> statements = provider.dialect().split(sql);
        assertEquals(sql, ReflectionTestUtils.invokeMethod(controller, "submittedHistorySql", body, statements));
        body.put("selectedText", "select 2;");
        assertEquals("select 2;", ReflectionTestUtils.invokeMethod(controller, "submittedHistorySql", body, statements));
        body.remove("selectedText"); body.put("scope", "current");
        assertEquals(statements.get(0).text(), ReflectionTestUtils.invokeMethod(controller, "submittedHistorySql", body, statements));
        ConnectionCatalogRepository.SystemEntry system = catalog.createSystem("历史快照系统-" + UUID.randomUUID());
        ConnectionCatalogRepository.EnvironmentEntry environment = catalog.createEnvironment(system.id(), "DEV");
        UUID profileId = UUID.randomUUID();
        ConnectionProfile profile = new ConnectionProfile(profileId, "mysql", "原名称", Collections.singletonMap("database", "orders"), "ref");
        profiles.save(profile, false, environment.id());
        try (DatabaseContext context = new DatabaseContext(provider, profile, new char[0])) {
            Map<String, String> snapshot = ReflectionTestUtils.invokeMethod(controller, "historyContext", context, statements);
            catalog.renameSystem(system.id(), "改名系统-" + UUID.randomUUID()); catalog.renameEnvironment(environment.id(), "SIT");
            assertEquals(system.name(), snapshot.get("systemName")); assertEquals("DEV", snapshot.get("environmentName"));
            assertEquals("原名称", snapshot.get("profileName")); assertEquals("snapshot", snapshot.get("contextSource"));
            assertEquals(HistorySqlSupport.categories(statements), snapshot.get("categories"));
        }
    }
    @Test @SuppressWarnings("unchecked")
    void recordsWholeExecutionWithAggregateRowsFailuresAndCancellation() throws Exception {
        String workspaceId = UUID.randomUUID().toString(); workspaces.create(workspaceId);
        Workspace workspace = workspaces.require(workspaceId);
        String editorId = workspace.editors().create().id().toString();
        ConnectionProfile profile = new ConnectionProfile(UUID.randomUUID(), "mysql", "callback-test",
                Collections.singletonMap("database", "orders"), "ref");
        String sql = "select 'recording_marker'; update t set n=2; select 3;";
        try (DatabaseContext context = new DatabaseContext(providers.require("mysql"), profile, new char[0])) {
            Map<String, String> snapshot = ReflectionTestUtils.invokeMethod(controller, "historyContext", context, context.provider().dialect().split(sql));
            com.dbstudio.desktop.query.StatementResult query = new com.dbstudio.desktop.query.StatementResult(
                    "select 'recording_marker'", com.dbstudio.spi.StatementType.QUERY, Collections.singletonList("value"),
                    Collections.singletonList(Collections.singletonList("recording_marker")), -1, false, java.time.Duration.ofMillis(8), null);
            for (String status : Arrays.asList("SUCCESS", "FAILED", "CANCELLED")) {
                com.dbstudio.desktop.query.StatementResult update = new com.dbstudio.desktop.query.StatementResult(
                        "update t set n=2", com.dbstudio.spi.StatementType.UPDATE, Collections.<String>emptyList(),
                        Collections.<List<String>>emptyList(), "FAILED".equals(status) ? -1 : 2, false,
                        java.time.Duration.ofMillis(12), "FAILED".equals(status) ? "callback error" : null);
                com.dbstudio.desktop.query.QueryExecution execution = new com.dbstudio.desktop.query.QueryExecution(
                        Arrays.asList(query, update), java.time.Duration.ofMillis(25), "CANCELLED".equals(status));
                ReflectionTestUtils.invokeMethod(controller, "finishExecution", workspace, context, editorId, UUID.randomUUID(),
                        execution, null, sql, snapshot);
                Map<String, Object> result = history.search("recording_marker", "ALL", null, null, "", "", "", 1, 50);
                Map<String, Object> row = ((List<Map<String, Object>>) result.get("items")).get(0);
                Map<String, Object> detail = history.detail(Long.parseLong((String) row.get("id")));
                assertEquals(sql, detail.get("sql")); assertEquals(status, detail.get("status"));
                assertEquals(25L, detail.get("durationMs")); assertEquals("FAILED".equals(status) ? 1L : 3L, detail.get("rowCount"));
            }
            assertEquals(3L, history.search("recording_marker", "ALL", null, null, "", "", "", 1, 50).get("total"));
        }
    }

}
