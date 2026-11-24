<template>
  <div class="execution-summary fill">
    <div class="execution-summary__table" role="table" aria-label="批量执行摘要"
         :aria-rowcount="filteredResults.length">
      <div class="execution-summary__header" role="row">
        <span class="execution-summary__col execution-summary__col--index" role="columnheader">#</span>
        <span class="execution-summary__col execution-summary__col--status" role="columnheader">状态</span>
        <span class="execution-summary__col execution-summary__col--type" role="columnheader">类型</span>
        <span class="execution-summary__col execution-summary__col--affected" role="columnheader">影响行</span>
        <span class="execution-summary__col execution-summary__col--duration" role="columnheader">耗时</span>
        <span class="execution-summary__col execution-summary__col--detail" role="columnheader">SQL / 结果信息</span>
      </div>

      <div ref="viewport" class="execution-summary__viewport" role="rowgroup" @scroll.passive="handleScroll">
        <div v-if="filteredResults.length" class="execution-summary__canvas"
             :style="{ height: `${filteredResults.length * ROW_HEIGHT}px` }">
          <div v-for="entry in visibleEntries" :key="entry.result.resultIndex"
               class="execution-summary__row" role="row"
               :class="{
                 'is-selected': entry.result.resultIndex === selectedResultIndex,
                 'is-error': Boolean(entry.result.errorMessage),
                 'is-zebra': zebraStripesEnabled && entry.rowIndex % 2 === 1
               }"
               :style="{ transform: `translateY(${entry.rowIndex * ROW_HEIGHT}px)`, height: `${ROW_HEIGHT}px` }"
               tabindex="0"
               @click="selectRow(entry.result)"
               @dblclick="openDetail(entry.result)"
               @keydown.space.prevent="selectRow(entry.result)"
               @keydown.enter.prevent="openDetail(entry.result)">
            <span class="execution-summary__col execution-summary__col--index" role="cell">
              {{ entry.result.resultIndex + 1 }}
            </span>
            <span class="execution-summary__col execution-summary__col--status" role="cell">
              <span class="execution-summary__dot" :class="statusClass(entry.result)" aria-hidden="true" />
              {{ statusLabel(entry.result) }}
            </span>
            <span class="execution-summary__col execution-summary__col--type" role="cell">
              {{ entry.result.type || "SQL" }}
            </span>
            <span class="execution-summary__col execution-summary__col--affected" role="cell">
              {{ !entry.result.errorMessage && entry.result.updateCount >= 0 ? entry.result.updateCount : "—" }}
            </span>
            <span class="execution-summary__col execution-summary__col--duration" role="cell">
              {{ entry.result.complete ? `${entry.result.durationMs} ms` : "—" }}
            </span>
            <span class="execution-summary__col execution-summary__col--detail" role="cell"
                  :title="entry.result.errorMessage ? `${entry.result.errorMessage}\n${entry.result.sql}` : entry.result.sql">
              <span v-if="entry.result.errorMessage" class="execution-summary__error-text">
                {{ entry.result.errorMessage }}
              </span>
              <span class="execution-summary__sql-text">{{ sqlPreview(entry.result.sql) }}</span>
            </span>
          </div>
        </div>
        <div v-else class="execution-summary__empty">没有匹配的执行记录</div>
      </div>
    </div>

    <ExecutionSummaryDetailDialog v-model="detailVisible" :result="detailResult"
                                  @copy-text="(text, message) => emit('copy-text', text, message)" />
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import ExecutionSummaryDetailDialog from "./ExecutionSummaryDetailDialog.vue";
import type { QueryResult } from "../types";
import type { ExecutionSummaryStatusFilter } from "../resultTabs";

const ROW_HEIGHT = 32;
const OVERSCAN = 8;

const props = withDefaults(defineProps<{
  executionId: string;
  results: QueryResult[];
  statusFilter?: ExecutionSummaryStatusFilter;
  keyword?: string;
  zebraStripesEnabled?: boolean;
}>(), {
  statusFilter: "all",
  keyword: "",
  zebraStripesEnabled: true
});

const emit = defineEmits<{
  "select-result": [result: QueryResult];
  "copy-text": [text: string, message: string];
}>();

const viewport = ref<HTMLElement>();
const scrollTop = ref(0);
const viewportHeight = ref(360);
const selectedResultIndex = ref<number>();
const detailResultIndex = ref<number>();
let resizeObserver: ResizeObserver | undefined;

const filteredResults = computed(() => {
  const filter = props.statusFilter;
  const query = props.keyword.trim().toLocaleLowerCase();
  if (filter === "all" && !query) return props.results;
  const matched: QueryResult[] = [];
  for (let index = 0; index < props.results.length; index++) {
    const item = props.results[index];
    if (filter === "failed" && !item.errorMessage) continue;
    if (filter === "success" && (item.errorMessage || !item.complete)) continue;
    if (query) {
      const inSql = item.sql.toLocaleLowerCase().includes(query);
      const inError = item.errorMessage ? item.errorMessage.toLocaleLowerCase().includes(query) : false;
      if (!inSql && !inError) continue;
    }
    matched.push(item);
  }
  return matched;
});

const visibleEntries = computed(() => {
  const list = filteredResults.value;
  if (!list.length) return [];
  const height = viewportHeight.value > 0 ? viewportHeight.value : 360;
  const start = Math.max(0, Math.floor(scrollTop.value / ROW_HEIGHT) - OVERSCAN);
  const count = Math.ceil(height / ROW_HEIGHT) + OVERSCAN * 2;
  const end = Math.min(list.length, start + count);
  const slice: Array<{ rowIndex: number; result: QueryResult }> = [];
  for (let rowIndex = start; rowIndex < end; rowIndex++) {
    slice.push({ rowIndex, result: list[rowIndex] });
  }
  return slice;
});

const detailResult = computed(() => {
  if (detailResultIndex.value === undefined) return undefined;
  return props.results.find((item) => item.resultIndex === detailResultIndex.value);
});

const detailVisible = computed({
  get: () => detailResult.value !== undefined,
  set: (visible: boolean) => {
    if (!visible) detailResultIndex.value = undefined;
  }
});

function statusClass(result: QueryResult): string {
  if (result.errorMessage) return "is-error";
  if (!result.complete) return "is-running";
  return "is-success";
}

function statusLabel(result: QueryResult): string {
  if (result.errorMessage) return "失败";
  if (!result.complete) return "执行中";
  return "成功";
}

function sqlPreview(sql: string): string {
  const compact = sql.replace(/\s+/g, " ").trim();
  return compact.length > 200 ? `${compact.slice(0, 200)}…` : compact;
}

function selectRow(result: QueryResult): void {
  selectedResultIndex.value = result.resultIndex;
  emit("select-result", result);
}

function openDetail(result: QueryResult): void {
  if (selectedResultIndex.value !== result.resultIndex) selectRow(result);
  detailResultIndex.value = result.resultIndex;
}

function handleScroll(): void {
  scrollTop.value = viewport.value?.scrollTop ?? 0;
}

watch(() => props.executionId, () => {
  selectedResultIndex.value = undefined;
  detailResultIndex.value = undefined;
  scrollTop.value = 0;
  if (viewport.value) viewport.value.scrollTop = 0;
});

watch(() => [props.statusFilter, props.keyword], () => {
  scrollTop.value = 0;
  if (viewport.value) viewport.value.scrollTop = 0;
});

onMounted(() => {
  if (viewport.value) {
    if (viewport.value.clientHeight > 0) viewportHeight.value = viewport.value.clientHeight;
    if (typeof ResizeObserver !== "undefined") {
      resizeObserver = new ResizeObserver((entries) => {
        const next = entries[0]?.contentRect.height ?? viewport.value?.clientHeight ?? 0;
        if (next > 0) viewportHeight.value = next;
      });
      resizeObserver.observe(viewport.value);
    }
  }
});

onBeforeUnmount(() => {
  resizeObserver?.disconnect();
});
</script>

<style scoped>
.execution-summary {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  flex: 1;
  background: var(--db-result-bg, var(--db-content));
  font-size: 12px;
}
.execution-summary__table {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-width: 0;
  min-height: 0;
}
.execution-summary__header,
.execution-summary__row {
  display: grid;
  grid-template-columns: 56px 72px 86px 72px 78px minmax(0, 1fr);
  align-items: center;
  box-sizing: border-box;
}
.execution-summary__header {
  height: 30px;
  border-bottom: 1px solid var(--db-border-soft);
  background: var(--db-result-header-bg, var(--db-panel-soft));
  color: var(--db-text-secondary);
  font-size: 11px;
  font-weight: 600;
  flex: none;
}
.execution-summary__viewport {
  position: relative;
  flex: 1;
  min-height: 0;
  overflow: auto;
}
.execution-summary__canvas {
  position: relative;
  width: 100%;
}
.execution-summary__row {
  position: absolute;
  top: 0;
  left: 0;
  right: 0;
  border-bottom: 1px solid var(--db-border-soft);
  cursor: pointer;
  outline: none;
}
.execution-summary__row.is-zebra {
  background: var(--db-result-zebra-bg, rgba(128, 128, 128, 0.04));
}
.execution-summary__row:hover {
  background: var(--db-hover, rgba(128, 128, 128, 0.08));
}
.execution-summary__row.is-selected {
  background: var(--db-result-selection-bg, rgba(0, 113, 227, 0.12));
}
.execution-summary__row:focus-visible {
  box-shadow: inset 0 0 0 1.5px var(--db-accent);
}
.execution-summary__col {
  padding: 0 10px;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.execution-summary__col--index,
.execution-summary__col--affected,
.execution-summary__col--duration {
  text-align: right;
  font-variant-numeric: tabular-nums;
  color: var(--db-text-secondary);
}
.execution-summary__col--status {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.execution-summary__col--type {
  font-family: var(--db-mono, monospace);
  font-size: 11px;
  color: var(--db-text-secondary);
}
.execution-summary__col--detail {
  display: flex;
  align-items: center;
  gap: 10px;
}
.execution-summary__dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex: none;
}
.execution-summary__dot.is-success { background: var(--el-color-success); }
.execution-summary__dot.is-error { background: var(--el-color-danger); }
.execution-summary__dot.is-running { background: var(--el-color-warning); }
.execution-summary__error-text {
  color: var(--el-color-danger);
  font-weight: 500;
  flex: 0 1 auto;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.execution-summary__sql-text {
  font-family: var(--db-result-font-family, var(--db-mono, monospace));
  color: var(--db-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.execution-summary__row.is-error .execution-summary__sql-text {
  color: var(--db-muted);
}
.execution-summary__empty {
  padding: 28px 12px;
  text-align: center;
  color: var(--db-muted);
}
</style>
