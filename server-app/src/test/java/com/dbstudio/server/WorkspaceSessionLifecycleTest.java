package com.dbstudio.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.dbstudio.desktop.DatabaseContext;
import com.dbstudio.desktop.persistence.ConnectionProfileRepository.SavedProfile;
import com.dbstudio.desktop.query.QueryResultListener;
import com.dbstudio.desktop.web.EditorSessionRegistry.EditorSession;
import com.dbstudio.spi.ColumnInfo;
import com.dbstudio.spi.ConnectionAdapter;
import com.dbstudio.spi.ConnectionField;
import com.dbstudio.spi.ConnectionProfile;
import com.dbstudio.spi.ConnectionTestResult;
import com.dbstudio.spi.DatabaseCapabilities;
import com.dbstudio.spi.DatabaseObject;
import com.dbstudio.spi.DatabaseObjectType;
import com.dbstudio.spi.DatabaseProvider;
import com.dbstudio.spi.DatabaseSession;
import com.dbstudio.spi.MetadataAdapter;
import com.dbstudio.spi.SqlDialect;
import com.dbstudio.spi.SqlStatement;
import com.dbstudio.spi.StatementType;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Files;
import java.io.ByteArrayInputStream;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

class WorkspaceSessionLifecycleTest {
    @TempDir Path directory;

    @Test
    void scopesLargeValueDraftsAndCleansTheirTemporaryFiles() throws Exception {
        EditorConnectionLimiter limiter = new EditorConnectionLimiter();
        Workspace workspace = new Workspace("lob-workspace", 100, 20, false,
                new ObjectMapper(), directory.resolve("temporary"), limiter);
        UUID execution = UUID.randomUUID();
        try {
            String token = workspace.storeLargeValueDraft("editor-1", execution, 2, 3,
                    new ByteArrayInputStream(new byte[] { 1, 2, 3, 4 }), 4);
            Path stored = workspace.requireLargeValueDraft(token, "editor-1", execution, 2, 3);
            assertTrue(Files.exists(stored));
            assertEquals(4, workspace.largeValueDraftSize(token));
            ApiException foreign = assertThrows(ApiException.class, () -> workspace.requireLargeValueDraft(
                    token, "editor-2", execution, 2, 3));
            assertEquals("RESULT_LOB_TOKEN_INVALID", foreign.getCode());
            assertThrows(ApiException.class, () -> workspace.storeLargeValueDraft("editor-1", execution,
                    2, 3, new ByteArrayInputStream(new byte[] { 1, 2, 3, 4, 5 }), 4));
            workspace.removeLargeValueDrafts("editor-1");
            assertFalse(Files.exists(stored));
        } finally {
            workspace.close();
        }
    }

    @Test
    void clonesLargeValueDraftsIntoIndependentTemporaryFiles() throws Exception {
        EditorConnectionLimiter limiter = new EditorConnectionLimiter();
        Workspace workspace = new Workspace("lob-clone-workspace", 100, 20, false,
                new ObjectMapper(), directory.resolve("clone-temporary"), limiter);
        UUID execution = UUID.randomUUID();
        try {
            String sourceToken = workspace.storeLargeValueDraft("editor-1", execution, 0, 2,
                    new ByteArrayInputStream(new byte[] { 1, 2, 3, 4 }), 8);
            Path source = workspace.requireLargeValueDraft(sourceToken, "editor-1", execution, 0, 2);
            String cloneToken = workspace.cloneLargeValueDraft(sourceToken, "editor-1", execution, 0, 2, 8);
            Path clone = workspace.requireLargeValueDraft(cloneToken, "editor-1", execution, 0, 2);

            assertFalse(source.equals(clone));
            assertArrayEquals(Files.readAllBytes(source), Files.readAllBytes(clone));
            workspace.removeLargeValueDraft(sourceToken);
            assertFalse(Files.exists(source));
            assertTrue(Files.exists(clone));
            assertArrayEquals(new byte[] { 1, 2, 3, 4 }, Files.readAllBytes(clone));
        } finally {
            workspace.close();
        }
    }

    @Test
    void removesAnIncompleteStreamedLargeValueDraft() throws Exception {
        EditorConnectionLimiter limiter = new EditorConnectionLimiter();
        Path temporary = directory.resolve("failed-clone-temporary");
        Workspace workspace = new Workspace("lob-failed-clone-workspace", 100, 20, false,
                new ObjectMapper(), temporary, limiter);
        UUID execution = UUID.randomUUID();
        try {
            assertThrows(IOException.class, () -> workspace.storeLargeValueDraft(
                    "editor-1", execution, 0, 2, output -> {
                        output.write(new byte[] { 1, 2, 3 });
                        throw new IOException("stream failed");
                    }, 8));
            assertTrue(Files.exists(temporary));
            try (java.util.stream.Stream<Path> files = Files.list(temporary)) {
                assertEquals(0L, files.count());
            }
        } finally {
            workspace.close();
        }
    }

    @Test
    void reusesIdleJdbcAndCreatesANewGenerationAfterDisconnect() throws Exception {
        AtomicInteger opened = new AtomicInteger();
        DatabaseProvider provider = provider(opened);
        ConnectionProfile profile = new ConnectionProfile(
                UUID.randomUUID(), "fake", "测试链接", Collections.<String, String>emptyMap(), "test-secret");
        EditorConnectionLimiter limiter = new EditorConnectionLimiter();
        limiter.setMaximum(10);
        DatabaseContext context = new DatabaseContext(provider, profile, new char[0]);
        WorkspaceJdbcPool pool = new WorkspaceJdbcPool("workspace:profile@revision", context, limiter, false);
        try {
            WorkspaceJdbcPool.Lease first = pool.borrow();
            pool.release(first);
            assertEquals(1, limiter.activeCount());
            assertEquals(1, opened.get());

            WorkspaceJdbcPool.Lease reused = pool.borrow();
            assertTrue(first.session() == reused.session());
            pool.release(reused);
            assertEquals(1, opened.get());

            pool.retireUnpinned();
            WorkspaceJdbcPool.Lease replacement = pool.borrow();
            assertEquals(2, opened.get());
            pool.release(replacement);
            pool.reap(Long.MAX_VALUE);
            assertEquals(0, limiter.activeCount());
        } finally {
            pool.close();
        }
        assertEquals(0, limiter.activeCount());
    }

    @Test
    void appliesAutoCommitToNewAndReusedEditorConnections() throws Exception {
        AtomicInteger opened = new AtomicInteger();
        DatabaseProvider provider = provider(opened);
        ConnectionProfile profile = new ConnectionProfile(
                UUID.randomUUID(), "fake", "测试链接", Collections.<String, String>emptyMap(), "test-secret");
        EditorConnectionLimiter limiter = new EditorConnectionLimiter();
        limiter.setMaximum(10);
        DatabaseContext context = new DatabaseContext(provider, profile, new char[0]);
        WorkspaceJdbcPool pool = new WorkspaceJdbcPool("workspace:auto-commit", context, limiter, false);
        try {
            WorkspaceJdbcPool.Lease manual = pool.borrow();
            assertTrue(!manual.session().jdbcConnection().getAutoCommit());
            assertThrows(IllegalStateException.class, () -> pool.setAutoCommit(true));
            pool.release(manual);

            pool.setAutoCommit(true);
            assertEquals(0, limiter.activeCount());
            WorkspaceJdbcPool.Lease automatic = pool.borrow();
            assertTrue(automatic.session().jdbcConnection().getAutoCommit());
            pool.release(automatic);

            WorkspaceJdbcPool.Lease reused = pool.borrow();
            assertTrue(automatic.session() == reused.session());
            assertTrue(reused.session().jdbcConnection().getAutoCommit());
            pool.release(reused);
            assertEquals(2, opened.get());
        } finally {
            pool.close();
        }
    }

    @Test
    void exposesIdleConnectionsProbesAndAbortsWithOptimisticVersions() throws Exception {
        AtomicInteger opened = new AtomicInteger();
        AtomicInteger aborted = new AtomicInteger();
        DatabaseProvider provider = provider(opened, aborted);
        ConnectionProfile profile = new ConnectionProfile(
                UUID.randomUUID(), "fake", "连接池测试", Collections.<String, String>emptyMap(), "test-secret");
        EditorConnectionLimiter limiter = new EditorConnectionLimiter();
        DatabaseContext context = new DatabaseContext(provider, profile, new char[0]);
        final List<WorkspaceJdbcPool.Snapshot> terminal = new java.util.concurrent.CopyOnWriteArrayList<WorkspaceJdbcPool.Snapshot>();
        WorkspaceJdbcPool pool = new WorkspaceJdbcPool("workspace:manager", context, limiter, false,
                new WorkspaceJdbcPool.Listener() {
                    @Override public void changed() { }
                    @Override public void terminal(WorkspaceJdbcPool.Snapshot snapshot) { terminal.add(snapshot); }
                });
        try {
            WorkspaceJdbcPool.Lease lease = pool.borrow();
            pool.release(lease);
            WorkspaceJdbcPool.Snapshot idle = pool.snapshots().get(0);
            assertEquals("idle", idle.state);

            WorkspaceJdbcPool.Snapshot healthy = pool.probe(idle.connectionId, idle.stateVersion)
                    .get(4, TimeUnit.SECONDS);
            assertEquals("idle", healthy.state);
            assertTrue(healthy.lastProbeLatencyMs >= 0);
            ApiException stale = assertThrows(ApiException.class,
                    () -> pool.abort(healthy.connectionId, healthy.stateVersion - 1));
            assertEquals("JDBC_CONNECTION_STATE_CHANGED", stale.getCode());

            WorkspaceJdbcPool.Snapshot aborting = pool.abort(healthy.connectionId, healthy.stateVersion);
            assertEquals("aborting", aborting.state);
            for (int retry = 0; retry < 20
                    && terminal.stream().noneMatch(value -> "disconnected".equals(value.state)); retry++) Thread.sleep(10L);
            assertEquals(1, aborted.get());
            assertEquals(0, limiter.activeCount());
            assertTrue(terminal.stream().anyMatch(value -> "disconnected".equals(value.state)));
        } finally {
            pool.close();
        }
    }

    @Test
    void isolatesAProbedConnectionAndNeverHoldsThePoolLockWhileAborting() throws Exception {
        AtomicInteger opened = new AtomicInteger();
        AtomicInteger aborted = new AtomicInteger();
        AtomicBoolean blockProbe = new AtomicBoolean(true);
        CountDownLatch probeEntered = new CountDownLatch(1);
        CountDownLatch releaseProbe = new CountDownLatch(1);
        CountDownLatch abortEntered = new CountDownLatch(1);
        CountDownLatch releaseAbort = new CountDownLatch(1);
        DatabaseProvider provider = provider(opened, aborted, () -> {
            if (!blockProbe.get()) return;
            probeEntered.countDown();
            await(releaseProbe);
        }, () -> {
            abortEntered.countDown();
            await(releaseAbort);
        });
        ConnectionProfile profile = new ConnectionProfile(
                UUID.randomUUID(), "fake", "并发连接池测试", Collections.<String, String>emptyMap(), "test-secret");
        EditorConnectionLimiter limiter = new EditorConnectionLimiter();
        limiter.setMaximum(4);
        WorkspaceJdbcPool pool = new WorkspaceJdbcPool("workspace:manager-concurrency",
                new DatabaseContext(provider, profile, new char[0]), limiter, false);
        try {
            WorkspaceJdbcPool.Lease original = pool.borrow();
            pool.release(original);
            WorkspaceJdbcPool.Snapshot idle = pool.snapshots().get(0);
            java.util.concurrent.CompletableFuture<WorkspaceJdbcPool.Snapshot> probing =
                    pool.probe(idle.connectionId, idle.stateVersion);
            assertTrue(probeEntered.await(1, TimeUnit.SECONDS));
            assertEquals("probing", pool.snapshot(idle.connectionId).state);

            WorkspaceJdbcPool.Lease replacement = pool.borrow();
            assertEquals(2, opened.get(), "探活连接不得被查询借用");
            pool.release(replacement);
            blockProbe.set(false);
            releaseProbe.countDown();
            WorkspaceJdbcPool.Snapshot healthy = probing.get(1, TimeUnit.SECONDS);

            pool.abort(healthy.connectionId, healthy.stateVersion);
            assertTrue(abortEntered.await(1, TimeUnit.SECONDS));
            WorkspaceJdbcPool.Lease duringAbort = pool.borrow();
            assertTrue(duringAbort.session() != original.session(), "abort 不得占用连接池锁");
            pool.release(duringAbort);
            releaseAbort.countDown();
        } finally {
            releaseProbe.countDown();
            releaseAbort.countDown();
            pool.close();
        }
    }

    @Test
    void autoAbortsConnectionWhenSoftCancelFailsWithoutUncommittedTransaction() throws Exception {
        AtomicInteger aborted = new AtomicInteger();
        CountDownLatch executing = new CountDownLatch(1);
        CountDownLatch abortCompleted = new CountDownLatch(1);
        DatabaseProvider provider = cancellableExecutionProvider(aborted, executing, abortCompleted);
        ConnectionProfile profile = new ConnectionProfile(
                UUID.randomUUID(), "fake", "取消降级测试", Collections.<String, String>emptyMap(), "test-secret");
        SavedProfile saved = new SavedProfile(profile, true, "dev", "1");
        EditorConnectionLimiter limiter = new EditorConnectionLimiter();
        limiter.setMaximum(4);
        ObjectMapper mapper = new ObjectMapper();
        Workspace workspace = new Workspace("cancel-fallback-ws", 100, 20, false,
                mapper, directory.resolve("cancel-fallback-tmp"), limiter);
        List<String> emitted = new CopyOnWriteArrayList<String>();
        try {
            attachSocketRecorder(workspace, emitted);
            DatabaseContext context = new DatabaseContext(provider, profile, new char[0]);
            workspace.registerContext(Workspace.bindingKey(saved), context);
            EditorSession editor = workspace.editors().create();
            workspace.bind(editor, saved, context);

            CountDownLatch started = new CountDownLatch(1);
            UUID executionId = workspace.execute(editor,
                    Collections.singletonList(new SqlStatement("SELECT 1", 0, 8, StatementType.QUERY)),
                    true, false, ignored -> started.countDown(), QueryResultListener.NONE,
                    (id, exec, failure) -> { });
            assertTrue(started.await(2, TimeUnit.SECONDS));
            assertTrue(executing.await(2, TimeUnit.SECONDS));

            Map<String, Object> result = workspace.cancelExecution(executionId.toString());
            assertEquals(Boolean.TRUE, result.get("cancelled"));
            assertEquals(Boolean.TRUE, result.get("aborted"));
            assertEquals(Boolean.FALSE, result.get("requiresForceAbort"));
            assertTrue(String.valueOf(result.get("message")).contains("Unknown thread id: 42"));
            assertTrue(abortCompleted.await(2, TimeUnit.SECONDS));
            assertEquals(1, aborted.get());
            assertTrue(editor.activeExecutionId() == null);
            assertFalse(editor.active());
            assertTrue(awaitEventPayload(emitted, "\"type\":\"jdbc.connectionAborted\"", "\"source\":\"cancel-fallback\""));
        } finally {
            workspace.close();
        }
    }

    @Test
    void degradesToForceAbortWhenSoftCancelFailsWithUncommittedTransaction() throws Exception {
        AtomicInteger aborted = new AtomicInteger();
        CountDownLatch executing = new CountDownLatch(1);
        CountDownLatch abortCompleted = new CountDownLatch(1);
        DatabaseProvider provider = cancellableExecutionProvider(aborted, executing, abortCompleted);
        ConnectionProfile profile = new ConnectionProfile(
                UUID.randomUUID(), "fake", "事务强断测试", Collections.<String, String>emptyMap(), "test-secret");
        SavedProfile saved = new SavedProfile(profile, true, "dev", "1");
        EditorConnectionLimiter limiter = new EditorConnectionLimiter();
        limiter.setMaximum(4);
        ObjectMapper mapper = new ObjectMapper();
        Workspace workspace = new Workspace("force-abort-ws", 100, 20, false,
                mapper, directory.resolve("force-abort-tmp"), limiter);
        List<String> emitted = new CopyOnWriteArrayList<String>();
        try {
            attachSocketRecorder(workspace, emitted);
            DatabaseContext context = new DatabaseContext(provider, profile, new char[0]);
            workspace.registerContext(Workspace.bindingKey(saved), context);
            EditorSession editor = workspace.editors().create();
            workspace.bind(editor, saved, context);

            CountDownLatch dmlFinished = new CountDownLatch(1);
            workspace.execute(editor,
                    Collections.singletonList(new SqlStatement("UPDATE demo SET x = 1", 0, 19, StatementType.UPDATE)),
                    true, false, ignored -> { }, QueryResultListener.NONE,
                    (id, exec, failure) -> dmlFinished.countDown());
            assertTrue(dmlFinished.await(2, TimeUnit.SECONDS));
            assertTrue(editor.transactionDirty());

            CountDownLatch longStarted = new CountDownLatch(1);
            UUID longExecutionId = workspace.execute(editor,
                    Collections.singletonList(new SqlStatement("SELECT 1", 0, 8, StatementType.QUERY)),
                    true, false, ignored -> longStarted.countDown(), QueryResultListener.NONE,
                    (id, exec, failure) -> { });
            assertTrue(longStarted.await(2, TimeUnit.SECONDS));
            assertTrue(executing.await(2, TimeUnit.SECONDS));

            Map<String, Object> degraded = workspace.cancelExecution(longExecutionId.toString());
            assertEquals(Boolean.FALSE, degraded.get("cancelled"));
            assertEquals(Boolean.FALSE, degraded.get("aborted"));
            assertEquals(Boolean.TRUE, degraded.get("requiresForceAbort"));
            assertEquals(Boolean.TRUE, degraded.get("transactionDirty"));
            assertEquals(0, aborted.get(), "有未提交事务时软取消失败不得自动断开连接");
            assertEquals(longExecutionId, editor.activeExecutionId());

            Map<String, Object> forced = workspace.forceAbortExecution(longExecutionId.toString());
            assertEquals(Boolean.TRUE, forced.get("aborted"));
            assertEquals(Boolean.FALSE, forced.get("alreadyCompleted"));
            assertEquals(Boolean.TRUE, forced.get("transactionLost"));
            assertTrue(abortCompleted.await(2, TimeUnit.SECONDS));
            assertEquals(1, aborted.get());
            assertTrue(editor.activeExecutionId() == null);
            assertTrue(awaitEventPayload(emitted, "\"type\":\"jdbc.connectionAborted\"", "\"source\":\"editor-force-abort\""));

            Map<String, Object> repeated = workspace.forceAbortExecution(longExecutionId.toString());
            assertEquals(Boolean.FALSE, repeated.get("aborted"));
            assertEquals(Boolean.TRUE, repeated.get("alreadyCompleted"));
        } finally {
            workspace.close();
        }
    }

    private static void attachSocketRecorder(Workspace workspace, List<String> emitted) throws Exception {
        WebSocketSession socket = Mockito.mock(WebSocketSession.class);
        Mockito.when(socket.isOpen()).thenReturn(true);
        Mockito.doAnswer(call -> {
            emitted.add(((TextMessage) call.getArgument(0)).getPayload());
            return null;
        }).when(socket).sendMessage(Mockito.any(TextMessage.class));
        workspace.events().attach(socket, "test-client");
    }

    private static boolean awaitEventPayload(List<String> emitted, String first, String second)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline) {
            for (String payload : emitted) {
                if (payload.contains(first) && payload.contains(second)) return true;
            }
            Thread.sleep(10L);
        }
        return false;
    }

    private static DatabaseProvider cancellableExecutionProvider(final AtomicInteger aborted,
                                                                   final CountDownLatch executing,
                                                                   final CountDownLatch abortCompleted) {
        final MetadataAdapter metadata = new MetadataAdapter() {
            @Override public List<String> listCatalogs(DatabaseSession session) { return Collections.emptyList(); }
            @Override public List<DatabaseObject> listObjects(DatabaseSession session, String catalog,
                                                               DatabaseObjectType type) { return Collections.emptyList(); }
            @Override public List<ColumnInfo> listColumns(DatabaseSession session, String catalog,
                                                          String schema, String objectName) { return Collections.emptyList(); }
            @Override public String definition(DatabaseSession session, DatabaseObject object) { return ""; }
        };
        final SqlDialect dialect = new SqlDialect() {
            @Override public String id() { return "fake"; }
            @Override public String quoteIdentifier(String identifier) { return identifier; }
            @Override public Set<String> keywords() { return Collections.emptySet(); }
            @Override public List<SqlStatement> split(String script) { return Collections.emptyList(); }
            @Override public Optional<SqlStatement> currentStatement(String script, int cursorOffset) {
                return Optional.empty();
            }
            @Override public StatementType classify(String sql) { return StatementType.QUERY; }
            @Override public String format(String sql) { return sql; }
        };
        return new DatabaseProvider() {
            @Override public String id() { return "fake"; }
            @Override public String displayName() { return "Fake"; }
            @Override public List<ConnectionField> connectionFields() { return Collections.emptyList(); }
            @Override public DatabaseCapabilities capabilities() { return DatabaseCapabilities.of(); }
            @Override public ConnectionAdapter connections() {
                return new ConnectionAdapter() {
                    @Override public ConnectionTestResult test(ConnectionProfile profile, char[] password) {
                        return new ConnectionTestResult(true, "ok", "fake", Duration.ZERO);
                    }
                    @Override public DatabaseSession connect(ConnectionProfile profile, char[] password) {
                        final AtomicBoolean closed = new AtomicBoolean();
                        final AtomicBoolean autoCommit = new AtomicBoolean();
                        final CountDownLatch abortSignal = new CountDownLatch(1);
                        final Connection jdbc = (Connection) Proxy.newProxyInstance(
                                Connection.class.getClassLoader(), new Class<?>[] { Connection.class },
                                (proxy, method, args) -> {
                                    String name = method.getName();
                                    if ("createStatement".equals(name)) {
                                        final AtomicBoolean stmtClosed = new AtomicBoolean();
                                        return (Statement) Proxy.newProxyInstance(
                                                Statement.class.getClassLoader(), new Class<?>[] { Statement.class },
                                                (stmtProxy, stmtMethod, stmtArgs) -> {
                                                    String stmtName = stmtMethod.getName();
                                                    if ("execute".equals(stmtName)) {
                                                        String sql = String.valueOf(stmtArgs[0]);
                                                        if (sql.startsWith("UPDATE")) return false;
                                                        executing.countDown();
                                                        abortSignal.await(5, TimeUnit.SECONDS);
                                                        throw new SQLException("Connection aborted");
                                                    }
                                                    if ("getUpdateCount".equals(stmtName)) {
                                                        return -1;
                                                    }
                                                    if ("cancel".equals(stmtName)) {
                                                        throw new SQLException("Unknown thread id: 42", "HY000", 1094);
                                                    }
                                                    if ("isClosed".equals(stmtName)) return stmtClosed.get();
                                                    if ("close".equals(stmtName)) { stmtClosed.set(true); return null; }
                                                    if (stmtMethod.getReturnType() == boolean.class) return false;
                                                    if (stmtMethod.getReturnType() == int.class) return 0;
                                                    return null;
                                                });
                                    }
                                    if ("isClosed".equals(name)) return closed.get();
                                    if ("isValid".equals(name)) return !closed.get();
                                    if ("getAutoCommit".equals(name)) return autoCommit.get();
                                    if ("setAutoCommit".equals(name)) { autoCommit.set((Boolean) args[0]); return null; }
                                    if ("abort".equals(name)) {
                                        aborted.incrementAndGet();
                                        closed.set(true);
                                        abortSignal.countDown();
                                        abortCompleted.countDown();
                                        return null;
                                    }
                                    if ("close".equals(name)) { closed.set(true); abortSignal.countDown(); return null; }
                                    if (method.getReturnType() == boolean.class) return false;
                                    if (method.getReturnType() == int.class) return 0;
                                    return null;
                                });
                        return new DatabaseSession() {
                            @Override public Connection jdbcConnection() { return jdbc; }
                            @Override public String currentCatalog() { return ""; }
                            @Override public boolean isClosed() { return closed.get(); }
                            @Override public void close() throws SQLException { jdbc.close(); }
                        };
                    }
                };
            }
            @Override public MetadataAdapter metadata() { return metadata; }
            @Override public SqlDialect dialect() { return dialect; }
        };
    }

    private static DatabaseProvider provider(final AtomicInteger opened) {
        return provider(opened, new AtomicInteger());
    }

    private static DatabaseProvider provider(final AtomicInteger opened, final AtomicInteger aborted) {
        return provider(opened, aborted, null, null);
    }

    private static DatabaseProvider provider(final AtomicInteger opened, final AtomicInteger aborted,
                                             final Runnable isValidHook, final Runnable abortHook) {
        final MetadataAdapter metadata = new MetadataAdapter() {
            @Override public List<String> listCatalogs(DatabaseSession session) { return Collections.emptyList(); }
            @Override public List<DatabaseObject> listObjects(DatabaseSession session, String catalog,
                                                               DatabaseObjectType type) { return Collections.emptyList(); }
            @Override public List<ColumnInfo> listColumns(DatabaseSession session, String catalog,
                                                          String schema, String objectName) { return Collections.emptyList(); }
            @Override public String definition(DatabaseSession session, DatabaseObject object) { return ""; }
        };
        final SqlDialect dialect = new SqlDialect() {
            @Override public String id() { return "fake"; }
            @Override public String quoteIdentifier(String identifier) { return identifier; }
            @Override public Set<String> keywords() { return Collections.emptySet(); }
            @Override public List<SqlStatement> split(String script) { return Collections.emptyList(); }
            @Override public Optional<SqlStatement> currentStatement(String script, int cursorOffset) {
                return Optional.empty();
            }
            @Override public StatementType classify(String sql) { return StatementType.QUERY; }
            @Override public String format(String sql) { return sql; }
        };
        return new DatabaseProvider() {
            @Override public String id() { return "fake"; }
            @Override public String displayName() { return "Fake"; }
            @Override public List<ConnectionField> connectionFields() { return Collections.emptyList(); }
            @Override public DatabaseCapabilities capabilities() { return DatabaseCapabilities.of(); }
            @Override public ConnectionAdapter connections() {
                return new ConnectionAdapter() {
                    @Override public ConnectionTestResult test(ConnectionProfile profile, char[] password) {
                        return new ConnectionTestResult(true, "ok", "fake", Duration.ZERO);
                    }
                    @Override public DatabaseSession connect(ConnectionProfile profile, char[] password) {
                        opened.incrementAndGet();
                        final AtomicBoolean closed = new AtomicBoolean();
                        final AtomicBoolean autoCommit = new AtomicBoolean();
                        final Connection jdbc = (Connection) Proxy.newProxyInstance(
                                Connection.class.getClassLoader(), new Class<?>[] { Connection.class },
                                (proxy, method, args) -> {
                                    String name = method.getName();
                                    if ("isClosed".equals(name)) return closed.get();
                                    if ("isValid".equals(name)) {
                                        if (isValidHook != null) isValidHook.run();
                                        return !closed.get();
                                    }
                                    if ("getAutoCommit".equals(name)) return autoCommit.get();
                                    if ("setAutoCommit".equals(name)) {
                                        autoCommit.set((Boolean) args[0]);
                                        return null;
                                    }
                                    if ("rollback".equals(name) && autoCommit.get()) {
                                        throw new SQLException("rollback is not allowed while auto-commit is enabled");
                                    }
                                    if ("abort".equals(name)) {
                                        aborted.incrementAndGet();
                                        if (abortHook != null) abortHook.run();
                                        closed.set(true); return null;
                                    }
                                    if ("close".equals(name)) { closed.set(true); return null; }
                                    if (method.getReturnType() == boolean.class) return false;
                                    if (method.getReturnType() == int.class) return 0;
                                    return null;
                                });
                        return new DatabaseSession() {
                            @Override public Connection jdbcConnection() { return jdbc; }
                            @Override public String currentCatalog() { return ""; }
                            @Override public boolean isClosed() { return closed.get(); }
                            @Override public void close() throws SQLException { jdbc.close(); }
                        };
                    }
                };
            }
            @Override public MetadataAdapter metadata() { return metadata; }
            @Override public SqlDialect dialect() { return dialect; }
        };
    }

    private static void await(CountDownLatch latch) {
        try { latch.await(); }
        catch (InterruptedException exception) { Thread.currentThread().interrupt(); }
    }
}
