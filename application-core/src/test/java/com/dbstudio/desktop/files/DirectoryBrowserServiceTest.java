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
    @Test @SuppressWarnings("unchecked") void browsesDirectoriesAndFilteredFilesBeforeListingHiddenAndSymlinkRules() throws Exception {
        Path sub=Files.createDirectory(home.resolve("sub")),db=Files.write(home.resolve("app.DB"),new byte[]{1,2,3});
        Files.write(home.resolve("notes.txt"),new byte[]{4}); Files.write(home.resolve(".hidden.sqlite"),new byte[]{5});
        Map<String,Object> result=browser.browseFiles(home.toString(),false,Arrays.asList(".db",".sqlite"));
        List<Map<String,Object>> entries=(List<Map<String,Object>>)result.get("entries");
        assertEquals(2,entries.size());
        assertEquals("sub",entries.get(0).get("name")); assertEquals("directory",entries.get(0).get("kind"));
        assertEquals(true,entries.get(0).get("selectable"));
        assertEquals("app.DB",entries.get(1).get("name")); assertEquals("file",entries.get(1).get("kind"));
        assertEquals(true,entries.get(1).get("selectable")); assertEquals(3L,((Number)entries.get(1).get("size")).longValue());
        assertEquals(db.toString(),entries.get(1).get("path"));
        List<Map<String,Object>> withHidden=(List<Map<String,Object>>)browser.browseFiles(home.toString(),true,Arrays.asList("db","sqlite")).get("entries");
        assertEquals(3,withHidden.size());
        Path link=home.resolve("link.sqlite");
        try { Files.createSymbolicLink(link,db); } catch(UnsupportedOperationException | IOException e) { return; }
        List<Map<String,Object>> afterLink=(List<Map<String,Object>>)browser.browseFiles(home.toString(),false,Arrays.asList(".db",".sqlite")).get("entries");
        Map<String,Object> linked=afterLink.stream().filter(e -> "link.sqlite".equals(e.get("name"))).findFirst().get();
        assertEquals("file",linked.get("kind")); assertEquals(false,linked.get("selectable")); assertEquals(true,linked.get("symlink"));
    }
}
