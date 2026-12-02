package com.dbstudio.mcp;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * DBStudio MCP 服务配置模型。
 *
 * <p>默认关闭服务且未授权任何系统、环境或链接，所有数值限制在加载与保存时统一裁剪到安全区间。</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public final class McpConfig {
    private final boolean enabled;
    private final boolean requireAuth;
    private final Scope scope;
    private final Limits limits;
    private final EditorBridgeConfig editorBridge;

    @JsonCreator
    public McpConfig(
            @JsonProperty("enabled") Boolean enabled,
            @JsonProperty("requireAuth") Boolean requireAuth,
            @JsonProperty("scope") Scope scope,
            @JsonProperty("limits") Limits limits,
            @JsonProperty("editorBridge") EditorBridgeConfig editorBridge) {
        this.enabled = enabled != null && enabled.booleanValue();
        this.requireAuth = true;
        this.scope = scope == null ? Scope.empty() : scope.normalized();
        this.limits = limits == null ? Limits.defaults() : limits.normalized();
        this.editorBridge = editorBridge == null ? EditorBridgeConfig.defaults() : editorBridge.normalized();
    }

    public static McpConfig defaults() {
        return new McpConfig(Boolean.FALSE, Boolean.TRUE, Scope.empty(), Limits.defaults(),
                EditorBridgeConfig.defaults());
    }

    public McpConfig normalized() {
        return new McpConfig(Boolean.valueOf(enabled), Boolean.TRUE,
                scope.normalized(), limits.normalized(), editorBridge.normalized());
    }

    public McpConfig withEnabled(boolean value) {
        return new McpConfig(Boolean.valueOf(value), Boolean.TRUE, scope, limits, editorBridge);
    }

    public boolean enabled() { return enabled; }
    @JsonProperty("enabled") public boolean isEnabled() { return enabled; }

    public boolean requireAuth() { return requireAuth; }
    @JsonProperty("requireAuth") public boolean isRequireAuth() { return requireAuth; }

    @JsonProperty("scope") public Scope scope() { return scope; }
    @JsonProperty("limits") public Limits limits() { return limits; }
    @JsonProperty("editorBridge") public EditorBridgeConfig editorBridge() { return editorBridge; }

    private static List<String> cleanIds(List<String> raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        Set<String> unique = new LinkedHashSet<String>();
        for (String item : raw) {
            if (item == null) continue;
            String trimmed = item.trim();
            if (!trimmed.isEmpty()) unique.add(trimmed);
        }
        return Collections.unmodifiableList(new ArrayList<String>(unique));
    }

    private static int clamp(Integer value, int fallback, int min, int max) {
        if (value == null) return fallback;
        return Math.max(min, Math.min(max, value.intValue()));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class Scope {
        private final List<String> systemIds;
        private final List<String> environmentIds;
        private final List<String> profileIds;

        @JsonCreator
        public Scope(
                @JsonProperty("systemIds") List<String> systemIds,
                @JsonProperty("environmentIds") List<String> environmentIds,
                @JsonProperty("profileIds") List<String> profileIds) {
            this.systemIds = cleanIds(systemIds);
            this.environmentIds = cleanIds(environmentIds);
            this.profileIds = cleanIds(profileIds);
        }

        public static Scope empty() {
            return new Scope(Collections.<String>emptyList(), Collections.<String>emptyList(),
                    Collections.<String>emptyList());
        }

        public Scope normalized() {
            return new Scope(systemIds, environmentIds, profileIds);
        }

        @JsonProperty("systemIds") public List<String> systemIds() { return systemIds; }
        @JsonProperty("environmentIds") public List<String> environmentIds() { return environmentIds; }
        @JsonProperty("profileIds") public List<String> profileIds() { return profileIds; }

        public boolean isEmpty() {
            return systemIds.isEmpty() && environmentIds.isEmpty() && profileIds.isEmpty();
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class Limits {
        public static final int DEFAULT_MAX_ROWS = 100;
        public static final int MIN_MAX_ROWS = 1;
        public static final int MAX_MAX_ROWS = 500;

        public static final int DEFAULT_QUERY_TIMEOUT_SECONDS = 30;
        public static final int MIN_QUERY_TIMEOUT_SECONDS = 5;
        public static final int MAX_QUERY_TIMEOUT_SECONDS = 300;

        public static final int DEFAULT_MAX_CELL_CHARS = 2000;
        public static final int MIN_MAX_CELL_CHARS = 200;
        public static final int MAX_MAX_CELL_CHARS = 20000;

        public static final int DEFAULT_MAX_PAYLOAD_BYTES = 262144;
        public static final int MIN_MAX_PAYLOAD_BYTES = 16384;
        public static final int MAX_MAX_PAYLOAD_BYTES = 2097152;

        private final int maxRows;
        private final int queryTimeoutSeconds;
        private final int maxCellChars;
        private final int maxPayloadBytes;

        @JsonCreator
        public Limits(
                @JsonProperty("maxRows") Integer maxRows,
                @JsonProperty("queryTimeoutSeconds") Integer queryTimeoutSeconds,
                @JsonProperty("maxCellChars") Integer maxCellChars,
                @JsonProperty("maxPayloadBytes") Integer maxPayloadBytes) {
            this.maxRows = clamp(maxRows, DEFAULT_MAX_ROWS, MIN_MAX_ROWS, MAX_MAX_ROWS);
            this.queryTimeoutSeconds = clamp(queryTimeoutSeconds, DEFAULT_QUERY_TIMEOUT_SECONDS,
                    MIN_QUERY_TIMEOUT_SECONDS, MAX_QUERY_TIMEOUT_SECONDS);
            this.maxCellChars = clamp(maxCellChars, DEFAULT_MAX_CELL_CHARS,
                    MIN_MAX_CELL_CHARS, MAX_MAX_CELL_CHARS);
            this.maxPayloadBytes = clamp(maxPayloadBytes, DEFAULT_MAX_PAYLOAD_BYTES,
                    MIN_MAX_PAYLOAD_BYTES, MAX_MAX_PAYLOAD_BYTES);
        }

        public static Limits defaults() {
            return new Limits(DEFAULT_MAX_ROWS, DEFAULT_QUERY_TIMEOUT_SECONDS,
                    DEFAULT_MAX_CELL_CHARS, DEFAULT_MAX_PAYLOAD_BYTES);
        }

        public Limits normalized() {
            return new Limits(Integer.valueOf(maxRows), Integer.valueOf(queryTimeoutSeconds),
                    Integer.valueOf(maxCellChars), Integer.valueOf(maxPayloadBytes));
        }

        @JsonProperty("maxRows") public int maxRows() { return maxRows; }
        @JsonProperty("queryTimeoutSeconds") public int queryTimeoutSeconds() { return queryTimeoutSeconds; }
        @JsonProperty("maxCellChars") public int maxCellChars() { return maxCellChars; }
        @JsonProperty("maxPayloadBytes") public int maxPayloadBytes() { return maxPayloadBytes; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class EditorBridgeConfig {
        private final boolean allowOpenSql;
        private final boolean allowReadActiveEditor;

        @JsonCreator
        public EditorBridgeConfig(
                @JsonProperty("allowOpenSql") Boolean allowOpenSql,
                @JsonProperty("allowReadActiveEditor") Boolean allowReadActiveEditor) {
            this.allowOpenSql = allowOpenSql == null || allowOpenSql.booleanValue();
            this.allowReadActiveEditor = allowReadActiveEditor != null && allowReadActiveEditor.booleanValue();
        }

        public static EditorBridgeConfig defaults() {
            return new EditorBridgeConfig(Boolean.TRUE, Boolean.FALSE);
        }

        public EditorBridgeConfig normalized() {
            return new EditorBridgeConfig(Boolean.valueOf(allowOpenSql), Boolean.valueOf(allowReadActiveEditor));
        }

        @JsonProperty("allowOpenSql") public boolean allowOpenSql() { return allowOpenSql; }
        @JsonProperty("allowReadActiveEditor") public boolean allowReadActiveEditor() { return allowReadActiveEditor; }
    }
}
