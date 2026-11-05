import { computed, onBeforeUnmount, ref, watch } from 'vue';
import type { RpcClient } from '../bridge/rpc';
import { useFileStore } from '../stores/files';
import { FILE_DRAG_TYPE, canOpenDraggedFile, isWorkspaceFileDrag } from './fileDrag';
import type { FileEntry } from './workspaceFiles';
export function useEditorFileDrop(rpc: RpcClient, open: (node: FileEntry) => Promise<unknown>) {
  const files = useFileStore(), over = ref(false);
  const label = computed(() => over.value && files.drag ? `打开「${files.drag.node.name}」` : '');
  const valid = () => files.drag && files.drag.workspaceId === rpc.activeWorkspaceId && files.drag.generation === files.generation
    && canOpenDraggedFile(files.drag.node, files.roots, files.tasks);
  function dragOver(event: DragEvent): void {
    if (!isWorkspaceFileDrag(event)) return;
    event.preventDefault(); event.stopPropagation(); over.value = Boolean(valid());
    if (event.dataTransfer) event.dataTransfer.dropEffect = over.value ? 'copy' : 'none';
  }
  function leave(event: DragEvent): void {
    if (!(event.relatedTarget instanceof Node) || !(event.currentTarget as HTMLElement).contains(event.relatedTarget)) over.value = false;
  }
  async function drop(event: DragEvent): Promise<void> {
    if (!isWorkspaceFileDrag(event)) return;
    event.preventDefault(); event.stopPropagation();
    const drag = files.drag, accepted = valid() && event.dataTransfer?.getData(FILE_DRAG_TYPE) === drag?.token;
    over.value = false; files.drag = undefined;
    if (accepted && drag) await open(drag.node);
  }
  watch(() => files.drag, () => { over.value = false; });
  const end = () => { over.value = false; };
  window.addEventListener('dragend', end);
  onBeforeUnmount(() => window.removeEventListener('dragend', end));
  return { label, dragOver, leave, drop };
}
