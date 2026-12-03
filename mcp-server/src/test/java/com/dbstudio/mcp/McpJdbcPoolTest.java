package com.dbstudio.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.dbstudio.desktop.persistence.ConnectionProfileRepository.SavedProfile;
import com.dbstudio.desktop.security.MemorySecretStore;
import com.dbstudio.spi.ConnectionAdapter;
import com.dbstudio.spi.ConnectionField;
import com.dbstudio.spi.ConnectionProfile;
import com.dbstudio.spi.ConnectionTestResult;
import com.dbstudio.spi.DatabaseCapabilities;
import com.dbstudio.spi.DatabaseNamespace;
import com.dbstudio.spi.DatabaseProvider;
import com.dbstudio.spi.DatabaseSession;
import com.dbstudio.spi.MetadataAdapter;
import com.dbstudio.spi.NamespaceKind;
import com.dbstudio.spi.SqlDialect;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class McpJdbcPoolTest {

    @Test
    void resetSessionRuntimeExceptionDoesNotLeakSlot() throws Exception {
        final AtomicInteger connectCount = new AtomicInteger(0);
        final AtomicBoolean failReset = new AtomicBoolean(true);
        McpAccessPolicy.AuthorizedConnection target = fakeTarget(new ConnectionAdapter() {
            @Override public ConnectionTestResult test(ConnectionProfile profile, char[] password) {
                throw new UnsupportedOperationException();
            }

            @Override public DatabaseSession connect(ConnectionProfile profile, char[] password) {
                connectCount.incrementAndGet();
                return new FakeSession(new AtomicBoolean(false), new AtomicBoolean(false), null);
            }

            @Override public void resetSession(DatabaseSession session, ConnectionProfile profile) {
                if (failReset.get()) {
                    throw new IllegalStateException("simulated reset failure");
                }
            }
        });

        try (McpJdbcPool pool = new McpJdbcPool(new MemorySecretStore(), 1, 500L, 60_000L, 5_000L)) {
            String first = pool.withSession(target, null, false, 1,
                    new McpJdbcPool.SessionCallback<String>() {
                        @Override public String execute(DatabaseSession session, String resolvedNamespace) {
                            return "first";
                        }
                    });
            assertEquals("first", first);

            failReset.set(false);
            String second = pool.withSession(target, null, false, 1,
                    new McpJdbcPool.SessionCallback<String>() {
                        @Override public String execute(DatabaseSession session, String resolvedNamespace) {
                            return "second";
                        }
                    });
            assertEquals("second", second);
            assertEquals(2, connectCount.get());
        }
    }

    @Test
    void isValidRuntimeExceptionOnReuseOpensFreshSessionWithoutLeaking() throws Exception {
        final AtomicInteger connectCount = new AtomicInteger(0);
        final AtomicBoolean firstIsValidThrows = new AtomicBoolean(true);
        McpAccessPolicy.AuthorizedConnection target = fakeTarget(new ConnectionAdapter() {
            @Override public ConnectionTestResult test(ConnectionProfile profile, char[] password) {
                throw new UnsupportedOperationException();
            }

            @Override public DatabaseSession connect(ConnectionProfile profile, char[] password) {
                int seq = connectCount.incrementAndGet();
                return new FakeSession(new AtomicBoolean(false), new AtomicBoolean(false),
                        seq == 1 ? firstIsValidThrows : null);
            }
        });

        try (McpJdbcPool pool = new McpJdbcPool(new MemorySecretStore(), 1, 500L, 60_000L, 5_000L)) {
            pool.withSession(target, null, false, 1,
                    new McpJdbcPool.SessionCallback<Void>() {
                        @Override public Void execute(DatabaseSession session, String resolvedNamespace) {
                            return null;
                        }
                    });

            String second = pool.withSession(target, null, false, 1,
                    new McpJdbcPool.SessionCallback<String>() {
                        @Override public String execute(DatabaseSession session, String resolvedNamespace) {
                            return "recreated";
                        }
                    });
            assertEquals("recreated", second);
            assertEquals(2, connectCount.get());
        }
    }

    @Test
    void waitQueueAllowsQueuedCallerAndRejectsWhenAcquireTimeoutExpires() throws Exception {
        McpAccessPolicy.AuthorizedConnection target = fakeTarget(new ConnectionAdapter() {
            @Override public ConnectionTestResult test(ConnectionProfile profile, char[] password) {
                throw new UnsupportedOperationException();
            }

            @Override public DatabaseSession connect(ConnectionProfile profile, char[] password) {
                return new FakeSession(new AtomicBoolean(false), new AtomicBoolean(false), null);
            }
        });

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try (McpJdbcPool pool = new McpJdbcPool(new MemorySecretStore(), 1, 1_000L, 60_000L, 5_000L)) {
            final CountDownLatch firstEntered = new CountDownLatch(1);
            final CountDownLatch releaseFirst = new CountDownLatch(1);

            Future<String> firstFuture = executor.submit(new Callable<String>() {
                @Override public String call() throws Exception {
                    return pool.withSession(target, null, false, 5,
                            new McpJdbcPool.SessionCallback<String>() {
                                @Override public String execute(DatabaseSession session, String resolvedNamespace) {
                                    firstEntered.countDown();
                                    try {
                                        releaseFirst.await(2, TimeUnit.SECONDS);
                                    } catch (InterruptedException ignored) {
                                        Thread.currentThread().interrupt();
                                    }
                                    return "first-done";
                                }
                            });
                }
            });

            assertTrue(firstEntered.await(2, TimeUnit.SECONDS));
            executor.submit(new Runnable() {
                @Override public void run() {
                    try {
                        Thread.sleep(100L);
                    } catch (InterruptedException ignored) {
                    }
                    releaseFirst.countDown();
                }
            });
            // Should wait briefly for firstFuture to finish rather than failing immediately.
            String second = pool.withSession(target, null, false, 5,
                    new McpJdbcPool.SessionCallback<String>() {
                        @Override public String execute(DatabaseSession session, String resolvedNamespace) {
                            return "second-done";
                        }
                    });
            assertEquals("second-done", second);
            assertEquals("first-done", firstFuture.get(2, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }

        // Now verify POOL_BUSY when first holds longer than acquireTimeoutMillis.
        ExecutorService busyExecutor = Executors.newSingleThreadExecutor();
        try (McpJdbcPool pool = new McpJdbcPool(new MemorySecretStore(), 1, 150L, 60_000L, 5_000L)) {
            final CountDownLatch firstEntered = new CountDownLatch(1);
            final CountDownLatch releaseFirst = new CountDownLatch(1);

            Future<Void> holder = busyExecutor.submit(new Callable<Void>() {
                @Override public Void call() throws Exception {
                    return pool.withSession(target, null, false, 5,
                            new McpJdbcPool.SessionCallback<Void>() {
                                @Override public Void execute(DatabaseSession session, String resolvedNamespace) {
                                    firstEntered.countDown();
                                    try {
                                        releaseFirst.await(2, TimeUnit.SECONDS);
                                    } catch (InterruptedException ignored) {
                                        Thread.currentThread().interrupt();
                                    }
                                    return null;
                                }
                            });
                }
            });

            assertTrue(firstEntered.await(2, TimeUnit.SECONDS));
            McpToolException busy = assertThrows(McpToolException.class,
                    new org.junit.jupiter.api.function.Executable() {
                        @Override public void execute() throws Throwable {
                            pool.withSession(target, null, false, 5,
                                    new McpJdbcPool.SessionCallback<Void>() {
                                        @Override public Void execute(DatabaseSession session, String resolvedNamespace) {
                                            return null;
                                        }
                                    });
                        }
                    });
            assertEquals("POOL_BUSY", busy.code());
            releaseFirst.countDown();
            holder.get(2, TimeUnit.SECONDS);
        } finally {
            busyExecutor.shutdownNow();
        }
    }

    @Test
    void expiredLeaseIsReclaimedAutomatically() throws Exception {
        final AtomicBoolean firstAborted = new AtomicBoolean(false);
        final AtomicInteger connectCount = new AtomicInteger(0);
        McpAccessPolicy.AuthorizedConnection target = fakeTarget(new ConnectionAdapter() {
            @Override public ConnectionTestResult test(ConnectionProfile profile, char[] password) {
                throw new UnsupportedOperationException();
            }

            @Override public DatabaseSession connect(ConnectionProfile profile, char[] password) {
                int seq = connectCount.incrementAndGet();
                return new FakeSession(new AtomicBoolean(false),
                        seq == 1 ? firstAborted : new AtomicBoolean(false), null);
            }
        });

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try (McpJdbcPool pool = new McpJdbcPool(new MemorySecretStore(), 1, 1_000L, 60_000L, 120L)) {
            final CountDownLatch firstEntered = new CountDownLatch(1);
            final CountDownLatch releaseFirst = new CountDownLatch(1);

            Future<Void> stuck = executor.submit(new Callable<Void>() {
                @Override public Void call() throws Exception {
                    return pool.withSession(target, null, false, 0,
                            new McpJdbcPool.SessionCallback<Void>() {
                                @Override public Void execute(DatabaseSession session, String resolvedNamespace) {
                                    firstEntered.countDown();
                                    try {
                                        releaseFirst.await(2, TimeUnit.SECONDS);
                                    } catch (InterruptedException ignored) {
                                        Thread.currentThread().interrupt();
                                    }
                                    return null;
                                }
                            });
                }
            });

            assertTrue(firstEntered.await(2, TimeUnit.SECONDS));
            String recovered = pool.withSession(target, null, false, 0,
                    new McpJdbcPool.SessionCallback<String>() {
                        @Override public String execute(DatabaseSession session, String resolvedNamespace) {
                            return "reclaimed";
                        }
                    });
            assertEquals("reclaimed", recovered);
            assertEquals(2, connectCount.get());
            releaseFirst.countDown();
            stuck.get(2, TimeUnit.SECONDS);
            assertTrue(firstAborted.get());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void invalidateAllForceReclaimsInUseConnections() throws Exception {
        final AtomicBoolean firstAborted = new AtomicBoolean(false);
        final AtomicInteger connectCount = new AtomicInteger(0);
        McpAccessPolicy.AuthorizedConnection target = fakeTarget(new ConnectionAdapter() {
            @Override public ConnectionTestResult test(ConnectionProfile profile, char[] password) {
                throw new UnsupportedOperationException();
            }

            @Override public DatabaseSession connect(ConnectionProfile profile, char[] password) {
                int seq = connectCount.incrementAndGet();
                return new FakeSession(new AtomicBoolean(false),
                        seq == 1 ? firstAborted : new AtomicBoolean(false), null);
            }
        });

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try (McpJdbcPool pool = new McpJdbcPool(new MemorySecretStore(), 1, 500L, 60_000L, 10_000L)) {
            final CountDownLatch firstEntered = new CountDownLatch(1);
            final CountDownLatch releaseFirst = new CountDownLatch(1);

            Future<Void> stuck = executor.submit(new Callable<Void>() {
                @Override public Void call() throws Exception {
                    return pool.withSession(target, null, false, 5,
                            new McpJdbcPool.SessionCallback<Void>() {
                                @Override public Void execute(DatabaseSession session, String resolvedNamespace) {
                                    firstEntered.countDown();
                                    try {
                                        releaseFirst.await(2, TimeUnit.SECONDS);
                                    } catch (InterruptedException ignored) {
                                        Thread.currentThread().interrupt();
                                    }
                                    return null;
                                }
                            });
                }
            });

            assertTrue(firstEntered.await(2, TimeUnit.SECONDS));
            pool.invalidateAll();

            String next = pool.withSession(target, null, false, 5,
                    new McpJdbcPool.SessionCallback<String>() {
                        @Override public String execute(DatabaseSession session, String resolvedNamespace) {
                            return "after-invalidate";
                        }
                    });
            assertEquals("after-invalidate", next);
            assertEquals(2, connectCount.get());
            releaseFirst.countDown();
            stuck.get(2, TimeUnit.SECONDS);
            assertTrue(firstAborted.get());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void invalidateSoftLeavesInUseRunningAndClosesOnRelease() throws Exception {
        final AtomicBoolean firstClosed = new AtomicBoolean(false);
        final AtomicBoolean firstAborted = new AtomicBoolean(false);
        final AtomicInteger connectCount = new AtomicInteger(0);
        McpAccessPolicy.AuthorizedConnection target = fakeTarget(new ConnectionAdapter() {
            @Override public ConnectionTestResult test(ConnectionProfile profile, char[] password) {
                throw new UnsupportedOperationException();
            }

            @Override public DatabaseSession connect(ConnectionProfile profile, char[] password) {
                int seq = connectCount.incrementAndGet();
                return seq == 1
                        ? new FakeSession(firstClosed, firstAborted, null)
                        : new FakeSession(new AtomicBoolean(false), new AtomicBoolean(false), null);
            }
        });

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (McpJdbcPool pool = new McpJdbcPool(new MemorySecretStore(), 2, 500L, 60_000L, 10_000L)) {
            final CountDownLatch firstEntered = new CountDownLatch(1);
            final CountDownLatch releaseFirst = new CountDownLatch(1);

            Future<String> inFlight = executor.submit(new Callable<String>() {
                @Override public String call() throws Exception {
                    return pool.withSession(target, null, false, 5,
                            new McpJdbcPool.SessionCallback<String>() {
                                @Override public String execute(DatabaseSession session, String resolvedNamespace) {
                                    firstEntered.countDown();
                                    try {
                                        releaseFirst.await(2, TimeUnit.SECONDS);
                                    } catch (InterruptedException ignored) {
                                        Thread.currentThread().interrupt();
                                    }
                                    return "in-flight-ok";
                                }
                            });
                }
            });

            assertTrue(firstEntered.await(2, TimeUnit.SECONDS));
            pool.invalidateSoft();
            assertFalse(firstAborted.get());
            assertFalse(firstClosed.get());

            releaseFirst.countDown();
            assertEquals("in-flight-ok", inFlight.get(2, TimeUnit.SECONDS));
            assertFalse(firstAborted.get());
            assertTrue(firstClosed.get());

            String next = pool.withSession(target, null, false, 5,
                    new McpJdbcPool.SessionCallback<String>() {
                        @Override public String execute(DatabaseSession session, String resolvedNamespace) {
                            return "fresh-session";
                        }
                    });
            assertEquals("fresh-session", next);
            assertEquals(2, connectCount.get());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void borrowDoesNotReturnEntryInvalidatedDuringHealthCheck() throws Exception {
        final AtomicInteger connectCount = new AtomicInteger(0);
        final AtomicReferenceFakePoolHolder poolHolder = new AtomicReferenceFakePoolHolder();
        McpAccessPolicy.AuthorizedConnection target = fakeTarget(new ConnectionAdapter() {
            @Override public ConnectionTestResult test(ConnectionProfile profile, char[] password) {
                throw new UnsupportedOperationException();
            }

            @Override public DatabaseSession connect(ConnectionProfile profile, char[] password) {
                final int seq = connectCount.incrementAndGet();
                Runnable onIsValid = seq == 1 ? new Runnable() {
                    @Override public void run() {
                        if (poolHolder.pool != null) {
                            poolHolder.pool.invalidateAll();
                        }
                    }
                } : null;
                return new FakeSession(new AtomicBoolean(false), new AtomicBoolean(false), null, onIsValid);
            }
        });

        try (McpJdbcPool pool = new McpJdbcPool(new MemorySecretStore(), 1, 500L, 60_000L, 5_000L)) {
            poolHolder.pool = pool;
            // Warm up entry 1
            pool.withSession(target, null, false, 5,
                    new McpJdbcPool.SessionCallback<Void>() {
                        @Override public Void execute(DatabaseSession session, String resolvedNamespace) {
                            return null;
                        }
                    });

            // Next borrow triggers invalidateAll() inside isValid(), so borrow() must discard entry 1
            // and open a fresh session (seq == 2) instead of returning the invalidated entry.
            final AtomicBoolean usedClosedSession = new AtomicBoolean(false);
            String result = pool.withSession(target, null, false, 5,
                    new McpJdbcPool.SessionCallback<String>() {
                        @Override public String execute(DatabaseSession session, String resolvedNamespace)
                                throws SQLException {
                            usedClosedSession.set(session.isClosed());
                            return "fresh";
                        }
                    });
            assertEquals("fresh", result);
            assertFalse(usedClosedSession.get());
            assertEquals(2, connectCount.get());
        }
    }

    @Test
    void skipsIsValidForRecentlyUsedConnectionWhenHealthCheckIdleWindowConfigured() throws Exception {
        final AtomicInteger isValidCalls = new AtomicInteger(0);
        McpAccessPolicy.AuthorizedConnection target = fakeTarget(new ConnectionAdapter() {
            @Override public ConnectionTestResult test(ConnectionProfile profile, char[] password) {
                throw new UnsupportedOperationException();
            }

            @Override public DatabaseSession connect(ConnectionProfile profile, char[] password) {
                return new FakeSession(new AtomicBoolean(false), new AtomicBoolean(false), null,
                        new Runnable() {
                            @Override public void run() {
                                isValidCalls.incrementAndGet();
                            }
                        });
            }
        });

        try (McpJdbcPool pool = new McpJdbcPool(new MemorySecretStore(), 1, 500L, 60_000L, 5_000L, 30_000L)) {
            pool.withSession(target, null, false, 5,
                    new McpJdbcPool.SessionCallback<Void>() {
                        @Override public Void execute(DatabaseSession session, String resolvedNamespace) {
                            return null;
                        }
                    });
            pool.withSession(target, null, false, 5,
                    new McpJdbcPool.SessionCallback<Void>() {
                        @Override public Void execute(DatabaseSession session, String resolvedNamespace) {
                            return null;
                        }
                    });
            assertEquals(0, isValidCalls.get());
        }
    }

    @Test
    void cachesNamespacesAcrossCallsAndClearsOnInvalidate() throws Exception {
        final AtomicInteger listNamespacesCalls = new AtomicInteger(0);
        final MetadataAdapter metadata = (MetadataAdapter) Proxy.newProxyInstance(
                MetadataAdapter.class.getClassLoader(),
                new Class<?>[]{MetadataAdapter.class},
                new InvocationHandler() {
                    @Override public Object invoke(Object proxy, Method method, Object[] args) {
                        if ("listNamespaces".equals(method.getName())) {
                            listNamespacesCalls.incrementAndGet();
                            return Collections.singletonList(
                                    new DatabaseNamespace("", "", "CBSAC", NamespaceKind.SCHEMA, true));
                        }
                        return Collections.emptyList();
                    }
                });
        ConnectionProfile profile = new ConnectionProfile(
                UUID.randomUUID(), "fake", "测试连接", Collections.<String, String>emptyMap(), null);
        SavedProfile saved = new SavedProfile(profile, false, "env-1", "rev-1");
        ConnectionAdapter adapter = new ConnectionAdapter() {
            @Override public ConnectionTestResult test(ConnectionProfile p, char[] password) {
                throw new UnsupportedOperationException();
            }
            @Override public DatabaseSession connect(ConnectionProfile p, char[] password) {
                return new FakeSession(new AtomicBoolean(false), new AtomicBoolean(false), null);
            }
        };
        DatabaseProvider provider = new DatabaseProvider() {
            @Override public String id() { return "fake"; }
            @Override public String displayName() { return "Fake"; }
            @Override public List<ConnectionField> connectionFields() { return Collections.emptyList(); }
            @Override public DatabaseCapabilities capabilities() { return null; }
            @Override public ConnectionAdapter connections() { return adapter; }
            @Override public MetadataAdapter metadata() { return metadata; }
            @Override public SqlDialect dialect() { return null; }
        };
        McpAccessPolicy.AuthorizedConnection target = new McpAccessPolicy.AuthorizedConnection(
                saved, null, null, provider, false, false);

        try (McpJdbcPool pool = new McpJdbcPool(new MemorySecretStore(), 1, 500L, 60_000L, 5_000L, 30_000L)) {
            for (int i = 0; i < 3; i++) {
                pool.withSession(target, "CBSAC", false, 5,
                        new McpJdbcPool.SessionCallback<String>() {
                            @Override public String execute(DatabaseSession session, String resolvedNamespace)
                                    throws SQLException {
                                return pool.resolveTargetNamespace(target, session, "CBSAC").label();
                            }
                        });
            }
            assertEquals(1, listNamespacesCalls.get());

            pool.invalidateProfile(profile.id());
            pool.withSession(target, "CBSAC", false, 5,
                    new McpJdbcPool.SessionCallback<String>() {
                        @Override public String execute(DatabaseSession session, String resolvedNamespace)
                                throws SQLException {
                            return pool.resolveTargetNamespace(target, session, "CBSAC").label();
                        }
                    });
            assertEquals(2, listNamespacesCalls.get());
        }
    }

    private static final class AtomicReferenceFakePoolHolder {
        private McpJdbcPool pool;
    }

    private static McpAccessPolicy.AuthorizedConnection fakeTarget(final ConnectionAdapter adapter) {
        ConnectionProfile profile = new ConnectionProfile(
                UUID.randomUUID(), "fake", "测试连接", Collections.<String, String>emptyMap(), null);
        SavedProfile saved = new SavedProfile(profile, false, "env-1", "rev-1");
        DatabaseProvider provider = new DatabaseProvider() {
            @Override public String id() { return "fake"; }
            @Override public String displayName() { return "Fake"; }
            @Override public List<ConnectionField> connectionFields() { return Collections.emptyList(); }
            @Override public DatabaseCapabilities capabilities() { return null; }
            @Override public ConnectionAdapter connections() { return adapter; }
            @Override public MetadataAdapter metadata() { return null; }
            @Override public SqlDialect dialect() { return null; }
        };
        return new McpAccessPolicy.AuthorizedConnection(saved, null, null, provider, false, false);
    }

    private static final class FakeSession implements DatabaseSession {
        private final AtomicBoolean closed;
        private final AtomicBoolean aborted;
        private final AtomicBoolean isValidThrows;
        private final Connection jdbcConnection;

        private FakeSession(AtomicBoolean closed, AtomicBoolean aborted, AtomicBoolean isValidThrows) {
            this(closed, aborted, isValidThrows, null);
        }

        private FakeSession(AtomicBoolean closed, AtomicBoolean aborted, AtomicBoolean isValidThrows,
                            final Runnable onIsValid) {
            this.closed = closed;
            this.aborted = aborted;
            this.isValidThrows = isValidThrows;
            this.jdbcConnection = (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class},
                    new InvocationHandler() {
                        @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                            String name = method.getName();
                            if ("getAutoCommit".equals(name)) return Boolean.FALSE;
                            if ("isClosed".equals(name)) return Boolean.valueOf(FakeSession.this.closed.get());
                            if ("isValid".equals(name)) {
                                if (onIsValid != null) {
                                    onIsValid.run();
                                }
                                if (FakeSession.this.isValidThrows != null && FakeSession.this.isValidThrows.get()) {
                                    throw new IllegalStateException("simulated isValid runtime failure");
                                }
                                return Boolean.valueOf(!FakeSession.this.closed.get());
                            }
                            if ("getSchema".equals(name) || "getCatalog".equals(name)) return "";
                            if ("abort".equals(name)) {
                                FakeSession.this.aborted.set(true);
                                FakeSession.this.closed.set(true);
                                return null;
                            }
                            if ("close".equals(name)) {
                                FakeSession.this.closed.set(true);
                                return null;
                            }
                            return null;
                        }
                    });
        }

        @Override public Connection jdbcConnection() { return jdbcConnection; }
        @Override public String currentCatalog() throws SQLException { return ""; }
        @Override public void close() throws SQLException { closed.set(true); }
    }
}
