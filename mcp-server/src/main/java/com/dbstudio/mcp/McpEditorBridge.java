package com.dbstudio.mcp;

/**
 * MCP 与 DBStudio 编辑器工作台之间的解耦桥接接口。
 *
 * <p>在 Streamable HTTP 模式下由 {@code server-app} 基于在线 Workspace WebSocket 实现；
 * 后续若扩展 stdio 模式，也可切换为基于本机发现文件的桥接实现。</p>
 */
public interface McpEditorBridge {
    OpenSqlResult openSqlInEditor(String connectionId, String namespace, String title, String sql);

    default OpenSqlResult openSqlInEditor(String connectionId, String namespace, String title, String sql, String mode) {
        return openSqlInEditor(connectionId, namespace, title, sql);
    }

    EditorContextSnapshot captureActiveEditorContext();

    final class OpenSqlResult {
        private final boolean opened;
        private final String action;
        private final String workspaceId;
        private final String workspaceName;
        private final String editorId;
        private final String title;
        private final String message;

        public OpenSqlResult(boolean opened, String workspaceId, String workspaceName, String message) {
            this(opened, opened ? "created_draft_tab" : "none", workspaceId, workspaceName, "", "", message);
        }

        public OpenSqlResult(boolean opened, String action, String workspaceId, String workspaceName,
                             String editorId, String title, String message) {
            this.opened = opened;
            this.action = action == null ? "" : action;
            this.workspaceId = workspaceId == null ? "" : workspaceId;
            this.workspaceName = workspaceName == null ? "" : workspaceName;
            this.editorId = editorId == null ? "" : editorId;
            this.title = title == null ? "" : title;
            this.message = message == null ? "" : message;
        }

        public boolean opened() { return opened; }
        public String action() { return action; }
        public String workspaceId() { return workspaceId; }
        public String workspaceName() { return workspaceName; }
        public String editorId() { return editorId; }
        public String title() { return title; }
        public String message() { return message; }
    }

    final class EditorContextSnapshot {
        private final boolean available;
        private final String source;
        private final String workspaceId;
        private final String editorId;
        private final String title;
        private final String connectionId;
        private final String namespace;
        private final String fullSql;
        private final String selectedSql;
        private final String currentStatementSql;
        private final int cursorOffset;
        private final String message;

        public EditorContextSnapshot(boolean available, String source, String workspaceId, String editorId,
                                     String title, String connectionId, String namespace,
                                     String fullSql, String selectedSql, String currentStatementSql,
                                     int cursorOffset, String message) {
            this.available = available;
            this.source = source == null ? "" : source;
            this.workspaceId = workspaceId == null ? "" : workspaceId;
            this.editorId = editorId == null ? "" : editorId;
            this.title = title == null ? "" : title;
            this.connectionId = connectionId == null ? "" : connectionId;
            this.namespace = namespace == null ? "" : namespace;
            this.fullSql = fullSql == null ? "" : fullSql;
            this.selectedSql = selectedSql == null ? "" : selectedSql;
            this.currentStatementSql = currentStatementSql == null ? "" : currentStatementSql;
            this.cursorOffset = Math.max(0, cursorOffset);
            this.message = message == null ? "" : message;
        }

        public static EditorContextSnapshot unavailable(String message) {
            return new EditorContextSnapshot(false, "none", "", "", "", "", "", "", "", "", 0, message);
        }

        public boolean available() { return available; }
        public String source() { return source; }
        public String workspaceId() { return workspaceId; }
        public String editorId() { return editorId; }
        public String title() { return title; }
        public String connectionId() { return connectionId; }
        public String namespace() { return namespace; }
        public String fullSql() { return fullSql; }
        public String selectedSql() { return selectedSql; }
        public String currentStatementSql() { return currentStatementSql; }
        public int cursorOffset() { return cursorOffset; }
        public String message() { return message; }
    }
}
