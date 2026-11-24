<template>
  <div class="execution-summary-toolbar" aria-label="执行摘要筛选">
    <el-select :model-value="statusFilter" class="execution-summary__status" size="small"
               :suffix-icon="ChevronDownIcon" popper-class="execution-summary-status-popper"
               aria-label="执行结果状态筛选"
               @update:model-value="emit('update:statusFilter', $event)">
      <template #label>
        <span class="execution-summary-status-trigger">
          <span class="execution-summary-status-dot" :class="selectedOption.dotClass" aria-hidden="true" />
          <span class="execution-summary-status-text">{{ selectedOption.label }}</span>
          <span class="execution-summary-status-count"
                :class="{ 'is-error': selectedOption.value === 'failed' && stats.failed > 0 }">
            {{ selectedOption.count }}
          </span>
        </span>
      </template>
      <el-option v-for="option in statusOptions" :key="option.value"
                 :value="option.value" :label="`${option.label} ${option.count}`" :disabled="option.disabled">
        <div class="execution-summary-status-option">
          <span class="execution-summary-status-option__lead">
            <span class="execution-summary-status-dot" :class="option.dotClass" aria-hidden="true" />
            <span>{{ option.label }}</span>
          </span>
          <span class="execution-summary-status-option__count"
                :class="{ 'is-error': option.value === 'failed' && stats.failed > 0 }">
            {{ option.count }}
          </span>
        </div>
      </el-option>
    </el-select>
    <el-input :model-value="keyword" class="execution-summary__search" size="small" clearable
              :prefix-icon="SearchIcon" :clear-icon="ClearIcon"
              placeholder="筛选 SQL 或错误信息" aria-label="筛选执行摘要"
              @update:model-value="emit('update:keyword', $event)" />
  </div>
</template>

<script setup lang="ts">
import { computed } from "vue";
import { ChevronDownIcon, ClearIcon, SearchIcon } from "../icons";
import type { ExecutionSummaryStats, ExecutionSummaryStatusFilter } from "../resultTabs";

interface StatusOption {
  value: ExecutionSummaryStatusFilter;
  label: string;
  count: number;
  dotClass: string;
  disabled: boolean;
}

const props = defineProps<{
  stats: ExecutionSummaryStats;
  statusFilter: ExecutionSummaryStatusFilter;
  keyword: string;
}>();

const emit = defineEmits<{
  "update:statusFilter": [value: ExecutionSummaryStatusFilter];
  "update:keyword": [value: string];
}>();

const statusOptions = computed<StatusOption[]>(() => [
  { value: "all", label: "全部", count: props.stats.total, dotClass: "is-all", disabled: false },
  { value: "success", label: "成功", count: props.stats.succeeded, dotClass: "is-success", disabled: false },
  {
    value: "failed",
    label: "失败",
    count: props.stats.failed,
    dotClass: "is-error",
    disabled: props.stats.failed === 0 && props.statusFilter !== "failed"
  }
]);

const selectedOption = computed(() =>
  statusOptions.value.find((option) => option.value === props.statusFilter) ?? statusOptions.value[0]
);
</script>

<style scoped>
.execution-summary-toolbar {
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  flex: 0 1 auto;
}
.execution-summary__status {
  width: 112px;
  flex: none;
}
.execution-summary__status :deep(.el-select__wrapper) {
  min-height: 24px;
  height: 24px;
  padding: 0 8px;
  border-radius: 8px;
  font-size: 12px;
  line-height: 20px;
}
.execution-summary-status-trigger {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  min-width: 0;
  width: 100%;
  color: var(--db-text);
  font-size: 12px;
  line-height: 20px;
}
.execution-summary-status-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.execution-summary-status-count {
  margin-left: auto;
  color: var(--db-muted);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
}
.execution-summary-status-count.is-error {
  color: var(--db-danger);
}
.execution-summary-status-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  flex: none;
}
.execution-summary-status-dot.is-all {
  background: var(--db-muted);
  opacity: 0.65;
}
.execution-summary-status-dot.is-success {
  background: var(--db-success);
}
.execution-summary-status-dot.is-error {
  background: var(--db-danger);
}
.execution-summary__search {
  --el-input-height: 24px;
  width: 210px;
  min-width: 140px;
  flex: 0 1 210px;
}
.execution-summary__search :deep(.el-input__wrapper) {
  height: 24px;
  min-height: 24px;
  padding: 0 8px;
  border-radius: 8px;
  font-size: 12px;
}
.execution-summary__search :deep(.el-input__inner) {
  height: 22px;
  line-height: 22px;
  font-size: 12px;
}
.execution-summary__search :deep(.el-input__prefix-inner > :last-child) {
  margin-right: 5px;
}
.execution-summary__search :deep(.el-input__icon) {
  font-size: 13px;
}
</style>

<style>
.execution-summary-status-popper .el-select-dropdown__list {
  padding: 5px;
}
.execution-summary-status-popper .el-select-dropdown__item {
  height: 28px;
  line-height: 28px;
  padding: 0 10px;
  border-radius: 7px;
  font-size: 12px;
  color: var(--db-text);
  transition: background-color 100ms var(--db-ease), color 100ms var(--db-ease);
}
.execution-summary-status-popper .el-select-dropdown__item.is-hovering:not(.is-disabled) {
  background: var(--db-accent-soft);
  color: var(--db-text);
}
.execution-summary-status-popper .el-select-dropdown__item.is-selected {
  color: var(--db-accent);
  font-weight: 500;
}
.execution-summary-status-option {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
}
.execution-summary-status-option__lead {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}
.execution-summary-status-option__count {
  color: var(--db-muted);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
}
.execution-summary-status-option__count.is-error {
  color: var(--db-danger);
}
.execution-summary-status-popper .execution-summary-status-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  flex: none;
}
.execution-summary-status-popper .execution-summary-status-dot.is-all {
  background: var(--db-muted);
  opacity: 0.65;
}
.execution-summary-status-popper .execution-summary-status-dot.is-success {
  background: var(--db-success);
}
.execution-summary-status-popper .execution-summary-status-dot.is-error {
  background: var(--db-danger);
}
</style>
