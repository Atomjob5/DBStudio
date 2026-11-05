import { defineStore } from "pinia";
import { ref } from "vue";
import type { WorkspaceFileDrag, MoveReveal } from "../files/fileDrag";
import type { FolderColor } from "../files/folderColors";
import type { RpcClient } from "../bridge/rpc";
import type { FileRoot, FileMoveTask } from "../files/workspaceFiles";

export const useFileStore = defineStore("files", () => {
  const drag = ref<WorkspaceFileDrag>();
  const moveReveals = ref<MoveReveal[]>([]);
  const folderColors = ref<FolderColor[]>([]);
  const roots = ref<FileRoot[]>([]);
  const tasks = ref<FileMoveTask[]>([]);
  const recent = ref<Array<{ name: string; rootId: string; path: string; identity: string }>>([]);
  const revision = ref(0);
  const generation = ref(0);
  const directoryChanges = ref<string[]>([]);
  let refreshTicket = 0;
  function invalidateDirectories(directories: Array<{ rootId: string; path: string }>): void {
    directoryChanges.value = [...new Set([...directoryChanges.value, ...directories.map(item => `${item.rootId}:${item.path}`)])];
  }
  const expandedKeys = ref<string[]>([]);
  let epoch = 0;
  function clear(): void { epoch++; generation.value++; drag.value = undefined; moveReveals.value = []; directoryChanges.value = []; folderColors.value = []; roots.value = []; tasks.value = []; recent.value = []; expandedKeys.value = []; revision.value++; }
  async function refresh(rpc: RpcClient): Promise<void> {
    const current = epoch, ticket = ++refreshTicket, workspace = rpc.activeWorkspaceId;
    const [result, recentFiles, colors] = await Promise.all([
      rpc.request<FileRoot[]>("files.roots"), rpc.request<typeof recent.value>("files.recent"), rpc.request<FolderColor[]>("files.folderColors"),
    ]);
    if (epoch === current && ticket === refreshTicket && workspace === rpc.activeWorkspaceId) {
      folderColors.value = Array.isArray(colors) ? colors : []; roots.value = result; recent.value = recentFiles; revision.value++;
    }
  }
  async function refreshTasks(rpc: RpcClient): Promise<void> {
    const current = epoch, workspace = rpc.activeWorkspaceId;
    const result = await rpc.request<FileMoveTask[]>("files.tasks");
    if (epoch === current && workspace === rpc.activeWorkspaceId) tasks.value = result;
  }
  return { drag, moveReveals, generation, directoryChanges, invalidateDirectories, folderColors, roots, tasks, recent, revision, expandedKeys, clear, refresh, refreshTasks };
});
