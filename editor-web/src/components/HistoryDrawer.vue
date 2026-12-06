<template>
  <el-drawer :model-value="modelValue" title="查询历史" size="62%" class="history-drawer"
             :close-on-press-escape="!activeFilter" @open="refresh"
             @update:model-value="$emit('update:modelValue', $event)">
    <template #header="{ titleId, titleClass }">
      <div class="history-heading">
        <div class="history-heading-title">
          <h2 :id="titleId" :class="titleClass">查询历史</h2>
          <span v-if="total > 0" class="history-count-pill">{{ total }} 条</span>
        </div>
        <div class="history-actions">
          <el-tooltip content="刷新查询历史" :show-after="350" :enterable="false" popper-class="history-filter-hint">
            <el-button text circle :icon="RefreshIcon" aria-label="刷新查询历史" :loading="loading" @click="refresh" />
          </el-tooltip>
        </div>
      </div>
    </template>
    <div class="history-content">
      <div class="history-toolbar">
        <el-input :clear-icon="ClearIcon" v-model="keyword" :prefix-icon="SearchIcon" clearable placeholder="搜索 SQL（空格分隔多条件，双引号精确匹配）" aria-label="搜索历史 SQL" />
        <el-button v-if="currentProfileId" size="small" :class="['history-current-conn-btn', { 'is-active': currentConnectionActive }]"
                   :aria-pressed="currentConnectionActive" @click="toggleCurrentConnection">
          仅看当前连接
        </el-button>
        <div class="history-filter-icons" aria-label="历史筛选工具">
          <HistoryFilterPopover :visible="activeFilter === 'status'" label="筛选历史状态" title="执行状态"
                                :icon="CheckIcon" :active="status !== 'ALL'" :summary="statusSummary"
                                :width="196" hide-footer
                                @update:visible="setFilterVisible('status', $event)">
            <div class="history-option-list">
              <button v-for="item in statusOptions" :key="item.value" type="button"
                      :class="['history-option-item', { 'is-selected': status === item.value }]"
                      @click="selectStatus(item.value)">
                <span>{{ item.label }}</span>
                <span v-if="status === item.value" aria-hidden="true">✓</span>
              </button>
            </div>
          </HistoryFilterPopover>
          <HistoryFilterPopover :visible="activeFilter === 'category'" label="筛选历史类别" title="筛选类别"
                                :icon="FilterIcon" :active="category !== 'ALL'" :summary="categorySummary"
                                :width="196" hide-footer
                                @update:visible="setFilterVisible('category', $event)">
            <div class="history-option-list">
              <button v-for="item in categories" :key="item.value" type="button"
                      :class="['history-option-item', { 'is-selected': category === item.value }]"
                      @click="selectCategory(item.value)">
                <span>{{ item.label }}</span>
                <span v-if="category === item.value" aria-hidden="true">✓</span>
              </button>
            </div>
          </HistoryFilterPopover>
          <HistoryFilterPopover :visible="activeFilter === 'time'" label="筛选历史时间" title="筛选时间（北京时间）"
                                :icon="CalendarIcon" :active="!!dateRange" :summary="timeSummary"
                                :clear-disabled="!dateRange" :apply-disabled="!validDraftDates"
                                @update:visible="setFilterVisible('time', $event)" @apply="applyTime" @clear="clearTime">
            <div class="history-date-shortcuts">
              <el-button v-for="days in [1, 7, 30]" :key="days" size="small" @click="chooseDates(days, true)">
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

      <!-- Visible active filter chips -->
      <div v-if="activeChips.length" class="history-active-chips" aria-label="已生效筛选条件">
        <span class="history-chips-label">已筛选</span>
        <span v-for="chip in activeChips" :key="chip.key" class="history-chip">
          <span>{{ chip.label }}</span>
          <button type="button" class="history-chip-close" :aria-label="`清除 ${chip.label}`" @click="chip.clear()">×</button>
        </span>
        <el-button link type="primary" size="small" aria-label="重置历史筛选" @click="reset">重置全部</el-button>
      </div>

      <el-alert v-if="hasNewEntries" title="有新的执行记录" type="info" :closable="false" show-icon>
        <el-button link type="primary" @click="refresh">点击刷新</el-button>
      </el-alert>
      <el-alert v-if="filtersError" :title="filtersError" type="warning" :closable="false">
        <el-button link type="primary" @click="loadFilters">重试筛选选项</el-button>
      </el-alert>
      <el-alert v-if="error" :title="entries.length ? `${error}（当前保留上次加载的记录）` : error" type="error" :closable="false" show-icon>
        <el-button link type="primary" @click="load">重试</el-button>
      </el-alert>

      <!-- Skeleton rows on initial load -->
      <div v-if="loading && !entries.length && !error" class="history-skeleton-list" aria-busy="true" aria-label="正在加载历史记录">
        <div v-for="n in 8" :key="n" class="history-skeleton-row">
          <span class="history-skel history-skel-time" />
          <span class="history-skel history-skel-status" />
          <span class="history-skel history-skel-sql" />
          <span class="history-skel history-skel-ctx" />
          <span class="history-skel history-skel-dur" />
        </div>
      </div>

      <el-table v-else ref="table" v-loading="loading && entries.length > 0" :data="entries" row-key="id"
                :class="['history-table', { 'is-stale': !!error && entries.length > 0 }]" height="100%"
                highlight-current-row border :row-class-name="() => 'history-clickable-row'" @row-click="showDetail">
        <el-table-column prop="executedAt" width="170" resizable>
          <template #header>
            <button type="button" class="history-sort-header" @click="toggleSort('executedAt')">
              <span>执行时间（北京时间）</span>
              <span class="history-sort-arrow" :class="{ active: sortBy === 'executedAt' }">
                {{ sortBy === 'executedAt' ? (sortDir === 'desc' ? '↓' : '↑') : '↕' }}
              </span>
            </button>
          </template>
          <template #default="{ row }"><span class="history-time">{{ formatHistoryTime(row.executedAt) }}</span></template>
        </el-table-column>
        <el-table-column prop="status" label="状态" width="84" resizable>
          <template #default="{ row }">
            <el-tag :type="historyStatusType(row.status)" size="small" effect="plain" class="history-status-tag">
              <span class="history-status-glyph" aria-hidden="true">{{ row.status === 'SUCCESS' ? '✓' : row.status === 'FAILED' ? '✕' : '–' }}</span>
              {{ historyStatusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="sqlPreview" label="SQL" min-width="260" resizable>
          <template #default="{ row }">
            <div class="history-sql-cell">
              <button class="history-sql-button" type="button" :aria-label="`查看历史详情 ${row.id}`" :title="row.sqlPreview" @click.stop="showDetail(row)">
                <template v-for="(seg, idx) in highlightHistorySegments(row.sqlPreview, keywordTokens)" :key="idx">
                  <mark v-if="seg.hit" class="history-sql-hit">{{ seg.text }}</mark>
                  <template v-else>{{ seg.text }}</template>
                </template>
              </button>
              <div class="history-row-actions">
                <button type="button" class="history-row-action-btn" :disabled="quickActionId === row.id" @click.stop="quickCopy(row)">复制</button>
                <button type="button" class="history-row-action-btn primary" :disabled="quickActionId === row.id" @click.stop="quickLoad(row)">载入</button>
              </div>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="归属" width="176" resizable show-overflow-tooltip>
          <template #default="{ row }">
            <div class="history-context-cell">
              <span class="history-context-primary">{{ row.profileName || '未知' }}</span>
              <span class="history-context-secondary">{{ [row.systemName || '未知', row.environmentName || '未知'].join(' · ') }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="durationMs" width="108" align="right" resizable>
          <template #header>
            <button type="button" class="history-sort-header right" @click="toggleSort('durationMs')">
              <span>耗时 / 行数</span>
              <span class="history-sort-arrow" :class="{ active: sortBy === 'durationMs' }">
                {{ sortBy === 'durationMs' ? (sortDir === 'desc' ? '↓' : '↑') : '↕' }}
              </span>
            </button>
          </template>
          <template #default="{ row }">
            <div class="history-metrics-cell">
              <span :class="['history-duration', { slow: row.durationMs >= 1000 }]">{{ formatDuration(row.durationMs) }}</span>
              <span class="history-rows-count">{{ row.rowCount }} 行 · {{ historyCategoryLabel(row.categories) }}</span>
            </div>
          </template>
        </el-table-column>
        <template #empty>
          <div class="history-empty-state">
            <span>{{ error ? '历史记录加载失败，请重试' : '没有符合条件的历史记录' }}</span>
            <el-button v-if="activeChips.length || keyword.trim()" link type="primary" size="small" @click="reset">清除筛选条件</el-button>
          </div>
        </template>
      </el-table>

      <div class="history-footer">
        <div class="history-footer-left">
          <span>共 {{ total }} 条 · 最近保留 5000 条</span>
          <el-button v-if="total > 0" link type="danger" size="small" :disabled="loading" @click="confirmClearAll">清空历史</el-button>
        </div>
        <el-pagination :prev-icon="ChevronLeftIcon" :next-icon="ChevronRightIcon" v-model:current-page="page" :page-size="pageSize" :total="total"
                       layout="prev, pager, next" size="small" background :disabled="loading" />
      </div>
    </div>
  </el-drawer>
  <HistoryDetailDialog v-model="detailVisible" :entry-id="detailId" :load-query="loadQuery"
                       @loaded="$emit('update:modelValue', false)" @deleted="refresh" />
</template>

<script setup lang="ts">
import { ElMessageBox } from "element-plus";
import {
  CalendarIcon, CheckIcon, ChevronDownIcon, ChevronLeftIcon, ChevronRightIcon, ClearIcon, CloseIcon,
  ConnectionManagerIcon, DoubleChevronLeftIcon, DoubleChevronRightIcon, FilterIcon, RefreshIcon, SearchIcon
} from "../icons";
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { rpc } from "../bridge/rpc";
import { writeClipboardText } from "../clipboard";
import { notify } from "../notifications";
import { formatHistoryTime } from "../historyTime";
import {
  highlightHistorySegments, historyCategoryLabel, historyContextId, historyDateRange, historyOptions,
  historyStatusLabel, historyStatusType, parseHistoryKeywords
} from "../history";
import type {
  HistoryContext, HistoryEntry, HistoryPage, HistoryQuickFilter, HistorySortBy, HistorySortDir,
  HistoryStatusFilter, HistorySummary
} from "../types";
import HistoryDetailDialog from "./HistoryDetailDialog.vue";
import HistoryFilterPopover from "./HistoryFilterPopover.vue";

const props = withDefaults(defineProps<{
  modelValue: boolean;
  loadQuery: (entry: HistoryEntry) => Promise<void>;
  currentProfileId?: string;
  currentProfileName?: string;
}>(), {
  currentProfileId: "",
  currentProfileName: ""
});
const emit = defineEmits<{ "update:modelValue": [value: boolean] }>();
const loading = ref(false), error = ref(""), filtersError = ref(""), hasNewEntries = ref(false);
const entries = ref<HistorySummary[]>([]), paths = ref<HistoryContext[]>([]);
const page = ref(1), total = ref(0), keyword = ref("");
const category = ref<HistoryQuickFilter>("ALL"), status = ref<HistoryStatusFilter>("ALL");
const sortBy = ref<HistorySortBy>("executedAt"), sortDir = ref<HistorySortDir>("desc");
const dateRange = ref<string[] | null>(null);
const systemId = ref(""), environmentId = ref(""), profileId = ref("");
const detailVisible = ref(false), detailId = ref(""), quickActionId = ref("");
const table = ref<{ setScrollTop: (value: number) => void }>();
const pageSize = 50;

const statusOptions: Array<{ value: HistoryStatusFilter; label: string }> = [
  { value: "ALL", label: "全部状态" },
  { value: "SUCCESS", label: "成功" },
  { value: "FAILED", label: "失败" },
  { value: "CANCELLED", label: "已取消" }
];
const categories: Array<{ value: HistoryQuickFilter; label: string }> = [
  { value: "ALL", label: "全部类别" },
  { value: "QUERY", label: "查询" },
  { value: "DATA_CHANGE", label: "数据变更" },
  { value: "STRUCTURE_CHANGE", label: "结构变更" }
];

type FilterKind = "status" | "category" | "time" | "context";
const activeFilter = ref<FilterKind | "">("");
const keywordTokens = computed(() => parseHistoryKeywords(keyword.value));
const draftFrom = ref<string | null>(null), draftTo = ref<string | null>(null);
const draftSystemId = ref(""), draftEnvironmentId = ref(""), draftProfileId = ref("");

const systemOptions = computed(() => historyOptions(paths.value, "system"));
const environmentPaths = computed(() => paths.value.filter(path => !draftSystemId.value || historyContextId(path.systemId) === draftSystemId.value));
const environmentOptions = computed(() => historyOptions(environmentPaths.value, "environment"));
const profileOptions = computed(() => historyOptions(environmentPaths.value.filter(path => !draftEnvironmentId.value
  || historyContextId(path.environmentId) === draftEnvironmentId.value), "profile"));

const currentConnectionActive = computed(() => !!props.currentProfileId
  && profileId.value === props.currentProfileId && !systemId.value && !environmentId.value);
const statusSummary = computed(() => `执行状态：${statusOptions.find(item => item.value === status.value)?.label ?? "全部状态"}`);
const categorySummary = computed(() => `筛选类别：${categories.find(item => item.value === category.value)?.label ?? "全部类别"}`);
const timeSummary = computed(() => dateRange.value ? `北京时间：${dateRange.value.join(" 至 ")}` : "筛选时间：不限");
const contextActive = computed(() => !!(systemId.value || environmentId.value || profileId.value));
const contextLabelText = computed(() => {
  const selected = ([["system", systemId.value], ["environment", environmentId.value], ["profile", profileId.value]] as const)
    .filter(([, id]) => id)
    .map(([kind, id]) => {
      if (kind === "profile" && id === props.currentProfileId && props.currentProfileName) return props.currentProfileName;
      return historyOptions(paths.value, kind).find(option => option.id === id)?.name || "未知";
    });
  return selected.join(" / ");
});
const contextSummary = computed(() => contextLabelText.value ? `筛选归属：${contextLabelText.value}` : "筛选归属：全部系统、环境和链接");
const validDraftDates = computed(() => !draftFrom.value && !draftTo.value
  || !!(draftFrom.value && draftTo.value && draftFrom.value <= draftTo.value));

const activeChips = computed(() => {
  const chips: Array<{ key: string; label: string; clear: () => void }> = [];
  if (currentConnectionActive.value) {
    chips.push({
      key: "current-conn",
      label: `当前连接: ${props.currentProfileName || "当前库"}`,
      clear: () => { profileId.value = ""; }
    });
  } else if (contextActive.value) {
    chips.push({ key: "context", label: `归属: ${contextLabelText.value}`, clear: clearContext });
  }
  if (status.value !== "ALL") {
    chips.push({
      key: "status",
      label: `状态: ${statusOptions.find(i => i.value === status.value)?.label ?? status.value}`,
      clear: () => { status.value = "ALL"; }
    });
  }
  if (category.value !== "ALL") {
    chips.push({
      key: "category",
      label: `类别: ${categories.find(i => i.value === category.value)?.label ?? category.value}`,
      clear: () => { category.value = "ALL"; }
    });
  }
  if (dateRange.value) {
    chips.push({ key: "time", label: `时间: ${dateRange.value.join(" 至 ")}`, clear: clearTime });
  }
  return chips;
});

function formatDuration(ms: number): string {
  if (ms >= 1000) return `${(ms / 1000).toFixed(2)} s`;
  return `${ms} ms`;
}

function setFilterVisible(kind: FilterKind, visible: boolean): void {
  if (!visible) { if (activeFilter.value === kind) activeFilter.value = ""; return; }
  if (kind === "time") { draftFrom.value = dateRange.value?.[0] ?? null; draftTo.value = dateRange.value?.[1] ?? null; }
  if (kind === "context") {
    draftSystemId.value = systemId.value; draftEnvironmentId.value = environmentId.value; draftProfileId.value = profileId.value;
  }
  activeFilter.value = kind;
}
function selectStatus(value: HistoryStatusFilter): void {
  status.value = value;
  activeFilter.value = "";
}
function selectCategory(value: HistoryQuickFilter): void {
  category.value = value;
  activeFilter.value = "";
}
function toggleCurrentConnection(): void {
  if (!props.currentProfileId) return;
  if (currentConnectionActive.value) {
    profileId.value = "";
  } else {
    systemId.value = "";
    environmentId.value = "";
    profileId.value = props.currentProfileId;
  }
}
function applyTime(): void {
  if (!validDraftDates.value) return;
  dateRange.value = draftFrom.value && draftTo.value ? [draftFrom.value, draftTo.value] : null;
  activeFilter.value = "";
}
function clearTime(): void { dateRange.value = null; activeFilter.value = ""; }
function applyContext(): void {
  systemId.value = draftSystemId.value; environmentId.value = draftEnvironmentId.value; profileId.value = draftProfileId.value;
  activeFilter.value = "";
}
function clearContext(): void { systemId.value = ""; environmentId.value = ""; profileId.value = ""; activeFilter.value = ""; }
function chooseDates(days: number, applyImmediately = false): void {
  const now = Date.now() + 8 * 60 * 60 * 1000;
  draftFrom.value = new Date(now - (days - 1) * 86_400_000).toISOString().slice(0, 10);
  draftTo.value = new Date(now).toISOString().slice(0, 10);
  if (applyImmediately) applyTime();
}
function toggleSort(field: HistorySortBy): void {
  if (sortBy.value === field) sortDir.value = sortDir.value === "desc" ? "asc" : "desc";
  else { sortBy.value = field; sortDir.value = "desc"; }
}

let requestId = 0, filterRequestId = 0;
let debounce: ReturnType<typeof setTimeout> | undefined;
let activeAbort: AbortController | undefined;
function cancelPending(): void {
  requestId++;
  clearTimeout(debounce);
  debounce = undefined;
  activeAbort?.abort();
  activeAbort = undefined;
}

async function load(): Promise<void> {
  clearTimeout(debounce); debounce = undefined;
  if (!props.modelValue) return;
  activeAbort?.abort();
  const controller = new AbortController();
  activeAbort = controller;
  const id = ++requestId;
  loading.value = true; error.value = "";
  try {
    const result = await rpc.request<HistoryPage>("history.search", {
      keyword: keyword.value.trim(),
      category: category.value,
      status: status.value,
      ...historyDateRange(dateRange.value),
      systemId: systemId.value,
      environmentId: environmentId.value,
      profileId: profileId.value,
      sortBy: sortBy.value,
      sortDir: sortDir.value,
      page: page.value,
      pageSize
    }, 30_000, controller.signal);
    if (id !== requestId) return;
    hasNewEntries.value = false;
    total.value = result.total;
    const lastPage = Math.max(1, Math.ceil(result.total / pageSize));
    if (page.value > lastPage) { page.value = lastPage; return; }
    entries.value = result.items;
    table.value?.setScrollTop(0);
  } catch (cause) {
    if (cause instanceof DOMException && cause.name === "AbortError") return;
    if (id === requestId) {
      error.value = cause instanceof Error ? cause.message : "历史记录加载失败";
    }
  } finally {
    if (activeAbort === controller) activeAbort = undefined;
    if (id === requestId) loading.value = false;
  }
}

async function loadFilters(): Promise<void> {
  const id = ++filterRequestId;
  filtersError.value = "";
  try { const result = await rpc.request<HistoryContext[]>("history.filters"); if (id === filterRequestId) paths.value = result; }
  catch { if (id === filterRequestId) filtersError.value = "历史筛选选项加载失败"; }
}

function refresh(): void {
  cancelPending();
  hasNewEntries.value = false;
  void load();
  void loadFilters();
}

function changed(delay = 0): void {
  cancelPending();
  page.value = 1;
  if (!props.modelValue) return;
  debounce = setTimeout(() => { void load(); }, delay);
}

watch(keyword, () => changed(300));
watch([category, status, dateRange, systemId, environmentId, profileId, sortBy, sortDir], () => changed());
watch(draftSystemId, () => {
  if (draftEnvironmentId.value && !environmentOptions.value.some(item => item.id === draftEnvironmentId.value)) draftEnvironmentId.value = "";
  if (draftProfileId.value && !profileOptions.value.some(item => item.id === draftProfileId.value)) draftProfileId.value = "";
});
watch(draftEnvironmentId, () => { if (draftProfileId.value && !profileOptions.value.some(item => item.id === draftProfileId.value)) draftProfileId.value = ""; });
watch(page, () => { if (!debounce) void load(); });
watch(() => props.modelValue, visible => {
  if (!visible) { cancelPending(); loading.value = false; detailVisible.value = false; activeFilter.value = ""; hasNewEntries.value = false; }
});

function reset(): void {
  activeFilter.value = "";
  const hadFilters = !!(keyword.value || category.value !== "ALL" || status.value !== "ALL"
    || dateRange.value || systemId.value || environmentId.value || profileId.value);
  keyword.value = "";
  category.value = "ALL";
  status.value = "ALL";
  dateRange.value = null;
  systemId.value = "";
  environmentId.value = "";
  profileId.value = "";
  if (!hadFilters) changed();
}

function showDetail(value: unknown): void {
  const entry = value as HistorySummary;
  detailId.value = entry.id;
  detailVisible.value = true;
}

async function quickCopy(value: unknown): Promise<void> {
  const row = value as HistorySummary;
  if (quickActionId.value) return;
  quickActionId.value = row.id;
  try {
    const detail = await rpc.request<HistoryEntry>("history.detail", { id: row.id });
    await writeClipboardText(detail.sql);
    notify.success("已复制 SQL");
  } catch (cause) {
    notify.toastError(cause instanceof Error ? cause.message : "复制失败，请重试");
  } finally {
    quickActionId.value = "";
  }
}

async function quickLoad(value: unknown): Promise<void> {
  const row = value as HistorySummary;
  if (quickActionId.value) return;
  quickActionId.value = row.id;
  try {
    const detail = await rpc.request<HistoryEntry>("history.detail", { id: row.id });
    await props.loadQuery(detail);
    emit("update:modelValue", false);
  } catch (cause) {
    notify.error(cause instanceof Error ? cause.message : "载入失败，请重试", { title: "载入历史 SQL 失败" });
  } finally {
    quickActionId.value = "";
  }
}

async function confirmClearAll(): Promise<void> {
  try {
    await ElMessageBox.confirm("清空全部查询历史记录？此操作不可恢复。", "清空查询历史", {
      closeIcon: CloseIcon,
      type: "warning",
      confirmButtonText: "清空",
      cancelButtonText: "取消"
    });
  } catch {
    return;
  }
  try {
    await rpc.request("history.clear");
    entries.value = [];
    total.value = 0;
    paths.value = [];
    notify.success("已清空查询历史");
  } catch (cause) {
    notify.toastError(cause instanceof Error ? cause.message : "清空历史失败，请重试");
  }
}

function onDocumentKeydown(event: KeyboardEvent): void {
  if (!props.modelValue || !activeFilter.value) return;
  if (event.key !== "Escape" && event.key !== "Esc") return;
  event.preventDefault();
  event.stopPropagation();
  activeFilter.value = "";
}
window.addEventListener("keydown", onDocumentKeydown, true);

const unsubscribe = rpc.on("history.changed", () => {
  if (!props.modelValue || detailVisible.value) return;
  if (page.value === 1 && !keyword.value.trim() && !activeChips.value.length) {
    refresh();
  } else {
    hasNewEntries.value = true;
  }
});
onBeforeUnmount(() => {
  window.removeEventListener("keydown", onDocumentKeydown, true);
  cancelPending();
  filterRequestId++;
  unsubscribe();
});
</script>

<style scoped>
.history-content { display: flex; flex-direction: column; gap: 10px; height: 100%; min-height: 0; }
.history-heading { display: flex; align-items: center; justify-content: space-between; gap: 12px; width: 100%; min-width: 0; }
.history-heading-title { display: flex; align-items: center; gap: 8px; min-width: 0; }
.history-heading h2 { margin: 0; }
.history-count-pill {
  font-size: 12px; font-weight: 500; color: var(--db-muted); font-variant-numeric: tabular-nums;
  padding: 1px 8px; border-radius: 999px; background: var(--db-panel-soft); border: 1px solid var(--db-border-soft);
}
.history-actions { display: flex; align-items: center; flex-shrink: 0; gap: 8px; }
.history-filter-icons { display: flex; align-items: center; flex-shrink: 0; gap: 4px; }
.history-actions :deep(.el-button) { width: 30px; height: 30px; padding: 0; color: var(--db-muted); }
.history-toolbar { display: flex; align-items: center; gap: 8px; flex-shrink: 0; flex-wrap: wrap; }
.history-toolbar > .el-input { flex: 1; min-width: 180px; }
.history-current-conn-btn {
  height: 30px; padding-inline: 10px; font-size: 12px; border-radius: 8px;
}
.history-current-conn-btn.is-active {
  color: var(--db-accent); background: var(--db-accent-soft); border-color: var(--db-accent);
}
.history-option-list { display: flex; flex-direction: column; gap: 2px; }
.history-option-item {
  display: flex; align-items: center; justify-content: space-between; width: 100%;
  padding: 6px 10px; border: none; border-radius: 8px; background: transparent;
  color: var(--db-text); font-size: 13px; text-align: left; cursor: pointer;
  transition: background-color 120ms ease, color 120ms ease;
}
.history-option-item:hover { background: var(--db-control-hover); }
.history-option-item.is-selected { background: var(--db-accent-soft); color: var(--db-accent); font-weight: 600; }
.history-active-chips { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; font-size: 12px; }
.history-chips-label { color: var(--db-muted); }
.history-chip {
  display: inline-flex; align-items: center; gap: 5px; padding: 2px 6px 2px 10px;
  border-radius: 999px; background: var(--db-accent-soft); color: var(--db-accent); font-weight: 500;
}
.history-chip-close {
  border: none; background: transparent; color: inherit; cursor: pointer; padding: 0;
  width: 16px; height: 16px; border-radius: 50%; display: inline-flex; align-items: center; justify-content: center;
  line-height: 1; font-size: 13px;
}
.history-chip-close:hover { background: color-mix(in srgb, var(--db-accent) 20%, transparent); }
.history-date-shortcuts { display: flex; gap: 4px; }
.history-date-shortcuts .el-button { flex: 1; margin: 0; padding-inline: 6px; }
.history-date-error { color: var(--el-color-danger); font-size: 12px; }

.history-skeleton-list {
  flex: 1; min-height: 0; border: 1px solid var(--db-border-soft); border-radius: 12px;
  padding: 12px 16px; display: flex; flex-direction: column; gap: 14px; overflow: hidden;
  background: var(--db-content);
}
.history-skeleton-row { display: grid; grid-template-columns: 140px 64px 1fr 140px 84px; gap: 12px; align-items: center; }
.history-skel {
  height: 14px; border-radius: 6px; background: var(--db-control-bg);
  animation: history-skel-pulse 1.4s ease-in-out infinite;
}
.history-skel-status { height: 20px; border-radius: 999px; }
@keyframes history-skel-pulse { 0%, 100% { opacity: 0.45; } 50% { opacity: 0.9; } }
@media (prefers-reduced-motion: reduce) { .history-skel { animation: none; opacity: 0.6; } }

.history-table {
  flex: 1; min-height: 0; border: 1px solid var(--db-border-soft); border-radius: 12px; overflow: hidden;
  --el-table-header-bg-color: var(--db-panel-soft);
  transition: opacity 150ms ease;
}
.history-table.is-stale { opacity: 0.7; }
.history-table :deep(.el-table__header-wrapper),
.history-table :deep(th.el-table__cell),
.history-table :deep(.el-table__header .gutter) { background: var(--db-panel-soft); }
.history-table :deep(.history-clickable-row) { cursor: pointer; font-variant-numeric: tabular-nums; }
.history-sort-header {
  display: inline-flex; align-items: center; gap: 4px; border: none; padding: 0;
  background: transparent; color: inherit; font: inherit; font-weight: 600; cursor: pointer;
}
.history-sort-header.right { justify-content: flex-end; width: 100%; }
.history-sort-arrow { font-size: 11px; opacity: 0.45; }
.history-sort-arrow.active { opacity: 1; color: var(--db-accent); }
.history-time { white-space: nowrap; font-size: 12px; color: var(--db-text-secondary); font-variant-numeric: tabular-nums; }
.history-status-tag { display: inline-flex; align-items: center; gap: 3px; }
.history-status-glyph { font-size: 10px; font-weight: 700; }
.history-sql-cell { position: relative; display: flex; align-items: center; min-width: 0; }
.history-sql-button {
  width: 100%; border: none; padding: 0; background: transparent; color: inherit;
  font-family: var(--db-mono); font-size: 12px; text-align: left;
  overflow: hidden; text-overflow: ellipsis; white-space: nowrap; cursor: pointer;
}
.history-sql-button:focus-visible { outline: 2px solid var(--el-color-primary); outline-offset: 2px; }
.history-sql-hit {
  background: color-mix(in srgb, var(--db-accent) 22%, transparent);
  color: var(--db-accent);
  border-radius: 3px;
  padding: 0 1px;
  font-weight: 600;
}
.history-row-actions {
  position: absolute; right: 0; top: 50%; transform: translateY(-50%);
  display: flex; align-items: center; gap: 4px; padding-left: 16px;
  opacity: 0; pointer-events: none; transition: opacity 120ms ease;
  background: linear-gradient(90deg, transparent, var(--db-content) 24%);
}
@media (hover: hover) and (pointer: fine) {
  .history-table :deep(.el-table__row:hover) .history-row-actions { opacity: 1; pointer-events: auto; }
}
.history-row-action-btn {
  border: 1px solid var(--db-border); border-radius: 6px; padding: 2px 7px; font-size: 12px;
  background: var(--db-panel); color: var(--db-text); cursor: pointer; line-height: 1.3;
  transition: transform 160ms cubic-bezier(0.23, 1, 0.32, 1), border-color 120ms ease, background-color 120ms ease;
}
.history-row-action-btn:hover { border-color: var(--db-accent); color: var(--db-accent); }
.history-row-action-btn:active:not(:disabled) { transform: scale(0.97); }
.history-row-action-btn.primary { background: var(--db-accent-fill); border-color: var(--db-accent-fill); color: #fff; }
.history-row-action-btn.primary:hover { background: var(--db-accent-fill-hover); color: #fff; }

.history-context-cell, .history-metrics-cell { display: flex; flex-direction: column; min-width: 0; line-height: 1.35; }
.history-context-primary { font-size: 12px; color: var(--db-text); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.history-context-secondary, .history-rows-count {
  font-size: 11px; color: var(--db-muted); overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}
.history-duration { font-size: 12px; font-weight: 500; font-variant-numeric: tabular-nums; }
.history-duration.slow { color: var(--db-warning); }
.history-empty-state { display: flex; flex-direction: column; align-items: center; gap: 6px; padding: 12px 0; }
.history-footer {
  min-height: 30px; display: flex; align-items: center; justify-content: space-between; gap: 8px;
  color: var(--db-muted); font-size: 12px; font-variant-numeric: tabular-nums;
}
.history-footer-left { display: flex; align-items: center; gap: 10px; }
@media (max-width: 760px) { .history-footer { flex-wrap: wrap; } }
</style>
<style>
.history-drawer { width: min(max(62vw, 840px), 96vw) !important; }
</style>
