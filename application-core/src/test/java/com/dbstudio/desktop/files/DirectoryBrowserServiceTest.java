package com.dbstudio.desktop.files;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermission;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class DirectoryBrowserServiceTest {
    @TempDir Path temporary;
    private Path home;
    private DirectoryBrowserService browser;
    @BeforeEach void setup() throws Exception {
        home=temporary.toRealPath(); browser=new DirectoryBrowserService(home,Arrays.asList(home.getRoot(),home.resolve("offline-disk")));
    }
    @Test @SuppressWarnings("unchecked") void listsExistingShortcutsAndRootsIncludingUnavailableVolumes() throws Exception {
        Files.createDirectory(home.resolve("Documents")); Files.createDirectory(home.resolve("Downloads"));
        List<Map<String,Object>> locations=(List<Map<String,Object>>)browser.directoryRoots().get("locations");
        assertEquals(home.toString(),locations.get(0).get("path"));
        assertTrue(locations.stream().anyMatch(e -> "文档".equals(e.get("name"))));
        assertFalse(locations.stream().anyMatch(e -> "桌面".equals(e.get("name"))));
        assertTrue(locations.stream().anyMatch(e -> "root".equals(e.get("kind")) && Boolean.FALSE.equals(e.get("selectable"))));
    }
    @Test @SuppressWarnings("unchecked") void browsesOneLevelOnlyWithBreadcrumbsAndOptionalHiddenFolders() throws Exception {
        Path folder=Files.createDirectories(home.resolve("中文目录/next"));
        Files.createDirectory(home.resolve(".hidden")); Files.write(home.resolve("file.sql"),new byte[]{1});
        Map<String,Object> result=browser.browseDirectories(home.toString(),false);
        List<Map<String,Object>> entries=(List<Map<String,Object>>)result.get("entries");
        assertEquals(1,entries.size()); assertEquals("中文目录",entries.get(0).get("name"));
        assertFalse(entries.get(0).containsKey("children")); assertFalse(entries.get(0).containsKey("content"));
        assertEquals(2,((List<?>)browser.browseDirectories(home.toString(),true).get("entries")).size());
        Map<String,Object> nested=browser.browseDirectories(folder.toString(),false);
        List<Map<String,Object>> crumbs=(List<Map<String,Object>>)nested.get("ancestors");
        assertEquals(folder.toString(),crumbs.get(crumbs.size()-1).get("path"));
        assertEquals(folder.getParent().toString(),nested.get("parent"));
        assertEquals(home.getRoot().toString(),crumbs.get(0).get("path"));
    }
    @Test @SuppressWarnings("unchecked") void refusesSymlinkTraversalAndMarksDirectoryLinksDisabled() throws Exception {
        Path folder=Files.createDirectory(home.resolve("folder")),link=home.resolve("link");
        try { Files.createSymbolicLink(link,folder); } catch(UnsupportedOperationException | IOException e) { Assumptions.assumeTrue(false,"Symbolic links unavailable"); }
        List<Map<String,Object>> entries=(List<Map<String,Object>>)browser.browseDirectories(home.toString(),false).get("entries");
        Map<String,Object> linked=entries.stream().filter(e -> "link".equals(e.get("name"))).findFirst().get();
        assertEquals(false,linked.get("selectable")); assertEquals(true,linked.get("symlink")); assertNotNull(linked.get("reason"));
        assertEquals("SYMLINK_UNSUPPORTED",assertThrows(FileOperationException.class,() -> browser.browseDirectories(link.toString(),false)).code());
    }
    @Test void rejectsRelativePathsFilesAndDeletedDirectoriesWithoutChangingDisk() throws Exception {
        assertEquals("INVALID_PATH",assertThrows(FileOperationException.class,() -> browser.browseDirectories("relative",false)).code());
        Path file=home.resolve("test.sql"); Files.write(file,new byte[]{1});
        assertEquals("NOT_DIRECTORY",assertThrows(FileOperationException.class,() -> browser.browseDirectories(file.toString(),false)).code());
        Path removed=Files.createDirectory(home.resolve("removed")); browser.browseDirectories(removed.toString(),false); Files.delete(removed);
        assertThrows(NoSuchFileException.class,() -> browser.browseDirectories(removed.toString(),false));
        assertArrayEquals(new byte[]{1},Files.readAllBytes(file));
    }
    @Test @SuppressWarnings("unchecked") void marksUnreadableFoldersAndDoesNotBrowseThem() throws Exception {
        Assumptions.assumeTrue(Files.getFileStore(home).supportsFileAttributeView("posix"));
        Path locked=Files.createDirectory(home.resolve("locked")); Set<PosixFilePermission> original=Files.getPosixFilePermissions(locked);
        try {
            Files.setPosixFilePermissions(locked,Collections.emptySet());
            Assumptions.assumeFalse(Files.isReadable(locked),"Privileged user bypasses filesystem permissions");
            Map<String,Object> entry=((List<Map<String,Object>>)browser.browseDirectories(home.toString(),false).get("entries")).get(0);
            assertEquals(false,entry.get("selectable")); assertNotNull(entry.get("reason"));
            assertThrows(AccessDeniedException.class,() -> browser.browseDirectories(locked.toString(),false));
        } finally { Files.setPosixFilePermissions(locked,original); }
    }
}
