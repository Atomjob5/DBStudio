package com.dbstudio.desktop.files;

import com.dbstudio.desktop.persistence.AppDatabase;
import com.dbstudio.desktop.persistence.WorkspaceRepository;
import com.dbstudio.desktop.persistence.WorkspaceRepository.EditorDraft;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.dbstudio.desktop.files.FileWorkspaceService.*;

class FileWorkspaceServiceTest {
    @TempDir Path temporary;
    private AppDatabase database;
    private FileWorkspaceRepository repository;
    private FileWorkspaceService files;
    private Path root;
    private String id;
    private Path trashed;
    @BeforeEach void setup() throws Exception {
        temporary=temporary.toRealPath(); root=Files.createDirectory(temporary.resolve("scripts"));
        database=new AppDatabase(temporary.resolve("data")); repository=new FileWorkspaceRepository(database,new ObjectMapper());
        files=new FileWorkspaceService(repository,new SystemTrash() {
            @Override public void move(Path path) { trashed=path; }
        });
        id=text(files.configure("workspace","",map("name","脚本","directory",root.toString(),"extensions","")),"id");
    }
    @AfterEach void close() throws Exception { files.close(); database.close(); }
    @SuppressWarnings("unchecked") private Map<String,Object> ref(Map<String,Object> doc) { return (Map<String,Object>)doc.get("reference"); }
    @Test void rootsFiltersAndOfflineSettingsArePersistentAndIsolated() throws Exception {
        Files.write(root.resolve("a.SQL"),new byte[0]); Files.write(root.resolve("a.txt"),new byte[0]); Files.createDirectory(root.resolve("nested"));
        assertEquals(3,files.list("workspace",id,"",false).size());
        files.configure("workspace",id,map("name","数据库脚本","extensions","*.SQL, sql; .pkb"));
        assertEquals(Arrays.asList(".sql",".pkb"),files.roots("workspace").get(0).get("extensions"));
        assertEquals(2,files.list("workspace",id,"",false).size());
        assertTrue(files.roots("other-workspace").isEmpty());
        Files.move(root,root.resolveSibling("offline"));
        assertEquals(false,files.roots("workspace").get(0).get("online"));
        files.configure("workspace",id,map("name","离线目录","extensions",""));
        assertEquals("离线目录",files.roots("workspace").get(0).get("name"));
        files.removeRoot("workspace",id); assertTrue(files.roots("workspace").isEmpty());
        assertTrue(Files.exists(root.resolveSibling("offline/a.txt")));
    }
    @Test void directoryEntriesExposeFileTimesWithoutFollowingLinks() throws Exception {
        Path file=Files.write(root.resolve("time.sql"),new byte[0]);
        java.nio.file.attribute.FileTime time=java.nio.file.attribute.FileTime.fromMillis(1234567890000L);
        Files.setLastModifiedTime(file,time);
        Map<String,Object> entry=files.list("workspace",id,"",false).get(0);
        assertEquals(1234567890000L,((Number)entry.get("modifiedAt")).longValue());
        assertTrue(entry.get("createdAt")==null || ((Number)entry.get("createdAt")).longValue()>0);
        try { Files.createSymbolicLink(root.resolve("link.sql"),file); }
        catch(UnsupportedOperationException | IOException e) { return; }
        Map<String,Object> link=files.list("workspace",id,"",false).stream().filter(v -> "link.sql".equals(v.get("name"))).findFirst().get();
        assertEquals(true,link.get("symlink"));
        assertEquals(Files.readAttributes(root.resolve("link.sql"),java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS).lastModifiedTime().toMillis(),((Number)link.get("modifiedAt")).longValue());
    }
    @Test void savePreservesBomAndCrLfAndRejectsConflictsAndExistingTargets() throws Exception {
        Path path=root.resolve("query.sql"); Files.write(path,"\ufeffselect 1;\r\n".getBytes(StandardCharsets.UTF_8));
        Map<String,Object> original=ref(files.read("workspace",id,"query.sql"));
        Map<String,Object> body=new LinkedHashMap<String,Object>(original); body.put("content","select 2;\n");
        files.save("workspace",id,body);
        assertEquals("\ufeffselect 2;\r\n",new String(Files.readAllBytes(path),StandardCharsets.UTF_8));
        assertEquals("FILE_CONFLICT",assertThrows(FileOperationException.class,() -> files.save("workspace",id,body)).code());
        body.put("overwrite",true); files.save("workspace",id,body);
        body.put("create",true);
        assertEquals("FILE_EXISTS",assertThrows(FileOperationException.class,() -> files.save("workspace",id,body)).code());
        assertEquals(1,files.recent("workspace").size());
    }
    @Test void rejectsTraversalLinksBinaryInvalidUtf8AndOversizedFiles() throws Exception {
        assertThrows(FileOperationException.class,() -> files.read("workspace",id,"../outside.sql"));
        assertThrows(FileOperationException.class,() -> files.trash("workspace",id,""));
        Files.write(root.resolve("binary"),new byte[]{0,1,2});
        assertEquals("BINARY_FILE",assertThrows(FileOperationException.class,() -> files.read("workspace",id,"binary")).code());
        Files.write(root.resolve("invalid"),new byte[]{(byte)0xff});
        assertEquals("INVALID_ENCODING",assertThrows(FileOperationException.class,() -> files.read("workspace",id,"invalid")).code());
        Files.write(root.resolve("large"),new byte[MAX_BYTES+1]);
        assertEquals("FILE_TOO_LARGE",assertThrows(FileOperationException.class,() -> files.read("workspace",id,"large")).code());
        try { Files.createSymbolicLink(root.resolve("link"),temporary); }
        catch(UnsupportedOperationException | IOException e) { return; }
        assertTrue(files.list("workspace",id,"",false).stream().anyMatch(v -> Boolean.TRUE.equals(v.get("symlink"))));
        assertThrows(FileOperationException.class,() -> files.create("workspace",id,map("parent","link","name","new.sql")));
    }
    @Test void trashDelegatesEntireDirectoryWithoutFilteringAndFailureNeverDeletes() throws Exception {
        Path folder=Files.createDirectory(root.resolve("folder")); Files.write(folder.resolve("hidden.bin"),new byte[]{1});
        files.configure("workspace",id,map("name","scripts","extensions","sql"));
        files.trash("workspace",id,"folder"); assertEquals(folder,trashed);
        assertTrue(Files.exists(folder.resolve("hidden.bin")));
        FileWorkspaceService failing=new FileWorkspaceService(repository,new SystemTrash() {
            @Override public void move(Path path) throws IOException { throw new IOException("trash failed"); }
        });
        try { assertThrows(IOException.class,() -> failing.trash("workspace",id,"folder")); assertTrue(Files.exists(folder)); }
        finally { failing.close(); }
    }
    @Test void copyMoveRebasesRecoveryCheckpointAndRecentFiles() throws Exception {
        Path folder=Files.createDirectory(root.resolve("folder")); Files.write(folder.resolve("query.sql"),"select 1".getBytes(StandardCharsets.UTF_8));
        Map<String,Object> reference=ref(files.read("workspace",id,"folder/query.sql"));
        WorkspaceRepository workspaces=new WorkspaceRepository(database);
        workspaces.create("workspace","uuid","machine","test");
        workspaces.saveDraft(new EditorDraft("workspace","editor","run","query.sql","select 1",0,"query.sql",folder.resolve("query.sql").toString(),null,false,true,"none",null,new ObjectMapper().writeValueAsString(reference)));
        Path destination=Files.createDirectory(temporary.resolve("destination"));
        String other=text(files.configure("workspace","",map("name","target","directory",destination.toString())),"id");
        FileWorkspaceService copying=new FileWorkspaceService(repository,new SystemTrash(),true);
        try {
            Map<String,Object> task=copying.move("workspace",id,map("path","folder","targetRootId",other,"targetDirectory",""));
            Map<String,Object> done=awaitTask(copying,text(task,"id"));
            assertEquals("complete",done.get("status"),String.valueOf(done));
            assertFalse(Files.exists(folder)); assertTrue(Files.exists(destination.resolve("folder/query.sql")));
            assertTrue(workspaces.checkpoints("workspace").get(0).fileReference().contains(other));
            assertTrue(workspaces.recoveryDrafts("workspace").get(0).filePath().startsWith(destination.toString()));
            assertEquals(other,copying.recent("workspace").get(0).get("rootId"));
            copying.persistDraft(workspaces,new EditorDraft("workspace","editor","run","query.sql","local changes",0,"query.sql",
                    folder.resolve("query.sql").toString(),null,true,true,"none",null,new ObjectMapper().writeValueAsString(reference)));
            assertTrue(workspaces.recoveryDrafts("workspace").get(0).filePath().startsWith(destination.toString()));
            assertEquals("local changes",workspaces.recoveryDrafts("workspace").get(0).sqlText());
        } finally { copying.close(); }
    }
    @Test void interruptedCopyRetainsSourceAndResumesAfterRestart() throws Exception {
        Path folder=Files.createDirectory(root.resolve("source")); Files.write(folder.resolve("a.sql"),new byte[]{1});
        Path target=root.resolve("target"); String taskId=UUID.randomUUID().toString();
        Path staging=Files.createDirectory(root.resolve(".dbstudio-move-"+taskId)); Files.write(staging.resolve("partial"),new byte[]{2});
        repository.put("workspace","move",map("id",taskId,"workspaceId","workspace","source",folder.toString(),"target",target.toString(),
                "sourceRootId",id,"targetRootId",id,"targetPath","target","stage","copying","status","running"));
        FileWorkspaceService restarted=new FileWorkspaceService(repository,new SystemTrash(),true);
        try {
            assertEquals("interrupted",restarted.tasks("workspace").get(0).get("status"));
            assertThrows(FileOperationException.class,() -> restarted.create("workspace",id,map("parent","source","name","blocked.sql")));
            restarted.resume("workspace",taskId); assertEquals("complete",awaitTask(restarted,taskId).get("status"));
            assertTrue(Files.exists(target.resolve("a.sql"))); assertFalse(Files.exists(folder)); assertFalse(Files.exists(staging));
        } finally { restarted.close(); }
    }
    @Test void refusesSelfMovesAndExistingDestinations() throws Exception {
        Files.createDirectory(root.resolve("source")); Files.createDirectory(root.resolve("target"));
        assertThrows(FileOperationException.class,() -> files.move("workspace",id,map("path","source","targetRootId",id,"targetDirectory","source")));
        assertEquals("FILE_EXISTS",assertThrows(FileOperationException.class,() -> files.move("workspace",id,map("path","source","targetRootId",id,"targetDirectory","","name","target"))).code());
    }
    @Test void versionFiveMigrationKeepsOldDraftsWithoutInventingPaths() throws Exception {
        Path legacy=temporary.resolve("legacy");
        try(AppDatabase db=new AppDatabase(legacy)) {
            WorkspaceRepository workspaces=new WorkspaceRepository(db);
            workspaces.create("legacy","uuid","machine","legacy");
            workspaces.saveDraft(new EditorDraft("legacy","old-editor","run","same.sql","select '草稿'",0,
                    "same.sql","same.sql",null,true,true,"none",null));
            try(java.sql.Statement statement=db.connection().createStatement()) {
                statement.execute("DROP TABLE workspace_file_record");
                statement.execute("ALTER TABLE workspace_editor_recovery DROP COLUMN file_reference");
                statement.execute("ALTER TABLE workspace_editor_checkpoint DROP COLUMN file_reference");
                statement.execute("DELETE FROM schema_version WHERE version=6");
            }
        }
        try(AppDatabase db=new AppDatabase(legacy)) {
            EditorDraft draft=new WorkspaceRepository(db).recoveryDrafts("legacy").get(0);
            assertEquals("same.sql",draft.filePath()); assertEquals("select '草稿'",draft.sqlText());
            assertNull(draft.fileReference());
        }
    }
    @Test void changedTargetDuringInterruptedCleanupRetainsTheSource() throws Exception {
        Path source=root.resolve("source.sql"),target=root.resolve("target.sql");
        Files.write(source,"original".getBytes(StandardCharsets.UTF_8)); Files.write(target,"changed".getBytes(StandardCharsets.UTF_8));
        String taskId=UUID.randomUUID().toString();
        repository.put("workspace","move",map("id",taskId,"workspaceId","workspace","source",source.toString(),"target",target.toString(),
                "sourceRootId",id,"targetRootId",id,"targetPath","target.sql","stage","cleaning","status","interrupted", "manifest",Collections.singletonMap("","expected-original-digest")));
        FileWorkspaceService restarted=new FileWorkspaceService(repository,new SystemTrash(),true);
        try {
            restarted.resume("workspace",taskId);
            assertEquals("interrupted",awaitTask(restarted,taskId).get("status"));
            assertEquals("original",new String(Files.readAllBytes(source),StandardCharsets.UTF_8));
            assertEquals("changed",new String(Files.readAllBytes(target),StandardCharsets.UTF_8));
        } finally { restarted.close(); }
    }
    @Test void changesDirectoryOnlyAfterReferencesCloseAndKeepsOldDiskFiles() throws Exception {
        Path oldFile=root.resolve("same.sql"); Files.write(oldFile,"old content".getBytes(StandardCharsets.UTF_8));
        Map<String,Object> reference=ref(files.read("workspace",id,"same.sql"));
        WorkspaceRepository workspaces=new WorkspaceRepository(database); workspaces.create("workspace","uuid","machine","test");
        workspaces.saveDraft(new EditorDraft("workspace","editor","run","same.sql","unsaved",0,"same.sql",oldFile.toString(),
                null,true,true,"active",null,new ObjectMapper().writeValueAsString(reference)));
        Path next=Files.createDirectory(temporary.resolve("replacement")); Files.write(next.resolve("same.sql"),"new content".getBytes(StandardCharsets.UTF_8));
        Map<String,Object> body=map("name","new root","directory",next.toString(),"previousDirectory",root.toString(),"extensions","SQL, .custom");
        assertEquals(true,files.validateConfiguration("workspace",id,body).get("changed"));
        assertEquals("ROOT_EDITORS_OPEN",assertThrows(FileOperationException.class,() -> files.configure("workspace",id,body)).code());
        assertEquals(root.toString(),files.roots("workspace").get(0).get("directory"));
        workspaces.removeEditor("workspace","editor");
        Map<String,Object> changed=files.configure("workspace",id,body);
        assertEquals(id,changed.get("id")); assertEquals(next.toString(),changed.get("directory"));
        assertEquals(Arrays.asList(".sql",".custom"),changed.get("extensions")); assertTrue(files.recent("workspace").isEmpty());
        assertEquals("old content",new String(Files.readAllBytes(oldFile),StandardCharsets.UTF_8));
        assertEquals("new content",new String(Files.readAllBytes(next.resolve("same.sql")),StandardCharsets.UTF_8));
        assertEquals("ROOT_CHANGED",assertThrows(FileOperationException.class,() -> files.configure("workspace",id,body)).code());
    }
    @Test void revalidatesDirectoryBeforeCommitAndRefusesDuplicateAndBusyRoots() throws Exception {
        Path next=Files.createDirectory(temporary.resolve("next"));
        Map<String,Object> body=map("name","new","directory",next.toString());
        files.validateConfiguration("workspace",id,body); Files.delete(next);
        assertThrows(java.nio.file.NoSuchFileException.class,() -> files.configure("workspace",id,body));
        assertEquals(root.toString(),files.roots("workspace").get(0).get("directory"));
        Files.createDirectory(next); files.configure("workspace","",body);
        assertEquals("DUPLICATE_ROOT",assertThrows(FileOperationException.class,() -> files.validateConfiguration("workspace",id,body)).code());
        Path free=Files.createDirectory(temporary.resolve("free"));
        repository.put("workspace","move",map("id","busy","workspaceId","workspace","source",root.resolve("source").toString(),
                "target",root.resolve("target").toString(),"status","interrupted","stage","copying"));
        try(FileWorkspaceService restarted=new FileWorkspaceService(repository,new SystemTrash())) {
            assertEquals("FILE_BUSY",assertThrows(FileOperationException.class,() -> restarted.configure("workspace",id,map("name","new","directory",free.toString()))).code());
        }
    }
    @Test void folderColorsValidatePersistMoveAndClearWithoutChangingFiles() throws Exception {
        Files.createDirectories(root.resolve("parent/child"));
        Files.write(root.resolve("file.sql"),new byte[0]);
        files.configure("workspace",id,map("name","脚本","color","#ABCDEF"));
        assertEquals("#abcdef",files.roots("workspace").get(0).get("color"));
        files.setFolderColor("workspace",id,"parent","#123456");
        files.setFolderColor("workspace",id,"parent/child","#654321");
        assertEquals(2,files.folderColors("workspace").size());
        assertTrue(files.folderColors("other").isEmpty());
        assertEquals("INVALID_COLOR",assertThrows(FileOperationException.class,() -> files.setFolderColor("workspace",id,"parent","red")).code());
        assertThrows(FileOperationException.class,() -> files.setFolderColor("workspace",id,"../escape","#123456"));
        assertEquals("NOT_DIRECTORY",assertThrows(FileOperationException.class,() -> files.setFolderColor("workspace",id,"file.sql","#123456")).code());
        Path destination=Files.createDirectory(temporary.resolve("destination"));
        String target=text(files.configure("workspace","",map("name","目标","directory",destination.toString())),"id");
        Map<String,Object> task=files.move("workspace",id,map("path","parent","targetRootId",target,"targetDirectory","","name","renamed"));
        assertEquals("complete",awaitTask(files,text(task,"id")).get("status"));
        assertTrue(files.folderColors("workspace").stream().allMatch(c -> target.equals(c.get("rootId")) && text(c,"path").startsWith("renamed")));
        repository.relocateFolderColors("workspace",files.tasks("workspace").get(0));
        assertEquals(2,files.folderColors("workspace").size());
        try(FileWorkspaceService reopened=new FileWorkspaceService(repository,new SystemTrash())) {
            assertEquals(2,reopened.folderColors("workspace").size());
        }
        files.setFolderColor("workspace",target,"renamed/child","");
        assertEquals(1,files.folderColors("workspace").size());
        files.removeRoot("workspace",target); assertTrue(files.folderColors("workspace").isEmpty());
        assertTrue(Files.isDirectory(destination.resolve("renamed/child")));
    }
    @Test void folderColorsAreClearedOnRootReplacementAndLockedDuringPendingMove() throws Exception {
        Files.createDirectory(root.resolve("folder")); files.setFolderColor("workspace",id,"folder","#123456");
        Path next=Files.createDirectory(temporary.resolve("next-color"));
        files.configure("workspace",id,map("name","新目录","directory",next.toString()));
        assertTrue(files.folderColors("workspace").isEmpty());
        Files.createDirectory(next.resolve("folder"));
        repository.put("workspace","move",map("id","color-busy","source",next.resolve("folder").toString(),"target",next.resolve("target").toString(),"status","interrupted"));
        try(FileWorkspaceService restarted=new FileWorkspaceService(repository,new SystemTrash())) {
            assertEquals("FILE_BUSY",assertThrows(FileOperationException.class,() -> restarted.setFolderColor("workspace",id,"folder","#123456")).code());
        }
    }
    @Test void interruptedPublishedMoveRestoresColorsFromJournal() throws Exception {
        Files.createDirectories(root.resolve("before/child")); files.setFolderColor("workspace",id,"before/child","#abcdef");
        Files.move(root.resolve("before"),root.resolve("after"));
        repository.put("workspace","move",map("id","color-recovery","workspaceId","workspace","source",root.resolve("before").toString(),
                "target",root.resolve("after").toString(),"sourceRootId",id,"targetRootId",id,"targetPath","after","stage","published","status","interrupted",
                "folderColors",Collections.singletonList(map("oldId",id+":before/child","path","after/child","color","#abcdef"))));
        try(FileWorkspaceService restarted=new FileWorkspaceService(repository,new SystemTrash())) {
            restarted.resume("workspace","color-recovery");
            assertEquals("complete",awaitTask(restarted,"color-recovery").get("status"));
            assertEquals("after/child",restarted.folderColors("workspace").get(0).get("path"));
        }
    }
    private Map<String,Object> awaitTask(FileWorkspaceService service,String taskId) throws Exception {
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        while(System.nanoTime()<deadline) {
            for(Map<String,Object> task:service.tasks("workspace")) if(taskId.equals(task.get("id")) && !"running".equals(task.get("status"))) return task;
            Thread.sleep(10);
        }
        fail("move task timed out"); return null;
    }
}
