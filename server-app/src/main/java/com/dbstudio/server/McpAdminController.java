package com.dbstudio.server;

import com.dbstudio.desktop.security.SecretStoreException;
import com.dbstudio.mcp.McpAccessPolicy;
import com.dbstudio.mcp.McpConfig;
import com.dbstudio.mcp.McpConfigService;
import com.dbstudio.mcp.McpEditorBridge.EditorContextSnapshot;
import com.dbstudio.mcp.McpEditorBridge.OpenSqlResult;
import com.dbstudio.mcp.McpJdbcPool;
import com.dbstudio.mcp.McpJsonRpcHandler;
import com.dbstudio.mcp.McpSessionRegistry;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * DBStudio 前端管理界面与编辑器上下文回传的本地 HTTP API。
 */
@RestController
@RequestMapping("/api/v1")
public final class McpAdminController {
    private static final Logger LOG = LoggerFactory.getLogger(McpAdminController.class);
    private final McpConfigService configService;
    private final McpAccessPolicy accessPolicy;
    private final McpSessionRegistry sessionRegistry;
    private final McpJdbcPool jdbcPool;
    private final WorkspaceMcpEditorBridge editorBridge;
    private final WorkspaceRegistry workspaces;
    private final McpJsonRpcHandler rpcHandler;

    public McpAdminController(McpConfigService configService,
                              McpAccessPolicy accessPolicy,
                              McpSessionRegistry sessionRegistry,
                              McpJdbcPool jdbcPool,
                              WorkspaceMcpEditorBridge editorBridge,
                              WorkspaceRegistry workspaces,
                              McpJsonRpcHandler rpcHandler) {
        this.configService = configService;
        this.accessPolicy = accessPolicy;
        this.sessionRegistry = sessionRegistry;
        this.jdbcPool = jdbcPool;
        this.editorBridge = editorBridge;
        this.workspaces = workspaces;
        this.rpcHandler = rpcHandler;
    }

    @GetMapping("/mcp/config")
    public Map<String, Object> getConfig(HttpServletRequest request) throws SQLException, SecretStoreException {
        McpConfig config = configService.loadConfig();
        return buildStatusPayload(config, request);
    }

    @PutMapping("/mcp/config")
    public Map<String, Object> updateConfig(@RequestBody(required = false) McpConfig body,
                                            HttpServletRequest request) throws SQLException, SecretStoreException {
        McpConfig saved = configService.saveConfig(body == null ? McpConfig.defaults() : body);
        return buildStatusPayload(saved, request);
    }

    @PostMapping("/mcp/token/reveal")
    public Map<String, Object> revealToken() throws SecretStoreException {
        String token = configService.ensureToken();
        return ApiPayloads.map(
                "token", token,
                "maskedToken", configService.maskedToken(),
                "tokenConfigured", true);
    }

    @PostMapping("/mcp/token/rotate")
    public Map<String, Object> rotateToken() throws SecretStoreException {
        String token = configService.rotateToken();
        sessionRegistry.invalidateAll("token_rotated");
        return ApiPayloads.map(
                "token", token,
                "maskedToken", configService.maskedToken(),
                "tokenConfigured", true,
                "activeSessions", sessionRegistry.activeCount());
    }

    @GetMapping("/mcp/sessions")
    public Map<String, Object> listSessions() throws SQLException {
        int maxSessions = configService.loadConfig().limits().maxSessions();
        List<McpSessionRegistry.McpSession> active = sessionRegistry.listSessions();
        List<Map<String, Object>> sessions = new ArrayList<Map<String, Object>>(active.size());
        for (McpSessionRegistry.McpSession session : active) {
            sessions.add(ApiPayloads.map(
                    "id", session.id(),
                    "clientName", session.clientName(),
                    "clientVersion", session.clientVersion(),
                    "protocolVersion", session.protocolVersion(),
                    "createdAt", session.createdAt(),
                    "lastAccessAt", session.lastAccessAt(),
                    "hasStream", session.hasStream(),
                    "initialized", Boolean.valueOf(session.isInitialized()),
                    "toolCallCount", Long.valueOf(session.toolCallCount())));
        }
        return ApiPayloads.map(
                "activeSessions", sessions.size(),
                "maxSessions", maxSessions,
                "sessions", sessions);
    }

    @DeleteMapping("/mcp/sessions")
    public Map<String, Object> clearSessions() {
        int clearedCount = sessionRegistry.invalidateAll("admin_clear");
        jdbcPool.invalidateAll();
        int remaining = sessionRegistry.activeCount();
        LOG.info("管理员清理全部 MCP 会话 clearedCount={} activeSessions={}",
                Integer.valueOf(clearedCount), Integer.valueOf(remaining));
        return ApiPayloads.map(
                "cleared", true,
                "clearedCount", Integer.valueOf(clearedCount),
                "activeSessions", remaining);
    }

    @DeleteMapping("/mcp/sessions/{sessionId}")
    public Map<String, Object> removeSession(@PathVariable String sessionId) {
        boolean removed = sessionRegistry.remove(sessionId, "admin_delete");
        int remaining = sessionRegistry.activeCount();
        LOG.info("管理员断开单个 MCP 会话 sessionId={} removed={} activeSessions={}",
                sessionId, Boolean.valueOf(removed), Integer.valueOf(remaining));
        return ApiPayloads.map(
                "removed", removed,
                "activeSessions", remaining);
    }

    @PostMapping("/workspaces/{workspaceId}/mcp/editor-context")
    public Map<String, Object> submitEditorContext(@PathVariable String workspaceId,
                                                   @RequestBody Map<String, Object> body) {
        workspaces.require(workspaceId);
        String requestId = ApiPayloads.required(body, "requestId");
        boolean available = ApiPayloads.bool(body, "available", false);
        String editorId = ApiPayloads.text(body, "editorId");
        String title = ApiPayloads.text(body, "title");
        String connectionId = ApiPayloads.text(body, "connectionId");
        String namespace = ApiPayloads.text(body, "namespace");
        String fullSql = ApiPayloads.text(body, "fullSql");
        String selectedSql = ApiPayloads.text(body, "selectedSql");
        String currentStatementSql = ApiPayloads.text(body, "currentStatementSql");
        int cursorOffset = intValue(body, "cursorOffset", 0);
        String message = ApiPayloads.text(body, "message");
        EditorContextSnapshot snapshot = new EditorContextSnapshot(
                available,
                available ? "live_editor" : "none",
                workspaceId,
                editorId,
                title,
                connectionId,
                namespace,
                fullSql,
                selectedSql,
                currentStatementSql,
                cursorOffset,
                message);
        boolean accepted = editorBridge.completeCapture(workspaceId, requestId, snapshot);
        return ApiPayloads.map("accepted", accepted);
    }

    @PostMapping("/workspaces/{workspaceId}/mcp/editor-open-result")
    public Map<String, Object> submitEditorOpenResult(@PathVariable String workspaceId,
                                                      @RequestBody Map<String, Object> body) {
        Workspace workspace = workspaces.require(workspaceId);
        String requestId = ApiPayloads.required(body, "requestId");
        boolean opened = ApiPayloads.bool(body, "opened", true);
        String action = ApiPayloads.text(body, "action");
        String editorId = ApiPayloads.text(body, "editorId");
        String title = ApiPayloads.text(body, "title");
        String message = ApiPayloads.text(body, "message");
        OpenSqlResult result = new OpenSqlResult(
                opened,
                action,
                workspace.id(),
                workspace.name(),
                editorId,
                title,
                message);
        boolean accepted = editorBridge.completeOpenSql(workspaceId, requestId, result);
        return ApiPayloads.map("accepted", accepted);
    }

    private Map<String, Object> buildStatusPayload(McpConfig config, HttpServletRequest request)
            throws SQLException, SecretStoreException {
        McpAccessPolicy.ScopeSummary summary = accessPolicy.summarize(config);
        Map<String, McpAccessPolicy.PasswordStatus> rawPasswordStatus = accessPolicy.passwordStatusByProfileId();
        Map<String, Map<String, Object>> passwordStatus = new LinkedHashMap<String, Map<String, Object>>();
        for (Map.Entry<String, McpAccessPolicy.PasswordStatus> entry : rawPasswordStatus.entrySet()) {
            passwordStatus.put(entry.getKey(), ApiPayloads.map(
                    "requiresPassword", entry.getValue().requiresPassword(),
                    "hasSavedPassword", entry.getValue().hasSavedPassword()));
        }

        List<Map<String, Object>> unsaved = new ArrayList<Map<String, Object>>();
        for (McpAccessPolicy.AuthorizedConnection conn : accessPolicy.findUnsavedPasswordProfiles(config.scope())) {
            unsaved.add(ApiPayloads.map(
                    "connectionId", conn.saved().profile().id().toString(),
                    "name", conn.saved().profile().name(),
                    "systemName", conn.system().name(),
                    "environmentName", conn.environment().name()));
        }

        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("config", config);
        result.put("endpointUrl", "http://127.0.0.1:" + request.getLocalPort() + "/mcp");
        result.put("tokenConfigured", configService.isTokenConfigured());
        result.put("maskedToken", configService.maskedToken());
        result.put("activeSessions", sessionRegistry.activeCount());
        result.put("summary", ApiPayloads.map(
                "connectionCount", summary.connectionCount(),
                "environmentCount", summary.environmentCount(),
                "systemCount", summary.systemCount()));
        result.put("passwordStatus", passwordStatus);
        result.put("unsavedPasswordConnections", unsaved);
        result.put("tools", rpcHandler.toolCatalog());
        return result;
    }

    private static int intValue(Map<String, Object> body, String key, int fallback) {
        if (body == null) return fallback;
        Object raw = body.get(key);
        if (raw instanceof Number) return ((Number) raw).intValue();
        if (raw instanceof String) {
            try {
                return Integer.parseInt(((String) raw).trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }
}
