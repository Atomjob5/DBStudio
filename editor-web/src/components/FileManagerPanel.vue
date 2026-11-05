<template>
  <section class="file-manager" aria-label="文件管理" v-loading="busy">
    <header class="file-manager-header">
      <div class="file-manager-title"><strong>文件管理</strong></div>
      <div class="file-manager-actions">
      <el-dropdown ref="headerMenu" trigger="click" @command="run">
        <IconTooltip content="文件操作菜单" placement="bottom"><el-button text circle size="small" :icon="MoreIcon" aria-label="文件操作菜单" /></IconTooltip>
        <template #dropdown><el-dropdown-menu>
          <el-dropdown-item v-for="action in actions" :key="action.id" :command="action.id" :disabled="action.disabled" :divided="action.id === 'delete'">{{ action.label }}</el-dropdown-item>

      <el-menu class="file-sort-menu" mode="horizontal" menu-trigger="click" :ellipsis="false" :default-active="`${settings.fileSortField}:${settings.fileSortDirection}`" @select="sortFromMenu">
        <el-sub-menu index="sort" :show-timeout="0" :hide-timeout="100" popper-class="file-sort-popup">
          <template #title><span>排序</span></template>
          <el-sub-menu v-for="field in FILE_SORT_FIELDS" :key="field.value" :index="field.value">
            <template #title>{{ field.label }}{{ settings.fileSortField === field.value ? ' ✓' : '' }}</template>
            <el-menu-item :index="`${field.value}:asc`">升序{{ settings.fileSortField === field.value && settings.fileSortDirection === 'asc' ? ' ✓' : '' }}</el-menu-item>
            <el-menu-item :index="`${field.value}:desc`">降序{{ settings.fileSortField === field.value && settings.fileSortDirection === 'desc' ? ' ✓' : '' }}</el-menu-item>
          </el-sub-menu>
        </el-sub-menu>
      </el-menu>
        </el-dropdown-menu></template>
      </el-dropdown>

      <IconTooltip content="刷新文件树" placement="bottom"><el-button text circle size="small" :icon="RefreshIcon" aria-label="刷新文件树" @click="refresh" /></IconTooltip>
      </div>
    </header>
    <div class="file-manager-search"><el-input v-model="filterText" :prefix-icon="Search" :clear-icon="ClearIcon" clearable size="small" placeholder="筛选已加载文件或文件夹" aria-label="筛选已加载文件或文件夹" /></div>
    <p v-if="failure" class="file-message" role="alert">{{ failure }} <el-button text size="small" @click="refresh">重试</el-button></p>
    <div v-if="expandingAll" class="file-task" role="status">正在展开 · 已读取 {{ expandedCount }} 个目录 <el-button text size="small" @click="cancelExpand">取消</el-button></div>
    <div v-for="task in files.tasks.filter(t => t.status !== 'complete')" :key="task.id" class="file-task" role="status">
      <span>{{ task.status === 'running' ? '正在移动' : '移动中断' }} · {{ stageLabel(task.stage) }}</span>
      <small :title="task.source">{{ task.source }} → {{ task.target }}</small>
      <small v-if="task.message">{{ task.message }}</small>
      <el-button v-if="task.status === 'interrupted'" size="small" @click="resume(task.id)">恢复移动</el-button>
    </div>
    <el-empty v-if="!files.roots.length" description="添加磁盘目录以管理 SQL 脚本" :image-size="64">
      <el-button size="small" @click="configure()">添加文件工作区</el-button>
    </el-empty>
    <el-dropdown v-else class="file-tree-context" trigger="contextmenu" @command="run">
    <div ref="treeRegion" class="file-tree-region" :class="{ 'file-tree-batch': expandingAll || batchChange }" @contextmenu.self="selected = undefined"
      @dragenter.capture="fileDrag.over" @dragover.capture="fileDrag.over" @dragleave="fileDrag.leave" @drop.capture="fileDrag.drop"
      @pointerdown.capture="fileDrag.pointerDown" @click.capture="fileDrag.guardClick" @dblclick.capture="fileDrag.guardClick">
    <el-tree :empty-text="filterText ? '已加载节点中没有匹配项' : '目录为空'" :icon="ChevronRightIcon" :filter-node-method="filterNode" ref="tree" class="file-tree" :data="initialTreeData" node-key="key"
             lazy :load="loadNodes" :props="{ label: 'name', isLeaf: 'leaf' }" highlight-current
             :expand-on-click-node="false" :default-expanded-keys="files.expandedKeys" :current-node-key="selected?.key"
             @node-expand="expand" @node-collapse="collapse" @node-click="select" @node-contextmenu="context">
      <template #default="{ data, node }">
        <el-dropdown class="file-node-menu" trigger="contextmenu" @command="command => runForNode(String(command), data)">
        <span class="file-node" :class="{ 'file-drop-target': fileDrag.targetKey.value === data.key }" :data-file-key="data.key"
          :draggable="fileDrag.canDrag(data)" @dragstart.stop="fileDrag.start($event, data)" @dragend="fileDrag.end" :title="nodeTitle(data)" @contextmenu="context($event, data)" @dblclick="open(data)">
          <el-icon v-if="data.directory" :style="{ color: folderColor(data) }"><component :is="node.expanded ? FolderOpenIcon : FolderIcon" /></el-icon><FileTypeIcon v-else :name="data.name" />
          <span>{{ data.name }}</span>
          <small v-if="emptyDirectories.has(data.key)">空目录</small><small v-if="data.symlink">链接</small><small v-else-if="data.root && !rootFor(data)?.online">离线</small>
        </span>
        <template #dropdown><el-dropdown-menu>
          <el-dropdown-item v-for="action in actionsFor(data)" :key="action.id" :command="action.id"
                            :disabled="action.disabled" :divided="action.id === 'delete'">{{ action.label }}</el-dropdown-item>
        </el-dropdown-menu></template>
        </el-dropdown>
      </template>
    </el-tree>
    <div v-if="fileDrag.hint.value" class="file-drag-hint" role="status">{{ fileDrag.hint.value }}</div>
    </div>
    <template #dropdown><el-dropdown-menu>
      <el-dropdown-item command="expand-all" :disabled="!files.roots.length || expandingAll">全部展开</el-dropdown-item>
      <el-dropdown-item command="collapse-all" :disabled="!files.roots.length">全部折叠</el-dropdown-item>
      <el-dropdown-item command="refresh">刷新</el-dropdown-item>
    </el-dropdown-menu></template>
    </el-dropdown>
    <div v-if="files.recent.length" class="file-recent-divider" role="separator" tabindex="0" aria-label="调整最近打开高度" aria-orientation="horizontal"
      :aria-valuenow="Math.round(recentHeight)" :aria-valuemin="Math.round(recentBounds.min)" :aria-valuemax="Math.round(recentBounds.max)"
      @pointerdown="startRecentResize" @keydown="resizeRecentWithKeyboard" />
    <div v-if="files.recent.length" :style="{ height: `${recentHeight}px` }" class="file-recent">
      <strong>最近打开</strong>
      <button v-for="item in files.recent" :key="item.identity" :title="item.identity"
              @click="emit('open', { ...item, directory: false })"><FileTypeIcon :name="item.name" /><span>{{ item.name }}</span></button>
    </div>
    <el-dialog v-model="settingsOpen" :title="editingRoot ? '设置文件工作区' : '添加文件工作区'" width="520px" append-to-body
               :close-on-click-modal="!selectingDirectory && !busy" :close-on-press-escape="!selectingDirectory && !busy"
               :show-close="!selectingDirectory && !busy">
      <el-form label-position="top" :disabled="selectingDirectory || busy" @submit.prevent="saveSettings">
        <el-form-item label="显示名称"><el-input v-model="form.name" maxlength="100" /></el-form-item>
        <el-form-item label="磁盘目录">
          <div class="directory-selection">
            <el-input :model-value="form.directory" readonly aria-label="已选择的磁盘目录" placeholder="在页面中选择文件夹" />
            <el-button ref="directoryTrigger" :disabled="busy || selectingDirectory" @click="chooseDirectory">{{ editingRoot ? '重新选择' : '选择目录' }}</el-button>
          </div>
        </el-form-item>
        <el-form-item label="文件夹颜色"><FolderColorField v-model="form.color" root /></el-form-item>
        <el-form-item label="显示后缀">
          <el-select v-model="form.extensions" multiple filterable allow-create clearable default-first-option
                     aria-label="显示后缀" placeholder="全部文件" @change="normalizeSelectedExtensions">
            <el-option v-for="option in extensionOptions" :key="option.value" :label="option.label" :value="option.value"><span class="file-extension-option"><FileTypeIcon :name="option.value" />{{ option.label }}</span></el-option>
          </el-select>
        </el-form-item>
        <p class="file-hint">{{ form.extensions.length ? `仅显示：${form.extensions.join('、')}` : '当前显示：全部文件' }}。文件夹始终显示，可搜索或添加自定义后缀。</p>
        <p v-if="dialogFailure" role="alert">{{ dialogFailure }}</p>
      </el-form>
      <template #footer><el-button :disabled="selectingDirectory || busy" @click="settingsOpen = false">取消</el-button><el-button type="primary" :disabled="selectingDirectory || !form.directory" :loading="busy" @click="saveSettings">保存</el-button></template>
    </el-dialog>
    <DirectoryBrowserDialog v-model="selectingDirectory" :rpc="rpc" :initial-directory="form.directory" @selected="form.directory = $event" @closed="restoreDirectoryFocus" />
    <el-dialog v-model="colorOpen" title="设置文件夹颜色" width="360px" append-to-body>
      <p class="file-hint">{{ colorTarget?.name }} · {{ colorTarget?.root ? '根目录默认颜色' : '未独立设色的子目录继承此颜色' }}</p>
      <FolderColorField v-model="chosenColor" :root="colorTarget?.root" :inherited-color="colorTarget && !colorTarget.root ? folderColor({ ...colorTarget, path: colorTarget.path.split('/').slice(0, -1).join('/') }) : undefined" />
      <p v-if="colorFailure" role="alert">{{ colorFailure }}</p>
      <template #footer><el-button :disabled="busy" @click="colorOpen = false">取消</el-button><el-button type="primary" :loading="busy" @click="saveColor">保存</el-button></template>
    </el-dialog>
    <el-dialog v-model="moveOpen" title="移动到文件夹" width="480px" append-to-body>
      <p class="file-hint">选择当前工作区内的目标文件夹，同名文件不会覆盖。</p>
      <el-tree :key="moveTreeKey" :data="rootNodes.filter(r => rootFor(r)?.online)" lazy :load="loadDirectories" node-key="key"
               :props="{ label: 'name', isLeaf: 'leaf' }" highlight-current @node-click="moveTarget = $event">
        <template #default="{ data, node }"><span class="file-node"><el-icon :style="{ color: folderColor(data) }"><component :is="node.expanded ? FolderOpenIcon : FolderIcon" /></el-icon><span>{{ data.name }}</span></span></template>
      </el-tree>
      <p v-if="dialogFailure" role="alert">{{ dialogFailure }}</p>
      <template #footer><el-button @click="moveOpen = false">取消</el-button><el-button type="primary" :disabled="!moveTarget" :loading="busy" @click="submitMove">移动</el-button></template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { ElMessage, ElMessageBox, type ButtonInstance, type DropdownInstance } from "element-plus";
import { Search } from "@element-plus/icons-vue";
import FileTypeIcon from "./FileTypeIcon.vue";
import FolderColorField from "./FolderColorField.vue";
import IconTooltip from "./IconTooltip.vue";
import { inheritedFolderColor } from "../files/folderColors";
import DirectoryBrowserDialog from "./DirectoryBrowserDialog.vue";
import type { RpcClient } from "../bridge/rpc";
import { useSettingsStore } from "../stores/settings";
import { useManagedFileTree, type FileTreeNode as Node } from "../files/useManagedFileTree";
import { FILE_SORT_FIELDS, clampRecentHeight, recentHeightBounds } from "../files/fileTreePresentation";
import { useFileTreeDrag } from "../files/useFileTreeDrag";
import { useFileStore } from "../stores/files";
import { FILE_EXTENSION_OPTIONS, normalizeExtensions } from "../files/fileExtensions";
import { joinDiskPath, type FileRoot, type FileEntry, type FileDocument, type FileMoveTask } from "../files/workspaceFiles";
import { MoreIcon, RefreshIcon, FolderIcon, FolderOpenIcon, ClearIcon, ChevronRightIcon } from "../icons";

const props = withDefaults(defineProps<{ active?: boolean; rpc: RpcClient; beforeDelete: (node: FileEntry) => Promise<boolean>; beforeDirectoryChange: (rootId: string) => Promise<boolean> }>(), { active: true });
const emit = defineEmits<{ open: [node: FileEntry]; saveAs: [node: FileEntry]; deleted: [identity: string]; refreshed: []; task: [task: FileMoveTask] }>();
const files = useFileStore();
const settings = useSettingsStore();
const { reveal, tree, treeRegion, initialTreeData, selected, failure, filterText, emptyDirectories, rootNodes, rootFor,
  filterNode, refresh, loadNodes, loadDirectories, expand, collapse, expandingAll, expandedCount, batchChange, cancelExpand, expandAll, collapseAll, setSort } = useManagedFileTree(props, () => emit("refreshed"));
const busy = ref(false);
const headerMenu = ref<DropdownInstance>();
async function sortFromMenu(command: string): Promise<void> { headerMenu.value?.handleClose(); await setSort(command); }
const fileDrag = useFileTreeDrag({ rpc: props.rpc, tree, region: treeRegion,
  select: node => { selected.value = { ...node, key: `${node.rootId}:${node.path}` }; },
  task: task => emit('task', task), error: error => { failure.value = errorText(error); ElMessage.error(failure.value); } });
let revealing = false;
watch(() => files.tasks, async () => {
  if (revealing) return;
  revealing = true;
  try {
    while (!disposed) {
      const request = files.moveReveals.find(item => files.tasks.some(task => task.id === item.taskId && task.status === 'complete'));
      if (!request) break;
      files.moveReveals = files.moveReveals.filter(item => item.taskId !== request.taskId);
      if (!await reveal(request.rootId, request.path) && !disposed) ElMessage.info('文件已移动，当前筛选条件下未显示');
    }
  } catch (error) { if (!disposed) failure.value = errorText(error); }
  finally { revealing = false; }
}, { deep: true });
watch(() => props.active, active => { if (!active) fileDrag.end(); });
const selectingDirectory = ref(false);
const directoryTrigger = ref<ButtonInstance>();
async function restoreDirectoryFocus(): Promise<void> {
  await nextTick();
  if (settingsOpen.value && !selectingDirectory.value) directoryTrigger.value?.ref?.focus();
}
// The nested trap may restore its previous (disabled) trigger after model updates.
// Wait until that release finishes before returning keyboard focus to the form.
watch(selectingDirectory, open => {
  if (!open) void nextTick(() => requestAnimationFrame(() => { void restoreDirectoryFocus(); }));
});
let disposed = false;
const settingsOpen = ref(false), editingRoot = ref<FileRoot>(), dialogFailure = ref("");
const form = ref({ name: "", directory: "", extensions: [] as string[], color: "" });
const extensionOptions = computed(() => [...FILE_EXTENSION_OPTIONS, ...form.value.extensions
  .filter(value => !FILE_EXTENSION_OPTIONS.some(option => option.value === value)).map(value => ({ value, label: value }))]);
const moveOpen = ref(false), moveTarget = ref<Node>(), moveSource = ref<Node>(), moveTreeKey = ref(0);
const colorOpen = ref(false), colorTarget = ref<Node>(), chosenColor = ref(""), colorFailure = ref("");
const folderColor = (node: FileEntry) => inheritedFolderColor(rootFor(node), node.path, files.folderColors) || "var(--db-muted)";
const nodeTitle = (node: FileEntry) => joinDiskPath(rootFor(node)?.directory ?? "", node.path);
const errorText = (error: unknown) => (error as Error)?.message || "文件操作失败";
const stageLabel = (stage: string) => ({ queued: "等待", renaming: "移动", copying: "复制", verified: "校验完成", published: "目标已就绪", cleaning: "清理源文件", complete: "完成" }[stage] ?? stage);
function actionsFor(node?: Node) {
  const root = node ? rootFor(node) : undefined;
  const writable = Boolean(node && root?.online && !node.symlink);
  return [
    { id: "add", label: "添加文件工作区", disabled: false },
    { id: "settings", label: "设置文件工作区", disabled: !node?.root },
    { id: "remove", label: "移除文件工作区", disabled: !node?.root },
    { id: "color", label: "设置文件夹颜色", disabled: !writable || !node?.directory },
    { id: "new-file", label: "新建文件", disabled: !writable || !node?.directory },
    { id: "new-folder", label: "新建文件夹", disabled: !writable || !node?.directory },
    { id: "open", label: "打开", disabled: !writable || node?.directory },
    { id: "save-as", label: "另存为", disabled: !writable || node?.directory },
    { id: "rename", label: "重命名", disabled: !writable || node?.root },
    { id: "move", label: "移动到…", disabled: !writable || node?.root },
    { id: "delete", label: "移到系统回收站", disabled: !writable || node?.root },
    { id: "expand-all", label: "全部展开", disabled: !files.roots.length || expandingAll.value },
    { id: "collapse-all", label: "全部折叠", disabled: !files.roots.length },
    { id: "refresh", label: "刷新", disabled: false },
  ];
}
const actions = computed(() => actionsFor(selected.value));
function select(data: Node, _node?: unknown, _instance?: unknown, event?: MouseEvent): void {
  selected.value = data;
  if (!event || event.detail > 1 || !data.directory || data.symlink) return;
  const node = tree.value?.getNode(data.key); if (!node) return;
  if (node.expanded) { node.collapse(); collapse(data); }
  else if (rootFor(data)?.online) node.expand(() => expand(data));
}
function context(evt: Event, node: Node): void {
  evt.preventDefault(); selected.value = node; tree.value?.setCurrentKey(node.key);
}
async function runForNode(command: string, node: Node): Promise<void> {
  selected.value = node; tree.value?.setCurrentKey(node.key); await run(command);
}
function open(node: FileEntry): void { if (!node.directory && !node.symlink) emit("open", node); }
function configure(root?: FileRoot): void {
  editingRoot.value = root; form.value = { name: root?.name ?? "", directory: root?.directory ?? "", extensions: [...(root?.extensions ?? [])], color: root?.color ?? "" };
  dialogFailure.value = ""; settingsOpen.value = true;
}
function normalizeSelectedExtensions(): void {
  try { form.value.extensions = normalizeExtensions(form.value.extensions); dialogFailure.value = ""; }
  catch (error) { dialogFailure.value = errorText(error); }
}
function chooseDirectory(): void {
  if (!busy.value) selectingDirectory.value = true;
}
async function saveSettings(): Promise<void> {
  if (busy.value || selectingDirectory.value) return;
  busy.value = true; dialogFailure.value = "";
  const workspace = props.rpc.activeWorkspaceId;
  try {
    form.value.extensions = normalizeExtensions(form.value.extensions);
    const rootId = editingRoot.value?.id ?? "";
    const payload = { rootId, ...form.value, extensions: form.value.extensions.join(","), previousDirectory: editingRoot.value?.directory };
    const validated = await props.rpc.request<{ directory: string; changed: boolean }>("files.validateRoot", payload);
    if (workspace !== props.rpc.activeWorkspaceId || disposed) return;
    if (rootId && validated.changed && !await props.beforeDirectoryChange(rootId)) return;
    if (workspace !== props.rpc.activeWorkspaceId || disposed) return;
    await props.rpc.request("files.configure", { ...payload, directory: validated.directory });
    if (rootId && validated.changed) files.expandedKeys = files.expandedKeys.filter(key => !key.startsWith(`${rootId}:`));
    settingsOpen.value = false; await refresh(); selected.value = undefined;
  } catch (e) { dialogFailure.value = errorText(e); }
  finally { busy.value = false; }
}
async function run(command: string): Promise<void> {
  if (actions.value.find(a => a.id === command)?.disabled) return;
  const node = selected.value;
  try {
    if (command === "add") { configure(); return; }
    if (command === "refresh") { await refresh(); return; }
    if (command === "expand-all") { await expandAll(); return; }
    if (command === "collapse-all") { await collapseAll(); return; }
    if (!node) return;
    if (command === "color") {
      colorTarget.value = { ...node }; chosenColor.value = node.root ? rootFor(node)?.color ?? "" : files.folderColors.find(item => item.rootId === node.rootId && item.path === node.path)?.color ?? "";
      colorFailure.value = ""; colorOpen.value = true; return;
    }
    if (command === "settings") { configure(rootFor(node)); return; }
    if (command === "open") { open(node); return; }
    if (command === "save-as") { emit("saveAs", node); return; }
    if (command === "remove") {
      await ElMessageBox.confirm("仅移除目录配置，磁盘文件不会删除。", "移除文件工作区", { type: "warning" });
      await props.rpc.request("files.remove", { rootId: node.rootId });
      selected.value = undefined; await refresh(); return;
    }
    if (command === "new-file" || command === "new-folder") {
      const directory = command === "new-folder";
      const { value: name } = await ElMessageBox.prompt("请输入名称", directory ? "新建文件夹" : "新建文件", { inputValue: directory ? "新建文件夹" : "新建文件.sql" });
      const result = await props.rpc.request<FileDocument & { path?: string }>("files.create", { rootId: node.rootId, parent: node.path, name, directory });
      files.invalidateDirectories([{ rootId: node.rootId, path: node.path }]);
      if (!directory) {
        emit("open", { rootId: node.rootId, path: result.reference.path, name, directory: false });
        const root = rootFor(node);
        if (root?.extensions.length && !root.extensions.some(ext => name.toLowerCase().endsWith(ext))) {
          await ElMessageBox.confirm("文件已创建并打开，但被后缀过滤隐藏。是否调整显示后缀？", "显示过滤", { confirmButtonText: "调整过滤", cancelButtonText: "保持当前设置" });
          configure(root);
        }
      }
      return;
    }
    if (command === "delete") {
      await ElMessageBox.confirm(node.directory ? "将此文件夹及全部内容（包括过滤隐藏的文件）移入系统回收站？" : "将此文件移入系统回收站？", "删除确认", { type: "warning" });
      if (!await props.beforeDelete(node)) return;
      const result = await props.rpc.request<{ identity: string }>("files.trash", { rootId: node.rootId, path: node.path });
      emit("deleted", result.identity); selected.value = undefined; files.invalidateDirectories([{ rootId: node.rootId, path: node.path.split("/").slice(0, -1).join("/") }]); return;
    }
    if (command === "rename") {
      const { value: name } = await ElMessageBox.prompt("请输入新名称", "重命名", { inputValue: node.name });
      const parent = node.path.split("/").slice(0, -1).join("/");
      const task = await props.rpc.request<FileMoveTask>("files.move", { rootId: node.rootId, path: node.path, targetRootId: node.rootId, targetDirectory: parent, name });
      emit("task", task); return;
    }
    if (command === "move") { moveSource.value = { ...node }; moveTarget.value = undefined; dialogFailure.value = ""; moveTreeKey.value++; moveOpen.value = true; }
  } catch (e) { if (e !== "cancel" && e !== "close") { failure.value = errorText(e); ElMessage.error(failure.value); } }
}
async function saveColor(): Promise<void> {
  const node = colorTarget.value; if (!node || busy.value) return;
  const workspace = props.rpc.activeWorkspaceId;
  busy.value = true; colorFailure.value = "";
  try {
    await props.rpc.request("files.setFolderColor", { rootId: node.rootId, path: node.path, color: chosenColor.value });
    // Update appearance without rebuilding the lazy tree or disturbing the selected node.
    const [roots, colors] = await Promise.all([props.rpc.request<FileRoot[]>("files.roots"), props.rpc.request<typeof files.folderColors>("files.folderColors")]);
    if (disposed || workspace !== props.rpc.activeWorkspaceId) return;
    for (const config of roots) { const existing = files.roots.find(item => item.id === config.id); if (existing) existing.color = config.color; }
    files.folderColors = colors; colorOpen.value = false;
  } catch (e) { colorFailure.value = errorText(e); }
  finally { busy.value = false; }
}
async function submitMove(): Promise<void> {
  const source = moveSource.value, target = moveTarget.value; if (!source || !target) return;
  busy.value = true;
  try {
    const task = await props.rpc.request<FileMoveTask>("files.move", { rootId: source.rootId, path: source.path, targetRootId: target.rootId, targetDirectory: target.path });
    moveOpen.value = false; emit("task", task);
  } catch (e) { dialogFailure.value = errorText(e); }
  finally { busy.value = false; }
}
async function resume(taskId: string): Promise<void> {
  try { emit("task", await props.rpc.request<FileMoveTask>("files.resume", { taskId })); }
  catch (e) { failure.value = errorText(e); }
}
const availableHeight = ref(600);
const recentBounds = computed(() => recentHeightBounds(availableHeight.value));
const recentHeight = computed(() => clampRecentHeight(settings.fileRecentHeight, availableHeight.value));
let resizeObserver: ResizeObserver | undefined;
let stopResize: (() => void) | undefined;
function measureRecentSpace(): void {
  const region = treeRegion.value;
  if (region && region.getBoundingClientRect().height) {
    const recent = region.closest('.file-manager')?.querySelector<HTMLElement>('.file-recent');
    availableHeight.value = region.getBoundingClientRect().height + (recent?.getBoundingClientRect().height ?? 0);
  }
}
function saveRecentHeight(): void {
  void props.rpc.request('settings.update', { key: 'layout.fileRecentHeight', value: String(settings.fileRecentHeight) }).catch(error => { failure.value = errorText(error); });
}
function startRecentResize(event: PointerEvent): void {
  if (event.button !== 0) return;
  event.preventDefault(); stopResize?.(); measureRecentSpace();
  const handle = event.currentTarget as HTMLElement, start = event.clientY, height = recentHeight.value;
  handle.setPointerCapture?.(event.pointerId);
  const move = (e: PointerEvent) => { settings.fileRecentHeight = clampRecentHeight(height + start - e.clientY, availableHeight.value); };
  const stop = () => { handle.removeEventListener('pointermove', move); handle.removeEventListener('pointerup', finish); handle.removeEventListener('pointercancel', finish); stopResize = undefined; };
  const finish = () => { stop(); saveRecentHeight(); };
  handle.addEventListener('pointermove', move); handle.addEventListener('pointerup', finish); handle.addEventListener('pointercancel', finish); stopResize = stop;
}
function resizeRecentWithKeyboard(event: KeyboardEvent): void {
  if (!['ArrowUp', 'ArrowDown', 'Home', 'End'].includes(event.key)) return;
  event.preventDefault(); measureRecentSpace();
  settings.fileRecentHeight = event.key === 'Home' ? recentBounds.value.min : event.key === 'End' ? recentBounds.value.max
    : clampRecentHeight(recentHeight.value + (event.key === 'ArrowUp' ? 10 : -10), availableHeight.value);
  saveRecentHeight();
}
watch([treeRegion, () => props.active], () => { void nextTick(() => { observeSize(); measureRecentSpace(); }); });
function observeSize(): void { const host = treeRegion.value?.closest('.file-manager'); if (host) resizeObserver?.observe(host); }
onMounted(() => {
  if (typeof ResizeObserver !== 'undefined') { resizeObserver = new ResizeObserver(measureRecentSpace); observeSize(); }
  void nextTick(measureRecentSpace);
});
onBeforeUnmount(() => { disposed = true; resizeObserver?.disconnect(); stopResize?.(); });
</script>

<style scoped>
.file-manager { height:100%; min-height:0; display:flex; flex-direction:column; overflow:hidden; color:var(--db-text); background:var(--db-panel-soft); }
.file-manager-header { flex-shrink:0; min-height:40px; padding:6px 8px 6px 12px; box-sizing:border-box; display:flex; align-items:center; justify-content:space-between; }
.file-manager-title { display:flex; align-items:center; min-width:0; }
.file-manager-title strong { font-size:13px; }
.file-manager-actions { display:flex; align-items:center; gap:1px; }
.file-manager-search { padding:0 8px 8px; border-bottom:1px solid var(--db-border-soft); }
.file-tree-context { display:flex; flex:1; min-height:0; overflow:hidden; color:inherit; }
.file-tree-region { width:100%; position:relative; overflow-anchor:none; flex:1; min-height:0; overflow:auto; padding:5px 6px 8px; }
.file-tree { background:transparent; }
.file-filter-empty { text-align:center; font-size:12px; color:var(--db-muted); padding:18px 8px; }
:deep(.el-tree-node__content) { min-height:30px; margin:1px 0; border-radius:7px; }
:deep(.el-tree-node__content:hover) { background:var(--db-control-hover); }
:deep(.el-tree-node.is-current>.el-tree-node__content) { background:var(--db-accent-soft); }
.file-node-menu { display:flex; width:100%; min-width:0; }
.directory-selection { display:flex; width:100%; gap:8px; }
.directory-selection .el-input { flex:1; min-width:0; }
.file-manager :deep(.el-select) { width:100%; }
.file-node { width:100%; display:flex; align-items:center; gap:6px; min-width:0; }
.file-node > span { overflow:hidden; text-overflow:ellipsis; white-space:nowrap; font-size:12px; font-weight:500; }
.file-node small { white-space:nowrap; font-size:9px; }
.file-extension-option { display:flex; align-items:center; gap:8px; }
.file-node small,.file-hint { color:var(--db-text-secondary); font-size:12px; }
.file-message,.file-task { font-size:12px; padding:8px; background:var(--db-panel-soft); overflow-wrap:anywhere; }
.file-task small { display:block; margin:4px 0; }
.file-recent { box-sizing:border-box; flex-shrink:0; overflow:auto; border-top:1px solid var(--db-border-soft); padding:8px; font-size:11px; }
.file-recent button { display:flex; align-items:center; gap:6px; width:100%; border:0; background:transparent; color:var(--db-text-secondary); text-align:left; cursor:pointer; padding:5px; overflow:hidden; text-overflow:ellipsis; white-space:nowrap; border-radius:7px; }
.file-recent-divider { height:5px; flex-shrink:0; cursor:row-resize; border-top:1px solid var(--db-border-soft); touch-action:none; }
.file-recent-divider:hover { background:var(--db-accent-soft); }
.file-recent-divider:focus-visible { outline:2px solid var(--db-accent); outline-offset:-2px; }
.file-sort-menu { width:100%; height:32px; border:0; background:transparent; --el-menu-horizontal-height:32px; --el-menu-item-height:32px; }
.file-sort-menu :deep(.el-sub-menu) { width:100%; }
.file-sort-menu :deep(.el-sub-menu__title) { width:100%; justify-content:space-between; border:0!important; padding:0 12px!important; height:32px; font-size:14px; color:var(--el-text-color-regular); }
.file-manager-actions :deep(.el-button) { width:24px; height:24px; padding:0; }
.file-manager-actions :deep(.el-button .el-icon) { font-size:12px; }
:deep(.el-tree-node__content:has(.file-drop-target)) { background:var(--db-accent-soft); outline:1px solid var(--db-accent); outline-offset:-1px; }
.file-node[draggable=true] { cursor:grab; }
.file-drag-hint { position:sticky; bottom:6px; margin:0 4px; padding:6px 8px; border-radius:6px; background:var(--db-panel); color:var(--db-text); border:1px solid var(--db-border); font-size:12px; pointer-events:none; }
.file-tree-batch :deep(.el-tree-node__children) { transition:none!important; }
@media (prefers-reduced-motion: reduce) { .file-tree :deep(.el-tree-node__children), .file-tree :deep(.el-tree-node__expand-icon) { transition:none!important; } }
.file-recent button:hover { background:var(--db-control-hover); }
.file-recent button span { overflow:hidden; text-overflow:ellipsis; }
</style>
