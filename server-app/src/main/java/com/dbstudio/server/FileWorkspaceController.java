package com.dbstudio.server;

import com.dbstudio.desktop.files.FileWorkspaceService;
import com.dbstudio.desktop.files.FileOperationException;
import java.util.*;
import org.springframework.web.bind.annotation.*;

/** Requests also pass LocalRequestFilter's workspace ownership and authentication checks. */
@RestController
@RequestMapping("/api/v1/workspaces/{workspaceId}/files")
public final class FileWorkspaceController {
    private final FileWorkspaceService files;
    private final com.dbstudio.desktop.files.DirectoryBrowserService directories;
    public FileWorkspaceController(FileWorkspaceService files,com.dbstudio.desktop.files.DirectoryBrowserService directories) {
        this.files=files; this.directories=directories;
    }

    @PostMapping("/{operation}")
    public Object operate(@PathVariable String workspaceId,@PathVariable String operation,
                          @RequestBody Map<String,Object> body,
                          @RequestHeader("X-DBStudio-Client-Id") String clientId) throws Exception {
        String id=FileWorkspaceService.text(body,"rootId"), path=FileWorkspaceService.text(body,"path");
        try {
            switch(operation) {
                case "directoryRoots": return directories.directoryRoots();
                case "browseDirectories": return directories.browseDirectories(path,Boolean.TRUE.equals(body.get("showHidden")));
                case "browseFiles": {
                    List<String> extensions=new ArrayList<String>();
                    if(body.get("extensions") instanceof List<?>) {
                        for(Object item:(List<?>)body.get("extensions")) if(item!=null) extensions.add(String.valueOf(item));
                    }
                    return directories.browseFiles(path,Boolean.TRUE.equals(body.get("showHidden")),extensions);
                }
                case "validateRoot": return files.validateConfiguration(workspaceId,id,body);
                case "folderColors": return files.folderColors(workspaceId);
                case "setFolderColor": return files.setFolderColor(workspaceId,id,path,FileWorkspaceService.text(body,"color"));
                case "roots": return files.roots(workspaceId);
                case "recent": return files.recent(workspaceId);
                case "configure": return files.configure(workspaceId,id,body);
                case "remove": files.removeRoot(workspaceId,id); return Collections.singletonMap("removed",true);
                case "list": return files.list(workspaceId,id,path,Boolean.TRUE.equals(body.get("directoriesOnly")));
                case "read": return files.read(workspaceId,id,path);
                case "save": return files.save(workspaceId,id,body);
                case "create": return files.create(workspaceId,id,body);
                case "trash": return files.trash(workspaceId,id,path);
                case "move": return files.move(workspaceId,id,body);
                case "tasks": return files.tasks(workspaceId);
                case "resume": return files.resume(workspaceId,FileWorkspaceService.text(body,"taskId"));
                default: throw new ApiException("UNKNOWN_FILE_OPERATION","未知文件操作");
            }
        } catch(FileOperationException e) { throw new ApiException(e.code(),e.getMessage()); }
        catch(java.nio.file.NoSuchFileException e) { throw new ApiException("FILE_MISSING","文件或目录不存在，请刷新"); }
        catch(java.nio.file.AccessDeniedException e) { throw new ApiException("FILE_ACCESS_DENIED","没有文件访问权限，请检查权限或文件占用情况"); }
        catch(java.nio.file.FileAlreadyExistsException e) { throw new ApiException("FILE_EXISTS","目标已存在，不会覆盖"); }
        catch(java.io.IOException e) { throw new ApiException("FILE_IO_ERROR","磁盘操作失败，请检查权限、磁盘空间及文件占用情况",e); }
    }
}
