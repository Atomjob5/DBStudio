package com.dbstudio.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ResultExportTaskStoreTest {
    @TempDir
    Path tempDir;

    @Test
    void supportsCompletionDownloadAndDeletesAfterClose() throws Exception {
        Path file = tempDir.resolve("export-1.xlsx");
        Files.write(file, "xlsx-bytes".getBytes(StandardCharsets.UTF_8));
        ResultExportTaskStore store = new ResultExportTaskStore(60_000L);

        ResultExportTaskStore.ExportHandle handle = store.register(
                "task-1", "dbstudio-full-result.xlsx", "excel", "full", "OB_PROD", file);
        assertThrows(ApiException.class, () -> store.requireDownloadable("task-1"));

        long expiresAt = handle.markCompleted(10L);
        assertTrue(expiresAt > System.currentTimeMillis());

        ResultExportTaskStore.DownloadableExport downloadable = store.requireDownloadable("task-1");
        assertEquals("dbstudio-full-result.xlsx", downloadable.filename());
        assertEquals("excel", downloadable.format());
        assertEquals(10L, downloadable.size());

        store.close();
        assertFalse(Files.exists(file));
        assertThrows(ApiException.class, () -> store.requireDownloadable("task-1"));
    }

    @Test
    void cancelsActiveStatementAndDeletesTemporaryFile() throws Exception {
        Path file = tempDir.resolve("export-cancel.csv");
        Files.write(file, "partial".getBytes(StandardCharsets.UTF_8));
        AtomicBoolean statementCancelled = new AtomicBoolean();
        Statement proxyStatement = (Statement) Proxy.newProxyInstance(
                Statement.class.getClassLoader(),
                new Class<?>[] { Statement.class },
                (proxy, method, args) -> {
                    if ("cancel".equals(method.getName())) {
                        statementCancelled.set(true);
                        return null;
                    }
                    return null;
                });

        try (ResultExportTaskStore store = new ResultExportTaskStore(60_000L)) {
            ResultExportTaskStore.ExportHandle handle = store.register(
                    "task-2", "dbstudio-full-result.csv", "csv", "full", "OB_PROD", file);
            handle.setActiveStatement(proxyStatement);

            assertTrue(store.cancel("task-2"));
            assertTrue(handle.isCancelled());
            assertTrue(statementCancelled.get());

            handle.markCancelled();
            assertFalse(Files.exists(file));
            assertThrows(ApiException.class, () -> store.requireDownloadable("task-2"));
        }
    }
}
