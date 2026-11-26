<template>
  <section class="classification-step" aria-label="整理并导入链接" :aria-busy="busy">
    <div class="classification-summary" aria-label="导入摘要">
      <strong>{{ rows.length }} 个连接</strong><span>· 新增 {{ rows.length - updatedCount }}</span>
      <el-button text :aria-pressed="statusFilter === 'update'" @click="toggleStatus('update')">更新 {{ updatedCount }}</el-button>
      <el-button text :aria-pressed="statusFilter === 'attention'" @click="toggleStatus('attention')">待处理 {{ attentionCount }}</el-button>
      <span class="spacer" />
      <el-dropdown trigger="click" @command="handleMore">
        <el-button :disabled="busy" aria-label="更多导入操作">更多</el-button>
        <template #dropdown><el-dropdown-menu>
          <el-dropdown-item v-if="unassignedCount" command="classify">归类未归类连接（{{ unassignedCount }}）</el-dropdown-item>
          <el-dropdown-item command="test" :disabled="!rows.some(row => !row.errors.length)">批量测试连通性（可选）</el-dropdown-item>
          <el-dropdown-item command="refresh">刷新目录并重新校验</el-dropdown-item>
        </el-dropdown-menu></template>
      </el-dropdown>
    </div>
    <div class="classification-toolbar">
      <el-input v-model="keyword" clearable placeholder="搜索连接、主机或分类" aria-label="搜索归类链接" />
      <el-button :aria-expanded="showFilters" @click="showFilters = !showFilters">筛选{{ folder || provider || onlyUnassigned || statusFilter ? ' · 已启用' : '' }}</el-button>
    </div>
    <div v-if="showFilters" class="classification-filters">
      <el-select v-model="folder" clearable placeholder="全部来源文件夹" aria-label="来源文件夹筛选">
        <el-option v-for="value in folders" :key="value" :value="value" :label="value" />
      </el-select>
      <el-select v-model="provider" clearable placeholder="全部数据库类型" aria-label="数据库类型筛选">
        <el-option v-for="value in providerOptions" :key="value" :value="value" :label="providerName(value)" />
      </el-select>
      <el-checkbox v-model="onlyUnassigned">仅未归类</el-checkbox>
      <el-button text @click="folder = ''; provider = ''; onlyUnassigned = false; statusFilter = ''">重置筛选</el-button>
    </div>
    <div v-if="selected.size" class="classification-actions">
      <span>已选择 {{ selected.size }} 条</span>
      <el-button :disabled="busy" @click="openCategory()">归类所选</el-button>
      <el-button text @click="selectFiltered">选择全部筛选结果（{{ filtered.length }}）</el-button>
      <el-button text @click="selected = new Set(); categoryOpen = false">清空选择</el-button>
      <el-button :disabled="busy" type="danger" text @click="removeSelected">移除所选</el-button>
    </div>
    <div v-if="categoryOpen" class="classification-target" role="group" aria-label="设置目标分类">
      <span>归类 {{ categoryScope.length }} 个连接</span>
      <el-select v-model="systemName" filterable allow-create default-first-option placeholder="选择或输入系统"
                 aria-label="目标系统" @change="environmentName = ''">
        <el-option v-for="name in systemOptions" :key="name" :value="name" :label="name" />
      </el-select>
      <el-select v-model="environmentName" filterable allow-create default-first-option :disabled="!systemName.trim()"
                 placeholder="选择或输入环境" aria-label="目标环境">
        <el-option v-for="name in environmentOptions" :key="name" :value="name" :label="name" />
      </el-select>
      <el-button :disabled="busy || !targetValid" @click="apply(categoryScope)">应用分类</el-button>
      <el-button text @click="categoryOpen = false">收起</el-button>
      <small>新分类将在确认导入时创建</small>
    </div>
    <el-table :data="pageRows" row-key="rowId" max-height="430" size="small" empty-text="没有符合条件的连接">
      <el-table-column label="连接" min-width="230">
        <template #header><div class="connection-cell"><el-checkbox aria-label="选择当前页" :disabled="busy" :model-value="allPageSelected"
          :indeterminate="somePageSelected && !allPageSelected" @change="togglePage" /><span>连接</span></div></template>
        <template #default="{ row }"><div class="connection-cell"><el-checkbox :aria-label="`选择 ${row.name}`" :disabled="busy" :model-value="selected.has(row.rowId)"
          @change="toggleRow(row.rowId)" /><div class="cell-lines"><strong :title="row.name">{{ row.name }}</strong>
          <small :title="rowSummary(row as ConnectionImportRow)">{{ providerName(row.providerId) }} · {{ rowSummary(row as ConnectionImportRow) }}</small></div></div></template>
      </el-table-column>
      <el-table-column label="目标分类" min-width="155">
        <template #default="{ row }"><div v-if="isAssigned(row as ConnectionImportRow)" class="cell-lines"><span>{{ row.systemName }}</span><small>{{ row.environmentName }}</small></div>
          <el-button v-else text class="unassigned-button" :disabled="busy" @click="categoryScope = [row.rowId]; categoryOpen = true">未归类</el-button></template>
      </el-table-column>
      <el-table-column label="状态" min-width="160">
        <template #default="{ row }"><div class="cell-lines">
          <span :class="{ attention: row.errors.length }">{{ row.operation === 'update' ? '将更新已有连接' : '新增连接' }}<template v-if="row.errors.length"> · {{ row.errors.length }} 项待修正</template><template v-else-if="row.warnings.length"> · 有提示</template></span>
          <small :title="credentialLabel(row as ConnectionImportRow)">{{ credentialLabel(row as ConnectionImportRow) }}</small>
        </div></template>
      </el-table-column>
      <el-table-column label="操作" width="68"><template #default="{ row }">
        <el-button text size="small" :disabled="busy" @click="$emit('edit', row as ConnectionImportRow)">详情</el-button>
      </template></el-table-column>
    </el-table>
    <div class="list-footer"><span>共 {{ filtered.length }} 条</span><el-pagination v-model:current-page="page" :page-size="100" :total="filtered.length" layout="prev, pager, next" size="small" /></div>
  </section>
</template>

<script setup lang="ts">
import { computed, ref, watch } from "vue";
import type { ConnectionEnvironment, ConnectionImportRow, ConnectionSystem, ProviderInfo } from "../types";
const props = defineProps<{ rows: ConnectionImportRow[]; systems: ConnectionSystem[];
  environments: ConnectionEnvironment[]; providers: ProviderInfo[]; busy?: boolean; credentialLabel: (row: ConnectionImportRow) => string }>();
const emit = defineEmits<{ apply: [ids: string[], system: string, environment: string];
  remove: [ids: string[]]; edit: [row: ConnectionImportRow]; refresh: []; test: [] }>();
const keyword = ref(""); const folder = ref(""); const provider = ref(""); const onlyUnassigned = ref(false);
const showFilters = ref(false); const categoryOpen = ref(false); const categoryScope = ref<string[]>([]);
const statusFilter = ref("");
const attentionCount = computed(() => props.rows.filter((row) => row.errors.length || row.warnings.length).length);
const updatedCount = computed(() => props.rows.filter((row) => row.operation === "update").length);
const page = ref(1); const selected = ref(new Set<string>());
const systemName = ref(""); const environmentName = ref("");
const normalize = (value: string) => value.trim().toLocaleLowerCase();
const isAssigned = (row: ConnectionImportRow) => Boolean(row.systemName.trim() && row.environmentName.trim());
const unique = (values: string[]) => [...new Map(values.filter(Boolean).map((value) => [normalize(value), value])).values()];
const unassignedCount = computed(() => props.rows.filter((row) => !isAssigned(row)).length);
const folders = computed(() => unique(props.rows.map((row) => row.sourceFolder ?? "")));
const providerOptions = computed(() => unique(props.rows.map((row) => row.providerId)));
const systemOptions = computed(() => unique([...props.systems.map((system) => system.name), ...props.rows.map((row) => row.systemName)]));
const environmentOptions = computed(() => {
  const system = props.systems.find((item) => normalize(item.name) === normalize(systemName.value));
  return unique([...props.environments.filter((item) => item.systemId === system?.id).map((item) => item.name),
    ...props.rows.filter((row) => normalize(row.systemName) === normalize(systemName.value)).map((row) => row.environmentName)]);
});
const targetValid = computed(() => systemName.value.trim().length > 0 && systemName.value.trim().length <= 64
  && environmentName.value.trim().length > 0 && environmentName.value.trim().length <= 64);
const filtered = computed(() => props.rows.filter((row) => (!folder.value || row.sourceFolder === folder.value)
  && (!statusFilter.value || (statusFilter.value === "update" ? row.operation === "update" : row.errors.length || row.warnings.length))
  && (!provider.value || row.providerId === provider.value) && (!onlyUnassigned.value || !isAssigned(row))
  && normalize([row.name, row.settings.host, row.settings.filePath, row.settings.username, row.sourceType, row.systemName, row.environmentName, ...row.errors, ...row.warnings].join(" ")).includes(normalize(keyword.value))));
const pageRows = computed(() => filtered.value.slice((page.value - 1) * 100, page.value * 100));
const allPageSelected = computed(() => pageRows.value.length > 0 && pageRows.value.every((row) => selected.value.has(row.rowId)));
const somePageSelected = computed(() => pageRows.value.some((row) => selected.value.has(row.rowId)));
watch([keyword, folder, provider, onlyUnassigned, statusFilter], () => { page.value = 1; selected.value = new Set(); categoryOpen.value = false; });
watch(selected, () => { categoryOpen.value = false; });
watch(() => props.rows, () => {
  const available = new Set(props.rows.map((row) => row.rowId));
  selected.value = new Set([...selected.value].filter((id) => available.has(id)));
});
watch(() => filtered.value.length, (length) => { page.value = Math.min(page.value, Math.max(1, Math.ceil(length / 100))); });
function providerName(id: string): string { return props.providers.find((item) => item.id === id)?.displayName ?? id; }
function rowSummary(row: ConnectionImportRow): string {
  return row.providerId === "sqlite"
    ? (row.settings.filePath || "未填写文件路径")
    : (row.settings.host || "未填写地址");
}
function toggleRow(id: string): void { const next = new Set(selected.value); if (!next.delete(id)) next.add(id); selected.value = next; }
function togglePage(): void {
  const next = new Set(selected.value);
  for (const row of pageRows.value) { if (allPageSelected.value) next.delete(row.rowId); else next.add(row.rowId); }
  selected.value = next;
}
function selectFiltered(): void { selected.value = new Set(filtered.value.map((row) => row.rowId)); }
function apply(ids: string[]): void {
  if (!targetValid.value) return;
  emit("apply", ids, systemName.value.trim(), environmentName.value.trim()); selected.value = new Set(); categoryOpen.value = false;
}
function openCategory(unassigned = false): void {
  categoryScope.value = unassigned ? props.rows.filter((row) => !isAssigned(row)).map((row) => row.rowId) : [...selected.value];
  categoryOpen.value = true;
}
function handleMore(command: string): void {
  if (command === "classify") openCategory(true);
  else if (command === "test") emit("test");
  else if (command === "refresh") emit("refresh");
}
function toggleStatus(value: string): void { statusFilter.value = statusFilter.value === value ? "" : value; }
function removeSelected(): void { emit("remove", [...selected.value]); selected.value = new Set(); }
</script>

<style scoped>
.classification-step{font-size:13px}
.classification-summary,.classification-toolbar,.classification-filters,.classification-actions,.classification-target{display:flex;align-items:center;gap:10px;flex-wrap:wrap;margin-bottom:12px}
.classification-summary .el-button{margin:0;padding:4px 8px}.classification-summary [aria-pressed="true"]{color:var(--db-accent);background:var(--db-accent-soft)}
.classification-summary>span,.classification-actions>span,small{color:var(--db-muted)}
.classification-toolbar .el-input{flex:1;min-width:190px}.spacer{flex:1}.classification-filters .el-select,.classification-target .el-select{width:190px}
.classification-actions,.classification-target{padding:10px;border-radius:8px;background:var(--db-panel-soft)}.classification-target small{width:100%;font-size:12px}
.connection-cell{display:flex;align-items:center;gap:10px}.connection-cell .el-checkbox{margin:0}.cell-lines{display:flex;flex-direction:column;min-width:0;gap:3px}.cell-lines>*{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.cell-lines strong{font-weight:500}.cell-lines small{font-size:12px}.unassigned-button{padding:0;color:var(--el-color-warning)}.attention{color:var(--el-color-warning)}
:deep(.el-table .cell){font-size:13px;line-height:20px}
.list-footer{display:flex;justify-content:flex-end;align-items:center;gap:14px;margin-top:12px;font-size:12px;color:var(--db-muted)}
@media(max-width:850px){.classification-toolbar .el-input{flex:1;min-width:190px}.classification-toolbar .spacer{display:none}.classification-target .el-select{flex:1;min-width:150px}.classification-actions .el-button,.classification-target .el-button{margin-left:0}}
</style>
