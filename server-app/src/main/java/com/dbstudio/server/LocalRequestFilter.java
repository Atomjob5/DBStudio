package com.dbstudio.server;

import com.dbstudio.desktop.logging.SqlLogSupport;
import com.dbstudio.desktop.security.SecretStoreException;
import com.dbstudio.mcp.McpConfig;
import com.dbstudio.mcp.McpConfigService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.sql.SQLException;
import java.util.UUID;
import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 本机 HTTP 安全与诊断过滤器。
 *
 * <p>所有 {@code /api/v1} 请求校验 Loopback Host/Origin 与可选浏览器会话令牌；
 * {@code /mcp} 端点校验 Loopback Host、跨站 Origin、MCP 开关状态以及 Bearer 访问令牌。</p>
 */
@Component
public final class LocalRequestFilter extends OncePerRequestFilter {
    private static final Logger LOG = LoggerFactory.getLogger(LocalRequestFilter.class);
    public static final String REQUEST_ID = "dbstudio.requestId";
    private final LocalAccessToken token;
    private final ObjectMapper mapper;
    private final WorkspaceRegistry workspaces;
    private final McpConfigService mcpConfig;

    public LocalRequestFilter(LocalAccessToken token, ObjectMapper mapper, WorkspaceRegistry workspaces) {
        this(token, mapper, workspaces, null);
    }

    @Autowired
    public LocalRequestFilter(LocalAccessToken token, ObjectMapper mapper, WorkspaceRegistry workspaces,
                              McpConfigService mcpConfig) {
        this.token = token;
        this.mapper = mapper;
        this.workspaces = workspaces;
        this.mcpConfig = mcpConfig;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = UUID.randomUUID().toString();
        request.setAttribute(REQUEST_ID, requestId);
        response.setHeader("X-Request-Id", requestId);
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
        response.setHeader("Content-Security-Policy", "default-src 'self'; script-src 'self'; "
                + "style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; font-src 'self' data:; "
                + "worker-src 'self' blob:; connect-src 'self' ws://127.0.0.1:*; object-src 'none'; "
                + "base-uri 'none'; frame-ancestors 'none'; form-action 'self'");

        String workspaceId = protectedWorkspaceId(request);
        String clientId = clientId(request);
        long started = System.nanoTime();
        try (LoggingContext ignored = LoggingContext.open(requestId, workspaceId, clientId, null, null)) {
            LOG.debug("HTTP请求开始 method={} path={}", request.getMethod(), request.getRequestURI());
            String path = request.getRequestURI();
            if ("/mcp".equals(path) || path.startsWith("/mcp/")) {
                response.setHeader("Cache-Control", "no-store");
                if (!handleMcpSecurity(request, response, requestId)) {
                    return;
                }
            } else if (path.startsWith("/api/v1")) {
                response.setHeader("Cache-Control", "no-store");
                if (!validHost(request) || !validOrigin(request)) {
                    LOG.warn("拒绝非本机HTTP请求 method={} path={}", request.getMethod(), path);
                    reject(response, requestId, HttpServletResponse.SC_FORBIDDEN,
                            "LOCAL_ACCESS_REQUIRED", "请求来源不是当前 DBStudio 本地服务");
                    return;
                }
                boolean exchange = "/api/v1/auth/exchange".equals(path);
                if (!exchange && !token.authenticated(request)) {
                    LOG.warn("拒绝未认证HTTP请求 method={} path={}", request.getMethod(), path);
                    reject(response, requestId, HttpServletResponse.SC_UNAUTHORIZED,
                            "UNAUTHORIZED", "本地会话未认证或已经失效");
                    return;
                }
                if (workspaceId != null) {
                    try {
                        workspaces.requireOwned(workspaceId, clientId);
                    } catch (ApiException exception) {
                        String safeMessage = SqlLogSupport.sanitizeMessage(exception.getMessage());
                        LOG.warn("Workspace归属校验失败 code={} message={}", exception.getCode(), safeMessage);
                        reject(response, requestId, HttpServletResponse.SC_CONFLICT,
                                exception.getCode(), safeMessage);
                        return;
                    }
                }
            }
            chain.doFilter(request, response);
        } finally {
            LOG.info("HTTP请求完成 method={} path={} status={} durationMs={}", request.getMethod(),
                    request.getRequestURI(), response.getStatus(),
                    (System.nanoTime() - started) / 1_000_000L);
        }
    }

    private boolean handleMcpSecurity(HttpServletRequest request, HttpServletResponse response, String requestId)
            throws IOException {
        if (!validMcpHost(request) || !validMcpOrigin(request)) {
            LOG.warn("拒绝非法MCP来源请求 method={} path={}", request.getMethod(), request.getRequestURI());
            reject(response, requestId, HttpServletResponse.SC_FORBIDDEN,
                    "LOCAL_ACCESS_REQUIRED", "MCP 请求来源不是合法的本机地址");
            return false;
        }
        if (mcpConfig == null) {
            reject(response, requestId, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "MCP_UNAVAILABLE", "MCP 服务尚未初始化");
            return false;
        }
        final McpConfig config;
        try {
            config = mcpConfig.loadConfig();
        } catch (SQLException exception) {
            LOG.warn("读取 MCP 配置失败", exception);
            reject(response, requestId, HttpServletResponse.SC_INTERNAL_SERVER_ERROR,
                    "MCP_CONFIG_ERROR", "无法读取 MCP 配置");
            return false;
        }
        if (!config.enabled()) {
            reject(response, requestId, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "MCP_DISABLED", "DBStudio MCP 服务尚未开启，请在 DBStudio 设置中启用");
            return false;
        }
        String bearer = extractBearerToken(request);
        boolean valid;
        try {
            valid = mcpConfig.verifyToken(bearer);
        } catch (SecretStoreException exception) {
            LOG.warn("校验 MCP 令牌失败", exception);
            valid = false;
        }
        if (!valid) {
            response.setHeader("WWW-Authenticate", "Bearer realm=\"dbstudio-mcp\"");
            LOG.warn("拒绝未认证MCP请求 method={} path={}", request.getMethod(), request.getRequestURI());
            reject(response, requestId, HttpServletResponse.SC_UNAUTHORIZED,
                    "UNAUTHORIZED", "MCP 访问令牌缺失或无效");
            return false;
        }
        return true;
    }

    private static String extractBearerToken(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null) return null;
        String trimmed = header.trim();
        if (trimmed.length() < 8) return null;
        if ("bearer ".equalsIgnoreCase(trimmed.substring(0, 7))) {
            return trimmed.substring(7).trim();
        }
        return null;
    }

    private static String protectedWorkspaceId(HttpServletRequest request) {
        String prefix = "/api/v1/workspaces/";
        String path = request.getRequestURI();
        if (!path.startsWith(prefix)) return null;
        String remaining = path.substring(prefix.length());
        int separator = remaining.indexOf('/');
        if (separator < 0) return null;
        String operation = remaining.substring(separator + 1);
        if ("open".equals(operation)) return null;
        return remaining.substring(0, separator);
    }

    private static String clientId(HttpServletRequest request) {
        String header = request.getHeader("X-DBStudio-Client-Id");
        return header == null || header.trim().isEmpty() ? request.getParameter("clientId") : header;
    }

    private boolean validHost(HttpServletRequest request) {
        String host = request.getHeader("Host");
        return host != null && (host.equals("127.0.0.1:" + request.getLocalPort())
                || (request.getLocalPort() == 80 && host.equals("127.0.0.1")));
    }

    private boolean validMcpHost(HttpServletRequest request) {
        String host = request.getHeader("Host");
        if (host == null) return false;
        int port = request.getLocalPort();
        return host.equals("127.0.0.1:" + port)
                || host.equalsIgnoreCase("localhost:" + port)
                || (port == 80 && (host.equals("127.0.0.1") || host.equalsIgnoreCase("localhost")));
    }

    private boolean validOrigin(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        if (origin == null || origin.isEmpty()) {
            return !"/api/v1/events".equals(request.getRequestURI());
        }
        return origin.equals("http://127.0.0.1:" + request.getLocalPort());
    }

    private boolean validMcpOrigin(HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        if (origin == null || origin.isEmpty()) {
            return true;
        }
        int port = request.getLocalPort();
        return origin.equals("http://127.0.0.1:" + port)
                || origin.equalsIgnoreCase("http://localhost:" + port);
    }

    private void reject(HttpServletResponse response, String requestId, int status, String code, String message)
            throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        mapper.writeValue(response.getOutputStream(), ApiPayloads.map(
                "code", code, "message", message, "requestId", requestId));
    }
}
