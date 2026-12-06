<template>
  <el-drawer v-model="open"
             direction="rtl"
             size="min(380px, 92vw)"
             :show-close="false"
             class="notification-center-drawer"
             modal-class="notification-center-overlay"
             append-to-body>
    <template #header="{ titleId }">
      <div class="notification-drawer__header">
        <div class="notification-drawer__heading">
          <h2 :id="titleId" class="notification-drawer__title">通知</h2>
          <span v-if="activeDrawerNotifications.length > 0" class="notification-drawer__unread-pill is-running">
            {{ activeDrawerNotifications.length }} 项进行中
          </span>
          <span v-else-if="unreadNotificationCount > 0" class="notification-drawer__unread-pill">
            {{ unreadNotificationCount }} 条未读
          </span>
        </div>
        <div class="notification-drawer__controls">
          <el-button text size="small" class="notification-drawer__mark-read"
                     :disabled="unreadNotificationCount === 0"
                     @click="markAllNotificationsRead">
            全部已读
          </el-button>
          <el-button text size="small" class="notification-drawer__clear"
                     :disabled="drawerNotifications.length === 0"
                     @click="clearAllNotifications">
            清空
          </el-button>
          <el-button text circle size="small" :icon="CloseIcon" class="notification-drawer__close"
                     aria-label="关闭通知中心" @click="open = false" />
        </div>
      </div>
    </template>

    <div class="notification-drawer__body" aria-label="所有系统状态和通知">
      <div v-if="activeDrawerNotifications.length === 0 && groupedItems.length === 0" class="notification-drawer__empty">
        <div class="notification-drawer__empty-icon" aria-hidden="true">
          <NotificationIcon />
        </div>
        <p class="notification-drawer__empty-title">暂无通知</p>
        <p class="notification-drawer__empty-desc">状态动态、导出进度与报错都会按时间整理在这里</p>
      </div>

      <section v-if="activeDrawerNotifications.length > 0"
               class="notification-group is-active-group" aria-label="进行中">
        <header class="notification-group__header">
          <span class="notification-group__title">进行中</span>
          <span class="notification-group__count">{{ activeDrawerNotifications.length }}</span>
        </header>
        <div class="notification-group__list">
          <article v-for="item in activeDrawerNotifications"
                   :key="item.id"
                   class="notification-card glass-surface is-pinned-active"
                   :class="[
                     `is-priority-${item.priority}`,
                     `tone-${item.tone}`,
                     { 'is-unread': !item.read, 'is-clickable': Boolean(item.onClick) }
                   ]"
                   :data-notification-id="item.id"
                   :data-priority="item.priority"
                   :data-tone="item.tone"
                   @click="handleCardClick(item)">
            <div class="notification-card__icon" aria-hidden="true">
              <component :is="toneIcon(item.tone)" :class="{ 'is-loading': item.tone === 'running' }" />
            </div>

            <div class="notification-card__main">
              <div class="notification-card__top">
                <div class="notification-card__title-wrap">
                  <strong class="notification-card__title">{{ item.title || defaultTitleForTone(item.tone) }}</strong>
                  <span v-if="item.badge" class="notification-card__badge">{{ item.badge }}</span>
                </div>
                <div class="notification-card__meta">
                  <span v-if="item.elapsedText" class="notification-card__time">{{ item.elapsedText }}</span>
                  <time v-else class="notification-card__time" :datetime="new Date(item.updatedAt).toISOString()">
                    {{ formatNotificationTime(item.updatedAt, nowTick) }}
                  </time>
                  <button v-if="item.dismissible !== false" type="button" class="notification-card__close" aria-label="关闭通知"
                          @click.stop="dismissNotification(item.id)">
                    <CloseIcon />
                  </button>
                </div>
              </div>

              <p class="notification-card__message">{{ item.message }}</p>

              <div v-if="item.progress" class="notification-card__progress">
                <div class="notification-card__progress-track" role="progressbar"
                     :aria-valuenow="item.progress.indeterminate ? undefined : Math.max(0, Math.min(100, item.progress.percent))"
                     aria-valuemin="0" aria-valuemax="100">
                  <div class="notification-card__progress-fill"
                       :class="{ 'is-indeterminate': item.progress.indeterminate }"
                       :style="item.progress.indeterminate ? undefined : { transform: `scaleX(${Math.max(0, Math.min(100, item.progress.percent)) / 100})` }" />
                </div>
                <div v-if="item.progress.metricLeft || item.progress.metricRight" class="notification-card__metrics">
                  <span>{{ item.progress.metricLeft }}</span>
                  <span>{{ item.progress.metricRight }}</span>
                </div>
              </div>

              <div v-if="item.footnote || item.action" class="notification-card__footer">
                <span v-if="item.footnote" class="notification-card__footnote">{{ item.footnote }}</span>
                <button v-if="item.action"
                        type="button"
                        class="notification-card__btn"
                        :class="`is-${item.action.variant || 'default'}`"
                        :disabled="item.action.disabled"
                        @click.stop="handleActionClick(item)">
                  {{ item.action.label }}
                </button>
              </div>
            </div>
          </article>
        </div>
      </section>

      <section v-for="group in groupedItems" :key="group.id"
               class="notification-group" :aria-label="group.label">
        <header class="notification-group__header">
          <span class="notification-group__title">{{ group.label }}</span>
          <span class="notification-group__count">{{ group.items.length }}</span>
        </header>
        <div class="notification-group__list">
          <article v-for="item in group.items"
                   :key="item.id"
                   class="notification-card glass-surface"
                   :class="[
                     `is-priority-${item.priority}`,
                     `tone-${item.tone}`,
                     { 'is-unread': !item.read, 'is-clickable': Boolean(item.onClick) }
                   ]"
                   :data-notification-id="item.id"
                   :data-priority="item.priority"
                   :data-tone="item.tone"
                   @click="handleCardClick(item)">
            <div class="notification-card__icon" aria-hidden="true">
              <component :is="toneIcon(item.tone)" :class="{ 'is-loading': item.tone === 'running' }" />
            </div>

            <div class="notification-card__main">
              <div class="notification-card__top">
                <div class="notification-card__title-wrap">
                  <strong class="notification-card__title">{{ item.title || defaultTitleForTone(item.tone) }}</strong>
                  <span v-if="item.badge" class="notification-card__badge">{{ item.badge }}</span>
                  <span v-if="item.count > 1" class="notification-card__repeat">×{{ item.count }}</span>
                </div>
                <div class="notification-card__meta">
                  <time class="notification-card__time" :datetime="new Date(item.updatedAt).toISOString()">
                    {{ formatNotificationTime(item.updatedAt, nowTick) }}
                  </time>
                  <span v-if="!item.read"
                        class="notification-card__unread-dot"
                        :class="`tone-${item.tone}`"
                        aria-label="未读" />
                  <button v-if="item.dismissible !== false" type="button" class="notification-card__close" aria-label="关闭通知"
                          @click.stop="dismissNotification(item.id)">
                    <CloseIcon />
                  </button>
                </div>
              </div>

              <p class="notification-card__message">{{ item.message }}</p>
              <p v-if="item.detail" class="notification-card__detail">{{ item.detail }}</p>

              <div v-if="item.footnote || item.action" class="notification-card__footer" :class="{ 'is-inline-action': !item.footnote && !item.action?.variant }">
                <span v-if="item.footnote" class="notification-card__footnote">{{ item.footnote }}</span>
                <template v-if="item.action">
                  <button v-if="item.footnote || item.action.variant"
                          type="button"
                          class="notification-card__btn"
                          :class="`is-${item.action.variant || 'default'}`"
                          :disabled="item.action.disabled"
                          @click.stop="handleActionClick(item)">
                    {{ item.action.label }}
                  </button>
                  <el-button v-else link type="primary" size="small" class="notification-card__action"
                             @click.stop="handleActionClick(item)">
                    {{ item.action.label }}
                  </el-button>
                </template>
              </div>
            </div>
          </article>
        </div>
      </section>
    </div>
  </el-drawer>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { ElButton, ElDrawer } from "element-plus";
import { Loading } from "@element-plus/icons-vue";
import {
  CloseIcon, NotificationIcon, StatusErrorIcon, StatusInfoIcon, StatusSuccessIcon, StatusWarningIcon
} from "../icons";
import {
  activeDrawerNotifications,
  clearAllNotifications,
  dismissNotification,
  drawerNotifications,
  formatNotificationTime,
  groupNotificationsByTime,
  historyDrawerNotifications,
  markAllNotificationsRead,
  markNotificationRead,
  removeNotificationById,
  unreadNotificationCount,
  type NotificationRecord,
  type NotificationTone
} from "../notifications";

const props = defineProps<{
  modelValue: boolean;
}>();

const emit = defineEmits<{
  "update:modelValue": [value: boolean];
}>();

const open = computed({
  get: () => props.modelValue,
  set: (value: boolean) => emit("update:modelValue", value)
});

const nowTick = ref(Date.now());
let tickTimer: number | undefined;

function startTimeRefresh(): void {
  stopTimeRefresh();
  nowTick.value = Date.now();
  tickTimer = window.setInterval(() => {
    nowTick.value = Date.now();
  }, 30_000);
}

function stopTimeRefresh(): void {
  if (tickTimer !== undefined) window.clearInterval(tickTimer);
  tickTimer = undefined;
}

watch(open, (visible) => {
  if (visible) startTimeRefresh();
  else stopTimeRefresh();
}, { immediate: true });

onBeforeUnmount(stopTimeRefresh);

const groupedItems = computed(() => groupNotificationsByTime(historyDrawerNotifications.value, nowTick.value));

function toneIcon(tone: NotificationTone) {
  if (tone === "error") return StatusErrorIcon;
  if (tone === "warning") return StatusWarningIcon;
  if (tone === "running") return Loading;
  if (tone === "success") return StatusSuccessIcon;
  return StatusInfoIcon;
}

function defaultTitleForTone(tone: NotificationTone): string {
  if (tone === "error") return "错误";
  if (tone === "warning") return "警告";
  if (tone === "success") return "完成";
  if (tone === "running") return "进行中";
  return "提示";
}

function handleCardClick(item: NotificationRecord): void {
  if (window.getSelection()?.toString()) {
    markNotificationRead(item.id);
    return;
  }
  markNotificationRead(item.id);
  if (!item.onClick) return;
  item.onClick();
  open.value = false;
}

function handleActionClick(item: NotificationRecord): void {
  if (!item.action) return;
  markNotificationRead(item.id);
  const { onClick, closeOnClick, removeOnClick } = item.action;
  onClick();
  if (removeOnClick) removeNotificationById(item.id);
  if (closeOnClick !== false) open.value = false;
}
</script>

<style scoped>
.notification-drawer__header {
  display: flex;
  width: 100%;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.notification-drawer__heading {
  display: inline-flex;
  min-width: 0;
  align-items: center;
  gap: 8px;
}

.notification-drawer__title {
  margin: 0;
  color: var(--db-text);
  font-size: 16px;
  font-weight: 650;
  letter-spacing: -0.015em;
}

.notification-drawer__unread-pill {
  display: inline-flex;
  align-items: center;
  height: 20px;
  padding: 0 8px;
  border-radius: 999px;
  background: var(--db-accent-soft);
  color: var(--db-accent);
  font-size: 11px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.notification-drawer__controls {
  display: inline-flex;
  flex: none;
  align-items: center;
  gap: 2px;
}

.notification-drawer__mark-read,
.notification-drawer__clear {
  min-height: 26px;
  padding: 0 8px;
  font-size: 12px;
  font-weight: 550;
}

.notification-drawer__close {
  width: 28px;
  height: 28px;
  min-height: 28px;
  padding: 0;
  color: var(--db-muted);
}

.notification-drawer__body {
  display: flex;
  min-height: 100%;
  flex-direction: column;
  gap: 16px;
}

.notification-drawer__empty {
  display: flex;
  flex: 1;
  min-height: 260px;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 32px 16px;
  text-align: center;
}

.notification-drawer__empty-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 44px;
  height: 44px;
  border-radius: 14px;
  background: var(--db-control-bg);
  color: var(--db-muted);
}

.notification-drawer__empty-icon svg {
  width: 20px;
  height: 20px;
}

.notification-drawer__empty-title {
  margin: 4px 0 0;
  color: var(--db-text);
  font-size: 13.5px;
  font-weight: 600;
}

.notification-drawer__empty-desc {
  margin: 0;
  color: var(--db-muted);
  font-size: 12px;
  line-height: 1.5;
}

.notification-group {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.notification-group__header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 2px;
}

.notification-group__title {
  color: var(--db-text-secondary);
  font-size: 12px;
  font-weight: 650;
  letter-spacing: -0.01em;
}

.notification-group__count {
  color: var(--db-muted);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
}

.notification-group__list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.notification-card {
  --card-tone: var(--db-accent);
  --card-soft: var(--db-accent-soft);
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 10px 10px 10px 12px;
  border: 1px solid var(--db-border-soft);
  border-radius: 14px;
  box-shadow: var(--db-shadow-sm);
  transition: border-color 140ms var(--db-ease), background-color 140ms var(--db-ease);
}

.notification-card.is-priority-important {
  border-color: color-mix(in srgb, var(--card-tone) 28%, var(--db-border));
}

.notification-card.is-unread {
  background: color-mix(in srgb, var(--card-tone) 4.5%, var(--db-glass));
}

.notification-card.is-clickable {
  cursor: pointer;
}

.notification-card:hover {
  border-color: var(--db-border);
}

.notification-card.tone-success {
  --card-tone: var(--db-success);
  --card-soft: var(--db-success-soft);
}

.notification-card.tone-warning {
  --card-tone: var(--db-warning);
  --card-soft: var(--db-warning-soft);
}

.notification-card.tone-error {
  --card-tone: var(--db-danger);
  --card-soft: var(--db-danger-soft);
}

.notification-card.tone-info,
.notification-card.tone-running {
  --card-tone: var(--db-accent);
  --card-soft: var(--db-accent-soft);
}

.notification-card.tone-neutral {
  --card-tone: var(--db-muted);
  --card-soft: var(--db-control-bg);
}

.notification-card__icon {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  margin-top: 1px;
  border-radius: 7px;
  color: var(--card-tone);
}

.notification-card.is-priority-important .notification-card__icon {
  width: 24px;
  height: 24px;
  margin-top: 0;
  background: var(--card-soft);
}

.notification-card__icon svg {
  width: 15px;
  height: 15px;
}

.notification-card__main {
  display: flex;
  min-width: 0;
  flex: 1;
  flex-direction: column;
  gap: 3px;
}

.notification-card__top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  min-width: 0;
}

.notification-card__title-wrap {
  display: inline-flex;
  min-width: 0;
  align-items: center;
  gap: 6px;
}

.notification-card__title {
  color: var(--db-text);
  font-size: 12.5px;
  font-weight: 600;
  letter-spacing: -0.01em;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.notification-card__repeat {
  display: inline-flex;
  flex: none;
  align-items: center;
  height: 16px;
  padding: 0 5px;
  border-radius: 999px;
  background: var(--db-control-bg);
  color: var(--db-muted);
  font-size: 10.5px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.notification-card__meta {
  display: inline-flex;
  flex: none;
  align-items: center;
  gap: 6px;
}

.notification-card__time {
  color: var(--db-muted);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.notification-card__unread-dot {
  width: 7px;
  height: 7px;
  flex: none;
  border-radius: 50%;
  background: var(--db-accent);
}

.notification-card__unread-dot.tone-error {
  background: var(--db-danger);
}

.notification-card__unread-dot.tone-warning {
  background: var(--db-warning);
}

.notification-card__close {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  padding: 0;
  border: 0;
  border-radius: 999px;
  background: transparent;
  color: var(--db-muted);
  opacity: 0.72;
  cursor: pointer;
  transition: opacity 140ms var(--db-ease), background-color 140ms var(--db-ease), color 140ms var(--db-ease);
}

.notification-card:hover .notification-card__close,
.notification-card__close:focus-visible {
  opacity: 1;
}

.notification-card__close:hover,
.notification-card__close:focus-visible {
  background: var(--db-control-hover);
  color: var(--db-text);
  outline: none;
}

.notification-card__close svg {
  width: 11px;
  height: 11px;
}

.notification-card__message {
  margin: 0;
  color: var(--db-text-secondary);
  font-size: 12px;
  line-height: 1.45;
  overflow-wrap: anywhere;
  user-select: text;
}

.notification-card.is-pinned-active {
  border-color: color-mix(in srgb, var(--card-tone) 36%, var(--db-border));
}

.notification-card__badge {
  display: inline-flex;
  flex: none;
  align-items: center;
  height: 18px;
  padding: 0 6px;
  border-radius: 5px;
  border: 1px solid var(--db-border-soft);
  background: var(--db-control-bg);
  color: var(--db-muted);
  font-size: 10.5px;
  font-weight: 600;
  line-height: 1;
}

.notification-card__detail {
  margin: 1px 0 0;
  color: var(--db-muted);
  font-size: 11.5px;
  line-height: 1.45;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
  user-select: text;
}

.notification-card__progress {
  display: flex;
  flex-direction: column;
  gap: 5px;
  margin-top: 5px;
}

.notification-card__progress-track {
  position: relative;
  height: 5px;
  width: 100%;
  border-radius: 999px;
  background: var(--db-control-bg);
  overflow: hidden;
}

.notification-card__progress-fill {
  height: 100%;
  width: 100%;
  border-radius: 999px;
  background: var(--card-tone);
  transform-origin: left center;
  transition: transform 240ms cubic-bezier(0.23, 1, 0.32, 1);
}

.notification-card__progress-fill.is-indeterminate {
  width: 44%;
  animation: exportIndeterminate 1.35s cubic-bezier(0.45, 0, 0.55, 1) infinite;
}

@keyframes exportIndeterminate {
  0% { transform: translateX(-100%) scaleX(0.35); }
  50% { transform: translateX(40%) scaleX(0.6); }
  100% { transform: translateX(225%) scaleX(0.35); }
}

.notification-card__metrics {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  color: var(--db-muted);
  font-size: 11px;
  font-variant-numeric: tabular-nums;
}

.notification-card__footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 6px;
  padding-top: 6px;
  border-top: 1px solid var(--db-border-soft);
}

.notification-card__footer.is-inline-action {
  margin-top: 2px;
  padding-top: 0;
  border-top: 0;
  justify-content: flex-start;
}

.notification-card__footnote {
  min-width: 0;
  color: var(--db-muted);
  font-size: 11px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.notification-card__btn {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  height: 28px;
  padding: 0 10px;
  border-radius: 8px;
  border: 1px solid var(--db-border);
  background: var(--db-control-bg);
  color: var(--db-text);
  font-size: 12px;
  font-weight: 550;
  cursor: pointer;
  transition: transform 140ms cubic-bezier(0.23, 1, 0.32, 1),
              background-color 140ms ease,
              border-color 140ms ease,
              color 140ms ease;
}

.notification-card__btn:hover:not(:disabled) {
  background: var(--db-control-hover);
  border-color: var(--db-accent);
  color: var(--db-accent);
}

.notification-card__btn:active:not(:disabled) {
  transform: scale(0.97);
}

.notification-card__btn:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.notification-card__btn.is-primary {
  border-color: transparent;
  background: var(--db-accent);
  color: #fff;
}

.notification-card__btn.is-primary:hover:not(:disabled) {
  background: color-mix(in srgb, var(--db-accent) 88%, #000);
  border-color: transparent;
  color: #fff;
}

.notification-card__btn.is-danger:hover:not(:disabled) {
  border-color: var(--db-danger);
  color: var(--db-danger);
}

.notification-card__close:active {
  transform: scale(0.94);
}

.notification-card__actions {
  display: flex;
  align-items: center;
  margin-top: 2px;
}

.notification-card__action {
  height: auto;
  min-height: 26px;
  padding: 0 6px;
  font-size: 12px;
  font-weight: 550;
  transition: transform 140ms cubic-bezier(0.23, 1, 0.32, 1);
}

.notification-card__action:active {
  transform: scale(0.97);
}

.is-loading {
  animation: rotating 0.85s linear infinite;
}

@media (prefers-reduced-motion: reduce) {
  .notification-card__progress-fill.is-indeterminate,
  .is-loading {
    animation: none;
  }
  .notification-card__progress-fill,
  .notification-card__btn,
  .notification-card__action {
    transition-duration: 0.01ms;
  }
}
</style>

<style>
.notification-center-overlay {
  background: rgba(0, 0, 0, 0.08) !important;
}

html[data-theme="dark"] .notification-center-overlay {
  background: rgba(0, 0, 0, 0.22) !important;
}

.notification-center-drawer.el-drawer {
  background: var(--db-glass-solid) !important;
  border-left: 1px solid var(--db-border) !important;
  box-shadow: var(--db-glass-highlight), var(--db-shadow-lg);
}

@supports ((-webkit-backdrop-filter: blur(24px)) or (backdrop-filter: blur(24px))) {
  .notification-center-drawer.el-drawer {
    background: var(--db-glass) !important;
    -webkit-backdrop-filter: saturate(180%) blur(24px);
    backdrop-filter: saturate(180%) blur(24px);
  }
}

@media (prefers-reduced-transparency: reduce) {
  .notification-center-drawer.el-drawer {
    background: var(--db-glass-solid) !important;
    -webkit-backdrop-filter: none !important;
    backdrop-filter: none !important;
  }
}

.notification-center-drawer .el-drawer__header {
  padding: 16px 16px 12px 20px;
  border-bottom: 1px solid var(--db-border-soft);
}

.notification-center-drawer .el-drawer__body {
  padding: 14px 16px 20px;
  overflow: auto;
}
</style>
