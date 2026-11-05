package com.dbstudio.desktop.files;

import com.sun.jna.platform.FileUtils;
import java.io.IOException;
import java.nio.file.Path;

/** Never falls back to permanent deletion. Kept injectable for filesystem tests. */
public class SystemTrash {
    public void move(Path path) throws IOException {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (!(os.contains("mac") || os.contains("windows")) || !FileUtils.getInstance().hasTrash())
            throw new FileOperationException("TRASH_UNAVAILABLE", "当前系统不支持回收站，文件未删除");
        FileUtils.getInstance().moveToTrash(path.toFile());
    }
}
