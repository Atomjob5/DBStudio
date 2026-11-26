package com.dbstudio.desktop.files;

import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import static com.dbstudio.desktop.files.FileWorkspaceService.map;

/** Read-only directory metadata outside registered roots, available only through authenticated local APIs. */
public final class DirectoryBrowserService {
    private final Path home;
    private final List<Path> roots;
    public DirectoryBrowserService() { this(Paths.get(System.getProperty("user.home")), null); }
    DirectoryBrowserService(Path home,List<Path> roots) {
        this.home=home; this.roots=roots==null?null:new ArrayList<Path>(roots);
    }
    private static List<Path> systemRoots() {
        List<Path> result=new ArrayList<Path>();
        for(File root:File.listRoots()) result.add(root.toPath());
        if(System.getProperty("os.name","").toLowerCase(Locale.ROOT).contains("mac")) {
            Path volumes=Paths.get("/Volumes");
            try(DirectoryStream<Path> children=Files.newDirectoryStream(volumes)) {
                for(Path child:children) if(Files.isDirectory(child,LinkOption.NOFOLLOW_LINKS)) result.add(child);
            } catch(IOException | SecurityException ignored) { /* Filesystem root remains navigable. */ }
        }
        return result;
    }
    public Map<String,Object> directoryRoots() {
        List<Map<String,Object>> locations=new ArrayList<Map<String,Object>>();
        Set<String> seen=new HashSet<String>();
        addLocation(locations,seen,"主目录",home,"home");
        for(String[] shortcut:new String[][]{{"Desktop","桌面"},{"Documents","文档"},{"Downloads","下载"}}) {
            Path path=home.resolve(shortcut[0]);
            if(Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS)||Files.isSymbolicLink(path))
                addLocation(locations,seen,shortcut[1],path,"shortcut");
        }
        for(Path root:roots==null?systemRoots():roots) addLocation(locations,seen,root.toString(),root,"root");
        return map("home",locations.get(0).get("path"),"locations",locations);
    }
    private void addLocation(List<Map<String,Object>> locations,Set<String> seen,String name,Path path,String kind) {
        Map<String,Object> entry=entry(path,name);
        // Normalize aliases for OS-provided shortcuts only. Arbitrary link entries remain disabled.
        if(Boolean.TRUE.equals(entry.get("selectable"))) {
            try { entry.put("path",path.toRealPath().toString()); }
            catch(IOException ignored) { entry.put("selectable",false); entry.put("reason","目录不可访问"); }
        }
        if(seen.add(String.valueOf(entry.get("path")))) { entry.put("kind",kind); locations.add(entry); }
    }
    public Map<String,Object> browseDirectories(String supplied,boolean showHidden) throws IOException {
        Path directory=resolveReadableDirectory(supplied);
        List<Map<String,Object>> entries=new ArrayList<Map<String,Object>>();
        try(DirectoryStream<Path> stream=Files.newDirectoryStream(directory)) {
            for(Path child:stream) {
                try {
                    BasicFileAttributes childAttributes=Files.readAttributes(child,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                    if(!childAttributes.isDirectory() && !(childAttributes.isSymbolicLink() && Files.isDirectory(child))) continue;
                    if(!showHidden && (child.getFileName().toString().startsWith(".")||Files.isHidden(child))) continue;
                    entries.add(entry(child,child.getFileName().toString()));
                } catch(NoSuchFileException ignored) { /* The directory entry disappeared during enumeration. */ }
                catch(AccessDeniedException | SecurityException ignored) {
                    if(Files.isDirectory(child,LinkOption.NOFOLLOW_LINKS))
                        entries.add(map("name",child.getFileName().toString(),"path",child.toString(),"selectable",false,"reason","无权访问"));
                }
            }
        }
        entries.sort(nameOrder());
        return map("path",directory.toString(),"parent",directory.getParent()==null?null:directory.getParent().toString(),
                "ancestors",buildAncestors(directory),"entries",entries);
    }
    /** Lists one level of subdirectories and regular files, optionally filtered by filename extensions. */
    public Map<String,Object> browseFiles(String supplied,boolean showHidden,List<String> extensions) throws IOException {
        Path directory=resolveReadableDirectory(supplied);
        Set<String> allowedExtensions=normalizeExtensions(extensions);
        List<Map<String,Object>> entries=new ArrayList<Map<String,Object>>();
        try(DirectoryStream<Path> stream=Files.newDirectoryStream(directory)) {
            for(Path child:stream) {
                String name=child.getFileName().toString();
                try {
                    BasicFileAttributes childAttributes=Files.readAttributes(child,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                    boolean dir=childAttributes.isDirectory() || (childAttributes.isSymbolicLink() && Files.isDirectory(child));
                    boolean file=childAttributes.isRegularFile() || (childAttributes.isSymbolicLink() && Files.isRegularFile(child));
                    if(!dir && !file) continue;
                    if(!showHidden && (name.startsWith(".")||Files.isHidden(child))) continue;
                    if(dir) {
                        Map<String,Object> item=new LinkedHashMap<String,Object>(entry(child,name));
                        item.put("kind","directory");
                        entries.add(item);
                    } else if(matchesExtension(name,allowedExtensions)) {
                        entries.add(fileEntry(child,name,childAttributes.size()));
                    }
                } catch(NoSuchFileException ignored) { /* The directory entry disappeared during enumeration. */ }
                catch(AccessDeniedException | SecurityException ignored) {
                    if(Files.isDirectory(child,LinkOption.NOFOLLOW_LINKS))
                        entries.add(map("name",name,"path",child.toString(),"kind","directory","selectable",false,"reason","无权访问"));
                    else if(Files.isRegularFile(child,LinkOption.NOFOLLOW_LINKS) && matchesExtension(name,allowedExtensions))
                        entries.add(map("name",name,"path",child.toString(),"kind","file","selectable",false,"reason","无权访问"));
                }
            }
        }
        entries.sort(Comparator.comparingInt((Map<String,Object> e) -> "directory".equals(e.get("kind")) ? 0 : 1)
                .thenComparing(nameOrder()));
        return map("path",directory.toString(),"parent",directory.getParent()==null?null:directory.getParent().toString(),
                "ancestors",buildAncestors(directory),"entries",entries);
    }
    private static Path resolveReadableDirectory(String supplied) throws IOException {
        Path requested;
        try { requested=Paths.get(supplied); }
        catch(InvalidPathException e) { throw new FileOperationException("INVALID_PATH","目录路径无效"); }
        if(!requested.isAbsolute()) throw new FileOperationException("INVALID_PATH","目录路径必须为绝对路径");
        requested=requested.normalize(); rejectLinks(requested);
        BasicFileAttributes attributes=Files.readAttributes(requested,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if(!attributes.isDirectory()) throw new FileOperationException("NOT_DIRECTORY","所选路径不是文件夹");
        if(!Files.isReadable(requested)) throw new AccessDeniedException(requested.toString());
        return requested.toRealPath();
    }
    private static List<Map<String,Object>> buildAncestors(Path directory) {
        List<Map<String,Object>> ancestors=new ArrayList<Map<String,Object>>();
        Path cursor=directory.getRoot(); ancestors.add(map("name",cursor.toString(),"path",cursor.toString()));
        for(Path segment:directory) { cursor=cursor.resolve(segment); ancestors.add(map("name",segment.toString(),"path",cursor.toString())); }
        return ancestors;
    }
    private static Comparator<Map<String,Object>> nameOrder() {
        return Comparator.comparing((Map<String,Object> e) -> String.valueOf(e.get("name")),String.CASE_INSENSITIVE_ORDER)
                .thenComparing(e -> String.valueOf(e.get("name")));
    }
    private static Set<String> normalizeExtensions(List<String> extensions) {
        if(extensions==null || extensions.isEmpty()) return Collections.emptySet();
        Set<String> normalized=new HashSet<String>();
        for(String ext:extensions) {
            if(ext==null) continue;
            String trimmed=ext.trim().toLowerCase(Locale.ROOT);
            if(trimmed.startsWith(".")) trimmed=trimmed.substring(1);
            if(!trimmed.isEmpty()) normalized.add(trimmed);
        }
        return normalized;
    }
    private static boolean matchesExtension(String name,Set<String> allowedExtensions) {
        if(allowedExtensions.isEmpty()) return true;
        int dot=name.lastIndexOf('.');
        if(dot<0 || dot==name.length()-1) return false;
        return allowedExtensions.contains(name.substring(dot+1).toLowerCase(Locale.ROOT));
    }
    private Map<String,Object> fileEntry(Path path,String name,long size) {
        boolean link=Files.isSymbolicLink(path),selectable=false;
        String reason=null;
        try {
            rejectLinks(path);
            selectable=Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)&&Files.isReadable(path);
            if(!selectable) reason=Files.exists(path,LinkOption.NOFOLLOW_LINKS)?"文件不可读":"文件不存在";
        } catch(IOException | FileOperationException | SecurityException e) { reason=link?"符号链接不支持选择":"文件不可读或经过符号链接"; }
        return map("name",name,"path",path.toAbsolutePath().normalize().toString(),"kind","file","selectable",selectable,"symlink",link,"reason",reason,"size",size);
    }
    private Map<String,Object> entry(Path path,String name) {
        boolean link=Files.isSymbolicLink(path),selectable=false;
        String reason=null;
        try {
            rejectLinks(path);
            selectable=Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS)&&Files.isReadable(path);
            if(!selectable) reason=Files.exists(path,LinkOption.NOFOLLOW_LINKS)?"目录不可访问":"目录不存在或磁盘已断开";
        } catch(IOException | FileOperationException | SecurityException e) { reason=link?"符号链接不支持选择":"目录不可访问或经过符号链接"; }
        return map("name",name,"path",path.toAbsolutePath().normalize().toString(),"selectable",selectable,"symlink",link,"reason",reason);
    }
    private static void rejectLinks(Path path) throws IOException {
        Path cursor=path.toAbsolutePath().getRoot();
        for(Path segment:path.toAbsolutePath()) {
            cursor=cursor.resolve(segment);
            if(Files.isSymbolicLink(cursor)) throw new FileOperationException("SYMLINK_UNSUPPORTED","符号链接目录不支持选择");
        }
    }
}
