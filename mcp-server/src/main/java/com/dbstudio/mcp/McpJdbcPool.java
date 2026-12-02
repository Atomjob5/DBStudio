package com.dbstudio.mcp;

import com.dbstudio.desktop.logging.SqlLogSupport;
import com.dbstudio.desktop.security.SecretStore;
import com.dbstudio.desktop.security.SecretStoreException;
import com.dbstudio.spi.ConnectionProfile;
import com.dbstudio.spi.DatabaseNamespace;
import com.dbstudio.spi.DatabaseProvider;
import com.dbstudio.spi.DatabaseSession;
import com.dbstudio.spi.NamespaceKind;
import com.dbstudio.spi.SqlLogCategory;
import com.dbstudio.spi.SqlLogging;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * MCP 专用的轻量只读连接池。
 *
 * <p>与编辑器 Workspace 会话池完全隔离，避免影响用户编辑标签的事务状态。最大并发连接数受限，
 * 每次借用均显式关闭自动提交并在归还前强制回滚。</p>
 */
public final class McpJdbcPool implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger(McpJdbcPool.class);
    private static final int MAX_POOL_SIZE = 3;
    private static final long IDLE_EVICT_MILLIS = TimeUnit.MINUTES.toMillis(2);

    private final SecretStore secrets;
    private final List<PoolEntry> entries = new ArrayList<PoolEntry>();
    private final ScheduledExecutorService reaper;
    private boolean closed;

    public McpJdbcPool(SecretStore secrets) {
        this.secrets = secrets;
        this.reaper = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            @Override public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "dbstudio-mcp-pool-reaper");
                thread.setDaemon(true);
                return thread;
            }
        });
        this.reaper.scheduleAtFixedRate(new Runnable() {
            @Override public void run() { evictIdle(); }
        }, 30L, 30L, TimeUnit.SECONDS);
    }

    public <T> T withSession(McpAccessPolicy.AuthorizedConnection target,
                             String requestedNamespace,
                             boolean enforceReadOnlyTransaction,
                             SessionCallback<T> callback) throws SQLException, SecretStoreException {
        PoolEntry entry = borrow(target);
        boolean broken = false;
        try {
            DatabaseSession session = entry.session;
            Connection jdbc = session.jdbcConnection();
            ensureNonAutoCommit(jdbc);
            String resolvedNamespace = applyNamespaceIfRequested(target.provider(), session, requestedNamespace);
            if (enforceReadOnlyTransaction) {
                enterReadOnlyTransaction(target.provider(), jdbc);
            }
            return callback.execute(session, resolvedNamespace);
        } catch (SQLException exception) {
            broken = !isConnectionHealthy(entry.session);
            throw exception;
        } catch (RuntimeException exception) {
            broken = !isConnectionHealthy(entry.session);
            throw exception;
        } finally {
            release(entry, broken);
        }
    }

    public synchronized void invalidateProfile(UUID profileId) {
        if (profileId == null) return;
        Iterator<PoolEntry> iterator = entries.iterator();
        while (iterator.hasNext()) {
            PoolEntry entry = iterator.next();
            if (entry.profileId.equals(profileId)) {
                entry.invalidated = true;
                if (!entry.inUse) {
                    closeQuietly(entry.session);
                    iterator.remove();
                }
            }
        }
    }

    public synchronized void invalidateAll() {
        Iterator<PoolEntry> iterator = entries.iterator();
        while (iterator.hasNext()) {
            PoolEntry entry = iterator.next();
            entry.invalidated = true;
            if (!entry.inUse) {
                closeQuietly(entry.session);
                iterator.remove();
            }
        }
    }

    private PoolEntry borrow(McpAccessPolicy.AuthorizedConnection target)
            throws SQLException, SecretStoreException {
        UUID profileId = target.saved().profile().id();
        String revision = target.saved().revision();

        PoolEntry reused = null;
        synchronized (this) {
            if (closed) throw new McpToolException("MCP_DISABLED", "MCP 连接池已关闭");
            Iterator<PoolEntry> iterator = entries.iterator();
            while (iterator.hasNext()) {
                PoolEntry entry = iterator.next();
                if (!entry.inUse && (entry.invalidated || !revision.equals(entry.revision))) {
                    closeQuietly(entry.session);
                    iterator.remove();
                    continue;
                }
                if (!entry.inUse && entry.profileId.equals(profileId)) {
                    entry.inUse = true;
                    entry.lastUsedAt = System.currentTimeMillis();
                    reused = entry;
                    break;
                }
            }
            if (reused == null) {
                evictExcessIdleLocked();
                if (entries.size() >= MAX_POOL_SIZE) {
                    throw new McpToolException("POOL_BUSY", "MCP 并发数据库连接已达上限，请稍后重试");
                }
            }
        }

        if (reused != null) {
            if (isConnectionHealthy(reused.session)) {
                return reused;
            }
            synchronized (this) {
                entries.remove(reused);
            }
            closeQuietly(reused.session);
            // Fall through to open a fresh session
        }

        char[] password = loadPassword(target);
        DatabaseSession opened = null;
        try {
            try (SqlLogging.Scope ignored = SqlLogging.scope(SqlLogCategory.BUSINESS)) {
                opened = target.provider().connections().connect(target.saved().profile(), password);
            }
            SqlLogging.categorize(opened.jdbcConnection(), SqlLogCategory.BUSINESS);
            PoolEntry created = new PoolEntry(profileId, revision, target.provider(),
                    target.saved().profile(), opened);
            created.inUse = true;
            created.lastUsedAt = System.currentTimeMillis();
            synchronized (this) {
                if (closed) {
                    closeQuietly(opened);
                    throw new McpToolException("MCP_DISABLED", "MCP 连接池已关闭");
                }
                evictExcessIdleLocked();
                if (entries.size() >= MAX_POOL_SIZE) {
                    closeQuietly(opened);
                    throw new McpToolException("POOL_BUSY", "MCP 并发数据库连接已达上限，请稍后重试");
                }
                entries.add(created);
                opened = null;
                return created;
            }
        } catch (SQLException exception) {
            if (opened != null) closeQuietly(opened);
            throw exception;
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    private void release(PoolEntry entry, boolean broken) {
        boolean shouldClose = broken || entry.invalidated || closed;
        if (!shouldClose) {
            try {
                entry.provider.connections().resetSession(entry.session, entry.profile);
            } catch (SQLException resetFailure) {
                LOG.debug("重置 MCP 只读会话失败，将关闭连接 profile={}", entry.profileId, resetFailure);
                shouldClose = true;
            }
        }
        synchronized (this) {
            entry.inUse = false;
            entry.lastUsedAt = System.currentTimeMillis();
            if (shouldClose || entry.invalidated || closed) {
                entries.remove(entry);
                closeQuietly(entry.session);
            }
        }
    }

    private void evictExcessIdleLocked() {
        while (entries.size() >= MAX_POOL_SIZE) {
            PoolEntry oldest = null;
            for (PoolEntry entry : entries) {
                if (!entry.inUse && (oldest == null || entry.lastUsedAt < oldest.lastUsedAt)) {
                    oldest = entry;
                }
            }
            if (oldest == null) break;
            entries.remove(oldest);
            closeQuietly(oldest.session);
        }
    }

    private synchronized void evictIdle() {
        if (closed) return;
        long cutoff = System.currentTimeMillis() - IDLE_EVICT_MILLIS;
        Iterator<PoolEntry> iterator = entries.iterator();
        while (iterator.hasNext()) {
            PoolEntry entry = iterator.next();
            if (!entry.inUse && entry.lastUsedAt < cutoff) {
                iterator.remove();
                closeQuietly(entry.session);
            }
        }
    }

    private char[] loadPassword(McpAccessPolicy.AuthorizedConnection target) throws SecretStoreException {
        if (!target.requiresPassword()) return new char[0];
        if (!target.saved().rememberPassword()) {
            throw new McpToolException("PASSWORD_REQUIRED",
                    "链接「" + target.saved().profile().name() + "」尚未保存密码，请先在 DBStudio 中录入并保存密码");
        }
        Optional<char[]> loaded = secrets.load(target.saved().profile().secretRef());
        if (!loaded.isPresent() || loaded.get().length == 0) {
            if (loaded.isPresent()) Arrays.fill(loaded.get(), '\0');
            throw new McpToolException("PASSWORD_REQUIRED",
                    "无法从系统凭据库读取链接「" + target.saved().profile().name() + "」的密码，请在 DBStudio 设置中重新保存");
        }
        return loaded.get();
    }

    private static void ensureNonAutoCommit(Connection jdbc) throws SQLException {
        if (jdbc.getAutoCommit()) {
            try {
                jdbc.setAutoCommit(false);
            } catch (SQLException exception) {
                LOG.debug("关闭自动提交失败: {}", SqlLogSupport.sanitizeMessage(exception.getMessage()));
            }
        }
    }

    private static void enterReadOnlyTransaction(DatabaseProvider provider, Connection jdbc) {
        try {
            jdbc.setReadOnly(true);
        } catch (SQLFeatureNotSupportedException ignored) {
        } catch (SQLException ignored) {
        }
        String providerId = provider.id().toLowerCase(Locale.ROOT);
        if ("oracle".equals(providerId) || "oceanbase-oracle".equals(providerId)) {
            try (Statement statement = jdbc.createStatement()) {
                statement.execute("SET TRANSACTION READ ONLY");
            } catch (SQLException exception) {
                LOG.debug("设置只读事务提示失败 provider={}: {}", providerId,
                        SqlLogSupport.sanitizeMessage(exception.getMessage()));
            }
        }
    }

    private static String applyNamespaceIfRequested(DatabaseProvider provider, DatabaseSession session,
                                                    String requestedNamespace) throws SQLException {
        if (requestedNamespace == null || requestedNamespace.trim().isEmpty()) {
            return currentNamespaceLabel(session);
        }
        String target = requestedNamespace.trim();
        DatabaseNamespace matched = findNamespace(provider, session, target);
        if (matched == null) {
            throw new McpToolException("NAMESPACE_NOT_FOUND", "未找到命名空间: " + target);
        }
        if (matched.kind() == NamespaceKind.CATALOG) {
            if (!"sqlite".equalsIgnoreCase(provider.id()) && !matched.catalog().isEmpty()) {
                session.jdbcConnection().setCatalog(matched.catalog());
            }
        } else if (matched.kind() == NamespaceKind.SCHEMA && !matched.schema().isEmpty()) {
            String providerId = provider.id().toLowerCase(Locale.ROOT);
            if ("oracle".equals(providerId) || "oceanbase-oracle".equals(providerId)) {
                try (Statement statement = session.jdbcConnection().createStatement()) {
                    statement.execute("ALTER SESSION SET CURRENT_SCHEMA = "
                            + provider.dialect().quoteIdentifier(matched.schema()));
                }
            } else {
                session.jdbcConnection().setSchema(matched.schema());
            }
        }
        return matched.label();
    }

    static DatabaseNamespace findNamespace(DatabaseProvider provider, DatabaseSession session, String target)
            throws SQLException {
        List<DatabaseNamespace> primary = provider.metadata().listNamespaces(session);
        DatabaseNamespace found = matchNamespace(primary, target);
        if (found != null) return found;
        List<DatabaseNamespace> extended = provider.metadata().listCompletionNamespaces(session);
        return matchNamespace(extended, target);
    }

    private static DatabaseNamespace matchNamespace(List<DatabaseNamespace> namespaces, String target) {
        if (namespaces == null) return null;
        for (DatabaseNamespace ns : namespaces) {
            if (target.equalsIgnoreCase(ns.label())
                    || (!ns.catalog().isEmpty() && target.equalsIgnoreCase(ns.catalog()))
                    || (!ns.schema().isEmpty() && target.equalsIgnoreCase(ns.schema()))) {
                return ns;
            }
        }
        return null;
    }

    private static String currentNamespaceLabel(DatabaseSession session) {
        try {
            String schema = session.currentSchema();
            if (schema != null && !schema.trim().isEmpty()) return schema;
        } catch (SQLException ignored) {
        }
        try {
            String catalog = session.currentCatalog();
            if (catalog != null && !catalog.trim().isEmpty()) return catalog;
        } catch (SQLException ignored) {
        }
        return "";
    }

    private static boolean isConnectionHealthy(DatabaseSession session) {
        try {
            if (session == null || session.isClosed()) return false;
            return session.jdbcConnection().isValid(2);
        } catch (SQLException exception) {
            return false;
        }
    }

    private static void closeQuietly(DatabaseSession session) {
        if (session == null) return;
        try {
            session.close();
        } catch (SQLException ignored) {
        }
    }

    @Override
    public void close() {
        List<PoolEntry> toClose;
        synchronized (this) {
            closed = true;
            toClose = new ArrayList<PoolEntry>(entries);
            entries.clear();
        }
        reaper.shutdownNow();
        for (PoolEntry entry : toClose) {
            closeQuietly(entry.session);
        }
    }

    public interface SessionCallback<T> {
        T execute(DatabaseSession session, String resolvedNamespace) throws SQLException;
    }

    private static final class PoolEntry {
        private final UUID profileId;
        private final String revision;
        private final DatabaseProvider provider;
        private final ConnectionProfile profile;
        private final DatabaseSession session;
        private boolean inUse;
        private boolean invalidated;
        private long lastUsedAt;

        private PoolEntry(UUID profileId, String revision, DatabaseProvider provider,
                          ConnectionProfile profile, DatabaseSession session) {
            this.profileId = profileId;
            this.revision = revision == null ? "" : revision;
            this.provider = provider;
            this.profile = profile;
            this.session = session;
        }
    }
}
