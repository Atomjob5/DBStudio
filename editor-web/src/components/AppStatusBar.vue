<template>
  <el-footer class="status-bar" :class="{ 'alignment-pending': resultContentOffset <= 0 }"
             height="24px" :style="statusBarStyle" aria-live="polite">
    <div class="status-execution-zone">
      <span class="status-item execution-status">
        <Loading v-if="busy" class="is-loading" />
        <span>{{ primaryStatusText }}</span>
      </span>
    </div>

    <div class="status-result-zone">
      <div v-if="!planActive" class="status-result-actions" role="toolbar" aria-label="结果操作工具栏">
        <span class="auto-refresh-trigger" @contextmenu.prevent.stop="autoRefreshMenuVisible = true">
          <IconTooltip :content="autoRefreshTooltip" placement="top">
            <el-button text :icon="AutoRefreshIcon" aria-label="切换定时刷新"
                       :aria-pressed="autoRefreshEnabled" :disabled="!canAutoRefresh"
                       :class="{ 'is-auto-refresh-enabled': autoRefreshEnabled }"
                       @click.stop="$emit('toggle-auto-refresh')" />
          </IconTooltip>
          <div v-if="autoRefreshMenuVisible" class="auto-refresh-menu" role="menu"
               aria-label="定时刷新周期" @click.stop @contextmenu.prevent>
            <button v-for="seconds in AUTO_REFRESH_PRESETS" :key="seconds" type="button" role="menuitem"
                    @click="selectAutoRefreshInterval(seconds)">
              <el-icon><CheckIcon v-if="autoRefreshIntervalSeconds === seconds" /></el-icon>
              <span>{{ seconds }} 秒</span>
            </button>
            <button class="custom-interval" type="button" role="menuitem" @click="openCustomAutoRefreshInterval">
              <el-icon><CheckIcon v-if="!AUTO_REFRESH_PRESETS.includes(autoRefreshIntervalSeconds)" /></el-icon>
              <span>自定义…</span>
            </button>
          </div>
        </span>
        <IconTooltip :content="nextPageTooltip" placement="top">
          <el-button text :icon="LoadNextPageIcon" aria-label="下一页数据" :disabled="!canLoadMore"
                     :loading="loadingMode === 'next'" @click="$emit('load-next')" />
        </IconTooltip>
        <IconTooltip :content="allRowsTooltip" placement="top">
          <el-button text :icon="LoadAllRowsIcon" aria-label="获取全部数据"
                     :disabled="!canLoadMore" :loading="loadingMode === 'all'" @click="$emit('load-all')" />
        </IconTooltip>
      </div>
      <button v-if="visibleColumnRemarks" class="selected-column-remarks" type="button"
              aria-label="查看完整字段备注" @dblclick="remarksDialog = true" @keydown="remarksKeydown">
        {{ [selectedColumn?.remarks, columnType].filter(Boolean).join("  ") }}
      </button>
    </div>

    <div class="status-system-zone">
      <button class="system-status-summary" type="button" aria-label="系统状态和通知"
              :aria-expanded="Boolean(notificationDrawerOpen)"
              :class="{ 'is-active': notificationDrawerOpen, 'is-icon-only': !currentSystemItem && unreadCount === 0 }"
              @click="$emit('toggle-notifications')">
        <template v-if="currentSystemItem">
          <component :is="systemActionIcon(currentSystemItem)"
                     class="system-status-icon"
                     :class="[`tone-${currentSystemItem.tone}`, { 'is-loading': currentSystemItem.tone === 'running' }]" />
          <span class="system-status-text">{{ currentSystemItem.message }}</span>
        </template>
        <NotificationIcon class="notification-bell-icon" />
        <span v-if="unreadCount > 0"
              class="notification-badge"
              :class="badgeSeverityClass"
              :aria-label="`${unreadCount} 条未读通知`">{{ badgeText }}</span>
      </button>
    </div>

    <el-dialog :close-icon="CloseIcon" v-model="remarksDialog" title="字段备注" width="min(520px, calc(100vw - 32px))" append-to-body>
      <dl v-if="selectedColumn" class="column-remarks-detail">
        <dt>字段</dt><dd>{{ selectedColumn.label }}</dd>
        <dt>完整路径</dt><dd>{{ columnPath }}</dd>
        <dt>类型</dt><dd>{{ columnType || "—" }}</dd>
        <dt>备注</dt><dd class="full-remarks">{{ selectedColumn.remarks }}</dd>
      </dl>
      <template #footer>
        <el-button @click="remarksDialog = false">关闭</el-button>
        <el-button type="primary" :icon="CopyIcon" @click="copyRemarks">复制备注</el-button>
      </template>
    </el-dialog>
  </el-footer>
</template>

<script setup lang="ts">
import {
  AutoRefreshIcon, CheckIcon, CloseIcon, CopyIcon, LoadAllRowsIcon, LoadNextPageIcon, NotificationIcon,
  StatusErrorIcon, StatusInfoIcon, StatusSuccessIcon, StatusWarningIcon
} from "../icons";
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { ElMessageBox } from "element-plus";
import { Loading } from "@element-plus/icons-vue";
import { writeClipboardText } from "../clipboard";
import { notify, type UnreadNotificationSeverity } from "../notifications";
import IconTooltip from "./IconTooltip.vue";
import type { SelectedResultColumn, StatusBarSystemItem } from "../types";

const props = defineProps<{
  planActive?: boolean;
  executionText: string;
  busy: boolean;
  selectedRowCount: number;
  selectedStatusText?: string;
  resultContentOffset: number;
  selectedColumn?: SelectedResultColumn;
  showSelectedColumnRemarks: boolean;
  systemItems: StatusBarSystemItem[];
  notificationUnreadCount?: number;
  notificationUnreadSeverity?: UnreadNotificationSeverity | null;
  notificationDrawerOpen?: boolean;
  canLoadMore: boolean;
  canAutoRefresh: boolean;
  autoRefreshEnabled: boolean;
  autoRefreshIntervalSeconds: number;
  autoRefreshTooltip: string;
  loadingMode?: "next" | "all";
  nextPageTooltip: string;
  allRowsTooltip: string;
}>();
const emit = defineEmits<{
  "load-next": [];
  "load-all": [];
  "toggle-notifications": [];
  "toggle-auto-refresh": [];
  "update-auto-refresh-interval": [seconds: number];
}>();

const remarksDialog = ref(false);
const autoRefreshMenuVisible = ref(false);
const currentSystemItemIndex = ref(0);
const MIN_EXECUTION_ZONE_WIDTH = 240;
const reducedMotion = window.matchMedia?.("(prefers-reduced-motion: reduce)").matches ?? false;
let rotationTimer: number | undefined;
const AUTO_REFRESH_PRESETS = [5, 10, 30, 60];

const statusBarStyle = computed(() => ({
  "--status-result-offset": `${Math.max(MIN_EXECUTION_ZONE_WIDTH, props.resultContentOffset)}px`
}));
const primaryStatusText = computed(() => props.busy
  ? props.executionText
  : props.selectedStatusText || (props.selectedRowCount > 0 ? `已选中 ${props.selectedRowCount} 行` : props.executionText));
const visibleColumnRemarks = computed(() => props.showSelectedColumnRemarks && Boolean(props.selectedColumn?.remarks));
const columnType = computed(() => {
  const column = props.selectedColumn;
  const name = column?.typeName.trim() || "";
  if (!column || name.includes("(")) return name;
  const type = name.toLowerCase();
  const { precision, scale } = column;
  // JDBC precision is the declared character count for character types.
  if (precision != null && precision > 0) {
    if (/^(?:n?(?:var)?char2?|character(?: varying)?|binary|varbinary|raw)$/.test(type)) {
      return `${type}(${precision})`;
    }
    if (/^(?:number|numeric|decimal|dec)$/.test(type) && scale != null && scale !== -127) {
      return `${type}(${precision},${scale})`;
    }
  }
  return type;
});
const columnPath = computed(() => props.selectedColumn
  ? [props.selectedColumn.catalog, props.selectedColumn.schema, props.selectedColumn.table, props.selectedColumn.name]
    .filter(Boolean).join(".") || props.selectedColumn.name
  : "");
const sortedSystemItems = computed(() => [...props.systemItems].sort((left, right) => {
  const rank = { error: 0, warning: 1, running: 2, neutral: 3, success: 4 };
  return rank[left.tone] - rank[right.tone] || right.updatedAt - left.updatedAt;
}));
const currentSystemItem = computed(() =>
  sortedSystemItems.value[Math.min(currentSystemItemIndex.value, sortedSystemItems.value.length - 1)]);
const unreadCount = computed(() => Math.max(0, props.notificationUnreadCount ?? 0));
const badgeText = computed(() => (unreadCount.value > 99 ? "99+" : String(unreadCount.value)));
const badgeSeverityClass = computed(() => {
  const severity = props.notificationUnreadSeverity ?? "info";
  return `severity-${severity}`;
});

watch([
  () => sortedSystemItems.value.map((item) => `${item.id}:${item.updatedAt}:${item.message}`).join("|"),
  () => props.notificationDrawerOpen
], scheduleRotation, { immediate: true });
watch(visibleColumnRemarks, (visible) => { if (!visible) remarksDialog.value = false; });
onBeforeUnmount(stopRotation);
onMounted(() => window.addEventListener("click", closeAutoRefreshMenu));
onBeforeUnmount(() => window.removeEventListener("click", closeAutoRefreshMenu));

function scheduleRotation(): void {
  stopRotation();
  if (currentSystemItemIndex.value >= sortedSystemItems.value.length) currentSystemItemIndex.value = 0;
  if (reducedMotion || props.notificationDrawerOpen || sortedSystemItems.value.length < 2) return;
  rotationTimer = window.setInterval(() => {
    currentSystemItemIndex.value = (currentSystemItemIndex.value + 1) % sortedSystemItems.value.length;
  }, 3_000);
}

function stopRotation(): void {
  if (rotationTimer !== undefined) window.clearInterval(rotationTimer);
  rotationTimer = undefined;
}

function systemActionIcon(item?: StatusBarSystemItem) {
  if (item?.tone === "error") return StatusErrorIcon;
  if (item?.tone === "warning") return StatusWarningIcon;
  if (item?.tone === "running") return Loading;
  if (item?.tone === "success") return StatusSuccessIcon;
  return StatusInfoIcon;
}

function remarksKeydown(event: KeyboardEvent): void {
  if (event.key !== "Enter" && event.key !== " ") return;
  event.preventDefault();
  remarksDialog.value = true;
}

async function copyRemarks(): Promise<void> {
  if (!props.selectedColumn?.remarks) return;
  try {
    await writeClipboardText(props.selectedColumn.remarks);
    notify.success("已复制字段备注");
  } catch (error) {
    notify.toastError(error instanceof Error ? error.message : "复制失败");
  }
}

function closeAutoRefreshMenu(): void {
  autoRefreshMenuVisible.value = false;
}

function selectAutoRefreshInterval(seconds: number): void {
  closeAutoRefreshMenu();
  emit("update-auto-refresh-interval", seconds);
}

async function openCustomAutoRefreshInterval(): Promise<void> {
  closeAutoRefreshMenu();
  try {
    const response = await ElMessageBox.prompt("请输入 1 到 3600 之间的整数秒数", "自定义定时刷新周期", { closeIcon: CloseIcon,
      inputValue: String(props.autoRefreshIntervalSeconds),
      inputValidator: (value) => {
        const seconds = Number(value);
        return /^\d+$/.test(value) && Number.isInteger(seconds) && seconds >= 1 && seconds <= 3600
          ? true : "刷新周期必须是 1 到 3600 之间的整数";
      },
      confirmButtonText: "保存",
      cancelButtonText: "取消"
    });
    emit("update-auto-refresh-interval", Number(response.value));
  } catch {
    // The prompt was cancelled.
  }
}
</script>

<style scoped>
.status-bar {
  display: grid;
  min-width: 0;
  grid-template-columns: minmax(0, var(--status-result-offset)) minmax(0, 1fr) auto;
  align-items: center;
  padding: 0;
  color: var(--db-text-secondary);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  background: transparent;
}
.status-bar.alignment-pending {
  grid-template-columns: minmax(0, 1fr) 0 auto;
}
.status-bar.alignment-pending .status-result-zone {
  visibility: hidden;
  overflow: hidden;
  padding: 0;
  border-left: 0;
}
.status-execution-zone,
.status-result-zone,
.status-system-zone {
  min-width: 0;
  height: 100%;
  display: flex;
  align-items: center;
}
.status-execution-zone {
  gap: 8px;
  overflow: hidden;
  padding: 0 10px;
}
.status-result-zone {
  gap: 8px;
  padding: 0 8px;
  border-left: 1px solid var(--db-border-soft);
}
.auto-refresh-trigger {
  position: relative;
  display: inline-flex;
}
.is-auto-refresh-enabled {
  color: var(--db-accent);
  background: var(--db-accent-soft);
}
.auto-refresh-menu {
  position: absolute;
  bottom: calc(100% + 6px);
  left: 0;
  z-index: 3000;
  display: flex;
  min-width: 112px;
  padding: 5px;
  flex-direction: column;
  border: 1px solid var(--db-border);
  border-radius: 8px;
  background: var(--db-surface-raised);
  box-shadow: var(--el-box-shadow-light);
}
.auto-refresh-menu button {
  display: grid;
  min-height: 30px;
  padding: 0 10px 0 6px;
  grid-template-columns: 18px 1fr;
  align-items: center;
  border: 0;
  border-radius: 7px;
  color: var(--db-text);
  background: transparent;
  font: inherit;
  text-align: left;
  cursor: pointer;
}
.auto-refresh-menu button:hover,
.auto-refresh-menu button:focus-visible {
  color: var(--db-text);
  background: var(--db-accent-soft);
  outline: none;
}
.auto-refresh-menu .custom-interval {
  margin-top: 4px;
  border-top: 1px solid var(--db-border-soft);
  border-radius: 0 0 7px 7px;
}
.status-system-zone {
  max-width: min(38vw, 480px);
  padding: 0 10px 0 8px;
  border-left: 1px solid var(--db-border-soft);
}
.status-item {
  display: inline-flex;
  min-width: 0;
  flex: none;
  align-items: center;
  gap: 6px;
  white-space: nowrap;
}
.execution-status {
  flex: 1;
  overflow: hidden;
}
.execution-status span {
  overflow: hidden;
  text-overflow: ellipsis;
}
.status-item svg,
.system-status-summary svg {
  width: 12px;
  height: 12px;
  flex: none;
}
.is-loading { animation: rotating 1.4s linear infinite; }
.selected-column-remarks,
.system-status-summary {
  min-width: 0;
  border: 0;
  background: transparent;
  color: inherit;
  font: inherit;
}
.selected-column-remarks {
  flex: 1;
  overflow: hidden;
  padding: 1px 0 1px 8px;
  border-left: 1px solid var(--db-border-soft);
  text-align: left;
  text-overflow: ellipsis;
  white-space: nowrap;
  cursor: default;
}
.selected-column-remarks:focus-visible,
.system-status-summary:focus-visible {
  outline: 1px solid var(--db-accent);
  outline-offset: 2px;
}
.system-status-summary {
  display: inline-flex;
  min-width: 0;
  max-width: 100%;
  height: 20px;
  align-items: center;
  gap: 5px;
  padding: 0 6px;
  border-radius: 5px;
  cursor: pointer;
  transition: background-color 140ms var(--db-ease), color 140ms var(--db-ease);
}
.system-status-summary:hover,
.system-status-summary.is-active {
  background: var(--db-control-bg);
  color: var(--db-text);
}
.system-status-summary.is-icon-only {
  padding: 0 5px;
  gap: 0;
}
.system-status-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.system-status-icon.tone-error { color: var(--db-danger); }
.system-status-icon.tone-warning { color: var(--db-warning); }
.system-status-icon.tone-success { color: var(--db-success); }
.system-status-icon.tone-running { color: var(--db-accent); }
.system-status-icon.tone-neutral { color: var(--db-muted); }
.notification-bell-icon {
  margin-left: 1px;
  color: var(--db-muted);
}
.system-status-summary.is-icon-only .notification-bell-icon {
  margin-left: 0;
}
.system-status-summary:hover .notification-bell-icon,
.system-status-summary.is-active .notification-bell-icon {
  color: var(--db-text-secondary);
}
.notification-badge {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  min-width: 15px;
  height: 14px;
  padding: 0 4px;
  border-radius: 999px;
  color: #ffffff;
  font-size: 9.5px;
  font-weight: 650;
  line-height: 14px;
  font-variant-numeric: tabular-nums;
}
.notification-badge.severity-error {
  background: var(--db-danger-fill);
}
.notification-badge.severity-warning {
  background: var(--db-warning-fill);
  color: var(--db-warning-ink);
}
.notification-badge.severity-info {
  background: var(--db-accent-fill);
}
.status-result-actions {
  height: 18px;
  display: inline-flex;
  flex: none;
  align-items: center;
  gap: 2px;
}
.status-result-actions :deep(.el-button) {
  width: 20px;
  height: 20px;
  min-height: 20px;
  margin: 0;
  padding: 0;
  border-radius: 5px;
}
.status-result-actions :deep(.el-button .el-icon) { width: 12px; height: 12px; }
.result-action-divider {
  width: 1px;
  height: 12px;
  margin: 0 3px;
  background: var(--db-border-soft);
}
.column-remarks-detail {
  display: grid;
  grid-template-columns: 72px minmax(0, 1fr);
  margin: 0;
  gap: 10px 14px;
}
.column-remarks-detail dt { color: var(--db-muted); }
.column-remarks-detail dd { min-width: 0; margin: 0; overflow-wrap: anywhere; }
.column-remarks-detail .full-remarks { max-height: 260px; overflow: auto; white-space: pre-wrap; }
</style>
