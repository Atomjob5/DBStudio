package com.dbstudio.spi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SqlLoggingTest {
    @Test
    void doesNotConsumeSingleReadUpdateCountDuringExecute() throws Exception {
        final SingleReadDriverState state = new SingleReadDriverState(5L, null);
        try (Connection connection = SqlLogging.wrap(singleReadConnection(state), SqlLogCategory.BUSINESS);
             Statement statement = connection.createStatement()) {
            assertFalse(statement.execute("DELETE FROM orders WHERE status = 'OLD'"));
            assertEquals(Collections.singletonList("execute"), state.calls);
            assertEquals(0, state.updateCountCalls.get());

            assertEquals(5, statement.getUpdateCount());
            assertEquals(-1, statement.getUpdateCount());
            assertEquals(2, state.updateCountCalls.get());
        }
        assertEquals(Arrays.asList("execute", "getUpdateCount", "getUpdateCount", "close"), state.calls);
    }

    @Test
    void preservesSingleReadLargeUpdateCountWithoutPriorConsumption() throws Exception {
        final SingleReadDriverState state = new SingleReadDriverState(42L, null);
        try (Connection connection = SqlLogging.wrap(singleReadConnection(state), SqlLogCategory.BUSINESS);
             Statement statement = connection.createStatement()) {
            assertFalse(statement.execute("UPDATE orders SET status = 'DONE'"));
            assertEquals(0, state.updateCountCalls.get());

            assertEquals(42L, statement.getLargeUpdateCount());
            assertEquals(-1L, statement.getLargeUpdateCount());
            assertEquals(2, state.updateCountCalls.get());
        }
        assertEquals(Arrays.asList("execute", "getLargeUpdateCount", "getLargeUpdateCount", "close"), state.calls);
    }

    @Test
    void capturesUnreadUpdateCountOnceBeforeClosingDelegateStatement() throws Exception {
        final SingleReadDriverState state = new SingleReadDriverState(7L, null);
        try (Connection connection = SqlLogging.wrap(singleReadConnection(state), SqlLogCategory.BUSINESS);
             Statement statement = connection.createStatement()) {
            assertFalse(statement.execute("DELETE FROM orders"));
            assertEquals(0, state.updateCountCalls.get());
        }
        assertEquals(1, state.updateCountCalls.get());
        assertEquals(Arrays.asList("execute", "getUpdateCount", "close"), state.calls);
        assertTrue(state.noMoreUpdateCounts.get());
    }

    @Test
    void doesNotReadUpdateCountOnCloseWhenExecuteThrowsSqlException() throws Exception {
        final SingleReadDriverState state = new SingleReadDriverState(3L, new SQLException("ORA-00942", "42000", 942));
        try (Connection connection = SqlLogging.wrap(singleReadConnection(state), SqlLogCategory.BUSINESS);
             Statement statement = connection.createStatement()) {
            assertThrows(SQLException.class, () -> statement.execute("DELETE FROM missing_table"));
        }
        assertEquals(0, state.updateCountCalls.get());
        assertEquals(Arrays.asList("execute", "close"), state.calls);
    }

    private static Connection singleReadConnection(final SingleReadDriverState state) {
        final Statement delegateStatement = (Statement) Proxy.newProxyInstance(
                SqlLoggingTest.class.getClassLoader(),
                new Class<?>[] { Statement.class },
                new InvocationHandler() {
                    @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                        String name = method.getName();
                        if ("execute".equals(name)) {
                            state.calls.add(name);
                            if (state.executeFailure != null) throw state.executeFailure;
                            state.noMoreUpdateCounts.set(false);
                            return Boolean.FALSE;
                        }
                        if ("getUpdateCount".equals(name) || "getLargeUpdateCount".equals(name)) {
                            state.calls.add(name);
                            state.updateCountCalls.incrementAndGet();
                            long count = state.noMoreUpdateCounts.compareAndSet(false, true)
                                    ? state.rowsProcessed : -1L;
                            if ("getUpdateCount".equals(name)) {
                                return Integer.valueOf((int) count);
                            }
                            return Long.valueOf(count);
                        }
                        if ("getMoreResults".equals(name)) {
                            state.calls.add(name);
                            state.noMoreUpdateCounts.set(true);
                            return Boolean.FALSE;
                        }
                        if ("close".equals(name)) {
                            state.calls.add(name);
                            state.closed.set(true);
                            return null;
                        }
                        if ("isClosed".equals(name)) return Boolean.valueOf(state.closed.get());
                        return defaultReturn(method.getReturnType());
                    }
                });
        return (Connection) Proxy.newProxyInstance(
                SqlLoggingTest.class.getClassLoader(),
                new Class<?>[] { Connection.class },
                new InvocationHandler() {
                    @Override public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                        String name = method.getName();
                        if ("createStatement".equals(name)) return delegateStatement;
                        if ("close".equals(name)) return null;
                        if ("getAutoCommit".equals(name)) return Boolean.FALSE;
                        return defaultReturn(method.getReturnType());
                    }
                });
    }

    private static Object defaultReturn(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == Boolean.TYPE) return Boolean.FALSE;
        if (type == Integer.TYPE) return Integer.valueOf(0);
        if (type == Long.TYPE) return Long.valueOf(0L);
        return null;
    }

    private static final class SingleReadDriverState {
        private final long rowsProcessed;
        private final SQLException executeFailure;
        private final AtomicBoolean noMoreUpdateCounts = new AtomicBoolean(true);
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final AtomicInteger updateCountCalls = new AtomicInteger();
        private final List<String> calls = new ArrayList<String>();

        private SingleReadDriverState(long rowsProcessed, SQLException executeFailure) {
            this.rowsProcessed = rowsProcessed;
            this.executeFailure = executeFailure;
        }
    }
}
