<template>
  <el-dialog :close-icon="CloseIcon" :model-value="modelValue" :title="dialogTitle"
             class="execution-summary-detail-dialog" width="min(720px, calc(100vw - 32px))"
             append-to-body destroy-on-close
             @update:model-value="emit('update:modelValue', $event)">
    <div v-if="result" class="summary-detail-body">
      <dl class="summary-detail-meta" aria-label="执行结果概览">
        <div class="summary-detail-meta__item">
          <dt>状态</dt>
          <dd class="summary-detail-status" :class="statusClass">
            <span class="summary-detail-status__dot" :class="statusClass" aria-hidden="true" />
            <span>{{ statusLabel }}</span>
          </dd>
        </div>
        <div class="summary-detail-meta__item">
          <dt>类型</dt>
          <dd class="summary-detail-mono">{{ result.type || "SQL" }}</dd>
        </div>
        <div class="summary-detail-meta__item">
          <dt>影响行</dt>
          <dd class="summary-detail-num">{{ affectedRowsText }}</dd>
        </div>
        <div class="summary-detail-meta__item">
          <dt>耗时</dt>
          <dd class="summary-detail-num">{{ durationText }}</dd>
        </div>
      </dl>

      <section v-if="result.errorMessage" class="summary-detail-section" aria-label="错误信息">
        <h4 class="summary-detail-section__title is-error">错误信息</h4>
        <pre class="summary-detail-error">{{ result.errorMessage }}</pre>
      </section>

      <section class="summary-detail-section" aria-label="SQL 语句">
        <h4 class="summary-detail-section__title">SQL 语句</h4>
        <pre class="summary-detail-sql">{{ result.sql }}</pre>
      </section>
    </div>

    <template #footer>
      <el-button v-if="result?.errorMessage" @click="copyError">复制错误信息</el-button>
      <el-button v-if="result" :icon="CopyIcon" @click="copySql">复制 SQL</el-button>
      <el-button type="primary" @click="emit('update:modelValue', false)">关闭</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed } from "vue";
import { CloseIcon, CopyIcon } from "../icons";
import type { QueryResult } from "../types";

const props = defineProps<{
  modelValue: boolean;
  result?: QueryResult;
}>();

const emit = defineEmits<{
  "update:modelValue": [value: boolean];
  "copy-text": [text: string, message: string];
}>();

const dialogTitle = computed(() =>
  props.result ? `第 ${props.result.resultIndex + 1} 条语句详情` : "语句详情"
);

const statusClass = computed(() => {
  if (!props.result) return "";
  if (props.result.errorMessage) return "is-error";
  if (!props.result.complete) return "is-running";
  return "is-success";
});

const statusLabel = computed(() => {
  if (!props.result) return "";
  if (props.result.errorMessage) return "失败";
  if (!props.result.complete) return "执行中";
  return "成功";
});

const affectedRowsText = computed(() => {
  if (!props.result || props.result.errorMessage || props.result.updateCount < 0) return "—";
  return String(props.result.updateCount);
});

const durationText = computed(() => {
  if (!props.result || !props.result.complete) return "—";
  return `${props.result.durationMs} ms`;
});

function copySql(): void {
  if (!props.result) return;
  emit("copy-text", props.result.sql, "已复制 SQL 语句");
}

function copyError(): void {
  if (!props.result?.errorMessage) return;
  emit("copy-text", props.result.errorMessage, "已复制错误信息");
}
</script>

<style scoped>
.summary-detail-body {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.summary-detail-meta {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px 16px;
  margin: 0;
  padding: 12px 14px;
  border: 1px solid var(--db-border-soft);
  border-radius: 10px;
  background: var(--db-panel-soft);
}
.summary-detail-meta__item {
  min-width: 0;
}
.summary-detail-meta dt {
  margin: 0 0 4px;
  color: var(--db-muted);
  font-size: 11px;
  font-weight: 500;
}
.summary-detail-meta dd {
  margin: 0;
  color: var(--db-text);
  font-size: 13px;
  font-weight: 550;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.summary-detail-status {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.summary-detail-status.is-error {
  color: var(--db-danger);
}
.summary-detail-status.is-success {
  color: var(--db-success);
}
.summary-detail-status.is-running {
  color: var(--db-warning);
}
.summary-detail-status__dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex: none;
}
.summary-detail-status__dot.is-success { background: var(--db-success); }
.summary-detail-status__dot.is-error { background: var(--db-danger); }
.summary-detail-status__dot.is-running { background: var(--db-warning); }
.summary-detail-mono {
  font-family: var(--db-editor-font-family);
  font-size: 12px;
}
.summary-detail-num {
  font-variant-numeric: tabular-nums;
}
.summary-detail-section {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.summary-detail-section__title {
  margin: 0;
  color: var(--db-text-secondary);
  font-size: 12px;
  font-weight: 600;
}
.summary-detail-section__title.is-error {
  color: var(--db-danger);
}
.summary-detail-error {
  margin: 0;
  padding: 10px 12px;
  max-height: 160px;
  overflow: auto;
  border: 1px solid color-mix(in srgb, var(--db-danger) 24%, transparent);
  border-radius: 10px;
  background: color-mix(in srgb, var(--db-danger) 8%, transparent);
  color: var(--db-danger);
  font-family: var(--db-editor-font-family);
  font-size: 12px;
  line-height: 1.55;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  user-select: text;
}
.summary-detail-sql {
  margin: 0;
  padding: 12px 14px;
  min-height: 96px;
  max-height: min(44vh, 360px);
  overflow: auto;
  border: 1px solid var(--db-border-soft);
  border-radius: 10px;
  background: var(--db-editor-bg);
  color: var(--db-text);
  font-family: var(--db-editor-font-family);
  font-size: 12.5px;
  line-height: 1.6;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  user-select: text;
}
@media (max-width: 560px) {
  .summary-detail-meta {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>

<style>
.execution-summary-detail-dialog {
  display: flex;
  flex-direction: column;
  max-height: 86vh;
  margin: 7vh auto !important;
}
.execution-summary-detail-dialog .el-dialog__header,
.execution-summary-detail-dialog .el-dialog__footer {
  flex-shrink: 0;
}
.execution-summary-detail-dialog .el-dialog__body {
  flex: 1;
  min-height: 0;
  overflow: auto;
}
.execution-summary-detail-dialog .el-dialog__footer {
  display: flex;
  justify-content: flex-end;
  flex-wrap: wrap;
  gap: 8px;
}
.execution-summary-detail-dialog .el-dialog__footer .el-button + .el-button {
  margin-left: 0;
}
</style>
