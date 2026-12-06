import { onBeforeUnmount, onMounted, watch, type Ref } from "vue";
import { ElMessageBox } from "element-plus";
import type { RpcClient } from "../bridge/rpc";
import { notify } from "../notifications";
import { useEditorStore } from "../stores/editor";
import { useFileStore } from "../stores/files";
import type { EditorTab } from "../types";
import { joinDiskPath, pathSuffix, rebaseReference, type FileDocument, type FileEntry, type FileMoveTask } from "./workspaceFiles";
import type FileEditorDialogs from "../components/FileEditorDialogs.vue";

export function useFileEditors(options: {
  rpc: RpcClient; dialogs: Ref<InstanceType<typeof FileEditorDialogs> | undefined>;
  getContent: (tab: EditorTab) => string;
  setContent: (tab: EditorTab, content: string) => void;
  newEditor: (content: string, path: string, title: string) => Promise<EditorTab | undefined>;
  persist: (id: string, immediate: boolean) => Promise<boolean>;
  report: (error: unknown) => void;
}) {
  const editors = useEditorStore(), files = useFileStore();
  const { rpc } = options;
  let timer: number | undefined, generation = 0, checking = false;
  const handled = new Set<string>();
  function moving(tab: EditorTab): boolean {
    return Boolean(tab.fileReference && files.tasks.some(task => task.status !== "complete"
      && (pathSuffix(tab.fileReference!.identity, task.source) !== undefined || pathSuffix(tab.fileReference!.identity, task.target) !== undefined)));
  }
  function remember(doc: FileDocument): void {
    const ref = doc.reference;
    files.recent = [{ name: ref.path.split("/").at(-1) ?? ref.path, rootId: ref.rootId, path: ref.path, identity: ref.identity },
      ...files.recent.filter(item => pathSuffix(item.identity, ref.identity) !== "")].slice(0, 20);
  }
  async function open(node: FileEntry): Promise<EditorTab | undefined> {
    const workspace = rpc.activeWorkspaceId;
    const doc = await rpc.request<FileDocument>("files.read", { rootId: node.rootId, path: node.path });
    if (workspace !== rpc.activeWorkspaceId) return;
    const existing = editors.tabs.find(tab => tab.fileReference && pathSuffix(tab.fileReference.identity, doc.reference.identity) === "");
    if (existing) { editors.activeId = existing.id; return existing; }
    const tab = await options.newEditor(doc.content, doc.reference.identity, node.name);
    if (tab) {
      editors.patch(tab.id, { fileReference: doc.reference }); remember(doc);
      await options.persist(tab.id, true);
    }
    return tab;
  }
  async function save(tab: EditorTab, saveAs = false, overwrite = false): Promise<boolean> {
    const ref = tab.fileReference; if (!ref) return false;
    if (moving(tab)) { notify.toastWarning("文件正在移动或移动待恢复，暂时无法保存"); return false; }
    const workspace = rpc.activeWorkspaceId, content = options.getContent(tab);
    const create = saveAs || tab.fileMissing || !files.roots.some(root => root.id === ref.rootId);
    const target = create
      ? await options.dialogs.value?.chooseTarget(files.roots.some(root => root.id === ref.rootId) ? ref.rootId : files.roots[0]?.id ?? "", ref.path)
      : { rootId: ref.rootId, path: ref.path };
    if (!target || workspace !== rpc.activeWorkspaceId) return false;
    if (create) {
      const root = files.roots.find(root => root.id === target.rootId);
      const identity = root ? joinDiskPath(root.directory, target.path) : "";
      if (editors.tabs.some(other => other.id !== tab.id && other.fileReference && pathSuffix(other.fileReference.identity, identity) === "")) {
        notify.toastWarning("目标文件已在其他标签打开"); return false;
      }
    }
    try {
      const doc = await rpc.request<FileDocument>("files.save", { ...ref, ...target, content, create, overwrite });
      if (workspace !== rpc.activeWorkspaceId || !editors.tabs.some(item => item.id === tab.id)) return false;
      editors.patch(tab.id, { fileReference: doc.reference, filePath: doc.reference.identity,
        title: doc.reference.path.split("/").at(-1) ?? tab.title,
        fileMissing: false, fileConflict: false, dirty: options.getContent(tab) !== content });
      remember(doc); await options.persist(tab.id, true);
      if (workspace === rpc.activeWorkspaceId) files.invalidateDirectories([{ rootId: doc.reference.rootId, path: doc.reference.path.split("/").slice(0, -1).join("/") }]);
      return true;
    } catch (error) {
      if ((error as { code?: string }).code === "FILE_CONFLICT") {
        editors.patch(tab.id, { fileConflict: true });
        const choice = await options.dialogs.value?.chooseConflict();
        if (workspace !== rpc.activeWorkspaceId) return false;
        if (choice === "overwrite") return save(tab, false, true);
        if (choice === "save-as") return save(tab, true);
        if (choice === "reload") { await reload(tab); return true; }
        return false;
      }
      if ((error as { code?: string }).code === "FILE_MISSING") editors.patch(tab.id, { fileMissing: true });
      throw error;
    }
  }
  async function reload(tab: EditorTab): Promise<void> {
    const ref = tab.fileReference; if (!ref) return;
    const workspace = rpc.activeWorkspaceId;
    const doc = await rpc.request<FileDocument>("files.read", { rootId: ref.rootId, path: ref.path });
    if (workspace !== rpc.activeWorkspaceId) return;
    options.setContent(tab, doc.content);
    editors.patch(tab.id, { content: doc.content, fileReference: doc.reference, dirty: false, fileConflict: false, fileMissing: false });
    await options.persist(tab.id, true);
  }
  async function checkActive(): Promise<void> {
    const tab = editors.active;
    if (checking || !tab?.fileReference || moving(tab) || rpc.transportState !== "ready" || document.hidden) return;
    const ref = tab.fileReference, workspace = rpc.activeWorkspaceId;
    checking = true;
    try {
      const doc = await rpc.request<FileDocument>("files.read", { rootId: ref.rootId, path: ref.path });
      if (workspace !== rpc.activeWorkspaceId || tab.fileReference !== ref) return;
      if (doc.reference.version !== ref.version) {
        if (tab.dirty) {
          if (!tab.fileConflict) notify.warning("磁盘文件已修改，保存时请选择冲突处理方式");
          editors.patch(tab.id, { fileConflict: true, fileMissing: false });
        } else {
          options.setContent(tab, doc.content);
          editors.patch(tab.id, { content: doc.content, fileReference: doc.reference, dirty: false, fileConflict: false, fileMissing: false });
          await options.persist(tab.id, true); notify.info("已重新加载磁盘上的文件修改");
        }
      } else editors.patch(tab.id, { fileMissing: false, fileConflict: false });
    } catch (error) {
      if (workspace === rpc.activeWorkspaceId && (error as { code?: string }).code === "FILE_MISSING") editors.patch(tab.id, { fileMissing: true });
    } finally { checking = false; }
  }
  async function beforeDelete(node: FileEntry): Promise<boolean> {
    const root = files.roots.find(item => item.id === node.rootId); if (!root) return false;
    const identity = joinDiskPath(root.directory, node.path), workspace = rpc.activeWorkspaceId;
    const affected = editors.tabs.filter(tab => tab.fileReference && pathSuffix(tab.fileReference.identity, identity) !== undefined && tab.dirty);
    for (const tab of affected) {
      try {
        await ElMessageBox.confirm(`“${tab.title}”有未保存修改，是否先保存？`, "未保存修改", {
          confirmButtonText: "保存", cancelButtonText: "放弃修改", distinguishCancelAndClose: true,
        });
        if (!await save(tab)) return false;
      } catch (error) { if (error !== "cancel") return false; await reload(tab); }
      if (workspace !== rpc.activeWorkspaceId) return false;
    }
    return true;
  }
  function deleted(identity: string): void {
    for (const tab of editors.tabs) if (tab.fileReference && pathSuffix(tab.fileReference.identity, identity) !== undefined) {
      editors.patch(tab.id, { fileMissing: true }); void options.persist(tab.id, true);
    }
  }
  async function pollTasks(): Promise<void> {
    const current = generation;
    if (timer !== undefined) window.clearTimeout(timer);
    timer = undefined;
    try {
      await files.refreshTasks(rpc); if (current !== generation) return;
      for (const task of files.tasks) if (task.status === "complete" && !handled.has(task.id)) {
        handled.add(task.id);
        for (const tab of editors.tabs) {
          if (!tab.fileReference) continue;
          const next = rebaseReference(tab.fileReference, task); if (!next) continue;
          const oldName = tab.fileReference.path.split("/").at(-1);
          editors.patch(tab.id, { fileReference: next, filePath: next.identity, fileMissing: false,
            title: tab.title === oldName ? next.path.split("/").at(-1) ?? tab.title : tab.title });
          await options.persist(tab.id, true);
        }
        files.recent = files.recent.map(item => {
          const suffix = pathSuffix(item.identity, task.source); if (suffix === undefined) return item;
          const path = [task.targetPath, suffix].filter(Boolean).join("/");
          return { rootId: task.targetRootId, path, identity: joinDiskPath(task.target, suffix), name: path.split("/").at(-1) ?? path };
        });
        files.invalidateDirectories([
          { rootId: task.targetRootId, path: task.targetPath.split("/").slice(0, -1).join("/") },
          ...files.roots.flatMap(root => {
            const path = pathSuffix(task.source, root.directory);
            return path === undefined ? [] : [{ rootId: root.id, path: path.split("/").slice(0, -1).join("/") }];
          }),
        ]);
      }
    } catch (error) { if (current === generation) options.report(error); }
    if (current === generation && files.tasks.some(task => task.status === "running")) timer = window.setTimeout(() => { void pollTasks(); }, 1000);
  }
  function taskStarted(task: FileMoveTask): void {
    files.tasks = [...files.tasks.filter(item => item.id !== task.id), task]; void pollTasks();
  }
  async function initialize(): Promise<void> {
    generation++; handled.clear(); files.clear();
    await files.refresh(rpc); await files.refreshTasks(rpc);
    // Completed journals have already rebased persisted drafts. Never replay old moves onto newly created files.
    for (const task of files.tasks) if (task.status === "complete") handled.add(task.id);
    await pollTasks(); await checkActive();
  }
  const focus = () => { void checkActive(); };
  watch(() => editors.activeId, focus);
  onMounted(() => { window.addEventListener("focus", focus); document.addEventListener("visibilitychange", focus); });
  onBeforeUnmount(() => { generation++; if (timer !== undefined) window.clearTimeout(timer); window.removeEventListener("focus", focus); document.removeEventListener("visibilitychange", focus); });
  return { open, save, reload, checkActive, beforeDelete, deleted, moving, taskStarted, initialize };
}
