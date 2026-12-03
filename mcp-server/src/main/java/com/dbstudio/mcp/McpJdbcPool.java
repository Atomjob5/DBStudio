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
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
    private static final int DEFAULT_MAX_POOL_SIZE = 6;
    private static final long DEFAULT_ACQUIRE_TIMEOUT_MILLIS = TimeUnit.SECONDS.toMillis(5);
    private static final long IDLE_EVICT_MILLIS = TimeUnit.MINUTES.toMillis(2);
    private static final int DEFAULT_OPERATION_TIMEOUT_SECONDS = 60;
    private static final long DEFAULT_LEASE_GRACE_MILLIS = TimeUnit.SECONDS.toMillis(30);
    private static final long DEFAULT_MIN_LEASE_MILLIS = TimeUnit.SECONDS.toMillis(45);
    private static final long MIN_NETWORK_TIMEOUT_MILLIS = TimeUnit.SECONDS.toMillis(15);
    private static final long NETWORK_TIMEOUT_GRACE_MILLIS = TimeUnit.SECONDS.toMillis(15);
    private static final long DEFAULT_HEALTH_CHECK_IDLE_MILLIS = TimeUnit.SECONDS.toMillis(30);
    private static final long NAMESPACE_CACHE_TTL_MILLIS = TimeUnit.SECONDS.toMillis(60);

    private final SecretStore secrets;
    private final int maxPoolSize;
    private final long acquireTimeoutMillis;
    private final long idleEvictMillis;
    private final long leaseGraceMillis;
    private final long minLeaseMillis;
    private final long healthCheckIdleMillis;
    private final List<PoolEntry> entries = new ArrayList<PoolEntry>();
    private final ConcurrentHashMap<UUID, CachedNamespaces> namespaceCache =
            new ConcurrentHashMap<UUID, CachedNamespaces>();
    private final ScheduledExecutorService reaper;
    private final ExecutorService abortExecutor;
    private int pendingCreates;
    private boolean closed;

    public McpJdbcPool(SecretStore secrets) {
        this(secrets, DEFAULT_MAX_POOL_SIZE, DEFAULT_ACQUIRE_TIMEOUT_MILLIS,
                IDLE_EVICT_MILLIS, DEFAULT_LEASE_GRACE_MILLIS, DEFAULT_MIN_LEASE_MILLIS,
                DEFAULT_HEALTH_CHECK_IDLE_MILLIS);
    }

    McpJdbcPool(SecretStore secrets, int maxPoolSize, long acquireTimeoutMillis,
                long idleEvictMillis, long leaseGraceMillis) {
        this(secrets, maxPoolSize, acquireTimeoutMillis, idleEvictMillis, leaseGraceMillis, 0L, 0L);
    }

    McpJdbcPool(SecretStore secrets, int maxPoolSize, long acquireTimeoutMillis,
                long idleEvictMillis, long leaseGraceMillis, long healthCheckIdleMillis) {
        this(secrets, maxPoolSize, acquireTimeoutMillis, idleEvictMillis, leaseGraceMillis, 0L, healthCheckIdleMillis);
    }

    private McpJdbcPool(SecretStore secrets, int maxPoolSize, long acquireTimeoutMillis,
                        long idleEvictMillis, long leaseGraceMillis, long minLeaseMillis,
                        long healthCheckIdleMillis) {
        this.secrets = secrets;
        this.maxPoolSize = Math.max(1, maxPoolSize);
        this.acquireTimeoutMillis = Math.max(0L, acquireTimeoutMillis);
        this.idleEvictMillis = Math.max(50L, idleEvictMillis);
        this.leaseGraceMillis = Math.max(10L, leaseGraceMillis);
        this.minLeaseMillis = Math.max(0L, minLeaseMillis);
        this.healthCheckIdleMillis = Math.max(0L, healthCheckIdleMillis);
        this.reaper = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
            @Override public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "dbstudio-mcp-pool-reaper");
                thread.setDaemon(true);
                return thread;
            }
        });
        final AtomicInteger abortThreadSeq = new AtomicInteger(1);
        this.abortExecutor = Executors.newCachedThreadPool(new ThreadFactory() {
            @Override public Thread newThread(Runnable runnable) {
                Thread thread = new Thread(runnable, "dbstudio-mcp-pool-abort-" + abortThreadSeq.getAndIncrement());
                thread.setDaemon(true);
                return thread;
            }
        });
        long reaperIntervalMillis = Math.min(TimeUnit.SECONDS.toMillis(30), this.idleEvictMillis);
        this.reaper.scheduleAtFixedRate(new Runnable() {
            @Override public void run() { evictIdle(); }
        }, reaperIntervalMillis, reaperIntervalMillis, TimeUnit.MILLISECONDS);
    }

    public <T> T withSession(McpAccessPolicy.AuthorizedConnection target,
                             String requestedNamespace,
                             boolean enforceReadOnlyTransaction,
                             SessionCallback<T> callback) throws SQLException, SecretStoreException {
        return withSession(target, requestedNamespace, enforceReadOnlyTransaction,
                DEFAULT_OPERATION_TIMEOUT_SECONDS, callback);
    }

    public <T> T withSession(McpAccessPolicy.AuthorizedConnection target,
                             String requestedNamespace,
                             boolean enforceReadOnlyTransaction,
                             int timeoutSeconds,
                             SessionCallback<T> callback) throws SQLException, SecretStoreException {
        long leaseTimeoutMillis = computeLeaseTimeoutMillis(timeoutSeconds);
        PoolEntry entry = borrow(target, leaseTimeoutMillis);
        boolean broken = false;
        try {
            DatabaseSession session = entry.session;
            Connection jdbc = session.jdbcConnection();
            applyNetworkTimeout(jdbc, computeNetworkTimeoutMillis(timeoutSeconds));
            ensureNonAutoCommit(jdbc);
            String resolvedNamespace = applyNamespaceIfRequested(target, session, requestedNamespace);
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
        } catch (Error error) {
            broken = true;
            throw error;
        } finally {
            release(entry, broken);
        }
    }

    public void invalidateProfile(UUID profileId) {
        if (profileId == null) return;
        namespaceCache.remove(profileId);
        List<DatabaseSession> toClose = new ArrayList<DatabaseSession>();
        synchronized (this) {
            Iterator<PoolEntry> iterator = entries.iterator();
            while (iterator.hasNext()) {
                PoolEntry entry = iterator.next();
                if (entry.profileId.equals(profileId)) {
                    entry.invalidated = true;
                    if (!entry.inUse) {
                        toClose.add(entry.session);
                        iterator.remove();
                    }
                }
            }
            notifyAll();
        }
        closeAllQuietly(toClose);
    }

    public void invalidateSoft() {
        namespaceCache.clear();
        List<DatabaseSession> idleToClose = new ArrayList<DatabaseSession>();
        synchronized (this) {
            Iterator<PoolEntry> iterator = entries.iterator();
            while (iterator.hasNext()) {
                PoolEntry entry = iterator.next();
                entry.invalidated = true;
                if (!entry.inUse) {
                    idleToClose.add(entry.session);
                    iterator.remove();
                }
            }
            notifyAll();
        }
        closeAllQuietly(idleToClose);
    }

    public void invalidateAll() {
        namespaceCache.clear();
        List<DatabaseSession> idleToClose = new ArrayList<DatabaseSession>();
        List<DatabaseSession> inUseToAbort = new ArrayList<DatabaseSession>();
        synchronized (this) {
            for (PoolEntry entry : entries) {
                entry.invalidated = true;
                if (entry.inUse) {
                    inUseToAbort.add(entry.session);
                } else {
                    idleToClose.add(entry.session);
                }
            }
            entries.clear();
            notifyAll();
        }
        closeAllQuietly(idleToClose);
        abortAndCloseAsync(inUseToAbort, "invalidateAll");
    }

    private PoolEntry borrow(McpAccessPolicy.AuthorizedConnection target, long leaseTimeoutMillis)
            throws SQLException, SecretStoreException {
        UUID profileId = target.saved().profile().id();
        String revision = target.saved().revision();

        long acquireDeadline = System.currentTimeMillis() + acquireTimeoutMillis;
        PoolEntry reused = null;
        long reusedIdleMillis = 0L;
        boolean reservedCreate = false;

        while (true) {
            List<DatabaseSession> toClose = new ArrayList<DatabaseSession>();
            List<DatabaseSession> toAbort = new ArrayList<DatabaseSession>();
            reused = null;
            reusedIdleMillis = 0L;

            try {
                synchronized (this) {
                    while (true) {
                        if (closed) throw new McpToolException("MCP_DISABLED", "MCP 连接池已关闭");
                        long now = System.currentTimeMillis();
                        reclaimExpiredLeasesLocked(now, toAbort);

                        Iterator<PoolEntry> iterator = entries.iterator();
                        while (iterator.hasNext()) {
                            PoolEntry entry = iterator.next();
                            if (!entry.inUse && (entry.invalidated || !revision.equals(entry.revision))) {
                                toClose.add(entry.session);
                                iterator.remove();
                                continue;
                            }
                            if (!entry.inUse && entry.profileId.equals(profileId)) {
                                reusedIdleMillis = Math.max(0L, now - entry.lastUsedAt);
                                entry.inUse = true;
                                entry.borrowedAt = now;
                                entry.leaseDeadlineMillis = now + leaseTimeoutMillis;
                                entry.lastUsedAt = now;
                                reused = entry;
                                break;
                            }
                        }
                        if (reused != null) {
                            break;
                        }

                        evictExcessIdleLocked(toClose);
                        if (entries.size() + pendingCreates < maxPoolSize) {
                            pendingCreates++;
                            reservedCreate = true;
                            break;
                        }

                        long remaining = acquireDeadline - now;
                        if (remaining <= 0L) {
                            throw new McpToolException("POOL_BUSY", "MCP 并发数据库连接已达上限，请稍后重试");
                        }
                        long waitMillis = remaining;
                        long earliestLease = earliestLeaseDeadlineLocked();
                        if (earliestLease > now) {
                            waitMillis = Math.min(waitMillis, Math.max(1L, earliestLease - now));
                        }
                        try {
                            wait(waitMillis);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new McpToolException("POOL_BUSY", "MCP 并发数据库连接已达上限，请稍后重试");
                        }
                    }
                }
            } finally {
                closeAllQuietly(toClose);
                abortAndCloseAsync(toAbort, "expiredLease");
            }

            if (reservedCreate) {
                break;
            }

            if (reused != null) {
                boolean healthy = false;
                Throwable healthError = null;
                try {
                    if (healthCheckIdleMillis > 0L && reusedIdleMillis < healthCheckIdleMillis) {
                        healthy = !reused.session.isClosed();
                    } else {
                        healthy = isConnectionHealthy(reused.session);
                    }
                } catch (Throwable failure) {
                    healthError = failure;
                }
                boolean validReuse = false;
                boolean removedReused = false;
                synchronized (this) {
                    if (healthy && !closed && !reused.invalidated && entries.contains(reused)) {
                        validReuse = true;
                    } else {
                        removedReused = entries.remove(reused);
                        if (healthError == null && !closed && entries.size() + pendingCreates < maxPoolSize) {
                            pendingCreates++;
                            reservedCreate = true;
                        } else if (removedReused) {
                            notifyAll();
                        }
                    }
                }
                if (validReuse) {
                    return reused;
                }
                closeQuietly(reused.session);
                if (healthError instanceof Error) {
                    throw (Error) healthError;
                }
                if (healthError instanceof RuntimeException) {
                    throw (RuntimeException) healthError;
                }
                if (reservedCreate) {
                    break;
                }
                if (closed) {
                    throw new McpToolException("MCP_DISABLED", "MCP 连接池已关闭");
                }
            }
        }

        char[] password = new char[0];
        DatabaseSession opened = null;
        try {
            password = loadPassword(target);
            try (SqlLogging.Scope ignored = SqlLogging.scope(SqlLogCategory.BUSINESS)) {
                opened = target.provider().connections().connect(target.saved().profile(), password);
            }
            SqlLogging.categorize(opened.jdbcConnection(), SqlLogCategory.BUSINESS);
            PoolEntry created = new PoolEntry(profileId, revision, target.provider(),
                    target.saved().profile(), opened);
            long now = System.currentTimeMillis();
            created.inUse = true;
            created.borrowedAt = now;
            created.leaseDeadlineMillis = now + leaseTimeoutMillis;
            created.lastUsedAt = now;
            synchronized (this) {
                if (reservedCreate) {
                    pendingCreates = Math.max(0, pendingCreates - 1);
                    reservedCreate = false;
                }
                if (closed) {
                    notifyAll();
                    throw new McpToolException("MCP_DISABLED", "MCP 连接池已关闭");
                }
                entries.add(created);
                opened = null;
                return created;
            }
        } catch (SQLException exception) {
            throw exception;
        } finally {
            Arrays.fill(password, '\0');
            if (reservedCreate) {
                synchronized (this) {
                    pendingCreates = Math.max(0, pendingCreates - 1);
                    notifyAll();
                }
            }
            if (opened != null) {
                closeQuietly(opened);
            }
        }
    }

    private void release(PoolEntry entry, boolean broken) {
        boolean shouldClose = broken || entry.invalidated || closed;
        if (!shouldClose) {
            try {
                entry.provider.connections().resetSession(entry.session, entry.profile);
            } catch (Throwable resetFailure) {
                LOG.debug("重置 MCP 只读会话失败，将关闭连接 profile={}", entry.profileId, resetFailure);
                shouldClose = true;
            }
        }
        boolean closeAfterUnlock = false;
        synchronized (this) {
            entry.inUse = false;
            entry.borrowedAt = 0L;
            entry.leaseDeadlineMillis = 0L;
            entry.lastUsedAt = System.currentTimeMillis();
            if (shouldClose || entry.invalidated || closed) {
                entries.remove(entry);
                closeAfterUnlock = true;
            }
            notifyAll();
        }
        if (closeAfterUnlock) {
            closeQuietly(entry.session);
        }
    }

    private void evictExcessIdleLocked(List<DatabaseSession> toClose) {
        while (entries.size() + pendingCreates >= maxPoolSize) {
            PoolEntry oldest = null;
            for (PoolEntry entry : entries) {
                if (!entry.inUse && (oldest == null || entry.lastUsedAt < oldest.lastUsedAt)) {
                    oldest = entry;
                }
            }
            if (oldest == null) break;
            entries.remove(oldest);
            toClose.add(oldest.session);
        }
    }

    private void reclaimExpiredLeasesLocked(long now, List<DatabaseSession> toAbort) {
        Iterator<PoolEntry> iterator = entries.iterator();
        boolean reclaimed = false;
        while (iterator.hasNext()) {
            PoolEntry entry = iterator.next();
            if (entry.inUse && entry.leaseDeadlineMillis > 0L && now >= entry.leaseDeadlineMillis) {
                LOG.warn("MCP 连接租约超时，强制回收 profile={} heldMs={}",
                        entry.profileId, now - entry.borrowedAt);
                entry.invalidated = true;
                iterator.remove();
                toAbort.add(entry.session);
                reclaimed = true;
            }
        }
        if (reclaimed) {
            notifyAll();
        }
    }

    private long earliestLeaseDeadlineLocked() {
        long earliest = Long.MAX_VALUE;
        for (PoolEntry entry : entries) {
            if (entry.inUse && entry.leaseDeadlineMillis > 0L && entry.leaseDeadlineMillis < earliest) {
                earliest = entry.leaseDeadlineMillis;
            }
        }
        return earliest == Long.MAX_VALUE ? 0L : earliest;
    }

    private void evictIdle() {
        List<DatabaseSession> toClose = new ArrayList<DatabaseSession>();
        List<DatabaseSession> toAbort = new ArrayList<DatabaseSession>();
        synchronized (this) {
            if (closed) return;
            long now = System.currentTimeMillis();
            reclaimExpiredLeasesLocked(now, toAbort);
            long cutoff = now - idleEvictMillis;
            Iterator<PoolEntry> iterator = entries.iterator();
            while (iterator.hasNext()) {
                PoolEntry entry = iterator.next();
                if (!entry.inUse && entry.lastUsedAt < cutoff) {
                    iterator.remove();
                    toClose.add(entry.session);
                }
            }
        }
        closeAllQuietly(toClose);
        abortAndCloseAsync(toAbort, "reaper");
    }

    private long computeLeaseTimeoutMillis(int timeoutSeconds) {
        long operationMillis = Math.max(0L, timeoutSeconds) * 1000L;
        return Math.max(minLeaseMillis, operationMillis + leaseGraceMillis);
    }

    private static int computeNetworkTimeoutMillis(int timeoutSeconds) {
        long millis = Math.max(0L, timeoutSeconds) * 1000L + NETWORK_TIMEOUT_GRACE_MILLIS;
        millis = Math.max(MIN_NETWORK_TIMEOUT_MILLIS, millis);
        return (int) Math.min(Integer.MAX_VALUE, millis);
    }

    private void applyNetworkTimeout(Connection jdbc, int timeoutMillis) {
        try {
            jdbc.setNetworkTimeout(abortExecutor, timeoutMillis);
        } catch (Throwable ignored) {
        }
    }

    private void abortAndCloseAsync(List<DatabaseSession> sessions, final String reason) {
        if (sessions == null || sessions.isEmpty()) return;
        for (final DatabaseSession session : sessions) {
            if (session == null) continue;
            try {
                abortExecutor.execute(new Runnable() {
                    @Override public void run() {
                        abortQuietly(session, reason);
                    }
                });
            } catch (RuntimeException rejected) {
                abortQuietly(session, reason);
            }
        }
    }

    private void abortQuietly(DatabaseSession session, String reason) {
        try {
            Connection jdbc = session.jdbcConnection();
            if (jdbc != null && !jdbc.isClosed()) {
                jdbc.abort(abortExecutor);
            }
        } catch (Throwable ignored) {
            LOG.debug("中止卡死 MCP 连接失败 reason={}", reason, ignored);
        } finally {
            closeQuietly(session);
        }
    }

    private static void closeAllQuietly(List<DatabaseSession> sessions) {
        if (sessions == null || sessions.isEmpty()) return;
        for (DatabaseSession session : sessions) {
            closeQuietly(session);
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

    public void cacheNamespaces(McpAccessPolicy.AuthorizedConnection target, List<DatabaseNamespace> primary) {
        if (target == null || primary == null) return;
        UUID profileId = target.saved().profile().id();
        String revision = target.saved().revision();
        CachedNamespaces existing = namespaceCache.get(profileId);
        List<DatabaseNamespace> extended = existing != null && revision.equals(existing.revision)
                ? existing.extended : null;
        namespaceCache.put(profileId, new CachedNamespaces(
                revision, System.currentTimeMillis(),
                Collections.unmodifiableList(new ArrayList<DatabaseNamespace>(primary)),
                extended));
    }

    public DatabaseNamespace resolveTargetNamespace(McpAccessPolicy.AuthorizedConnection target,
                                                    DatabaseSession session,
                                                    String requestedNamespace) throws SQLException {
        if (requestedNamespace != null && !requestedNamespace.trim().isEmpty()) {
            DatabaseNamespace matched = findNamespaceCached(target, session, requestedNamespace.trim());
            if (matched == null) {
                throw new McpToolException("NAMESPACE_NOT_FOUND", "未找到命名空间: " + requestedNamespace);
            }
            return matched;
        }
        List<DatabaseNamespace> all = listPrimaryNamespacesCached(target, session);
        for (DatabaseNamespace ns : all) {
            if (ns.current()) return ns;
        }
        if (!all.isEmpty()) return all.get(0);
        return new DatabaseNamespace("", "", "", NamespaceKind.SCHEMA, true);
    }

    private String applyNamespaceIfRequested(McpAccessPolicy.AuthorizedConnection targetConnection,
                                                   DatabaseSession session,
                                                   String requestedNamespace) throws SQLException {
        if (requestedNamespace == null || requestedNamespace.trim().isEmpty()) {
            return currentNamespaceLabel(session);
        }
        String target = requestedNamespace.trim();
        DatabaseProvider provider = targetConnection.provider();
        DatabaseNamespace matched = findNamespaceCached(targetConnection, session, target);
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

    private List<DatabaseNamespace> listPrimaryNamespacesCached(McpAccessPolicy.AuthorizedConnection target,
                                                              DatabaseSession session) throws SQLException {
        UUID profileId = target.saved().profile().id();
        String revision = target.saved().revision();
        long now = System.currentTimeMillis();
        CachedNamespaces cached = namespaceCache.get(profileId);
        if (cached != null && revision.equals(cached.revision)
                && (now - cached.fetchedAtMillis) < NAMESPACE_CACHE_TTL_MILLIS) {
            return cached.primary;
        }
        List<DatabaseNamespace> primary = Collections.unmodifiableList(
                new ArrayList<DatabaseNamespace>(target.provider().metadata().listNamespaces(session)));
        namespaceCache.put(profileId, new CachedNamespaces(revision, now, primary, null));
        return primary;
    }

    private DatabaseNamespace findNamespaceCached(McpAccessPolicy.AuthorizedConnection target,
                                                    DatabaseSession session,
                                                    String requestedTarget) throws SQLException {
        UUID profileId = target.saved().profile().id();
        String revision = target.saved().revision();
        long now = System.currentTimeMillis();
        CachedNamespaces cached = namespaceCache.get(profileId);
        if (cached != null && revision.equals(cached.revision)
                && (now - cached.fetchedAtMillis) < NAMESPACE_CACHE_TTL_MILLIS) {
            DatabaseNamespace hit = matchNamespace(cached.primary, requestedTarget);
            if (hit != null) return hit;
            if (cached.extended != null) {
                hit = matchNamespace(cached.extended, requestedTarget);
                if (hit != null) return hit;
            }
        }

        List<DatabaseNamespace> primary = Collections.unmodifiableList(
                new ArrayList<DatabaseNamespace>(target.provider().metadata().listNamespaces(session)));
        DatabaseNamespace found = matchNamespace(primary, requestedTarget);
        if (found != null) {
            namespaceCache.put(profileId, new CachedNamespaces(revision, System.currentTimeMillis(), primary, null));
            return found;
        }
        List<DatabaseNamespace> extended = Collections.unmodifiableList(
                new ArrayList<DatabaseNamespace>(target.provider().metadata().listCompletionNamespaces(session)));
        namespaceCache.put(profileId, new CachedNamespaces(revision, System.currentTimeMillis(), primary, extended));
        return matchNamespace(extended, requestedTarget);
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
            return session.jdbcConnection().isValid(1);
        } catch (SQLException | RuntimeException exception) {
            return false;
        }
    }

    private static void closeQuietly(DatabaseSession session) {
        if (session == null) return;
        try {
            session.close();
        } catch (SQLException | RuntimeException ignored) {
        }
    }

    @Override
    public void close() {
        namespaceCache.clear();
        List<PoolEntry> toClose;
        synchronized (this) {
            closed = true;
            toClose = new ArrayList<PoolEntry>(entries);
            entries.clear();
            notifyAll();
        }
        reaper.shutdownNow();
        for (PoolEntry entry : toClose) {
            closeQuietly(entry.session);
        }
        abortExecutor.shutdownNow();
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
        private long borrowedAt;
        private long leaseDeadlineMillis;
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

    private static final class CachedNamespaces {
        private final String revision;
        private final long fetchedAtMillis;
        private final List<DatabaseNamespace> primary;
        private final List<DatabaseNamespace> extended;

        private CachedNamespaces(String revision, long fetchedAtMillis,
                                 List<DatabaseNamespace> primary, List<DatabaseNamespace> extended) {
            this.revision = revision == null ? "" : revision;
            this.fetchedAtMillis = fetchedAtMillis;
            this.primary = primary;
            this.extended = extended;
        }
    }
}
