import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import type { FilterNodeMethodFunction, LoadFunction, TreeInstance } from 'element-plus';
import type { RpcClient } from '../bridge/rpc';
import { useFileStore } from '../stores/files';
import { useSettingsStore } from '../stores/settings';
import type { FileEntry } from './workspaceFiles';
import { FILE_SORT_FIELDS, compareFileEntries, createFileTreeMotion, type FileSortField, type FileSortDirection } from './fileTreePresentation';

export type FileTreeNode = FileEntry & { key: string; leaf?: boolean };
type TreeNode = NonNullable<ReturnType<TreeInstance['getNode']>>;
export function useManagedFileTree(props: { rpc: RpcClient; active?: boolean }, refreshed: () => void) {
  const files = useFileStore(), settings = useSettingsStore();
  const tree = ref<TreeInstance>(), treeRegion = ref<HTMLElement>();
  const initialTreeData: FileTreeNode[] = [];
  const selected = ref<FileTreeNode>(), failure = ref(''), filterText = ref('');
  const loadedNodes = ref<FileTreeNode[]>([]), emptyDirectories = ref(new Set<string>());
  const rootNodes = computed<FileTreeNode[]>(() => files.roots.map(root => ({ root: true, rootId: root.id, path: '', name: root.name, directory: true, key: `${root.id}:`, leaf: false })));
  const rootFor = (node: FileEntry) => files.roots.find(root => root.id === node.rootId);
  const errorText = (error: unknown) => (error as Error)?.message || '文件操作失败';
  const directories = new Map<string, FileTreeNode[]>(), knownDirectories = new Map<string, string>();
  const pending = new Map<string, Promise<FileTreeNode[]>>();
  const motion = createFileTreeMotion(() => treeRegion.value);
  const expandingAll = ref(false), expandedCount = ref(0), batchChange = ref(false);
  let disposed = false, expansion = 0;
  let batchTimer: ReturnType<typeof setTimeout> | undefined;
  function suppressBatchMotion(): void {
    batchChange.value = true;
    if (batchTimer) clearTimeout(batchTimer);
    batchTimer = setTimeout(() => { batchChange.value = false; }, 200);
  }
  const workspace = props.rpc.activeWorkspaceId;
  const valid = () => !disposed && workspace === props.rpc.activeWorkspaceId;
  let filterExpansion: string[] | undefined;
  const filterNode: FilterNodeMethodFunction = (query, data) => String(data.name).toLowerCase().includes(query.trim().toLowerCase());
  const applyFilter = () => { tree.value?.filter(filterText.value); };
  watch(filterText, async (query, previous) => {
    if (query && !previous) filterExpansion = [...files.expandedKeys];
    await nextTick(); applyFilter();
    if (!query && filterExpansion) {
      for (const node of [...rootNodes.value, ...loadedNodes.value]) { const instance = tree.value?.getNode(node.key); if (instance) instance.expanded = filterExpansion.includes(node.key); }
      files.expandedKeys = filterExpansion; filterExpansion = undefined;
    }
  });
  const sorted = (entries: FileTreeNode[]) => [...entries].sort((a, b) => compareFileEntries(a, b, settings.fileSortField, settings.fileSortDirection));
  function drop(key: string, root = false): void {
    const affected = (item: string) => item === key || item.startsWith(`${key}/`) || (root && item.startsWith(key));
    for (const cached of directories.keys()) if (affected(cached)) { directories.delete(cached); emptyDirectories.value.delete(cached); }
    files.expandedKeys = files.expandedKeys.filter(item => !affected(item));
    if (filterExpansion) filterExpansion = filterExpansion.filter(item => !affected(item));
    if (selected.value && affected(selected.value.key)) { selected.value = undefined; tree.value?.setCurrentKey(undefined); }
  }
  // Element Plus exposes Node through getNode; retain each Node and its descendants.
  function reconcile(parent: TreeNode, entries: FileTreeNode[]): void {
    const keys = new Set(entries.map(entry => entry.key));
    for (const child of [...parent.childNodes]) if (!keys.has(String(child.key))) {
      drop(String(child.key), Boolean(child.data.root)); parent.removeChild(child);
    }
    entries.forEach((entry, index) => {
      let child = parent.childNodes.find(item => item.key === entry.key);
      if (child && (child.data.directory !== entry.directory || Boolean(child.data.symlink) !== Boolean(entry.symlink))) {
        drop(entry.key); parent.removeChild(child); child = undefined;
      }
      if (!child) { parent.insertChild({ data: entry }, index); child = parent.childNodes[index]; }
      else {
        Object.assign(child.data, entry);
        const old = parent.childNodes.indexOf(child);
        if (old !== index) { parent.childNodes.splice(old, 1); parent.childNodes.splice(index, 0, child); }
      }
      child.updateLeafState();
    });
    parent.updateLeafState();
  }
  let reading = 0;
  const readWaiters: Array<() => void> = [];
  async function withReadSlot<T>(operation: () => Promise<T>): Promise<T> {
    if (reading === 4) await new Promise<void>(resolve => readWaiters.push(resolve)); else reading++;
    try { if (!valid()) throw new Error('文件工作空间已切换'); return await operation(); }
    finally { const next = readWaiters.shift(); if (next) next(); else reading--; }
  }
  async function readDirectory(node: FileTreeNode, force = false): Promise<FileTreeNode[]> {
    if (pending.has(node.key)) {
      const previous = await pending.get(node.key)!;
      return force ? readDirectory(node, true) : previous;
    }
    if (!force && directories.has(node.key)) return sorted(directories.get(node.key)!);
    const rootDirectory = rootFor(node)?.directory;
    const request = withReadSlot(() => props.rpc.request<FileEntry[]>('files.list', { rootId: node.rootId, path: node.path, directoriesOnly: false })).then(entries => {
      if (!valid() || rootFor(node)?.directory !== rootDirectory) throw new Error('文件工作空间已切换');
      const children = entries.map(entry => ({ ...entry, rootId: node.rootId, key: `${node.rootId}:${entry.path}`, leaf: !entry.directory || Boolean(entry.symlink) }));
      directories.set(node.key, children); loadedNodes.value = [...directories.values()].flat();
      if (children.length) emptyDirectories.value.delete(node.key); else emptyDirectories.value.add(node.key);
      return sorted(children);
    }).finally(() => { if (pending.get(node.key) === request) pending.delete(node.key); });
    pending.set(node.key, request); return request;
  }
  const loadNodes: LoadFunction = (node, resolve, reject) => {
    if (node.level === 0) { resolve(rootNodes.value); return; }
    if (node.data.symlink || !rootFor(node.data as FileTreeNode)?.online) { reject(); return; }
    const currentExpansion = expansion;
    void readDirectory(node.data as FileTreeNode).then(children => {
      if (!valid()) { reject(); return; }
      resolve(children);
      if (currentExpansion !== expansion) {
        node.collapse();
        const data = node.data as FileTreeNode;
        files.expandedKeys = files.expandedKeys.filter(key => key !== data.key && !key.startsWith(`${data.key}/`) && !(data.root && key.startsWith(data.key)));
      }
      if (filterText.value) void nextTick(applyFilter);
    }).catch(error => { if (valid()) failure.value = errorText(error); reject(); });
  };
  const loadDirectories: LoadFunction = (node, resolve, reject) => {
    if (node.level === 0) { resolve(rootNodes.value.filter(root => rootFor(root)?.online)); return; }
    void props.rpc.request<FileEntry[]>('files.list', { rootId: node.data.rootId, path: node.data.path, directoriesOnly: true })
      .then(entries => { if (!valid()) { reject(); return; } resolve(entries.map(entry => ({ ...entry, rootId: node.data.rootId, key: `${node.data.rootId}:${entry.path}`, leaf: false }))); })
      .catch(error => { if (valid()) failure.value = errorText(error); reject(); });
  };
  let scanning: Promise<void> | undefined, scanAll = false;
  const scanKeys = new Set<string>();
  async function scan(): Promise<void> {
    while (valid() && (scanAll || scanKeys.size)) {
      const all = scanAll; scanAll = false;
      const keys = all ? [...directories.keys()] : [...scanKeys]; scanKeys.clear();
      const rootChanges = new Set(files.roots.filter(root => knownDirectories.has(root.id) && knownDirectories.get(root.id) !== root.directory).map(root => root.id));
      const errors: string[] = [], results: Array<{ key: string; entries: FileTreeNode[] }> = [];
      const queue = keys.filter(key => !rootChanges.has(key.split(':')[0]));
      await Promise.all(Array.from({ length: Math.min(4, queue.length) }, async () => {
        while (queue.length && valid()) {
          const key = queue.shift()!, node = tree.value?.getNode(key)?.data as FileTreeNode | undefined;
          if (!node || !rootFor(node)?.online) continue;
          try { results.push({ key, entries: await readDirectory(node, true) }); }
          catch (error) { errors.push(errorText(error)); }
        }
      }));
      if (!valid()) return;
      await motion.update(() => {
        const root = tree.value?.store.root;
        if (root) {
          for (const id of rootChanges) { const old = tree.value?.getNode(`${id}:`); if (old) { drop(`${id}:`, true); root.removeChild(old); } }
          reconcile(root, rootNodes.value);
        }
        for (const result of results) { const parent = tree.value?.getNode(result.key); if (parent) { reconcile(parent, sorted(result.entries)); parent.loaded = true; parent.updateLeafState(); } }
        knownDirectories.clear(); files.roots.forEach(root => knownDirectories.set(root.id, root.directory));
      }, nextTick, props.active !== false && !expandingAll.value);
      if (filterText.value) applyFilter();
      loadedNodes.value = [...directories.values()].flat();
      failure.value = [...new Set(errors)].join('；');
    }
  }
  function scheduleScan(all = false, keys: string[] = []): Promise<void> {
    scanAll ||= all; keys.forEach(key => scanKeys.add(key));
    if (!scanning) scanning = Promise.resolve().then(scan).finally(() => { scanning = undefined; if (valid() && (scanAll || scanKeys.size)) void scheduleScan(); });
    return scanning;
  }
  watch(() => files.revision, () => { void scheduleScan(true); });
  watch(() => files.directoryChanges, keys => { if (keys.length) { files.directoryChanges = []; void scheduleScan(false, keys); } });
  async function refresh(): Promise<void> {
    try { await files.refresh(props.rpc); if (!valid()) return; await scheduleScan(true); refreshed(); }
    catch (error) { if (valid()) failure.value = errorText(error); }
  }
  function cancelExpand(): void { expansion++; expandingAll.value = false; suppressBatchMotion(); }
  async function expandAll(): Promise<void> {
    cancelExpand(); const current = expansion;
    expandingAll.value = true; batchChange.value = true; expandedCount.value = 0; motion.cancel();
    const errors: string[] = [];
    const queue = rootNodes.value.filter(node => rootFor(node)?.online);
    while (queue.length && current === expansion && valid()) {
      const children = await Promise.all(queue.splice(0, 4).map(async data => {
        try {
          const entries = await readDirectory(data);
          if (current !== expansion || !valid()) return [];
          const node = tree.value?.getNode(data.key); if (!node) return [];
          reconcile(node, entries); node.loaded = true; node.loading = false; node.updateLeafState(); node.expand();
          expandedCount.value++;
          if (!files.expandedKeys.includes(data.key)) files.expandedKeys.push(data.key);
          return entries.filter(entry => entry.directory && !entry.symlink);
        } catch (error) { errors.push(errorText(error)); return []; }
      }));
      queue.push(...children.flat()); await nextTick();
      // Let input and paint run even when an entire large subtree is already cached.
      if (queue.length > 4 || expandedCount.value % 16 === 0) await new Promise<void>(resolve => setTimeout(resolve, 0));
    }
    if (current === expansion && valid()) {
      if (filterText.value) { filterExpansion = [...files.expandedKeys]; applyFilter(); }
      failure.value = errors.length ? `部分目录未能展开：${[...new Set(errors)].join('；')}` : '';
      await nextTick(); expandingAll.value = false; suppressBatchMotion();
    }
  }
  async function collapseAll(): Promise<void> {
    cancelExpand(); motion.cancel();
    for (const data of [...rootNodes.value, ...loadedNodes.value]) tree.value?.getNode(data.key)?.collapse();
    files.expandedKeys = []; if (filterExpansion) filterExpansion = [];
    await nextTick(); suppressBatchMotion();
  }
  async function setSort(value: string): Promise<void> {
    const [field, direction] = value.split(':');
    if (!FILE_SORT_FIELDS.some(item => item.value === field) || !['asc', 'desc'].includes(direction)) return;
    settings.fileSortField = field as FileSortField; settings.fileSortDirection = direction as FileSortDirection;
    await motion.update(() => {
      for (const [key, entries] of directories) { const parent = tree.value?.getNode(key); if (parent) reconcile(parent, sorted(entries)); }
    }, nextTick);
    if (filterText.value) applyFilter();
    await Promise.all([
      props.rpc.request('settings.update', { key: 'files.sortField', value: field }),
      props.rpc.request('settings.update', { key: 'files.sortDirection', value: direction }),
    ]).catch(error => { if (valid()) failure.value = errorText(error); });
  }
  async function reveal(rootId: string, path: string): Promise<boolean> {
    const parts = path.split('/').filter(Boolean);
    let parentPath = '';
    for (let index = 0; index < parts.length; index++) {
      if (!valid()) return false;
      const parent = tree.value?.getNode(`${rootId}:${parentPath}`);
      if (!parent || !rootFor(parent.data as FileTreeNode)?.online) return false;
      const entries = await readDirectory(parent.data as FileTreeNode, true);
      if (!valid()) return false;
      reconcile(parent, entries); parent.loaded = true; parent.updateLeafState(); parent.expand(); expand(parent.data as FileTreeNode);
      parentPath = [parentPath, parts[index]].filter(Boolean).join('/'); await nextTick();
    }
    const node = tree.value?.getNode(`${rootId}:${path}`);
    if (!node) return false;
    selected.value = node.data as FileTreeNode; tree.value?.setCurrentKey(`${rootId}:${path}`, false);
    if (filterText.value) applyFilter();
    return true;
  }
  function expand(node: FileTreeNode): void { if (!filterText.value && !files.expandedKeys.includes(node.key)) files.expandedKeys.push(node.key); }
  function collapse(node: FileTreeNode): void { if (!filterText.value) files.expandedKeys = files.expandedKeys.filter(key => key !== node.key && !key.startsWith(`${node.key}/`) && !(node.root && key.startsWith(node.key))); }
  watch(() => props.active, active => { if (active) void refresh(); });
  onMounted(() => { files.roots.forEach(root => knownDirectories.set(root.id, root.directory)); if (props.active !== false) void refresh(); });
  onBeforeUnmount(() => { disposed = true; cancelExpand(); if (batchTimer) clearTimeout(batchTimer); motion.cancel(); });
  return { reveal, tree, treeRegion, initialTreeData, selected, failure, filterText, loadedNodes, emptyDirectories, rootNodes, rootFor,
    filterNode, refresh, loadNodes, loadDirectories, expand, collapse, expandingAll, expandedCount, batchChange, cancelExpand, expandAll, collapseAll, setSort };
}
