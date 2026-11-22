<template>
  <el-drawer :model-value="modelValue" title="查询历史" size="62%" class="history-drawer" @open="refresh"
             @update:model-value="$emit('update:modelValue', $event)">
    <template #header="{ titleId, titleClass }">
      <div class="history-heading">
        <h2 :id="titleId" :class="titleClass">查询历史</h2>
        <div class="history-actions">
          <el-tooltip content="重置全部历史筛选" :show-after="800" :enterable="false" popper-class="history-filter-hint">
            <el-button text circle :icon="ResetFilterIcon" aria-label="重置历史筛选" @click="reset" />
          </el-tooltip>
          <el-tooltip content="刷新查询历史" :show-after="800" :enterable="false" popper-class="history-filter-hint">
            <el-button text circle :icon="RefreshIcon" aria-label="刷新查询历史" :loading="loading" @click="refresh" />
          </el-tooltip>
        </div>
      </div>
    </template>
    <div class="history-content">
      <div class="history-toolbar">
        <el-input :clear-icon="ClearIcon" v-model="keyword" :prefix-icon="SearchIcon" clearable placeholder="搜索 SQL" aria-label="搜索历史 SQL" />
        <div class="history-filter-icons" aria-label="历史筛选工具">
          <HistoryFilterPopover :visible="activeFilter === 'category'" label="筛选历史类别" title="筛选类别"
                                :icon="FilterIcon" :active="category !== 'ALL'" :summary="categorySummary"
                                :clear-disabled="category === 'ALL'" @update:visible="setFilterVisible('category', $event)"
                                @apply="applyCategory" @clear="clearCategory">
            <el-select :suffix-icon="ChevronDownIcon" :clear-icon="ClearIcon" v-model="draftCategory" aria-label="历史类别" :teleported="false">
              <el-option v-for="item in categories" :key="item.value" :label="item.label" :value="item.value" />
            </el-select>
          </HistoryFilterPopover>
          <HistoryFilterPopover :visible="activeFilter === 'time'" label="筛选历史时间" title="筛选时间（北京时间）"
                                :icon="CalendarIcon" :active="!!dateRange" :summary="timeSummary"
                                :clear-disabled="!dateRange" :apply-disabled="!validDraftDates"
                                @update:visible="setFilterVisible('time', $event)" @apply="applyTime" @clear="clearTime">
            <div class="history-date-shortcuts">
              <el-button v-for="days in [1, 7, 30]" :key="days" size="small" @click="chooseDates(days)">
                {{ days === 1 ? '今天' : `最近 ${days} 天` }}
              </el-button>
            </div>
            <el-date-picker :clear-icon="ClearIcon" v-model="draftFrom" type="date" value-format="YYYY-MM-DD" format="YYYY-MM-DD"
              placeholder="开始日期（北京时间）" aria-label="历史开始日期" :teleported="false">
              <template #prev-month><ChevronLeftIcon /></template>
              <template #next-month><ChevronRightIcon /></template>
              <template #prev-year><DoubleChevronLeftIcon /></template>
              <template #next-year><DoubleChevronRightIcon /></template>
            </el-date-picker>
            <el-date-picker :clear-icon="ClearIcon" v-model="draftTo" type="date" value-format="YYYY-MM-DD" format="YYYY-MM-DD"
              placeholder="结束日期" aria-label="历史结束日期" :teleported="false">
              <template #prev-month><ChevronLeftIcon /></template>
              <template #next-month><ChevronRightIcon /></template>
              <template #prev-year><DoubleChevronLeftIcon /></template>
              <template #next-year><DoubleChevronRightIcon /></template>
            </el-date-picker>
            <span v-if="draftFrom && draftTo && draftFrom > draftTo" class="history-date-error" role="status">结束日期不能早于开始日期</span>
          </HistoryFilterPopover>
          <HistoryFilterPopover :visible="activeFilter === 'context'" label="筛选历史归属" title="筛选归属"
                                :icon="ConnectionManagerIcon" :active="contextActive" :summary="contextSummary" :clear-disabled="!contextActive"
                                @update:visible="setFilterVisible('context', $event)" @apply="applyContext" @clear="clearContext">
            <el-select :suffix-icon="ChevronDownIcon" :clear-icon="ClearIcon" v-model="draftSystemId" clearable filterable placeholder="全部系统" aria-label="筛选历史系统" :teleported="false">
              <el-option v-for="option in systemOptions" :key="option.id" :label="option.name" :value="option.id" />
            </el-select>
            <el-select :suffix-icon="ChevronDownIcon" :clear-icon="ClearIcon" v-model="draftEnvironmentId" clearable filterable placeholder="全部环境" aria-label="筛选历史环境" :teleported="false">
              <el-option v-for="option in environmentOptions" :key="option.id" :label="option.name" :value="option.id" />
            </el-select>
            <el-select :suffix-icon="ChevronDownIcon" :clear-icon="ClearIcon" v-model="draftProfileId" clearable filterable placeholder="全部链接" aria-label="筛选历史链接" :teleported="false">
              <el-option v-for="option in profileOptions" :key="option.id" :label="option.name" :value="option.id" />
            </el-select>
          </HistoryFilterPopover>
        </div>
      </div>
      <el-alert v-if="filtersError" :title="filtersError" type="warning" :closable="false">
        <el-button link type="primary" @click="loadFilters">重试筛选选项</el-button>
      </el-alert>
      <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon>
        <el-button link type="primary" @click="load">重试</el-button>
      </el-alert>
      <el-table ref="table" v-loading="loading" :data="entries" row-key="id" class="history-table" height="100%"
                highlight-current-row :row-class-name="() => 'history-clickable-row'" @row-click="showDetail">
        <el-table-column prop="executedAt" label="执行时间（北京时间）" width="210">
          <template #default="{ row }"><span class="history-time">{{ formatHistoryTime(row.executedAt) }}</span></template>
        </el-table-column>
        <el-table-column prop="status" label="状态" width="90">
          <template #default="{ row }"><el-tag :type="historyStatusType(row.status)" size="small" effect="plain">{{ historyStatusLabel(row.status) }}</el-tag></template>
        </el-table-column>
        <el-table-column prop="sqlPreview" label="SQL" min-width="300" show-overflow-tooltip>
          <template #default="{ row }">
            <button class="history-sql-button" type="button" :aria-label="`查看历史详情 ${row.id}`" @click.stop="showDetail(row)">{{ row.sqlPreview }}</button>
          </template>
        </el-table-column>
        <el-table-column prop="systemName" label="系统" width="130" show-overflow-tooltip>
          <template #default="{ row }">{{ row.systemName || '未知' }}</template>
        </el-table-column>
        <el-table-column prop="environmentName" label="环境" width="100" show-overflow-tooltip>
          <template #default="{ row }">{{ row.environmentName || '未知' }}</template>
        </el-table-column>
        <el-table-column prop="profileName" label="链接" width="150" show-overflow-tooltip>
          <template #default="{ row }">{{ row.profileName || '未知' }}</template>
        </el-table-column>
        <el-table-column label="分类" width="110"><template #default="{ row }">{{ historyCategoryLabel(row.categories) }}</template></el-table-column>
        <el-table-column prop="durationMs" label="耗时" width="100"><template #default="{ row }">{{ row.durationMs }} ms</template></el-table-column>
        <el-table-column prop="rowCount" label="行数" width="90" />
        <template #empty>{{ loading ? '正在加载历史记录…' : error ? '历史记录加载失败，请重试' : '没有符合条件的历史记录' }}</template>
      </el-table>
      <div class="history-footer">
        <span>共 {{ total }} 条 · 最近保留 5000 条</span>
        <el-pagination :prev-icon="ChevronLeftIcon" :next-icon="ChevronRightIcon" v-model:current-page="page" :page-size="pageSize" :total="total"
                       layout="prev, pager, next" size="small" background :disabled="loading" />
      </div>
    </div>
  </el-drawer>
  <HistoryDetailDialog v-model="detailVisible" :entry-id="detailId" :load-query="loadQuery"
                       @loaded="$emit('update:modelValue', false)" />
</template>

<script setup lang="ts">
import {
  CalendarIcon, ChevronDownIcon, ChevronLeftIcon, ChevronRightIcon, ClearIcon, ConnectionManagerIcon,
  DoubleChevronLeftIcon, DoubleChevronRightIcon, FilterIcon, RefreshIcon, ResetFilterIcon, SearchIcon
} from "../icons";
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { rpc } from "../bridge/rpc";
import { formatHistoryTime } from "../historyTime";
import { historyCategoryLabel, historyContextId, historyDateRange, historyOptions, historyStatusLabel, historyStatusType } from "../history";
import type { HistoryContext, HistoryEntry, HistoryPage, HistoryQuickFilter, HistorySummary } from "../types";
import HistoryDetailDialog from "./HistoryDetailDialog.vue";
import HistoryFilterPopover from "./HistoryFilterPopover.vue";

const props = defineProps<{ modelValue: boolean; loadQuery: (entry: HistoryEntry) => Promise<void> }>();
defineEmits<{ "update:modelValue": [value: boolean] }>();
const loading = ref(false), error = ref(""), filtersError = ref("");
const entries = ref<HistorySummary[]>([]), paths = ref<HistoryContext[]>([]);
const page = ref(1), total = ref(0), keyword = ref(""), category = ref<HistoryQuickFilter>("ALL");
const dateRange = ref<string[] | null>(null);
const systemId = ref(""), environmentId = ref(""), profileId = ref("");
const detailVisible = ref(false), detailId = ref("");
const table = ref<{ setScrollTop: (value: number) => void }>();
const pageSize = 50;
const categories: Array<{ value: HistoryQuickFilter; label: string }> = [
  { value: "ALL", label: "全部" }, { value: "QUERY", label: "查询" }, { value: "DATA_CHANGE", label: "数据变更" },
  { value: "STRUCTURE_CHANGE", label: "结构变更" }, { value: "FAILED", label: "失败" }
];
type FilterKind = "category" | "time" | "context";
const activeFilter = ref<FilterKind | "">("");
const draftCategory = ref<HistoryQuickFilter>("ALL");
const draftFrom = ref<string | null>(null), draftTo = ref<string | null>(null);
const draftSystemId = ref(""), draftEnvironmentId = ref(""), draftProfileId = ref("");
const systemOptions = computed(() => historyOptions(paths.value, "system"));
const environmentPaths = computed(() => paths.value.filter(path => !draftSystemId.value || historyContextId(path.systemId) === draftSystemId.value));
const environmentOptions = computed(() => historyOptions(environmentPaths.value, "environment"));
const profileOptions = computed(() => historyOptions(environmentPaths.value.filter(path => !draftEnvironmentId.value
  || historyContextId(path.environmentId) === draftEnvironmentId.value), "profile"));
const categorySummary = computed(() => `筛选类别：${categories.find(item => item.value === category.value)?.label ?? '全部'}`);
const timeSummary = computed(() => dateRange.value ? `北京时间：${dateRange.value.join(' 至 ')}` : "筛选时间：不限");
const contextActive = computed(() => !!(systemId.value || environmentId.value || profileId.value));
const contextSummary = computed(() => {
  const selected = ([['system', systemId.value], ['environment', environmentId.value], ['profile', profileId.value]] as const)
    .filter(([, id]) => id).map(([kind, id]) => historyOptions(paths.value, kind).find(option => option.id === id)?.name || "未知");
  return selected.length ? `筛选归属：${selected.join(' / ')}` : "筛选归属：全部系统、环境和链接";
});
const validDraftDates = computed(() => !draftFrom.value && !draftTo.value
  || !!(draftFrom.value && draftTo.value && draftFrom.value <= draftTo.value));
function setFilterVisible(kind: FilterKind, visible: boolean): void {
  if (!visible) { if (activeFilter.value === kind) activeFilter.value = ""; return; }
  if (kind === "category") draftCategory.value = category.value;
  if (kind === "time") { draftFrom.value = dateRange.value?.[0] ?? null; draftTo.value = dateRange.value?.[1] ?? null; }
  if (kind === "context") {
    draftSystemId.value = systemId.value; draftEnvironmentId.value = environmentId.value; draftProfileId.value = profileId.value;
  }
  activeFilter.value = kind;
}
function applyCategory(): void { category.value = draftCategory.value; activeFilter.value = ""; changed(); }
function clearCategory(): void { category.value = "ALL"; activeFilter.value = ""; }
function applyTime(): void {
  if (!validDraftDates.value) return;
  dateRange.value = draftFrom.value && draftTo.value ? [draftFrom.value, draftTo.value] : null;
  activeFilter.value = ""; changed();
}
function clearTime(): void { dateRange.value = null; activeFilter.value = ""; }
function applyContext(): void {
  systemId.value = draftSystemId.value; environmentId.value = draftEnvironmentId.value; profileId.value = draftProfileId.value;
  activeFilter.value = ""; changed();
}
function clearContext(): void { systemId.value = ""; environmentId.value = ""; profileId.value = ""; activeFilter.value = ""; }
function chooseDates(days: number): void {
  const now = Date.now() + 8 * 60 * 60 * 1000;
  draftFrom.value = new Date(now - (days - 1) * 86_400_000).toISOString().slice(0, 10);
  draftTo.value = new Date(now).toISOString().slice(0, 10);
}
let requestId = 0, filterRequestId = 0;
let debounce: ReturnType<typeof setTimeout> | undefined;
function cancelPending(): void { requestId++; clearTimeout(debounce); debounce = undefined; }
async function load(): Promise<void> {
  clearTimeout(debounce); debounce = undefined;
  if (!props.modelValue) return;
  const id = ++requestId;
  loading.value = true; error.value = "";
  try {
    const result = await rpc.request<HistoryPage>("history.search", { keyword: keyword.value.trim(), category: category.value,
      ...historyDateRange(dateRange.value), systemId: systemId.value, environmentId: environmentId.value,
      profileId: profileId.value, page: page.value, pageSize });
    if (id !== requestId) return;
    total.value = result.total;
    const lastPage = Math.max(1, Math.ceil(result.total / pageSize));
    if (page.value > lastPage) { page.value = lastPage; return; }
    entries.value = result.items;
    table.value?.setScrollTop(0);
  } catch (cause) {
    if (id === requestId) { entries.value = []; total.value = 0; error.value = cause instanceof Error ? cause.message : "历史记录加载失败"; }
  } finally { if (id === requestId) loading.value = false; }
}
async function loadFilters(): Promise<void> {
  const id = ++filterRequestId;
  filtersError.value = "";
  try { const result = await rpc.request<HistoryContext[]>("history.filters"); if (id === filterRequestId) paths.value = result; }
  catch { if (id === filterRequestId) filtersError.value = "历史筛选选项加载失败"; }
}
function refresh(): void { cancelPending(); void load(); void loadFilters(); }
function changed(delay = 0): void {
  cancelPending(); page.value = 1;
  if (!props.modelValue) return;
  debounce = setTimeout(() => { void load(); }, delay);
}
watch(keyword, () => changed(300));
watch([category, dateRange, systemId, environmentId, profileId], () => changed());
watch(draftSystemId, () => {
  if (draftEnvironmentId.value && !environmentOptions.value.some(item => item.id === draftEnvironmentId.value)) draftEnvironmentId.value = "";
  if (draftProfileId.value && !profileOptions.value.some(item => item.id === draftProfileId.value)) draftProfileId.value = "";
});
watch(draftEnvironmentId, () => { if (draftProfileId.value && !profileOptions.value.some(item => item.id === draftProfileId.value)) draftProfileId.value = ""; });
watch(page, () => { if (!debounce) void load(); });
watch(() => props.modelValue, visible => { if (!visible) { cancelPending(); loading.value = false; detailVisible.value = false; activeFilter.value = ""; } });
function reset(): void { activeFilter.value = ""; keyword.value = ""; category.value = "ALL"; dateRange.value = null; systemId.value = ""; environmentId.value = ""; profileId.value = ""; changed(); }
function showDetail(value: unknown): void { const entry = value as HistorySummary; detailId.value = entry.id; detailVisible.value = true; }
const unsubscribe = rpc.on("history.changed", () => { if (props.modelValue && !detailVisible.value) refresh(); });
onBeforeUnmount(() => { cancelPending(); filterRequestId++; unsubscribe(); });
</script>

<style scoped>
.history-content { display: flex; flex-direction: column; gap: 12px; height: 100%; min-height: 0; }
.history-heading { display: flex; align-items: center; justify-content: space-between; gap: 12px; width: 100%; min-width: 0; }
.history-heading h2 { margin: 0; }
.history-actions, .history-filter-icons { display: flex; align-items: center; flex-shrink: 0; gap: 4px; }
.history-actions :deep(.el-button) { width: 28px; height: 28px; padding: 0; color: var(--db-muted); }
.history-toolbar { display: flex; align-items: center; gap: 10px; flex-shrink: 0; }
.history-toolbar > .el-input { flex: 1; min-width: 0; }
.history-date-shortcuts { display: flex; gap: 4px; }
.history-date-shortcuts .el-button { flex: 1; margin: 0; padding-inline: 6px; }
.history-date-error { color: var(--el-color-danger); font-size: 12px; }
.history-table { flex: 1; min-height: 0; border: 1px solid var(--db-border-soft); border-radius: 12px; overflow: hidden;
  --el-table-header-bg-color: var(--db-panel-soft); }
.history-table :deep(.el-table__header-wrapper),
.history-table :deep(th.el-table__cell),
.history-table :deep(.el-table__header .gutter) { background: var(--db-panel-soft); }
.history-table :deep(.history-clickable-row) { cursor: pointer; font-variant-numeric: tabular-nums; }
.history-time { white-space: nowrap; font-variant-numeric: tabular-nums; }
.history-sql-button { width: 100%; border: none; padding: 0; background: transparent; color: inherit; font: inherit; text-align: left;
  overflow: hidden; text-overflow: ellipsis; white-space: nowrap; cursor: pointer; }
.history-sql-button:focus-visible { outline: 2px solid var(--el-color-primary); outline-offset: 2px; }
.history-footer { min-height: 30px; display: flex; align-items: center; justify-content: space-between; gap: 8px; color: var(--db-muted); font-size: 11px; font-variant-numeric: tabular-nums; }
@media (max-width: 760px) { .history-footer { flex-wrap: wrap; } }
</style>
<style>
@media (max-width: 760px) { .history-drawer { width: 96vw !important; } }
</style>
