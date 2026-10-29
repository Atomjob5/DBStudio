package com.dbstudio.server;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.dbstudio.desktop.query.QueryExecution;
import com.dbstudio.desktop.query.QueryRunner;
import com.dbstudio.desktop.query.StatementResult;
import com.dbstudio.desktop.web.EditorSessionRegistry.EditorSession;
import com.dbstudio.spi.DatabaseSession;
import com.dbstudio.spi.SqlStatement;
import com.dbstudio.spi.StatementType;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ResultCleanupTest {
    @TempDir Path directory;

    @Test void editsAndRollsBackPackedRowsWithoutExpandingUnchangedRows() throws Exception {
        try (Workspace workspace = workspace("packed-edits")) {
            EditorSession editor = workspace.editors().create();
            UUID id = UUID.randomUUID();
            assertTrue(editor.beginExecution(id));
            List<String> columns = new ArrayList<String>();
            List<String> row = new ArrayList<String>();
            for (int i = 0; i < 50; i++) { columns.add("C" + i); row.add(String.join("", Collections.nCopies(64, "x"))); }
            StatementResult result = new StatementResult("select wide", StatementType.QUERY, columns,
                    Arrays.asList(row, row), -1, false, Duration.ZERO, null);
            Method complete = EditorSession.class.getDeclaredMethod("completeExecution", UUID.class, QueryExecution.class);
            complete.setAccessible(true);
            complete.invoke(editor, id, new QueryExecution(Collections.singletonList(result), Duration.ZERO, false));
            List<String> unchanged = result.rows().get(1);
            assertInstanceOf(com.dbstudio.desktop.query.PackedStringRow.class, unchanged);
            editor.recordResultChanges(id, 0, Collections.singletonList(new QueryRunner.RowChange(0,
                    Arrays.asList(new QueryRunner.CellChange(2, "edited"), new QueryRunner.CellChange(3, null)))));
            StatementResult changed = editor.execution(id).results().get(0);
            assertSame(unchanged, changed.rows().get(1));
            assertEquals("edited", changed.rows().get(0).get(2));
            assertNull(changed.rows().get(0).get(3));
            assertEquals(row, result.rows().get(0));
            editor.rollbackResultChanges();
            StatementResult restored = editor.execution(id).results().get(0);
            assertEquals(row, restored.rows().get(0));
            assertSame(unchanged, restored.rows().get(1));
        }
    }

    private Workspace workspace(String id) {
        return new Workspace(id, 1000, 100, false, new ObjectMapper(), directory.resolve(id),
                new EditorConnectionLimiter());
    }

    static UUID retain(EditorSession editor) throws Exception {
        UUID id = UUID.randomUUID();
        assertTrue(editor.beginExecution(id));
        complete(editor, id);
        return id;
    }

    private static void complete(EditorSession editor, UUID id) throws Exception {
        StatementResult result = new StatementResult("select 1", StatementType.QUERY,
                Collections.singletonList("value"), Collections.singletonList(Collections.singletonList("value")),
                -1, true, Duration.ZERO, null);
        Method complete = EditorSession.class.getDeclaredMethod("completeExecution", UUID.class, QueryExecution.class);
        complete.setAccessible(true);
        complete.invoke(editor, id, new QueryExecution(Collections.singletonList(result), Duration.ZERO, false));
    }

    @Test void waitsThirtySecondsAndIgnoresCancelledTimersAndOldGenerations() throws Exception {
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        List<Runnable> timers = new ArrayList<Runnable>();
        when(scheduler.schedule(any(Runnable.class), eq(30L), eq(TimeUnit.SECONDS))).thenAnswer(call -> {
            timers.add(call.getArgument(0));
            return mock(ScheduledFuture.class);
        });
        try (Workspace workspace = workspace("disconnect"); ResultCleanupScheduler cleanup = new ResultCleanupScheduler(scheduler)) {
            EditorSession editor = workspace.editors().create();
            UUID id = retain(editor);
            workspace.browserDisconnected();
            long generation = workspace.disconnectionGeneration();
            cleanup.disconnected(workspace);
            cleanup.disconnected(workspace);
            assertEquals(1, timers.size(), "duplicate notifications must not extend the grace period");
            workspace.retryResultCleanup();
            assertTrue(editor.hasExecution(id));
            cleanup.cancel(workspace.id());
            workspace.browserConnected();
            timers.get(0).run();
            workspace.releaseDisconnectedResults(generation);
            assertTrue(editor.hasExecution(id));
            workspace.browserDisconnected();
            cleanup.disconnected(workspace);
            timers.get(0).run();
            assertTrue(editor.hasExecution(id));
            timers.get(1).run();
            assertFalse(editor.hasExecution(id));
            assertNull(editor.lastExecution());
            assertNull(editor.lastExecutionId());
            assertTrue(((List<?>) workspace.editorRuntimeStates().get(0).get("retainedExecutionIds")).isEmpty());
        }
    }

    @Test void aReplacedRuntimeCannotBeCleanedByItsOldTimer() throws Exception {
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        List<Runnable> timers = new ArrayList<Runnable>();
        when(scheduler.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class))).thenAnswer(call -> {
            timers.add(call.getArgument(0)); return mock(ScheduledFuture.class);
        });
        try (Workspace old = workspace("same"); Workspace replacement = workspace("same");
             ResultCleanupScheduler cleanup = new ResultCleanupScheduler(scheduler)) {
            old.browserDisconnected(); cleanup.disconnected(old);
            EditorSession editor = replacement.editors().create(); UUID id = retain(editor);
            replacement.browserDisconnected(); cleanup.disconnected(replacement);
            timers.get(0).run(); assertTrue(editor.hasExecution(id));
            timers.get(1).run(); assertFalse(editor.hasExecution(id));
        }
    }

    @Test void releasesOnlyCapturedResultsAndTheirFilesAndIsIdempotent() throws Exception {
        try (Workspace workspace = workspace("files")) {
            EditorSession editor = workspace.editors().create();
            editor.rename("SQL draft stays");
            UUID old = retain(editor);
            String token = workspace.storeLargeValueDraft(editor.id().toString(), old, 0, 0,
                    new ByteArrayInputStream(new byte[] {1}), 1);
            Path file = workspace.requireLargeValueDraft(token, editor.id().toString(), old, 0, 0);
            assertTrue(editor.beginTransactionOperation());
            workspace.releaseAbandonedResults();
            editor.endTransactionOperation();
            UUID current = retain(editor);
            workspace.retryResultCleanup(); workspace.retryResultCleanup();
            assertFalse(editor.hasExecution(old)); assertFalse(Files.exists(file));
            assertTrue(editor.hasExecution(current)); assertEquals(current, editor.lastExecutionId());
            assertEquals("SQL draft stays", editor.title());
        }
    }

    @Test void protectsResultChangesUntilRollbackAndKeepsProtectionOnReconnect() throws Exception {
        try (Workspace workspace = workspace("changes")) {
            EditorSession editor = workspace.editors().create(); UUID id = retain(editor);
            editor.recordResultChanges(id, 0, Collections.singletonList(new QueryRunner.RowChange(0,
                    Collections.singletonList(new QueryRunner.CellChange(0, "changed")))));
            workspace.browserDisconnected(); workspace.releaseDisconnectedResults(workspace.disconnectionGeneration());
            assertTrue(editor.hasExecution(id)); assertTrue(editor.resultChangesDirty());
            workspace.browserConnected(); editor.rollbackResultChanges(); workspace.retryResultCleanup();
            assertTrue(editor.hasExecution(id), "reconnected pages retain protected results");
            workspace.releaseAbandonedResults(); assertFalse(editor.hasExecution(id));
        }
    }

    @Test void protectsUncommittedJdbcTransactionWithoutCommittingOrRollingItBack() throws Exception {
        try (Workspace workspace = workspace("transaction")) {
            final Connection jdbc = DriverManager.getConnection("jdbc:sqlite::memory:");
            jdbc.setAutoCommit(false);
            jdbc.createStatement().execute("create table test(value integer)"); jdbc.commit();
            DatabaseSession session = new DatabaseSession() {
                public Connection jdbcConnection() { return jdbc; }
                public String currentCatalog() { return ""; }
                public void close() throws java.sql.SQLException { jdbc.close(); }
            };
            EditorSession editor = workspace.editors().create(); UUID id = retain(editor);
            QueryRunner runner = new QueryRunner(session); editor.attachRunner(runner);
            String sql = "insert into test values (1)";
            runner.execute(Collections.singletonList(new SqlStatement(sql, 0, sql.length(), StatementType.INSERT)), true).join();
            assertTrue(editor.transactionDirty());
            assertFalse(workspace.gcBusy(), "an idle transaction alone does not block collection of other results");
            assertTrue(editor.beginTransactionOperation()); assertTrue(workspace.gcBusy()); editor.endTransactionOperation();
            workspace.releaseAbandonedResults(); assertTrue(editor.hasExecution(id));
            assertTrue(editor.transactionDirty());
            runner.rollback().join(); workspace.retryResultCleanup(); assertFalse(editor.hasExecution(id));
        }
    }

    @Test void defersAnInFlightResultAndDoesNotCaptureNewQueriesAfterDisconnect() throws Exception {
        try (Workspace workspace = workspace("running")) {
            EditorSession editor = workspace.editors().create(); UUID old = UUID.randomUUID();
            assertTrue(editor.beginExecution(old));
            workspace.browserDisconnected();
            workspace.releaseDisconnectedResults(workspace.disconnectionGeneration());
            complete(editor, old);
            UUID current = retain(editor);
            workspace.retryResultCleanup();
            assertFalse(editor.hasExecution(old)); assertTrue(editor.hasExecution(current));
        }
    }

    @Test void waitsForExportsBeforeReleasingCapturedRows() throws Exception {
        try (Workspace workspace = workspace("export")) {
            EditorSession editor = workspace.editors().create(); UUID id = retain(editor);
            CountDownLatch started = new CountDownLatch(1), finish = new CountDownLatch(1);
            workspace.startTask("export", task -> { started.countDown(); finish.await(2, TimeUnit.SECONDS); return null; });
            assertTrue(started.await(1, TimeUnit.SECONDS));
            workspace.releaseAbandonedResults(); assertTrue(editor.hasExecution(id));
            finish.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (editor.hasExecution(id) && System.nanoTime() < deadline) Thread.yield();
            assertFalse(editor.hasExecution(id));
        }
    }

    @Test void streamingExportsHoldResultsUntilFinishedAndNotifyOnlyAfterRelease() throws Exception {
        try (Workspace workspace = workspace("streaming-export")) {
            List<Integer> released = new ArrayList<Integer>();
            workspace.editors().setResultReleaseListener(released::add);
            EditorSession editor = workspace.editors().create(); UUID id = retain(editor);
            workspace.beginResultExport(editor, id);
            workspace.releaseAbandonedResults();
            assertTrue(editor.hasExecution(id)); assertTrue(released.isEmpty()); assertTrue(workspace.gcBusy());
            workspace.endResultExport(editor, id);
            assertFalse(editor.hasExecution(id)); assertEquals(Collections.singletonList(1), released);
            assertFalse(workspace.gcBusy()); workspace.retryResultCleanup(); assertEquals(1, released.size());
        }
    }

    @Test void replacementDefersOnlyExportedExecutions() throws Exception {
        try (Workspace workspace = workspace("replacement-export")) {
            List<Integer> released = new ArrayList<Integer>(); workspace.editors().setResultReleaseListener(released::add);
            EditorSession editor = workspace.editors().create(); UUID held = retain(editor); UUID other = retain(editor);
            workspace.beginResultExport(editor, held);
            UUID next = UUID.randomUUID(); assertTrue(editor.beginExecution(next, false));
            assertTrue(editor.hasExecution(held)); assertFalse(editor.hasExecution(other));
            assertEquals(Collections.singletonList(1), released);
            workspace.endResultExport(editor, held);
            assertFalse(editor.hasExecution(held)); assertEquals(Arrays.asList(1, 1), released);
            editor.endExecution(next);
        }
    }

    @Test void replacingAResultDropsTheLastExecutionReferenceBeforeTheNewQueryCompletes() throws Exception {
        try (Workspace workspace = workspace("replacement")) {
            EditorSession editor = workspace.editors().create(); UUID old = retain(editor);
            UUID current = UUID.randomUUID();
            assertTrue(editor.beginExecution(current, false));
            assertFalse(editor.hasExecution(old)); assertNull(editor.lastExecution()); assertNull(editor.lastExecutionId());
            editor.endExecution(current);
        }
    }
}
