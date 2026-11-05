package com.dbstudio.desktop.files;

import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;

/** Local filesystem access is confined to registered roots; links are never followed. */
public final class FileWorkspaceService implements AutoCloseable {
    public static final int MAX_BYTES = 10 * 1024 * 1024;
    private final FileWorkspaceRepository repository;
    private final SystemTrash trash;
    private final boolean forceCopy;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "file-moves"); t.setDaemon(true); return t;
    });
    private final Set<String> running = ConcurrentHashMap.newKeySet();
    private final Map<String,List<Path>> busy = new ConcurrentHashMap<String,List<Path>>();
    public FileWorkspaceService(FileWorkspaceRepository repository, SystemTrash trash) {
        this(repository, trash, false);
    }
    FileWorkspaceService(FileWorkspaceRepository repository, SystemTrash trash, boolean forceCopy) {
        this.repository = repository; this.trash = trash; this.forceCopy = forceCopy;
        try { for(Map<String,Object> task:repository.pendingMoves())
            busy.put(text(task,"id"),Arrays.asList(Paths.get(text(task,"source")),Paths.get(text(task,"target"))));
        } catch(Exception e) { throw new IllegalStateException("无法加载文件移动日志",e); }
    }
    public synchronized void persistDraft(com.dbstudio.desktop.persistence.WorkspaceRepository workspaces,
            com.dbstudio.desktop.persistence.WorkspaceRepository.EditorDraft draft) throws Exception {
        workspaces.saveDraft(repository.canonicalDraft(draft));
    }
    public static Map<String,Object> map(Object... pairs) {
        Map<String,Object> result = new LinkedHashMap<String,Object>();
        for (int i=0;i<pairs.length;i+=2) result.put(String.valueOf(pairs[i]), pairs[i+1]); return result;
    }
    public static String text(Map<String,Object> value, String key) {
        Object v=value.get(key); return v==null?"":String.valueOf(v);
    }
    private static FileOperationException error(String code, String message) { return new FileOperationException(code,message); }
    public synchronized List<Map<String,Object>> roots(String workspace) throws Exception {
        List<Map<String,Object>> roots = repository.list(workspace,"root");
        for (Map<String,Object> root: roots) {
            try { rootPath(root); root.put("online",true); }
            catch (IOException | FileOperationException e) { root.put("online",false); }
        }
        return roots;
    }
    public synchronized Map<String,Object> validateConfiguration(String workspace,String id,Map<String,Object> body) throws Exception {
        String name=text(body,"name").trim();
        if(body.containsKey("color")) color(text(body,"color"));
        if(name.isEmpty() || name.length()>100) throw error("INVALID_NAME","名称应为 1 至 100 个字符");
        Map<String,Object> existing=id.isEmpty()?null:root(workspace,id);
        String old=existing==null?"":text(existing,"directory");
        if(existing!=null && body.containsKey("previousDirectory") && !old.equals(text(body,"previousDirectory")))
            throw error("ROOT_CHANGED","目录配置已发生变化，请刷新后重新设置");
        String requested=body.containsKey("directory")?text(body,"directory"):old;
        boolean changed=!requested.equals(old);
        Path directory;
        // Name/filter-only edits remain possible for an offline directory.
        if(existing!=null && !changed) directory=Paths.get(old);
        else {
            Path supplied=Paths.get(requested);
            if(!supplied.isAbsolute()) throw error("INVALID_PATH","请选择本机磁盘目录");
            rejectLinks(supplied); directory=supplied.toRealPath();
            if(!Files.isDirectory(directory)||!Files.isReadable(directory)) throw error("ROOT_OFFLINE","目录不可访问，请重新选择");
            changed=existing==null || !directory.equals(Paths.get(old));
        }
        for(Map<String,Object> other:repository.list(workspace,"root"))
            if(!id.equals(text(other,"id")) && Paths.get(text(other,"directory")).equals(directory))
                throw error("DUPLICATE_ROOT","该目录已经添加");
        if(changed) {
            if(existing!=null) ensureIdle(Paths.get(old));
            ensureIdle(directory);
        }
        return map("directory",directory.toString(),"changed",changed,"name",name,"extensions",extensions(text(body,"extensions")));
    }
    public synchronized Map<String,Object> configure(String workspace, String id, Map<String,Object> body) throws Exception {
        Map<String,Object> validated=validateConfiguration(workspace,id,body);
        Map<String,Object> root=id.isEmpty()?map("id",UUID.randomUUID().toString()):root(workspace,id);
        if(!id.isEmpty() && Boolean.TRUE.equals(validated.get("changed"))) {
            if(repository.hasRootReferences(workspace,id)) throw error("ROOT_EDITORS_OPEN","更换目录前请先关闭该文件工作区的全部编辑标签");
            repository.clearRootRecent(workspace,id);
            clearFolderColors(workspace,id);
        }
        root.put("directory",validated.get("directory")); root.put("name",validated.get("name"));
        root.put("extensions",validated.get("extensions"));
        if(body.containsKey("color")) { ensureIdle(Paths.get(text(root,"directory"))); root.put("color",color(text(body,"color"))); }
        repository.put(workspace,"root",root); return root;
    }
    public synchronized void removeRoot(String workspace,String id) throws Exception {
        Map<String,Object> root=root(workspace,id); ensureIdle(Paths.get(text(root,"directory")));
        repository.remove(workspace,"root",id); clearFolderColors(workspace,id);
    }
    private static String color(String value) {
        if(value.isEmpty()) return "";
        if(!value.matches("#[0-9a-fA-F]{6}")) throw error("INVALID_COLOR","颜色应为 #RRGGBB 格式");
        return value.toLowerCase(Locale.ROOT);
    }
    public synchronized List<Map<String,Object>> folderColors(String workspace) throws Exception {
        return repository.list(workspace,"folderColor");
    }
    private void clearFolderColors(String workspace,String rootId) throws Exception {
        for(Map<String,Object> entry:folderColors(workspace)) if(rootId.equals(text(entry,"rootId")))
            repository.remove(workspace,"folderColor",text(entry,"id"));
    }
    public synchronized Map<String,Object> setFolderColor(String workspace,String id,String relative,String value) throws Exception {
        String normalized=color(value); Path folder=resolve(workspace,id,relative,true); ensureIdle(folder);
        if(!Files.isDirectory(folder)) throw error("NOT_DIRECTORY","只能设置文件夹颜色");
        String path=portable(rootPath(root(workspace,id)).relativize(folder));
        if(path.isEmpty()) {
            Map<String,Object> config=root(workspace,id); config.put("color",normalized); repository.put(workspace,"root",config); return config;
        }
        Map<String,Object> entry=map("id",id+":"+path,"rootId",id,"path",path,"color",normalized);
        if(normalized.isEmpty()) repository.remove(workspace,"folderColor",text(entry,"id"));
        else repository.put(workspace,"folderColor",entry);
        return entry;
    }
    public static List<String> extensions(String input) {
        Set<String> result=new LinkedHashSet<String>();
        for (String part:input.split("[,;，；\\s]+")) {
            String value=part.toLowerCase(Locale.ROOT).replaceFirst("^\\*?\\.?", "");
            if (value.isEmpty() || "*".equals(value)) continue;
            if (!value.matches("[\\p{L}\\p{N}_-]+(?:\\.[\\p{L}\\p{N}_-]+)*"))
                throw error("INVALID_EXTENSION","后缀格式无效，请使用 sql、.sql 或 *.sql，以逗号分隔");
            result.add("."+value);
        }
        return new ArrayList<String>(result);
    }
    private Map<String,Object> root(String workspace,String id) throws Exception {
        for (Map<String,Object> r:repository.list(workspace,"root")) if (id.equals(text(r,"id"))) return r;
        throw error("ROOT_NOT_FOUND","文件工作区不存在，请刷新");
    }
    private Path rootPath(Map<String,Object> root) throws IOException {
        Path path=Paths.get(text(root,"directory")); rejectLinks(path);
        if (!Files.isDirectory(path) || !Files.isReadable(path)) throw error("ROOT_OFFLINE","目录不可用，请检查路径和权限后刷新");
        return path.toRealPath();
    }
    private Path resolve(String workspace,String id,String relative,boolean rootAllowed) throws Exception {
        Path base=rootPath(root(workspace,id)); Path part=Paths.get(relative);
        if (part.isAbsolute()) throw error("INVALID_PATH","不允许绝对文件路径");
        Path path=base.resolve(part).normalize();
        if (!path.startsWith(base) || (!rootAllowed && path.equals(base))) throw error("INVALID_PATH","路径超出文件工作区或操作针对根目录");
        rejectLinks(path); return path;
    }
    private static void rejectLinks(Path path) throws IOException {
        Path cursor=path.toAbsolutePath().getRoot();
        for (Path part:path.toAbsolutePath()) {
            cursor=cursor.resolve(part);
            if (Files.isSymbolicLink(cursor)) throw error("SYMLINK_UNSUPPORTED","不允许通过符号链接访问文件");
        }
    }
    private void ensureIdle(Path path) {
        for (List<Path> paths:busy.values()) for (Path busyPath:paths)
            if (path.startsWith(busyPath)||busyPath.startsWith(path)) throw error("FILE_BUSY","文件正在移动，请等待任务完成");
    }
    @SuppressWarnings("unchecked")
    public synchronized List<Map<String,Object>> list(String workspace,String id,String relative,boolean directoriesOnly) throws Exception {
        Map<String,Object> root=root(workspace,id); Path base=rootPath(root);
        Path directory=resolve(workspace,id,relative,true);
        if (!Files.isDirectory(directory)) throw error("NOT_DIRECTORY","目录不存在");
        List<String> filter=(List<String>)root.get("extensions");
        List<Map<String,Object>> result=new ArrayList<Map<String,Object>>();
        try (DirectoryStream<Path> stream=Files.newDirectoryStream(directory)) {
            for(Path child:stream) {
                String name=child.getFileName().toString();
                // Internal staging directories belong to recoverable move journals.
                if(name.startsWith(".dbstudio-move-")) continue;
                boolean link=Files.isSymbolicLink(child), dir=Files.isDirectory(child,LinkOption.NOFOLLOW_LINKS);
                if(directoriesOnly && (!dir||link)) continue;
                if(!dir && !link && !directoriesOnly && filter!=null && !filter.isEmpty()
                        && filter.stream().noneMatch(ext -> name.toLowerCase(Locale.ROOT).endsWith(ext))) continue;
                Map<String,Object> entry=map("name",name,"path",portable(base.relativize(child)),"directory",dir,"symlink",link);
                try {
                    BasicFileAttributes attributes=Files.readAttributes(child,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                    entry.put("modifiedAt",attributes.lastModifiedTime().toMillis());
                    long created=attributes.creationTime().toMillis();
                    entry.put("createdAt",created>0?created:null);
                } catch(IOException | SecurityException ignored) {
                    // A concurrently removed or inaccessible entry must not fail the whole directory.
                    entry.put("modifiedAt",null); entry.put("createdAt",null);
                }
                result.add(entry);
            }
        }
        result.sort(Comparator.<Map<String,Object>,Boolean>comparing(v -> !Boolean.TRUE.equals(v.get("directory")))
                .thenComparing(v -> text(v,"name"),String.CASE_INSENSITIVE_ORDER));
        return result;
    }
    public synchronized Map<String,Object> read(String workspace,String id,String relative) throws Exception {
        Path path=resolve(workspace,id,relative,false);
        Map<String,Object> doc=document(path,id,relative); remember(workspace,id,relative,path); return doc;
    }
    private void remember(String workspace,String id,String relative,Path path) throws Exception {
        String key=digest(path.toString().getBytes(StandardCharsets.UTF_8));
        for(Map<String,Object> recent:repository.list(workspace,"recent"))
            if(path.toString().equals(text(recent,"identity")) && !key.equals(text(recent,"id"))) repository.remove(workspace,"recent",text(recent,"id"));
        repository.put(workspace,"recent",map("id",key,
                "rootId",id,"path",relative,"identity",path.toString(),"name",path.getFileName().toString(),"openedAt",System.currentTimeMillis()));
        List<Map<String,Object>> recent=recent(workspace);
        List<Map<String,Object>> all=repository.list(workspace,"recent");
        Set<String> keep=new HashSet<String>(); for(Map<String,Object> value:recent) keep.add(text(value,"id"));
        for(Map<String,Object> value:all) if(!keep.contains(text(value,"id"))) repository.remove(workspace,"recent",text(value,"id"));
    }
    public synchronized List<Map<String,Object>> recent(String workspace) throws Exception {
        List<Map<String,Object>> result=repository.list(workspace,"recent");
        result.sort(Comparator.comparingLong((Map<String,Object> r) -> ((Number)r.get("openedAt")).longValue()).reversed());
        return new ArrayList<Map<String,Object>>(result.subList(0,Math.min(20,result.size())));
    }
    private Map<String,Object> document(Path path,String id,String relative) throws Exception {
        if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)) throw error("FILE_MISSING","源文件已删除或不是普通文件");
        byte[] bytes=readBounded(path); boolean bom=bytes.length>=3 && bytes[0]==(byte)0xef && bytes[1]==(byte)0xbb && bytes[2]==(byte)0xbf;
        String content;
        try { content=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes,bom?3:0,bytes.length-(bom?3:0))).toString(); }
        catch(CharacterCodingException e) { throw error("INVALID_ENCODING","只支持有效 UTF-8 文本文件"); }
        for(int i=0;i<content.length();i++) {
            char c=content.charAt(i);
            if(c<32 && c!='\r' && c!='\n' && c!='\t' && c!='\f') throw error("BINARY_FILE","二进制文件不能作为 SQL 脚本打开");
        }
        String eol=content.contains("\r\n")?"\r\n":content.contains("\r")?"\r":"\n";
        return map("content",content,"reference",map("rootId",id,"path",relative,"identity",path.toRealPath().toString(),
                "version",digest(bytes),"bom",bom,"eol",eol));
    }
    private static byte[] readBounded(Path path) throws IOException {
        if(Files.size(path)>MAX_BYTES) throw error("FILE_TOO_LARGE","文件超过 10 MiB，无法编辑");
        try(InputStream in=Files.newInputStream(path); ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] buffer=new byte[8192]; int length;
            while((length=in.read(buffer))!=-1) {
                if(out.size()+length>MAX_BYTES) throw error("FILE_TOO_LARGE","文件超过 10 MiB，无法编辑");
                out.write(buffer,0,length);
            }
            return out.toByteArray();
        }
    }
    private static String digest(byte[] bytes) {
        try { return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch(NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    public synchronized Map<String,Object> save(String workspace,String id,Map<String,Object> body) throws Exception {
        String relative=text(body,"path"); Path path=resolve(workspace,id,relative,false); ensureIdle(path);
        boolean create=Boolean.TRUE.equals(body.get("create"));
        if(create && Files.exists(path,LinkOption.NOFOLLOW_LINKS)) throw error("FILE_EXISTS","目标已存在，不会覆盖");
        String content=text(body,"content"); boolean bom=Boolean.TRUE.equals(body.get("bom")); String eol=text(body,"eol");
        if(!create) {
            Map<String,Object> current=document(path,id,relative);
            @SuppressWarnings("unchecked") Map<String,Object> ref=(Map<String,Object>)current.get("reference");
            if(!Boolean.TRUE.equals(body.get("overwrite")) && !text(ref,"version").equals(text(body,"version")))
                throw error("FILE_CONFLICT","磁盘文件已被其他程序修改");
            bom=Boolean.TRUE.equals(ref.get("bom")); eol=text(ref,"eol");
        }
        if(!"\r\n".equals(eol)&&!"\r".equals(eol)) eol="\n";
        content=content.replace("\r\n","\n").replace("\r","\n").replace("\n",eol);
        byte[] bytes=((bom?"\ufeff":"")+content).getBytes(StandardCharsets.UTF_8);
        if(bytes.length>MAX_BYTES) throw error("FILE_TOO_LARGE","文件超过 10 MiB，无法保存");
        Path temporary=Files.createTempFile(path.getParent(),".dbstudio-save-",".tmp");
        try {
            Files.write(temporary,bytes);
            if(!create && Files.getFileStore(path).supportsFileAttributeView("posix"))
                Files.setPosixFilePermissions(temporary,Files.getPosixFilePermissions(path,LinkOption.NOFOLLOW_LINKS));
            resolve(workspace,id,relative,false);
            if(create) Files.move(temporary,path);
            else {
                if(!Boolean.TRUE.equals(body.get("overwrite")) && !digest(readBounded(path)).equals(text(body,"version")))
                    throw error("FILE_CONFLICT","磁盘文件已被其他程序修改");
                try { Files.move(temporary,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
                catch(AtomicMoveNotSupportedException e) { Files.move(temporary,path,StandardCopyOption.REPLACE_EXISTING); }
            }
        } finally { Files.deleteIfExists(temporary); }
        remember(workspace,id,relative,path); return document(path,id,relative);
    }
    private static void validName(String name) {
        if(name.trim().isEmpty() || name.equals(".") || name.equals("..") || name.matches(".*[\\\\/:*?\"<>|\\p{Cntrl}].*")
                || name.endsWith(".") || name.endsWith(" ") || name.startsWith(".dbstudio-")) throw error("INVALID_NAME","文件名无效");
        String stem=name.split("\\.")[0].toUpperCase(Locale.ROOT);
        if(stem.matches("CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]")) throw error("INVALID_NAME","文件名是系统保留名称");
    }
    public synchronized Map<String,Object> create(String workspace,String id,Map<String,Object> body) throws Exception {
        String name=text(body,"name"); validName(name);
        Path parent=resolve(workspace,id,text(body,"parent"),true); ensureIdle(parent);
        String path=portable(rootPath(root(workspace,id)).relativize(parent.resolve(name)));
        Path target=resolve(workspace,id,path,false);
        if(Files.exists(target,LinkOption.NOFOLLOW_LINKS)) throw error("FILE_EXISTS","目标已存在，不会覆盖");
        if(Boolean.TRUE.equals(body.get("directory"))) { Files.createDirectory(target); return map("path",path); }
        return save(workspace,id,map("path",path,"content","","create",true));
    }
    public synchronized Map<String,Object> trash(String workspace,String id,String relative) throws Exception {
        Path path=resolve(workspace,id,relative,false); ensureIdle(path); protectRegisteredRoots(workspace,path);
        trash.move(path); return map("identity",path.toString(),"deleted",true);
    }
    private void protectRegisteredRoots(String workspace,Path source) throws Exception {
        for(Map<String,Object> root:repository.list(workspace,"root"))
            if(Paths.get(text(root,"directory")).startsWith(source)) throw error("REGISTERED_ROOT","操作包含已添加的根目录，请先移除该目录配置");
    }
    public synchronized Map<String,Object> move(String workspace,String id,Map<String,Object> body) throws Exception {
        Path source=resolve(workspace,id,text(body,"path"),false); ensureIdle(source); protectRegisteredRoots(workspace,source);
        String targetRoot=text(body,"targetRootId"), name=text(body,"name");
        if(name.isEmpty()) name=source.getFileName().toString(); validName(name);
        Path parent=resolve(workspace,targetRoot,text(body,"targetDirectory"),true);
        Path target=parent.resolve(name); rejectLinks(target); ensureIdle(target);
        if(source.equals(target)) throw error("SAME_PATH","目标与源路径相同");
        if(target.startsWith(source)) throw error("INVALID_TARGET","不能移动到自身或子目录");
        if(Files.exists(target,LinkOption.NOFOLLOW_LINKS)) throw error("FILE_EXISTS","目标已存在，不会覆盖");
        if(!Files.exists(source,LinkOption.NOFOLLOW_LINKS)) throw error("FILE_MISSING","源文件不存在");
        String taskId=UUID.randomUUID().toString();
        Map<String,Object> task=map("id",taskId,"source",source.toString(),"target",target.toString(),
                "sourceRootId",id,"targetRootId",targetRoot,"targetPath",portable(rootPath(root(workspace,targetRoot)).relativize(target)),
                "stage","queued","status","running","workspaceId",workspace);
        List<Map<String,Object>> colors=new ArrayList<Map<String,Object>>();
        Path sourceRelative=rootPath(root(workspace,id)).relativize(source);
        for(Map<String,Object> entry:folderColors(workspace)) {
            Path path=Paths.get(text(entry,"path"));
            if(Files.isDirectory(source,LinkOption.NOFOLLOW_LINKS) && id.equals(text(entry,"rootId")) && path.startsWith(sourceRelative)) {
                colors.add(map("oldId",entry.get("id"),"path",portable(Paths.get(text(task,"targetPath")).resolve(sourceRelative.relativize(path))),"color",entry.get("color")));
            }
        }
        task.put("folderColors",colors);
        repository.put(workspace,"move",task); busy.put(taskId,Arrays.asList(source,target)); running.add(taskId);
        Map<String,Object> snapshot=new LinkedHashMap<String,Object>(task);
        executor.submit(() -> executeMove(workspace,task)); return snapshot;
    }
    private void stage(String workspace,Map<String,Object> task,String stage) throws Exception {
        task.put("stage",stage); repository.put(workspace,"move",task);
    }
    private void executeMove(String workspace,Map<String,Object> task) {
        String id=text(task,"id"); Path source=Paths.get(text(task,"source")),target=Paths.get(text(task,"target"));
        try {
            rejectLinks(source); rejectLinks(target);
            if("queued".equals(text(task,"stage"))) {
                // Direct rename is used only on the same filesystem and never replaces a target.
                if(!forceCopy && Files.getFileStore(source).equals(Files.getFileStore(target.getParent()))) {
                    stage(workspace,task,"renaming"); Files.move(source,target); stage(workspace,task,"published");
                } else {
                    Path temp=target.getParent().resolve(".dbstudio-move-"+id);
                    task.put("temporary",temp.toString()); stage(workspace,task,"copying");
                    copyTree(source,temp); verifyTrees(source,temp);
                    task.put("manifest",manifest(source)); stage(workspace,task,"verified");
                    if(Files.exists(target,LinkOption.NOFOLLOW_LINKS)) throw error("FILE_EXISTS","目标已存在");
                    rejectLinks(target); Files.move(temp,target); stage(workspace,task,"published");
                }
            }
            if("published".equals(text(task,"stage")) && Files.exists(source,LinkOption.NOFOLLOW_LINKS)) {
                verifyTrees(source,target); stage(workspace,task,"cleaning");
            }
            if("cleaning".equals(text(task,"stage"))) cleanSource(task,source,target);
            if(!Files.exists(target,LinkOption.NOFOLLOW_LINKS)) throw error("MOVE_INCOMPLETE","目标不可用，请检查移动任务");
            synchronized(this) {
                repository.relocateEditors(workspace,source,target,text(task,"targetRootId"),text(task,"targetPath"));
                repository.relocateFolderColors(workspace,task);
                task.put("status","complete"); stage(workspace,task,"complete"); busy.remove(id);
            }
        } catch(Exception e) {
            task.put("status","interrupted"); task.put("message", e instanceof FileOperationException?e.getMessage():"移动未完成，请检查源、目标及临时副本后重试："+e.getClass().getSimpleName());
            try { repository.put(workspace,"move",task); } catch(Exception ignored) { /* Existing journal remains durable. */ }
        } finally { running.remove(id); }
    }
    public synchronized List<Map<String,Object>> tasks(String workspace) throws Exception {
        List<Map<String,Object>> tasks=repository.list(workspace,"move");
        for(Map<String,Object> task:tasks) if(!"complete".equals(text(task,"status"))) {
            busy.put(text(task,"id"),Arrays.asList(Paths.get(text(task,"source")),Paths.get(text(task,"target"))));
            if(!running.contains(text(task,"id"))) { task.put("status","interrupted"); repository.put(workspace,"move",task); }
        }
        return tasks;
    }
    public synchronized Map<String,Object> resume(String workspace,String id) throws Exception {
        for(Map<String,Object> task:tasks(workspace)) if(id.equals(text(task,"id"))) {
            if(running.contains(id)||"complete".equals(text(task,"status"))) return task;
            Path source=Paths.get(text(task,"source")),target=Paths.get(text(task,"target"));
            // Revalidate both paths against the current registered directories after restart.
            Path sourceBase=rootPath(root(workspace,text(task,"sourceRootId")));
            if(!source.startsWith(sourceBase)||source.equals(sourceBase)) throw error("INVALID_PATH","源路径不在原文件工作区内");
            rejectLinks(source);
            if(!resolve(workspace,text(task,"targetRootId"),text(task,"targetPath"),false).equals(target)) throw error("INVALID_PATH","目标目录配置已改变");
            String stage=text(task,"stage");
            if("renaming".equals(stage)) {
                if(!Files.exists(source)&&Files.exists(target)) task.put("stage","published");
                else if(Files.exists(source)&&!Files.exists(target)) task.put("stage","queued");
                else throw error("MOVE_INCOMPLETE","源和目标状态不明确，请手动检查，副本已保留");
            } else if("copying".equals(stage)||"verified".equals(stage)) {
                Path temp=target.getParent().resolve(".dbstudio-move-"+id);
                if(Files.exists(target)) {
                    if(!"verified".equals(stage)||Files.exists(temp)) throw error("MOVE_INCOMPLETE","目标已存在，请手动检查，副本已保留");
                    verifyTrees(source,target); task.put("stage","published");
                } else {
                    if(Files.exists(temp,LinkOption.NOFOLLOW_LINKS)) deleteTree(temp);
                    task.put("stage","queued");
                }
            }
            task.put("status","running"); repository.put(workspace,"move",task); running.add(id);
            Map<String,Object> snapshot=new LinkedHashMap<String,Object>(task);
            executor.submit(() -> executeMove(workspace,task)); return snapshot;
        }
        throw error("TASK_NOT_FOUND","移动任务不存在");
    }
    private static void copyTree(Path source,Path target) throws IOException {
        Files.walkFileTree(source,new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult preVisitDirectory(Path dir,BasicFileAttributes attrs) throws IOException {
                rejectLinks(dir); Files.createDirectory(target.resolve(source.relativize(dir))); return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file,BasicFileAttributes attrs) throws IOException {
                rejectLinks(file);
                if(!attrs.isRegularFile()) throw error("SPECIAL_FILE","目录中包含符号链接或特殊文件，无法移动");
                Files.copy(file,target.resolve(source.relativize(file)),StandardCopyOption.COPY_ATTRIBUTES); return FileVisitResult.CONTINUE;
            }
        });
    }
    private static Map<String,String> manifest(Path source) throws IOException {
        Map<String,String> result=new TreeMap<String,String>();
        Files.walkFileTree(source,new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult preVisitDirectory(Path dir,BasicFileAttributes attrs) throws IOException {
                rejectLinks(dir); result.put(portable(source.relativize(dir)),"directory"); return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file,BasicFileAttributes attrs) throws IOException {
                rejectLinks(file); if(!attrs.isRegularFile()) throw error("SPECIAL_FILE","不支持移动特殊文件");
                try {
                    MessageDigest md=MessageDigest.getInstance("SHA-256");
                    try(InputStream in=Files.newInputStream(file)) { byte[] b=new byte[65536]; int n; while((n=in.read(b))!=-1) md.update(b,0,n); }
                    result.put(portable(source.relativize(file)),Base64.getEncoder().encodeToString(md.digest()));
                } catch(NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
                return FileVisitResult.CONTINUE;
            }
        }); return result;
    }
    private static void verifyTrees(Path source,Path target) throws IOException {
        if(!manifest(source).equals(manifest(target))) throw error("MOVE_CONFLICT","移动期间内容发生变化，副本已保留");
    }
    @SuppressWarnings("unchecked")
    private static void cleanSource(Map<String,Object> task,Path source,Path target) throws IOException {
        Map<String,String> expected=(Map<String,String>)task.get("manifest");
        if(expected==null) throw error("MOVE_INCOMPLETE","缺少跨盘移动校验记录，副本已保留");
        if(!expected.equals(manifest(target))) throw error("MOVE_CONFLICT","目标内容已变化，源副本已保留");
        if(!Files.exists(source,LinkOption.NOFOLLOW_LINKS)) return;
        Map<String,String> remaining=manifest(source);
        for(Map.Entry<String,String> entry:remaining.entrySet())
            if(!entry.getValue().equals(expected.get(entry.getKey()))) throw error("MOVE_CONFLICT","源内容已变化，副本已保留");
        // Recheck each file immediately before removal; stop on a concurrent external modification.
        Files.walkFileTree(source,new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file,BasicFileAttributes attrs) throws IOException {
                String key=portable(source.relativize(file));
                if(!manifest(file).get("").equals(expected.get(key))) throw error("MOVE_CONFLICT","源内容已变化，副本已保留");
                Files.delete(file); return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir,IOException e) throws IOException {
                if(e!=null) throw e; Files.delete(dir); return FileVisitResult.CONTINUE;
            }
        });
    }
    private static void deleteTree(Path root) throws IOException {
        rejectLinks(root);
        Files.walkFileTree(root,new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file,BasicFileAttributes attrs) throws IOException { Files.delete(file); return FileVisitResult.CONTINUE; }
            @Override public FileVisitResult postVisitDirectory(Path dir,IOException e) throws IOException { if(e!=null) throw e; Files.delete(dir); return FileVisitResult.CONTINUE; }
        });
    }
    private static String portable(Path path) { return path.toString().replace(File.separatorChar,'/'); }
    @Override public void close() { executor.shutdown(); }
}
