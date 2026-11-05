package com.dbstudio.desktop.files;

import com.dbstudio.desktop.persistence.AppDatabase;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.*;
import java.util.*;
import java.io.IOException;

/** Durable directory configuration and move journals. All database access is serialized. */
public final class FileWorkspaceRepository {
    private final Connection connection;
    private final ObjectMapper mapper;
    public FileWorkspaceRepository(AppDatabase database, ObjectMapper mapper) {
        this.connection = database.connection(); this.mapper = mapper;
    }
    public synchronized List<Map<String,Object>> list(String workspace, String kind) throws SQLException, IOException {
        List<Map<String,Object>> result = new ArrayList<Map<String,Object>>();
        try (PreparedStatement s = connection.prepareStatement(
                "SELECT json FROM workspace_file_record WHERE workspace_id=? AND kind=? ORDER BY rowid")) {
            s.setString(1, workspace); s.setString(2, kind);
            try (ResultSet r = s.executeQuery()) { while (r.next()) result.add(mapper.readValue(r.getString(1),
                    new TypeReference<LinkedHashMap<String,Object>>() {})); }
        }
        return result;
    }
    public synchronized void put(String workspace, String kind, Map<String,Object> value) throws SQLException, IOException {
        try (PreparedStatement s = connection.prepareStatement("INSERT INTO workspace_file_record(workspace_id,kind,id,json) "
                + "VALUES(?,?,?,?) ON CONFLICT(workspace_id,kind,id) DO UPDATE SET json=excluded.json")) {
            s.setString(1, workspace); s.setString(2, kind); s.setString(3, String.valueOf(value.get("id")));
            s.setString(4, mapper.writeValueAsString(value)); s.executeUpdate();
        }
    }
    public synchronized List<Map<String,Object>> pendingMoves() throws Exception {
        List<Map<String,Object>> result = new ArrayList<Map<String,Object>>();
        try (PreparedStatement s = connection.prepareStatement("SELECT json FROM workspace_file_record WHERE kind='move'");
             ResultSet r = s.executeQuery()) {
            while(r.next()) {
                Map<String,Object> task = mapper.readValue(r.getString(1), new TypeReference<LinkedHashMap<String,Object>>() {});
                if(!"complete".equals(task.get("status"))) result.add(task);
            }
        }
        return result;
    }
    /** A delayed browser draft must not undo a completed move's authoritative file association. */
    public synchronized com.dbstudio.desktop.persistence.WorkspaceRepository.EditorDraft canonicalDraft(
            com.dbstudio.desktop.persistence.WorkspaceRepository.EditorDraft draft) throws Exception {
        if(draft.fileReference()==null) return draft;
        Map<String,Object> supplied=mapper.readValue(draft.fileReference(),new TypeReference<LinkedHashMap<String,Object>>() {});
        String previous=null;
        try(PreparedStatement s=connection.prepareStatement("SELECT file_reference FROM workspace_editor_recovery WHERE workspace_id=? AND editor_id=?")) {
            s.setString(1,draft.workspaceId()); s.setString(2,draft.editorId());
            try(ResultSet r=s.executeQuery()) { if(r.next()) previous=r.getString(1); }
        }
        if(previous==null) return draft;
        Map<String,Object> stored=mapper.readValue(previous,new TypeReference<LinkedHashMap<String,Object>>() {});
        java.nio.file.Path original=java.nio.file.Paths.get(String.valueOf(supplied.get("identity")));
        java.nio.file.Path candidate=original;
        for(Map<String,Object> task:list(draft.workspaceId(),"move")) {
            if(!"complete".equals(task.get("status"))) continue;
            java.nio.file.Path source=java.nio.file.Paths.get(String.valueOf(task.get("source")));
            if(candidate.startsWith(source)) candidate=java.nio.file.Paths.get(String.valueOf(task.get("target"))).resolve(source.relativize(candidate));
        }
        if(candidate.equals(original) || !candidate.toString().equals(String.valueOf(stored.get("identity")))) return draft;
        supplied.put("identity",stored.get("identity")); supplied.put("rootId",stored.get("rootId")); supplied.put("path",stored.get("path"));
        String title=draft.title().equals(original.getFileName().toString())?candidate.getFileName().toString():draft.title();
        return new com.dbstudio.desktop.persistence.WorkspaceRepository.EditorDraft(draft.workspaceId(),draft.editorId(),draft.runId(),title,
                draft.sqlText(),draft.sortOrder(),candidate.getFileName().toString(),candidate.toString(),draft.profileId(),draft.dirty(),draft.active(),
                draft.transactionState(),draft.updatedAt(),mapper.writeValueAsString(supplied));
    }
    public synchronized void relocateEditors(String workspace, java.nio.file.Path source, java.nio.file.Path target,
                                              String rootId, String relativeTarget) throws Exception {
        for(Map<String,Object> recent:list(workspace,"recent")) {
            java.nio.file.Path old=java.nio.file.Paths.get(String.valueOf(recent.get("identity")));
            if(!old.startsWith(source)) continue;
            java.nio.file.Path next=target.resolve(source.relativize(old));
            recent.put("identity",next.toString()); recent.put("rootId",rootId); recent.put("name",next.getFileName().toString());
            recent.put("path",java.nio.file.Paths.get(relativeTarget).resolve(source.relativize(old)).toString().replace(java.io.File.separatorChar,'/'));
            put(workspace,"recent",recent);
        }
        for(String table: Arrays.asList("workspace_editor_recovery", "workspace_editor_checkpoint")) {
            List<Map<String,Object>> updates = new ArrayList<Map<String,Object>>();
            try(PreparedStatement s=connection.prepareStatement("SELECT editor_id,title,file_reference FROM "+table+" WHERE workspace_id=? AND file_reference IS NOT NULL")) {
                s.setString(1,workspace);
                try(ResultSet rows=s.executeQuery()) { while(rows.next()) {
                    Map<String,Object> ref=mapper.readValue(rows.getString("file_reference"),new TypeReference<LinkedHashMap<String,Object>>() {});
                    java.nio.file.Path old=java.nio.file.Paths.get(String.valueOf(ref.get("identity")));
                    if(!old.startsWith(source)) continue;
                    java.nio.file.Path next=target.resolve(source.relativize(old));
                    ref.put("rootId",rootId); ref.put("identity",next.toString());
                    ref.put("path",java.nio.file.Paths.get(relativeTarget).resolve(source.relativize(old)).toString().replace(java.io.File.separatorChar,'/'));
                    String title=rows.getString("title");
                    if(title.equals(old.getFileName().toString())) title=next.getFileName().toString();
                    Map<String,Object> update=new HashMap<String,Object>();
                    update.put("id",rows.getString("editor_id")); update.put("title",title); update.put("path",next.toString());
                    update.put("name",next.getFileName().toString()); update.put("reference",mapper.writeValueAsString(ref)); updates.add(update);
                } }
            }
            for(Map<String,Object> update:updates) try(PreparedStatement s=connection.prepareStatement(
                    "UPDATE "+table+" SET title=?,file_name=?,file_path=?,file_reference=? WHERE workspace_id=? AND editor_id=?")) {
                s.setString(1,String.valueOf(update.get("title"))); s.setString(2,String.valueOf(update.get("name")));
                s.setString(3,String.valueOf(update.get("path"))); s.setString(4,String.valueOf(update.get("reference")));
                s.setString(5,workspace); s.setString(6,String.valueOf(update.get("id"))); s.executeUpdate();
            }
        }
    }
    /** Replay-safe: persisted move snapshots are authoritative while related directories are locked. */
    @SuppressWarnings("unchecked")
    public synchronized void relocateFolderColors(String workspace,Map<String,Object> task) throws Exception {
        Object stored=task.get("folderColors"); if(!(stored instanceof List)) return;
        boolean auto=connection.getAutoCommit(); connection.setAutoCommit(false);
        try {
            for(Map<String,Object> entry:(List<Map<String,Object>>)stored) remove(workspace,"folderColor",String.valueOf(entry.get("oldId")));
            for(Map<String,Object> entry:(List<Map<String,Object>>)stored) {
                String root=String.valueOf(task.get("targetRootId")),path=String.valueOf(entry.get("path"));
                put(workspace,"folderColor",FileWorkspaceService.map("id",root+":"+path,"rootId",root,"path",path,"color",entry.get("color")));
            }
            connection.commit();
        } catch(Exception e) { connection.rollback(); throw e; }
        finally { connection.setAutoCommit(auto); }
    }
    public synchronized boolean hasRootReferences(String workspace,String rootId) throws Exception {
        for(String table:Arrays.asList("workspace_editor_recovery","workspace_editor_checkpoint")) {
            try(PreparedStatement s=connection.prepareStatement("SELECT file_reference FROM "+table+" WHERE workspace_id=? AND file_reference IS NOT NULL")) {
                s.setString(1,workspace);
                try(ResultSet rows=s.executeQuery()) {
                    while(rows.next()) {
                        Map<String,Object> ref=mapper.readValue(rows.getString(1),new TypeReference<LinkedHashMap<String,Object>>() {});
                        if(rootId.equals(ref.get("rootId"))) return true;
                    }
                }
            }
        }
        return false;
    }
    public synchronized void clearRootRecent(String workspace,String rootId) throws Exception {
        for(Map<String,Object> recent:list(workspace,"recent"))
            if(rootId.equals(recent.get("rootId"))) remove(workspace,"recent",String.valueOf(recent.get("id")));
    }
    public synchronized void remove(String workspace, String kind, String id) throws SQLException {
        try (PreparedStatement s = connection.prepareStatement(
                "DELETE FROM workspace_file_record WHERE workspace_id=? AND kind=? AND id=?")) {
            s.setString(1, workspace); s.setString(2, kind); s.setString(3, id); s.executeUpdate();
        }
    }
}
