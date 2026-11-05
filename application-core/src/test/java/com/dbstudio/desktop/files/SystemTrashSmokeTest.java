package com.dbstudio.desktop.files;

import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Opt-in native macOS smoke test. The disposable item is restored immediately after verification. */
class SystemTrashSmokeTest {
    @TempDir Path directory;
    @Test
    @EnabledIfSystemProperty(named="dbstudio.test.systemTrash",matches="true")
    void recyclesAndRestoresDisposableDirectoryOnMac() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").toLowerCase().contains("mac"));
        Path source=Files.createDirectory(directory.toRealPath().resolve("dbstudio-trash-smoke-"+UUID.randomUUID()));
        Files.write(source.resolve("test.sql"),"select 1".getBytes(StandardCharsets.UTF_8));
        Path recycled=Paths.get(System.getProperty("user.home"),".Trash",source.getFileName().toString());
        try {
            new SystemTrash().move(source);
            assertFalse(Files.exists(source)); assertTrue(Files.exists(recycled.resolve("test.sql")));
        } finally {
            if(Files.exists(recycled)) Files.move(recycled,source);
        }
        assertEquals("select 1",new String(Files.readAllBytes(source.resolve("test.sql")),StandardCharsets.UTF_8));
    }
}
