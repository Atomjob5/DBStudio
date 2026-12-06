<template>
  <el-dialog :close-icon="CloseIcon" :model-value="modelValue" title="查询历史详情" class="history-detail-dialog" width="min(960px, 94vw)" append-to-body
             destroy-on-close :close-on-click-modal="false" :close-on-press-escape="!opening"
             @update:model-value="$emit('update:modelValue', $event)">
    <div v-loading="loading" class="history-detail-content">
      <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon>
        <el-button link type="primary" @click="load">重试</el-button>
      </el-alert>
      <template v-else-if="entry">
        <div class="history-detail-status">
          <el-tag :type="historyStatusType(entry.status)">{{ historyStatusLabel(entry.status) }}</el-tag>
          <el-tag type="info">{{ historyCategoryLabel(entry.categories) }}</el-tag>
          <span>{{ formatHistoryTime(entry.executedAt) }}（北京时间）</span>
        </div>
        <dl class="history-detail-meta">
          <div><dt>系统</dt><dd>{{ entry.systemName || '未知' }}</dd></div>
          <div><dt>环境</dt><dd>{{ entry.environmentName || '未知' }}</dd></div>
          <div><dt>链接</dt><dd>{{ entry.profileName || '未知' }}</dd></div>
          <div><dt>数据库 / Schema</dt><dd>{{ [entry.catalog, entry.schema].filter(Boolean).join(' / ') || '未知' }}</dd></div>
          <div><dt>数据库类型</dt><dd>{{ ({ mysql: "MySQL", oracle: "Oracle", "oceanbase-oracle": "OceanBase Oracle", sqlite: "SQLite" })[entry.providerId ?? ""] || entry.providerId || "未知" }}</dd></div>
          <div><dt>耗时</dt><dd>{{ entry.durationMs }} ms</dd></div>
          <div><dt>汇总行数</dt><dd>{{ entry.rowCount }}（返回及影响行数）</dd></div>
        </dl>
        <p v-if="entry.contextSource !== 'snapshot'" class="history-detail-note">
          {{ entry.contextSource === 'reconstructed' ? '链接归属由当前配置补全，不代表执行时配置。' : '此记录的执行上下文未知。' }}
          旧记录可能仅保留最后一条 SQL。
        </p>
        <p class="history-detail-note">以下为本次提交的 SQL；遇错停止或取消时，不代表所有语句均已执行。</p>
        <div class="history-sql-view" aria-label="历史完整 SQL"><ObjectDdlViewer :value="entry.sql" /></div>
        <div v-if="entry.errorMessage" class="history-detail-error">
          <strong>错误信息</strong><pre>{{ entry.errorMessage }}</pre>
        </div>
      </template>
    </div>
    <template #footer>
      <el-button :disabled="!entry || loading" @click="copy(entry!.sql)">复制 SQL</el-button>
      <el-button v-if="entry?.errorMessage" @click="copy(entry.errorMessage)">复制错误信息</el-button>
      <el-button type="primary" :disabled="!entry || loading" :loading="opening" @click="openQuery">载入新查询</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import {
  CloseIcon
} from "../icons";
import { onBeforeUnmount, ref, watch } from "vue";
import { rpc } from "../bridge/rpc";
import { writeClipboardText } from "../clipboard";
import { notify } from "../notifications";
import { formatHistoryTime } from "../historyTime";
import { historyCategoryLabel, historyStatusLabel, historyStatusType } from "../history";
import type { HistoryEntry } from "../types";
import ObjectDdlViewer from "./ObjectDdlViewer.vue";

const props = defineProps<{ modelValue: boolean; entryId: string; loadQuery: (entry: HistoryEntry) => Promise<void> }>();
const emit = defineEmits<{ "update:modelValue": [value: boolean]; loaded: [] }>();
const entry = ref<HistoryEntry>();
const loading = ref(false), opening = ref(false), error = ref("");
let requestId = 0;
async function load(): Promise<void> {
  const id = ++requestId;
  entry.value = undefined; loading.value = true; error.value = "";
  try { const value = await rpc.request<HistoryEntry>("history.detail", { id: props.entryId });
    if (id === requestId) entry.value = value;
  } catch (cause) { if (id === requestId) error.value = cause instanceof Error ? cause.message : "历史详情加载失败";
  } finally { if (id === requestId) loading.value = false; }
}
watch(() => [props.modelValue, props.entryId], () => {
  if (props.modelValue && props.entryId) void load();
  else { requestId++; entry.value = undefined; }
}, { immediate: true });
onBeforeUnmount(() => { requestId++; });
async function copy(value: string): Promise<void> {
  try { await writeClipboardText(value); notify.success("已复制"); }
  catch { notify.toastError("复制失败，请重试"); }
}
async function openQuery(): Promise<void> {
  if (!entry.value || opening.value) return;
  opening.value = true;
  try { await props.loadQuery(entry.value); emit("update:modelValue", false); emit("loaded"); }
  catch (cause) { notify.error(cause instanceof Error ? cause.message : "载入失败，请重试", { title: "载入历史 SQL 失败" }); }
  finally { opening.value = false; }
}
</script>

<style scoped>
.history-detail-content { min-height: 180px; overflow: visible; }
.history-detail-status { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; }
.history-detail-status > span:last-child, .history-detail-note { color: var(--db-muted); font-size: 12px; }
.history-detail-meta { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 14px 24px; margin: 20px 0; }
.history-detail-meta dt { color: var(--db-muted); font-size: 12px; margin-bottom: 5px; }
.history-detail-meta dd { margin: 0; overflow-wrap: anywhere; }
.history-sql-view { height: 300px; display: flex; border: 1px solid var(--db-border-soft); border-radius: 8px; overflow: hidden; }
.history-detail-error { margin-top: 16px; color: var(--el-color-danger); }
.history-detail-error pre { white-space: pre-wrap; overflow-wrap: anywhere; font-size: 12px; }
@media (max-width: 700px) { .history-detail-meta { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
</style>

<style>
.history-detail-dialog { display: flex; flex-direction: column; max-height: 92vh; margin: 4vh auto !important; }
.history-detail-dialog .el-dialog__header, .history-detail-dialog .el-dialog__footer { flex-shrink: 0; }
.history-detail-dialog .el-dialog__body { flex: 1; min-height: 0; overflow: auto; }
.history-detail-dialog .el-dialog__footer { display: flex; justify-content: flex-end; flex-wrap: wrap; gap: 8px; }
.history-detail-dialog .el-dialog__footer .el-button + .el-button { margin-left: 0; }
</style>
