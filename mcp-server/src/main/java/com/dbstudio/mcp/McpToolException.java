package com.dbstudio.mcp;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * MCP 工具调用及权限校验异常。
 */
public final class McpToolException extends RuntimeException {
    private final String code;
    private final Map<String, Object> details;

    public McpToolException(String code, String message) {
        this(code, message, null, null);
    }

    public McpToolException(String code, String message, Throwable cause) {
        this(code, message, null, cause);
    }

    public McpToolException(String code, String message, Map<String, Object> details, Throwable cause) {
        super(message, cause);
        this.code = code == null || code.trim().isEmpty() ? "MCP_ERROR" : code;
        this.details = details == null
                ? Collections.<String, Object>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<String, Object>(details));
    }

    public String code() { return code; }
    public Map<String, Object> details() { return details; }
}
