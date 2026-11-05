<template>
  <el-dialog :model-value="modelValue" title="选择目录" width="min(760px, 94vw)" append-to-body
             class="directory-browser-dialog" @close-auto-focus="emit('closed')" @update:model-value="emit('update:modelValue', $event)">
    <div class="directory-browser" :aria-busy="loadingRoots || navigating || confirming">
      <aside class="directory-locations" aria-label="常用位置">
        <strong>常用位置</strong>
        <button v-for="location in roots?.locations ?? []" :key="location.path" type="button"
                :title="location.reason || location.path" :disabled="!location.selectable || confirming || loadingRoots"
                @click="navigate(location.path)">
          <el-icon><FolderIcon /></el-icon><span>{{ location.name }}</span><small v-if="!location.selectable">不可用</small>
        </button>
      </aside>
      <section class="directory-content">
        <nav class="directory-breadcrumbs" aria-label="当前位置">
          <template v-for="(crumb, index) in breadcrumbs" :key="crumb.path">
            <span v-if="index" aria-hidden="true">›</span>
            <button type="button" :title="crumb.path" :disabled="confirming || loadingRoots" @click="navigate(crumb.path)">{{ crumb.name }}</button>
          </template>
        </nav>
        <div class="directory-options">
          <el-button size="small" :disabled="breadcrumbs.length < 2 || confirming || loadingRoots" @click="navigate(breadcrumbs[breadcrumbs.length - 2].path)">上一级</el-button>
          <el-checkbox v-model="showHidden" :disabled="confirming || navigating || loadingRoots" @change="toggleHidden">显示隐藏目录</el-checkbox>
        </div>
        <p v-if="hint" class="directory-hint" role="status">{{ hint }}</p>
        <div v-if="failure" class="directory-failure" role="alert">
          <span>{{ failure }}</span><el-button text size="small" :disabled="navigating || loadingRoots || confirming" @click="retry">重试</el-button>
        </div>
        <div v-loading="loadingRoots || navigating || confirming" class="directory-tree-viewport">
          <el-tree v-if="listing" ref="treeRef" :key="treeEpoch" :data="treeRoots" node-key="path" lazy :load="loadChildren"
                   :props="{ label: 'name', isLeaf: 'leaf' }" :default-expanded-keys="[listing.path]"
                   :current-node-key="selected?.path" highlight-current :expand-on-click-node="false" @node-click="selectNode">
            <template #default="{ data }">
              <span class="directory-node" :class="{ unavailable: !data.selectable }" :aria-disabled="!data.selectable"
                    :title="data.reason || data.path">
                <el-icon><FolderIcon /></el-icon><span>{{ data.name }}</span><small v-if="data.reason">{{ data.reason }}</small>
              </span>
            </template>
          </el-tree>
          <el-empty v-else-if="!loadingRoots && !navigating" :image-size="48" description="请选择可访问的位置" />
        </div>
      </section>
    </div>
    <div class="directory-selected" aria-label="待选择目录">{{ selected?.path || '尚未选择目录' }}</div>
    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :disabled="!selected?.selectable || loadingRoots || navigating || confirming" :loading="confirming" @click="confirm">选择此目录</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import type { LoadFunction } from "element-plus";
import type { RpcClient } from "../bridge/rpc";
import { childNodes, type BrowseNode, type DirectoryListing, type DirectoryRoots } from "../files/directoryBrowser";
import { FolderIcon } from "../icons";

const props = defineProps<{ modelValue: boolean; initialDirectory: string; rpc: RpcClient }>();
const emit = defineEmits<{ "update:modelValue": [value: boolean]; selected: [path: string]; closed: [] }>();
const roots = ref<DirectoryRoots>(), listing = ref<DirectoryListing>(), selected = ref<BrowseNode>();
const showHidden = ref(false), loadingRoots = ref(false), navigating = ref(false), confirming = ref(false);
const hint = ref(""), failure = ref(""), failedPath = ref("");
const treeEpoch = ref(0);
let lifecycle = 0, navigation = 0, treeVersion = 0;
const treeRef = ref<{ setCurrentKey: (path?: string) => void }>();
const breadcrumbs = computed(() => selected.value?.ancestors ?? listing.value?.ancestors ?? []);
const treeRoots = computed<BrowseNode[]>(() => listing.value ? [{ name: listing.value.ancestors.at(-1)?.name ?? listing.value.path,
  path: listing.value.path, selectable: true, ancestors: listing.value.ancestors, leaf: false }] : []);
const message = (error: unknown) => (error as Error)?.message || "目录读取失败，请检查权限或磁盘连接后重试";
function current(epoch: number, workspace: string): boolean {
  return props.modelValue && lifecycle === epoch && props.rpc.activeWorkspaceId === workspace;
}
async function navigate(path: string): Promise<boolean> {
  const epoch = lifecycle, workspace = props.rpc.activeWorkspaceId, request = ++navigation;
  treeVersion++; navigating.value = true; failure.value = "";
  try {
    const result = await props.rpc.request<DirectoryListing>("files.browseDirectories", { path, showHidden: showHidden.value });
    if (!current(epoch, workspace) || request !== navigation) return false;
    listing.value = result;
    selected.value = { name: result.ancestors.at(-1)?.name ?? result.path, path: result.path,
      selectable: true, ancestors: result.ancestors, leaf: false };
    treeEpoch.value++; failedPath.value = ""; return true;
  } catch (error) {
    if (current(epoch, workspace) && request === navigation) { failure.value = message(error); failedPath.value = path; }
    return false;
  } finally { if (current(epoch, workspace) && request === navigation) navigating.value = false; }
}
const loadChildren: LoadFunction = (node, resolve, stopLoading) => {
  if (node.level === 0) { resolve(treeRoots.value); return; }
  const data = node.data as BrowseNode;
  if (data.path === listing.value?.path) { resolve(childNodes(listing.value)); return; }
  if (!data.selectable) { resolve([]); return; }
  const epoch = lifecycle, workspace = props.rpc.activeWorkspaceId, tree = treeVersion;
  void props.rpc.request<DirectoryListing>("files.browseDirectories", { path: data.path, showHidden: showHidden.value }).then(result => {
    if (!current(epoch, workspace) || tree !== treeVersion) { stopLoading(); return; }
    resolve(childNodes(result));
  }).catch(error => {
    if (current(epoch, workspace) && tree === treeVersion) { failure.value = message(error); failedPath.value = data.path; }
    stopLoading();
  });
};
function selectNode(node: BrowseNode): void {
  if (node.selectable && !confirming.value && !navigating.value) selected.value = node;
  else treeRef.value?.setCurrentKey(selected.value?.path);
}
async function initialize(): Promise<void> {
  const epoch = ++lifecycle, workspace = props.rpc.activeWorkspaceId;
  navigation++; treeVersion++; roots.value = undefined; listing.value = undefined; selected.value = undefined;
  hint.value = ""; failure.value = ""; failedPath.value = "";
  loadingRoots.value = true; navigating.value = false; confirming.value = false;
  try {
    const result = await props.rpc.request<DirectoryRoots>("files.directoryRoots");
    if (!current(epoch, workspace)) return;
    roots.value = result;
    if (props.initialDirectory) {
      if (await navigate(props.initialDirectory)) return;
      if (!current(epoch, workspace)) return;
      hint.value = "原目录不可用，请从可访问的位置重新选择。";
    }
    const initial = result.locations.find(location => location.kind === "home" && location.selectable)
      ?? result.locations.find(location => location.selectable);
    if (initial) await navigate(initial.path);
    else failure.value = "没有可访问的位置，请检查磁盘连接和目录权限后重试";
  } catch (error) { if (current(epoch, workspace)) failure.value = message(error); }
  finally { if (current(epoch, workspace)) loadingRoots.value = false; }
}
function retry(): void { if (failedPath.value) void navigate(failedPath.value); else void initialize(); }
function toggleHidden(): void { if (selected.value) void navigate(selected.value.path); }
async function confirm(): Promise<void> {
  const node = selected.value; if (!node?.selectable || navigating.value || loadingRoots.value || confirming.value) return;
  const epoch = lifecycle, workspace = props.rpc.activeWorkspaceId;
  confirming.value = true; failure.value = "";
  try {
    const result = await props.rpc.request<DirectoryListing>("files.browseDirectories", { path: node.path, showHidden: showHidden.value });
    if (!current(epoch, workspace)) return;
    emit("selected", result.path); emit("update:modelValue", false);
  } catch (error) {
    if (current(epoch, workspace)) { failure.value = message(error); failedPath.value = node.path; }
  } finally { if (current(epoch, workspace)) confirming.value = false; }
}
watch(() => props.modelValue, open => {
  if (open) { showHidden.value = false; void initialize(); }
  else { lifecycle++; navigation++; treeVersion++; }
}, { immediate: true });
onBeforeUnmount(() => { lifecycle++; navigation++; treeVersion++; });
</script>

<style scoped>
.directory-browser { display:grid; grid-template-columns:155px minmax(0, 1fr); min-height:330px; gap:14px; }
.directory-locations { border-right:1px solid var(--db-border); padding-right:10px; }
.directory-locations strong { display:block; font-size:12px; color:var(--db-text-secondary); margin-bottom:10px; }
.directory-locations button { display:flex; align-items:center; gap:7px; width:100%; padding:9px 6px; border:0; border-radius:7px; text-align:left; background:transparent; color:var(--db-text); cursor:pointer; }
.directory-locations button span { overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.directory-locations button:hover:not(:disabled),.directory-breadcrumbs button:hover { background:var(--db-accent-soft); color:var(--db-accent); }
.directory-locations button:disabled { opacity:.5; cursor:default; }
.directory-content { min-width:0; }
.directory-breadcrumbs { display:flex; flex-wrap:wrap; gap:4px; align-items:center; min-height:30px; max-height:85px; overflow:auto; }
.directory-breadcrumbs button { border:0; border-radius:4px; background:transparent; color:var(--db-text); padding:3px 5px; cursor:pointer; overflow-wrap:anywhere; }
.directory-options { display:flex; align-items:center; justify-content:space-between; gap:12px; padding:8px 0; }
.directory-tree-viewport { height:280px; overflow:auto; border:1px solid var(--db-border); border-radius:8px; padding:6px; }
.directory-tree-viewport :deep(.el-tree) { background:transparent; }
.directory-node { display:flex; gap:6px; align-items:center; min-width:0; color:var(--db-text); }
.directory-node > span { overflow:hidden; text-overflow:ellipsis; }
.directory-node small { color:var(--db-text-secondary); }
.directory-node.unavailable { opacity:.5; cursor:not-allowed; }
.directory-selected { margin-top:12px; color:var(--db-text-secondary); overflow-wrap:anywhere; font-size:12px; }
.directory-failure { display:flex; align-items:center; justify-content:space-between; gap:8px; color:var(--el-color-danger); font-size:12px; }
.directory-hint { color:var(--db-text-secondary); font-size:12px; }
@media(max-width:600px) { .directory-browser { grid-template-columns:115px minmax(0, 1fr); gap:8px; } }
</style>
