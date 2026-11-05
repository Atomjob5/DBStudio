import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createPinia, setActivePinia } from 'pinia';
import { defineComponent, ref } from 'vue';
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils';
import type { TreeInstance } from 'element-plus';
import type { RpcClient } from '../bridge/rpc';
import { useFileStore } from '../stores/files';
import { FILE_DRAG_TYPE } from './fileDrag';
import { useFileTreeDrag } from './useFileTreeDrag';
import { useEditorFileDrop } from './useEditorFileDrop';
const source = { rootId: 'r', path: 'a.sql', name: 'a.sql', directory: false };
const target = { rootId: 's', path: '', name: 'target', directory: true, root: true, key: 's:' };
function transfer() {
  const data = new Map<string, string>();
  return { types: [] as string[], effectAllowed: '', dropEffect: '', setData(type: string, value: string) { data.set(type, value); this.types = [...data.keys()]; }, getData: (type: string) => data.get(type) ?? '' };
}
function event(data: ReturnType<typeof transfer>, target?: Element) {
  return { dataTransfer: data, target, relatedTarget: null, preventDefault: vi.fn(), stopPropagation: vi.fn(), clientY: 100 } as unknown as DragEvent;
}
describe('file drag/drop interactions', () => {
  let wrapper: VueWrapper;
  beforeEach(() => { setActivePinia(createPinia()); const files = useFileStore(); files.roots = [
    { id: 'r', name: 'source', directory: '/source', online: true, extensions: [] },
    { id: 's', name: 'target', directory: '/target', online: true, extensions: [] },
  ]; });
  afterEach(() => { wrapper?.unmount(); vi.useRealTimers(); vi.restoreAllMocks(); document.body.innerHTML = ''; });
  function setupTree(request = vi.fn().mockResolvedValue({ id: 't', targetRootId: 's', targetPath: 'a.sql', status: 'running' })) {
    let drag!: ReturnType<typeof useFileTreeDrag>;
    const region = document.createElement('div'); region.innerHTML = '<div data-key="s:"><div class="el-tree-node__content"><span>target</span></div></div>'; document.body.append(region);
    const expand = vi.fn((done?: () => void) => done?.()), task = vi.fn(), error = vi.fn();
    const rpc = { request, activeWorkspaceId: 'w' } as unknown as RpcClient;
    wrapper = mount(defineComponent({ setup() {
      drag = useFileTreeDrag({ rpc, tree: ref({ getNode: () => ({ data: target, expand }), setCurrentKey: vi.fn() } as unknown as TreeInstance), region: ref(region), task, error });
      return () => null;
    } }));
    return { drag, request, task, error, expand, label: region.querySelector('span')!, rpc };
  }
  it('submits a cross-root move only on drop, preserves the tree and queues selection after success', async () => {
    const state = setupTree(), data = transfer();
    state.drag.start(event(data), source); state.drag.over(event(data, state.label));
    expect(data.dropEffect).toBe('move'); expect(state.drag.hint.value).toBe('移动到「target」'); expect(state.request).not.toHaveBeenCalled();
    await state.drag.drop(event(data, state.label));
    expect(state.request).toHaveBeenCalledWith('files.move', { rootId: 'r', path: 'a.sql', targetRootId: 's', targetDirectory: '' });
    expect(state.task).toHaveBeenCalledOnce(); expect(useFileStore().moveReveals).toEqual([{ taskId: 't', rootId: 's', path: 'a.sql' }]);
    expect(state.label.textContent).toBe('target'); expect(useFileStore().drag).toBeUndefined();
    const click = new MouseEvent('click', { cancelable: true }); state.drag.guardClick(click); expect(click.defaultPrevented).toBe(true);
    state.drag.pointerDown(); const fresh = new MouseEvent('click', { cancelable: true }); state.drag.guardClick(fresh); expect(fresh.defaultPrevented).toBe(false);
  });
  it('expands hovered folders after 600ms and clears pending hover on leave or cancel', async () => {
    vi.useFakeTimers(); const state = setupTree(), data = transfer(); state.drag.start(event(data), source);
    state.drag.over(event(data, state.label)); await vi.advanceTimersByTimeAsync(599); expect(state.expand).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(1); expect(state.expand).toHaveBeenCalledOnce(); expect(useFileStore().expandedKeys).toContain('s:');
    state.drag.leave(event(data, state.label)); expect(state.drag.hint.value).toBe('');
    state.drag.over(event(data, state.label)); state.drag.end(); await vi.advanceTimersByTimeAsync(700); expect(state.expand).toHaveBeenCalledOnce();
  });
  it('scrolls at tree edges even over an invalid drop row and stops on cancellation', () => {
    const frame = vi.spyOn(window, 'requestAnimationFrame').mockReturnValue(1);
    const cancel = vi.spyOn(window, 'cancelAnimationFrame');
    const state = setupTree(), data = transfer(), region = state.label.closest('div[data-key]')!.parentElement!;
    region.getBoundingClientRect = () => ({ top: 0, bottom: 200 } as DOMRect);
    state.drag.start(event(data), source);
    state.drag.over({ ...event(data, region), clientY: 199 } as DragEvent);
    expect(data.dropEffect).toBe('none'); expect(frame).toHaveBeenCalled();
    frame.mock.calls[0][0](0); expect(region.scrollTop).toBe(8);
    state.drag.end(); expect(cancel).toHaveBeenCalled();
  });
  it('keeps a failed move in place and rejects stale workspace drags', async () => {
    const state = setupTree(vi.fn().mockRejectedValue(new Error('target exists'))), data = transfer(); state.drag.start(event(data), source);
    await state.drag.drop(event(data, state.label)); expect(state.error).toHaveBeenCalled(); expect(state.task).not.toHaveBeenCalled(); expect(state.label.textContent).toBe('target');
    state.drag.start(event(data), source); useFileStore().clear(); await state.drag.drop(event(data, state.label)); expect(state.request).toHaveBeenCalledTimes(1);
  });
  it('opens dropped files without moving them and intercepts internal payloads before the editor', async () => {
    const files = useFileStore(), open = vi.fn().mockResolvedValue(undefined);
    let api!: ReturnType<typeof useEditorFileDrop>;
    const rpc = { activeWorkspaceId: 'w' } as RpcClient;
    wrapper = mount(defineComponent({ setup() { api = useEditorFileDrop(rpc, open); return () => null; } }));
    const data = transfer(); data.setData(FILE_DRAG_TYPE, 'token');
    files.drag = { token: 'token', workspaceId: 'w', generation: files.generation, node: source }; await flushPromises();
    const over = event(data); api.dragOver(over); expect(api.label.value).toBe('打开「a.sql」'); expect(data.dropEffect).toBe('copy'); expect(over.stopPropagation).toHaveBeenCalled();
    await api.drop(event(data)); expect(open).toHaveBeenCalledWith(source); expect(files.drag).toBeUndefined();
    files.drag = { token: 'token', workspaceId: 'old-workspace', generation: files.generation, node: source };
    await api.drop(event(data)); expect(open).toHaveBeenCalledTimes(1);
    files.drag = { token: 'token', workspaceId: 'w', generation: files.generation, node: { ...source, directory: true } };
    api.dragOver(event(data)); expect(data.dropEffect).toBe('none'); await api.drop(event(data)); expect(open).toHaveBeenCalledTimes(1);
    const external = event(transfer()); api.dragOver(external); expect(external.preventDefault).not.toHaveBeenCalled();
  });
});
