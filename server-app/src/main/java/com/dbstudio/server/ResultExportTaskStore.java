package com.dbstudio.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 管理工作空间内的异步导出任务、取消句柄与临时文件生命周期（默认保留 30 分钟）。 */
final class ResultExportTaskStore implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(ResultExportTaskStore.class);
    static final long DEFAULT_RETENTION_MILLIS = TimeUnit.MINUTES.toMillis(30);

    private final long retentionMillis;
    private final Map<String, ExportEntry> entries = new ConcurrentHashMap<String, ExportEntry>();

    ResultExportTaskStore() {
        this(DEFAULT_RETENTION_MILLIS);
    }

    ResultExportTaskStore(long retentionMillis) {
        this.retentionMillis = Math.max(1_000L, retentionMillis);
    }

    ExportHandle register(String taskId, String filename, String format, String scope,
                          String connectionName, Path file) {
        cleanupExpired();
        ExportEntry entry = new ExportEntry(taskId, filename, format, scope, connectionName, file);
        entries.put(taskId, entry);
        return new ExportHandle(this, entry);
    }

    boolean cancel(String taskId) {
        ExportEntry entry = entries.get(taskId);
        if (entry == null) {
            return false;
        }
        return entry.requestCancel();
    }

    DownloadableExport requireDownloadable(String taskId) {
        cleanupExpired();
        ExportEntry entry = entries.get(taskId);
        if (entry == null) {
            throw new ApiException("EXPORT_FILE_EXPIRED", "导出文件已过期或已被清理，请重新导出");
        }
        if (entry.state == State.RUNNING) {
            throw new ApiException("EXPORT_NOT_READY", "导出任务尚未完成，请稍候下载");
        }
        if (entry.state != State.COMPLETED || entry.isExpired(System.currentTimeMillis()) || !Files.isRegularFile(entry.file)) {
            removeAndDelete(taskId, entry);
            throw new ApiException("EXPORT_FILE_EXPIRED", "导出文件已过期或已被清理，请重新导出");
        }
        return new DownloadableExport(entry.file, entry.filename, entry.format, entry.fileSize);
    }

    void cleanupExpired() {
        long now = System.currentTimeMillis();
        for (Map.Entry<String, ExportEntry> pair : new ArrayList<Map.Entry<String, ExportEntry>>(entries.entrySet())) {
            ExportEntry entry = pair.getValue();
            if (entry.state != State.RUNNING && entry.isExpired(now)) {
                removeAndDelete(pair.getKey(), entry);
            }
        }
    }

    private void removeAndDelete(String taskId, ExportEntry entry) {
        entries.remove(taskId, entry);
        deleteQuietly(entry.file);
    }

    private static void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException exception) {
            LOG.debug("清理临时导出文件失败 file={}", file, exception);
        }
    }

    @Override
    public void close() {
        List<ExportEntry> snapshot = new ArrayList<ExportEntry>(entries.values());
        entries.clear();
        for (ExportEntry entry : snapshot) {
            entry.requestCancel();
            deleteQuietly(entry.file);
        }
    }

    enum State {
        RUNNING,
        COMPLETED,
        CANCELLED,
        FAILED
    }

    static final class DownloadableExport {
        private final Path file;
        private final String filename;
        private final String format;
        private final long size;

        DownloadableExport(Path file, String filename, String format, long size) {
            this.file = file;
            this.filename = filename;
            this.format = format;
            this.size = size;
        }

        Path file() {
            return file;
        }

        String filename() {
            return filename;
        }

        String format() {
            return format;
        }

        long size() {
            return size;
        }
    }

    static final class ExportHandle {
        private final ResultExportTaskStore store;
        private final ExportEntry entry;

        private ExportHandle(ResultExportTaskStore store, ExportEntry entry) {
            this.store = store;
            this.entry = entry;
        }

        String taskId() {
            return entry.taskId;
        }

        Path file() {
            return entry.file;
        }

        void attachFuture(Future<?> future) {
            entry.futureRef.set(future);
            if (entry.cancelled.get() && future != null) {
                future.cancel(true);
            }
        }

        void setActiveStatement(Statement statement) {
            entry.statementRef.set(statement);
            if (entry.cancelled.get() && statement != null) {
                cancelStatementQuietly(statement);
            }
        }

        boolean isCancelled() {
            return entry.cancelled.get();
        }

        long markCompleted(long fileSize) {
            long expiresAt = System.currentTimeMillis() + store.retentionMillis;
            entry.fileSize = fileSize;
            entry.expiresAt = expiresAt;
            entry.state = State.COMPLETED;
            entry.statementRef.set(null);
            return expiresAt;
        }

        void markCancelled() {
            entry.state = State.CANCELLED;
            entry.statementRef.set(null);
            store.removeAndDelete(entry.taskId, entry);
        }

        void markFailed() {
            entry.state = State.FAILED;
            entry.statementRef.set(null);
            store.removeAndDelete(entry.taskId, entry);
        }
    }

    private static final class ExportEntry {
        private final String taskId;
        private final String filename;
        private final String format;
        private final String scope;
        private final String connectionName;
        private final Path file;
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final AtomicReference<Statement> statementRef = new AtomicReference<Statement>();
        private final AtomicReference<Future<?>> futureRef = new AtomicReference<Future<?>>();
        private volatile State state = State.RUNNING;
        private volatile long fileSize;
        private volatile long expiresAt;

        private ExportEntry(String taskId, String filename, String format, String scope,
                            String connectionName, Path file) {
            this.taskId = taskId;
            this.filename = filename;
            this.format = format;
            this.scope = scope;
            this.connectionName = connectionName;
            this.file = file;
        }

        private boolean requestCancel() {
            if (state != State.RUNNING) {
                return false;
            }
            if (!cancelled.compareAndSet(false, true)) {
                return true;
            }
            Statement statement = statementRef.getAndSet(null);
            if (statement != null) {
                cancelStatementQuietly(statement);
            }
            Future<?> future = futureRef.get();
            if (future != null) {
                future.cancel(true);
            }
            return true;
        }

        private boolean isExpired(long now) {
            return expiresAt > 0L && now >= expiresAt;
        }
    }

    private static void cancelStatementQuietly(Statement statement) {
        try {
            statement.cancel();
        } catch (SQLException | RuntimeException ignored) {
            // 部分驱动在语句已结束或连接关闭时取消会抛异常，忽略即可。
        }
    }
}
