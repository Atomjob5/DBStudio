<template>
  <el-dialog :close-icon="CloseIcon" :model-value="modelValue" :title="title" width="min(780px, 94vw)" append-to-body
             class="local-file-browser-dialog" @close-auto-focus="emit('closed')" @update:model-value="emit('update:modelValue', $event)">
    <div class="directory-browser" :aria-busy="loadingRoots || navigating">
      <aside class="directory-locations" aria-label="常用位置">
        <strong>常用位置</strong>
        <button v-for="location in roots?.locations ?? []" :key="location.path" type="button"
                :title="location.reason || location.path" :disabled="!location.selectable || loadingRoots"
                @click="navigate(location.path)">
          <el-icon><FolderIcon /></el-icon><span>{{ location.name }}</span><small v-if="!location.selectable">不可用</small>
        </button>
      </aside>
      <section class="directory-content">
        <nav class="directory-breadcrumbs" aria-label="当前位置">
          <template v-for="(crumb, index) in breadcrumbs" :key="crumb.path">
            <span v-if="index" aria-hidden="true">›</span>
            <button type="button" :title="crumb.path" :disabled="loadingRoots" @click="navigate(crumb.path)">{{ crumb.name }}</button>
          </template>
        </nav>
        <div class="directory-options">
          <el-button size="small" :disabled="breadcrumbs.length < 2 || loadingRoots" @click="navigate(breadcrumbs[breadcrumbs.length - 2].path)">上一级</el-button>
          <div class="file-filter-controls">
            <el-checkbox v-if="extensions.length" v-model="filterByExtension" :disabled="navigating || loadingRoots" @change="toggleExtensionFilter">
              仅显示 SQLite 文件
            </el-checkbox>
            <el-checkbox v-model="showHidden" :disabled="navigating || loadingRoots" @change="toggleHidden">显示隐藏文件</el-checkbox>
          </div>
        </div>
        <p v-if="hint" class="directory-hint" role="status">{{ hint }}</p>
        <div v-if="failure" class="directory-failure" role="alert">
          <span>{{ failure }}</span><el-button text size="small" :disabled="navigating || loadingRoots" @click="retry">重试</el-button>
        </div>
        <div v-loading="loadingRoots || navigating" class="file-list-viewport">
          <ul v-if="listing && listing.entries.length" class="file-list" role="listbox" aria-label="文件列表">
            <li v-for="entry in listing.entries" :key="entry.path">
              <button type="button" class="file-row" :class="{ selected: selected?.path === entry.path, unavailable: !entry.selectable }"
                      :disabled="!entry.selectable || navigating" :title="entry.reason || entry.path"
                      @click="handleEntryClick(entry)" @dblclick="handleEntryDoubleClick(entry)">
                <el-icon><component :is="entry.kind === 'directory' ? FolderIcon : FileIcon" /></el-icon>
                <span class="file-name">{{ entry.name }}</span>
                <small v-if="!entry.selectable && entry.reason">{{ entry.reason }}</small>
                <small v-else-if="entry.kind === 'file' && entry.size != null">{{ formatBytes(entry.size) }}</small>
              </button>
            </li>
          </ul>
          <el-empty v-else-if="listing && !loadingRoots && !navigating" :image-size="48" description="当前目录没有匹配的文件夹或文件" />
          <el-empty v-else-if="!loadingRoots && !navigating" :image-size="48" description="请选择可访问的位置" />
        </div>
      </section>
    </div>
    <div class="directory-selected" aria-label="待选择文件">{{ selected?.path || '尚未选择文件' }}</div>
    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :disabled="!selected?.selectable || loadingRoots || navigating" @click="confirm">选择此文件</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import type { RpcClient } from "../bridge/rpc";
import type { DirectoryRoots, FileBrowseEntry, FileBrowseListing } from "../files/directoryBrowser";
import { CloseIcon, FileIcon, FolderIcon } from "../icons";

const props = withDefaults(defineProps<{
  modelValue: boolean;
  rpc: RpcClient;
  initialPath?: string;
  extensions?: string[];
  title?: string;
}>(), {
  initialPath: "",
  extensions: () => [".db", ".sqlite", ".sqlite3", ".s3db"],
  title: "选择本地数据库文件"
});

const emit = defineEmits<{ "update:modelValue": [value: boolean]; selected: [path: string]; closed: [] }>();
const roots = ref<DirectoryRoots>();
const listing = ref<FileBrowseListing>();
const selected = ref<FileBrowseEntry>();
const showHidden = ref(false);
const filterByExtension = ref(true);
const loadingRoots = ref(false);
const navigating = ref(false);
const hint = ref("");
const failure = ref("");
const failedPath = ref("");
let lifecycle = 0;
let navigation = 0;

const breadcrumbs = computed(() => listing.value?.ancestors ?? []);
const activeExtensions = computed(() => (filterByExtension.value && props.extensions.length ? props.extensions : []));
const errorMessage = (error: unknown) => (error as Error)?.message || "目录读取失败，请检查权限或磁盘连接后重试";

function current(epoch: number, workspace: string): boolean {
  return props.modelValue && lifecycle === epoch && props.rpc.activeWorkspaceId === workspace;
}

function parentPathOf(rawPath: string): string {
  const normalized = rawPath.trim().replace(/[\\/]+$/, "");
  const index = Math.max(normalized.lastIndexOf("/"), normalized.lastIndexOf("\\"));
  if (index < 0) return "";
  if (index === 0) return "/";
  const parent = normalized.slice(0, index);
  return /^[A-Za-z]:$/.test(parent) ? `${parent}\\` : parent;
}

function formatBytes(size: number): string {
  if (size < 1024) return `${size} B`;
  if (size < 1024 * 1024) return `${(size / 1024).toFixed(1)} KB`;
  if (size < 1024 * 1024 * 1024) return `${(size / (1024 * 1024)).toFixed(1)} MB`;
  return `${(size / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

async function navigate(path: string, preferredFilePath?: string): Promise<boolean> {
  const epoch = lifecycle;
  const workspace = props.rpc.activeWorkspaceId;
  const request = ++navigation;
  navigating.value = true;
  failure.value = "";
  try {
    const result = await props.rpc.request<FileBrowseListing>("files.browseFiles", {
      path,
      showHidden: showHidden.value,
      extensions: activeExtensions.value
    });
    if (!current(epoch, workspace) || request !== navigation) return false;
    listing.value = result;
    const matched = preferredFilePath
      ? result.entries.find((entry) => entry.kind === "file" && entry.selectable && entry.path === preferredFilePath)
      : undefined;
    selected.value = matched;
    failedPath.value = "";
    return true;
  } catch (error) {
    if (current(epoch, workspace) && request === navigation) {
      failure.value = errorMessage(error);
      failedPath.value = path;
    }
    return false;
  } finally {
    if (current(epoch, workspace) && request === navigation) navigating.value = false;
  }
}

function handleEntryClick(entry: FileBrowseEntry): void {
  if (!entry.selectable || navigating.value) return;
  if (entry.kind === "directory") {
    void navigate(entry.path);
  } else {
    selected.value = entry;
  }
}

function handleEntryDoubleClick(entry: FileBrowseEntry): void {
  if (!entry.selectable || navigating.value) return;
  if (entry.kind === "file") {
    selected.value = entry;
    confirm();
  }
}

function confirm(): void {
  if (!selected.value?.selectable || selected.value.kind !== "file" || loadingRoots.value || navigating.value) return;
  emit("selected", selected.value.path);
  emit("update:modelValue", false);
}

function retry(): void {
  if (failedPath.value) void navigate(failedPath.value);
  else void initialize();
}

function toggleHidden(): void {
  if (listing.value) void navigate(listing.value.path, selected.value?.path);
}

function toggleExtensionFilter(): void {
  if (listing.value) void navigate(listing.value.path, selected.value?.path);
}

async function initialize(): Promise<void> {
  const epoch = ++lifecycle;
  const workspace = props.rpc.activeWorkspaceId;
  navigation++;
  roots.value = undefined;
  listing.value = undefined;
  selected.value = undefined;
  hint.value = "";
  failure.value = "";
  failedPath.value = "";
  loadingRoots.value = true;
  navigating.value = false;
  try {
    const result = await props.rpc.request<DirectoryRoots>("files.directoryRoots");
    if (!current(epoch, workspace)) return;
    roots.value = result;
    const rawInitial = props.initialPath?.trim() ?? "";
    if (rawInitial) {
      const parent = parentPathOf(rawInitial);
      if (parent && await navigate(parent, rawInitial)) return;
      if (!current(epoch, workspace)) return;
      if (await navigate(rawInitial)) return;
      if (!current(epoch, workspace)) return;
      hint.value = "原路径所在目录不可用，请从可访问的位置重新选择。";
    }
    const initial = result.locations.find((location) => location.kind === "home" && location.selectable)
      ?? result.locations.find((location) => location.selectable);
    if (initial) await navigate(initial.path);
    else failure.value = "没有可访问的位置，请检查磁盘连接和目录权限后重试";
  } catch (error) {
    if (current(epoch, workspace)) failure.value = errorMessage(error);
  } finally {
    if (current(epoch, workspace)) loadingRoots.value = false;
  }
}

watch(() => props.modelValue, (open) => {
  if (open) {
    showHidden.value = false;
    filterByExtension.value = props.extensions.length > 0;
    void initialize();
  } else {
    lifecycle++;
    navigation++;
  }
}, { immediate: true });

onBeforeUnmount(() => {
  lifecycle++;
  navigation++;
});
</script>

<style scoped>
.directory-browser { display: grid; grid-template-columns: 155px minmax(0, 1fr); min-height: 330px; gap: 14px; }
.directory-locations { border-right: 1px solid var(--db-border); padding-right: 10px; }
.directory-locations strong { display: block; font-size: 12px; color: var(--db-text-secondary); margin-bottom: 10px; }
.directory-locations button { display: flex; align-items: center; gap: 7px; width: 100%; padding: 9px 6px; border: 0; border-radius: 7px; text-align: left; background: transparent; color: var(--db-text); cursor: pointer; }
.directory-locations button span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.directory-locations button:hover:not(:disabled), .directory-breadcrumbs button:hover { background: var(--db-accent-soft); color: var(--db-accent); }
.directory-locations button:disabled { opacity: .5; cursor: default; }
.directory-content { min-width: 0; }
.directory-breadcrumbs { display: flex; flex-wrap: wrap; gap: 4px; align-items: center; min-height: 30px; max-height: 85px; overflow: auto; }
.directory-breadcrumbs button { border: 0; border-radius: 4px; background: transparent; color: var(--db-text); padding: 3px 5px; cursor: pointer; overflow-wrap: anywhere; }
.directory-options { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 8px 0; }
.file-filter-controls { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.file-list-viewport { height: 280px; overflow: auto; border: 1px solid var(--db-border); border-radius: 8px; padding: 6px; }
.file-list { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 2px; }
.file-row { width: 100%; display: flex; align-items: center; gap: 8px; padding: 6px 8px; border: 0; border-radius: 6px; background: transparent; color: var(--db-text); text-align: left; cursor: pointer; font-size: 12.5px; }
.file-row:hover:not(:disabled) { background: var(--db-hover-bg, rgba(128, 128, 128, 0.1)); }
.file-row.selected { background: var(--db-accent-soft); color: var(--db-accent); }
.file-row.unavailable, .file-row:disabled { opacity: .5; cursor: not-allowed; }
.file-name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.file-row small { color: var(--db-text-secondary); flex-shrink: 0; }
.directory-selected { margin-top: 12px; color: var(--db-text-secondary); overflow-wrap: anywhere; font-size: 12px; }
.directory-failure { display: flex; align-items: center; justify-content: space-between; gap: 8px; color: var(--el-color-danger); font-size: 12px; margin-bottom: 6px; }
.directory-hint { color: var(--db-text-secondary); font-size: 12px; margin: 0 0 6px; }
@media(max-width:600px) { .directory-browser { grid-template-columns: 115px minmax(0, 1fr); gap: 8px; } }
</style>
