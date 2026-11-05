import { onBeforeUnmount, ref, watch, type Ref } from 'vue';
import type { TreeInstance } from 'element-plus';
import type { RpcClient } from '../bridge/rpc';
import { useFileStore } from '../stores/files';
import { FILE_DRAG_TYPE, canDragEntry, canMoveEntry, isWorkspaceFileDrag } from './fileDrag';
import type { FileEntry, FileMoveTask } from './workspaceFiles';
import type { FileTreeNode } from './useManagedFileTree';

export function useFileTreeDrag(options: {
  rpc: RpcClient; tree: Ref<TreeInstance | undefined>; region: Ref<HTMLElement | undefined>;
  select?: (node: FileEntry) => void; task: (task: FileMoveTask) => void; error: (error: unknown) => void;
}) {
  const files = useFileStore();
  const targetKey = ref(''), hint = ref('');
  let hoverTimer: ReturnType<typeof setTimeout> | undefined, scrollFrame = 0, speed = 0;
  let suppressUntil = 0;
  const submitting = ref(false);
  function clearTarget(): void {
    targetKey.value = ''; hint.value = ''; if (hoverTimer) clearTimeout(hoverTimer); hoverTimer = undefined;
    if (scrollFrame) cancelAnimationFrame(scrollFrame); scrollFrame = 0; speed = 0;
  }
  function end(): void { clearTarget(); files.drag = undefined; suppressUntil = Date.now() + 250; }
  const canDrag = (node: FileEntry) => !submitting.value && canDragEntry(node, files.roots, files.tasks);
  function start(event: DragEvent, node: FileEntry): void {
    if (!event.dataTransfer || !canDrag(node)) { event.preventDefault(); return; }
    options.select?.(node); options.tree.value?.setCurrentKey(`${node.rootId}:${node.path}`, false);
    const token = crypto.randomUUID();
    files.drag = { token, node: { ...node }, workspaceId: options.rpc.activeWorkspaceId, generation: files.generation };
    event.dataTransfer.setData(FILE_DRAG_TYPE, token); event.dataTransfer.effectAllowed = 'copyMove';
    suppressUntil = Infinity;
  }
  function current(event: DragEvent): boolean {
    return isWorkspaceFileDrag(event) && Boolean(files.drag && files.drag.workspaceId === options.rpc.activeWorkspaceId && files.drag.generation === files.generation);
  }
  function nodeAt(event: DragEvent): FileTreeNode | undefined {
    const content = (event.target as Element | null)?.closest<HTMLElement>('.el-tree-node__content');
    const key = content?.parentElement?.dataset.key;
    return key ? options.tree.value?.getNode(key)?.data as FileTreeNode | undefined : undefined;
  }
  function scroll(): void {
    if (!speed || !options.region.value) { scrollFrame = 0; return; }
    options.region.value.scrollTop += speed; scrollFrame = requestAnimationFrame(scroll);
  }
  function over(event: DragEvent): void {
    if (!isWorkspaceFileDrag(event)) return;
    event.preventDefault(); event.stopPropagation();
    const target = nodeAt(event), allowed = current(event) && target && canMoveEntry(files.drag!.node, target, files.roots, files.tasks);
    if (event.dataTransfer) event.dataTransfer.dropEffect = allowed ? 'move' : 'none';
    if (!allowed || !target) { clearTarget(); if (current(event)) autoScroll(event); return; }
    if (targetKey.value !== target.key) {
      clearTarget(); targetKey.value = target.key; hint.value = `移动到「${target.name}」`;
      hoverTimer = setTimeout(() => {
        const node = options.tree.value?.getNode(target.key), token = files.drag?.token;
        if (node && !node.expanded) node.expand(() => {
          if (targetKey.value !== target.key || !token || files.drag?.token !== token) { node.collapse(); return; }
          if (!files.expandedKeys.includes(target.key)) files.expandedKeys.push(target.key);
        });
        hoverTimer = undefined;
      }, 600);
    }
    autoScroll(event);
  }
  function autoScroll(event: DragEvent): void {
    const bounds = options.region.value?.getBoundingClientRect();
    speed = bounds && bounds.bottom > bounds.top ? event.clientY < bounds.top + 28 ? -8 : event.clientY > bounds.bottom - 28 ? 8 : 0 : 0;
    if (speed && !scrollFrame) scrollFrame = requestAnimationFrame(scroll);
  }
  function leave(event: DragEvent): void {
    if (!(event.relatedTarget instanceof Node) || !options.region.value?.contains(event.relatedTarget)) clearTarget();
  }
  async function drop(event: DragEvent): Promise<void> {
    if (!isWorkspaceFileDrag(event)) return;
    event.preventDefault(); event.stopPropagation();
    const drag = files.drag, target = nodeAt(event);
    const valid = current(event) && event.dataTransfer?.getData(FILE_DRAG_TYPE) === drag?.token && target && canMoveEntry(drag!.node, target, files.roots, files.tasks);
    end(); if (!valid || !drag || !target || submitting.value) return;
    submitting.value = true;
    try {
      const task = await options.rpc.request<FileMoveTask>('files.move', { rootId: drag.node.rootId, path: drag.node.path, targetRootId: target.rootId, targetDirectory: target.path });
      if (drag.workspaceId !== options.rpc.activeWorkspaceId || drag.generation !== files.generation) return;
      files.moveReveals.push({ taskId: task.id, rootId: task.targetRootId, path: task.targetPath }); options.task(task);
    } catch (error) { if (drag.workspaceId === options.rpc.activeWorkspaceId && drag.generation === files.generation) options.error(error); }
    finally { submitting.value = false; }
  }
  function guardClick(event: MouseEvent): void { if (Date.now() < suppressUntil) { event.preventDefault(); event.stopPropagation(); } }
  function pointerDown(): void { if (!files.drag) suppressUntil = 0; }
  function key(event: KeyboardEvent): void { if (event.key === 'Escape' && files.drag) end(); }
  watch(() => files.drag, drag => { if (!drag) clearTarget(); });
  document.addEventListener('keydown', key); window.addEventListener('dragend', end);
  onBeforeUnmount(() => { end(); document.removeEventListener('keydown', key); window.removeEventListener('dragend', end); });
  return { canDrag, start, end, over, leave, drop, guardClick, pointerDown, targetKey, hint };
}
