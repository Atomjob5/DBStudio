package com.dbstudio.server;

import com.dbstudio.desktop.persistence.WorkspaceRepository;
import com.dbstudio.desktop.persistence.WorkspaceRepository.EditorDraft;
import com.dbstudio.desktop.persistence.WorkspaceRepository.WorkspaceRecord;
import com.dbstudio.mcp.McpEditorBridge;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 基于活跃 Workspace WebSocket 与本地草稿仓库的 MCP 编辑器联动桥接实现。
 */
public final class WorkspaceMcpEditorBridge implements McpEditorBridge {
    private static final Logger LOG = LoggerFactory.getLogger(WorkspaceMcpEditorBridge.class);
    private static final long CAPTURE_TIMEOUT_MILLIS = 1500L;

    private final WorkspaceRegistry workspaces;
    private final WorkspaceRepository repository;
    private final Map<String, CompletableFuture<EditorContextSnapshot>> pendingCaptures =
            new ConcurrentHashMap<String, CompletableFuture<EditorContextSnapshot>>();

    public WorkspaceMcpEditorBridge(WorkspaceRegistry workspaces, WorkspaceRepository repository) {
        this.workspaces = workspaces;
        this.repository = repository;
    }

    @Override
    public OpenSqlResult openSqlInEditor(String connectionId, String namespace, String title, String sql) {
        Workspace target = findMostActiveConnectedWorkspace();
        if (target == null) {
            return new OpenSqlResult(false, "", "",
                    "当前没有打开的 DBStudio 工作空间窗口，请先在浏览器中打开工作台后再试");
        }
        String effectiveTitle = title == null || title.trim().isEmpty() ? "MCP SQL" : title.trim();
        target.events().emit("mcp.editor.openSql", ApiPayloads.map(
                "connectionId", connectionId == null ? "" : connectionId,
                "namespace", namespace == null ? "" : namespace,
                "title", effectiveTitle,
                "sql", sql));
        return new OpenSqlResult(true, target.id(), target.name(),
                "已在工作空间「" + target.name() + "」新建 SQL 标签页（仅生成草稿，未自动执行）");
    }

    @Override
    public EditorContextSnapshot captureActiveEditorContext() {
        Workspace target = findMostActiveConnectedWorkspace();
        if (target != null) {
            String requestId = UUID.randomUUID().toString();
            CompletableFuture<EditorContextSnapshot> future = new CompletableFuture<EditorContextSnapshot>();
            pendingCaptures.put(requestId, future);
            try {
                target.events().emit("mcp.editor.captureRequest", ApiPayloads.map("requestId", requestId));
                EditorContextSnapshot live = future.get(CAPTURE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                if (live != null) return live;
            } catch (TimeoutException timeout) {
                LOG.debug("实时拉取编辑器上下文超时，准备降级读取草稿 requestId={}", requestId);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (Exception failure) {
                LOG.debug("实时拉取编辑器上下文失败，准备降级读取草稿 requestId={}", requestId, failure);
            } finally {
                pendingCaptures.remove(requestId);
            }
        }
        return captureSavedDraftFallback();
    }

    public boolean completeCapture(String workspaceId, String requestId, EditorContextSnapshot snapshot) {
        CompletableFuture<EditorContextSnapshot> future = pendingCaptures.remove(requestId);
        if (future == null) return false;
        future.complete(snapshot);
        return true;
    }

    private Workspace findMostActiveConnectedWorkspace() {
        Workspace best = null;
        for (Workspace workspace : workspaces.openRuntimes()) {
            if (!workspace.events().connected()) continue;
            if (best == null || workspace.lastInteractionAt() > best.lastInteractionAt()) {
                best = workspace;
            }
        }
        return best;
    }

    private EditorContextSnapshot captureSavedDraftFallback() {
        try {
            List<WorkspaceRecord> records = repository.findAll();
            for (WorkspaceRecord record : records) {
                List<EditorDraft> drafts = repository.recoveryDrafts(record.id());
                if (drafts.isEmpty()) {
                    drafts = repository.checkpoints(record.id());
                }
                if (drafts.isEmpty()) continue;
                EditorDraft chosen = null;
                for (EditorDraft draft : drafts) {
                    if (draft.active()) {
                        chosen = draft;
                        break;
                    }
                }
                if (chosen == null) chosen = drafts.get(0);
                return new EditorContextSnapshot(
                        true,
                        "saved_draft",
                        record.id(),
                        chosen.editorId(),
                        chosen.title(),
                        chosen.profileId(),
                        "",
                        chosen.sqlText(),
                        "",
                        "",
                        0,
                        "浏览器工作台当前未在线或响应超时，已降级读取最近保存的编辑器草稿");
            }
        } catch (SQLException exception) {
            LOG.warn("回退读取编辑器草稿失败", exception);
        }
        return EditorContextSnapshot.unavailable("当前没有可用的在线编辑器标签或已保存草稿");
    }
}
