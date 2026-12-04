package com.dbstudio.server;

import com.dbstudio.mcp.McpConfig;
import com.dbstudio.mcp.McpConfigService;
import com.dbstudio.mcp.McpJsonRpcHandler;
import com.dbstudio.mcp.McpSessionRegistry;
import com.dbstudio.mcp.McpSessionRegistry.McpSession;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import javax.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * MCP Streamable HTTP 端点控制器（挂载于 {@code /mcp}）。
 */
@RestController
@RequestMapping("/mcp")
public final class McpHttpController {
    private static final Logger LOG = LoggerFactory.getLogger(McpHttpController.class);
    public static final String HEADER_SESSION_ID = "Mcp-Session-Id";
    public static final String HEADER_PROTOCOL_VERSION = "MCP-Protocol-Version";

    private final McpJsonRpcHandler rpcHandler;
    private final McpSessionRegistry sessions;
    private final McpConfigService configService;
    private final ObjectMapper mapper;

    public McpHttpController(McpJsonRpcHandler rpcHandler, McpSessionRegistry sessions,
                             McpConfigService configService, ObjectMapper mapper) {
        this.rpcHandler = rpcHandler;
        this.sessions = sessions;
        this.configService = configService;
        this.mapper = mapper;
    }

    @PostMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Object> post(
            @RequestHeader(value = HEADER_SESSION_ID, required = false) String sessionId,
            @RequestBody(required = false) String rawBody) {
        if (rawBody == null || rawBody.trim().isEmpty()) {
            return jsonRpcError(HttpStatus.BAD_REQUEST, -32700, "请求体不能为空");
        }
        final JsonNode body;
        try {
            body = mapper.readTree(rawBody);
        } catch (IOException parseFailure) {
            return jsonRpcError(HttpStatus.BAD_REQUEST, -32700, "JSON 解析失败");
        }
        if (body == null || !body.isObject()) {
            return jsonRpcError(HttpStatus.BAD_REQUEST, -32600, "仅支持单个 JSON-RPC 请求对象");
        }

        String method = body.has("method") && body.get("method").isTextual()
                ? body.get("method").asText() : "";
        boolean isInitialize = "initialize".equals(method);

        McpSession activeSession = null;
        if (!isInitialize) {
            if (sessionId == null || sessionId.trim().isEmpty()) {
                return jsonRpcError(HttpStatus.BAD_REQUEST, -32001, "缺少 Mcp-Session-Id 请求头，请先调用 initialize");
            }
            activeSession = sessions.get(sessionId.trim());
            if (activeSession == null) {
                LOG.info("MCP 请求会话不存在或已回收 method={} sessionId={}", method, sessionId.trim());
                return jsonRpcError(HttpStatus.NOT_FOUND, -32001, "MCP 会话不存在或已失效，请重新初始化");
            }
            activeSession.markInitialized();
            if ("tools/call".equals(method)) {
                activeSession.recordToolCall();
            }
        }

        final McpJsonRpcHandler.DispatchResult result;
        if (activeSession != null) {
            activeSession.beginRequest();
            try {
                result = rpcHandler.handle(body);
            } finally {
                activeSession.endRequest();
            }
        } else {
            result = rpcHandler.handle(body);
        }
        if (result.isInitialize()) {
            int maxSessions = McpConfig.Limits.DEFAULT_MAX_SESSIONS;
            try {
                maxSessions = configService.loadConfig().limits().maxSessions();
            } catch (SQLException ignored) {
            }
            McpSession created = sessions.tryCreate(
                    result.negotiatedProtocolVersion(),
                    result.clientName(),
                    result.clientVersion(),
                    maxSessions);
            if (created == null) {
                return jsonRpcError(HttpStatus.TOO_MANY_REQUESTS, -32002,
                        "已达到最大并发 MCP 会话数上限（" + maxSessions + "），请关闭未释放的旧会话或在 DBStudio MCP 会话管理中清理");
            }
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set(HEADER_SESSION_ID, created.id());
            headers.set(HEADER_PROTOCOL_VERSION, created.protocolVersion());
            return new ResponseEntity<Object>(result.payload(), headers, HttpStatus.OK);
        }

        if (result.isAcceptedOnly()) {
            HttpHeaders acceptedHeaders = new HttpHeaders();
            if (activeSession != null) {
                acceptedHeaders.set(HEADER_SESSION_ID, activeSession.id());
                acceptedHeaders.set(HEADER_PROTOCOL_VERSION, activeSession.protocolVersion());
            }
            return ResponseEntity.accepted().headers(acceptedHeaders).build();
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (activeSession != null) {
            headers.set(HEADER_SESSION_ID, activeSession.id());
            headers.set(HEADER_PROTOCOL_VERSION, activeSession.protocolVersion());
        }
        return new ResponseEntity<Object>(result.payload(), headers, HttpStatus.OK);
    }

    @GetMapping
    public SseEmitter stream(
            @RequestHeader(value = HEADER_SESSION_ID, required = false) String sessionId,
            HttpServletResponse response) throws IOException {
        if (sessionId == null || sessionId.trim().isEmpty()) {
            writeJsonRpcError(response, HttpStatus.BAD_REQUEST, -32001, "建立 SSE 通道必须携带 Mcp-Session-Id");
            return null;
        }
        final McpSession session = sessions.get(sessionId.trim());
        if (session == null) {
            writeJsonRpcError(response, HttpStatus.NOT_FOUND, -32001, "MCP 会话不存在或已失效");
            return null;
        }

        final SseEmitter emitter = new SseEmitter(0L);
        final McpSessionRegistry.NotificationSink sink = new McpSessionRegistry.NotificationSink() {
            @Override public void send(String jsonPayload) {
                try {
                    emitter.send(SseEmitter.event().name("message").data(jsonPayload, MediaType.APPLICATION_JSON));
                } catch (IOException | RuntimeException failure) {
                    handleStreamDisconnected(session, this, "MCP SSE 推送通知失败，已断开流", failureMessage(failure));
                    safeComplete(emitter);
                }
            }

            @Override public boolean heartbeat() {
                try {
                    emitter.send(SseEmitter.event().comment("keepalive"));
                    return true;
                } catch (IOException | RuntimeException failure) {
                    handleStreamDisconnected(session, this, "MCP SSE 心跳检测失败，已断开流", failureMessage(failure));
                    safeComplete(emitter);
                    return false;
                }
            }

            @Override public void close() {
                safeComplete(emitter);
            }
        };

        session.attachStream(sink);
        LOG.info("MCP SSE 通道已建立 sessionId={} client={}", session.id(), formatClient(session));
        emitter.onCompletion(new Runnable() {
            @Override public void run() {
                handleStreamDisconnected(session, sink, "MCP SSE 通道已关闭", "completed");
            }
        });
        emitter.onTimeout(new Runnable() {
            @Override public void run() {
                handleStreamDisconnected(session, sink, "MCP SSE 通道已关闭", "timeout");
            }
        });
        emitter.onError(new Consumer<Throwable>() {
            @Override public void accept(Throwable failure) {
                handleStreamDisconnected(session, sink, "MCP SSE 通道异常断开", failureMessage(failure));
            }
        });

        response.setHeader(HEADER_SESSION_ID, session.id());
        response.setHeader(HEADER_PROTOCOL_VERSION, session.protocolVersion());
        response.setHeader("Cache-Control", "no-cache, no-store");
        response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);

        try {
            emitter.send(SseEmitter.event().comment("connected"));
        } catch (IOException | RuntimeException failure) {
            handleStreamDisconnected(session, sink, "MCP SSE 初始握手发送失败，已断开流", failureMessage(failure));
            safeComplete(emitter);
        }

        return emitter;
    }

    private void handleStreamDisconnected(McpSession session,
                                          McpSessionRegistry.NotificationSink sink,
                                          String logMessage,
                                          String reason) {
        if (session.markStreamDisconnected(sink)) {
            LOG.info("{} sessionId={} client={} reason={}",
                    logMessage, session.id(), formatClient(session), reason);
            sessions.onStreamDisconnected(session);
        }
    }

    @DeleteMapping
    public ResponseEntity<Object> terminate(
            @RequestHeader(value = HEADER_SESSION_ID, required = false) String sessionId) {
        if (sessionId == null || sessionId.trim().isEmpty()) {
            return jsonRpcError(HttpStatus.BAD_REQUEST, -32001, "缺少 Mcp-Session-Id");
        }
        boolean removed = sessions.remove(sessionId.trim(), "client_delete");
        return removed ? ResponseEntity.noContent().build()
                : jsonRpcError(HttpStatus.NOT_FOUND, -32001, "MCP 会话不存在或已结束");
    }

    private static String formatClient(McpSession session) {
        String name = session.clientName();
        String version = session.clientVersion();
        if (name == null || name.isEmpty()) {
            return "unknown";
        }
        return (version == null || version.isEmpty()) ? name : name + "/" + version;
    }

    private static String failureMessage(Throwable failure) {
        if (failure == null) {
            return "unknown";
        }
        String message = failure.getMessage();
        return (message == null || message.trim().isEmpty())
                ? failure.getClass().getSimpleName()
                : failure.getClass().getSimpleName() + ": " + message;
    }

    private static void safeComplete(SseEmitter emitter) {
        try {
            emitter.complete();
        } catch (RuntimeException ignored) {
        }
    }

    private void writeJsonRpcError(HttpServletResponse response, HttpStatus status, int code, String message)
            throws IOException {
        response.setStatus(status.value());
        response.setContentType("application/json;charset=UTF-8");
        mapper.writeValue(response.getOutputStream(), jsonRpcErrorBody(code, message));
    }

    private static ResponseEntity<Object> jsonRpcError(HttpStatus status, int code, String message) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
                .body(jsonRpcErrorBody(code, message));
    }

    private static Map<String, Object> jsonRpcErrorBody(int code, String message) {
        Map<String, Object> error = new LinkedHashMap<String, Object>();
        error.put("code", code);
        error.put("message", message);
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("jsonrpc", "2.0");
        body.put("id", null);
        body.put("error", error);
        return body;
    }
}
