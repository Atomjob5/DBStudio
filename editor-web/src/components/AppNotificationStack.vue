<template>
  <aside v-if="!notificationDrawerOpen && visibleToastNotifications.length"
         class="app-notification-stack"
         aria-label="应用通知"
         aria-live="polite">
    <TransitionGroup name="toast-stack" tag="div" class="app-notification-stack__list">
      <article v-for="item in visibleToastNotifications"
               :key="item.id"
               class="app-toast-card glass-surface"
               :class="[`is-${item.priority}`, `tone-${item.tone}`, { 'is-clickable': Boolean(item.onClick) }]"
               :data-notification-id="item.id"
               :data-priority="item.priority"
               :data-tone="item.tone"
               :role="item.tone === 'error' ? 'alert' : 'status'"
               @mouseenter="pauseToastTimer(item.id)"
               @mouseleave="resumeToastTimer(item.id)"
               @focusin="pauseToastTimer(item.id)"
               @focusout="resumeToastTimer(item.id)"
               @click="handleCardClick(item)">
        <span class="app-toast-card__icon" aria-hidden="true">
          <component :is="toneIcon(item.tone)" :class="{ 'is-loading': item.tone === 'running' }" />
        </span>

        <div v-if="item.priority === 'transient'" class="app-toast-card__inline">
          <strong v-if="item.title" class="app-toast-card__title">{{ item.title }}</strong>
          <span class="app-toast-card__message">{{ item.message }}</span>
          <span v-if="item.count > 1" class="app-toast-card__count">×{{ item.count }}</span>
          <el-button v-if="item.action" link type="primary" size="small" class="app-toast-card__action"
                     @click.stop="handleActionClick(item)">
            {{ item.action.label }}
          </el-button>
        </div>

        <div v-else class="app-toast-card__body">
          <div v-if="item.title || item.count > 1" class="app-toast-card__header">
            <strong v-if="item.title" class="app-toast-card__title">{{ item.title }}</strong>
            <span v-if="item.count > 1" class="app-toast-card__count">×{{ item.count }}</span>
          </div>
          <p class="app-toast-card__message">{{ item.message }}</p>
          <div v-if="item.action" class="app-toast-card__actions">
            <el-button link type="primary" size="small" class="app-toast-card__action"
                       @click.stop="handleActionClick(item)">
              {{ item.action.label }}
            </el-button>
          </div>
        </div>

        <button type="button" class="app-toast-card__close" aria-label="关闭通知"
                @click.stop="dismissNotificationToast(item.id)">
          <CloseIcon />
        </button>
      </article>
    </TransitionGroup>
  </aside>
</template>

<script setup lang="ts">
import { ElButton } from "element-plus";
import { Loading } from "@element-plus/icons-vue";
import {
  CloseIcon, StatusErrorIcon, StatusInfoIcon, StatusSuccessIcon, StatusWarningIcon
} from "../icons";
import {
  dismissNotificationToast,
  markNotificationRead,
  notificationDrawerOpen,
  pauseToastTimer,
  removeNotificationById,
  resumeToastTimer,
  visibleToastNotifications,
  type NotificationRecord,
  type NotificationTone
} from "../notifications";

function toneIcon(tone: NotificationTone) {
  if (tone === "error") return StatusErrorIcon;
  if (tone === "warning") return StatusWarningIcon;
  if (tone === "running") return Loading;
  if (tone === "success") return StatusSuccessIcon;
  return StatusInfoIcon;
}

function handleCardClick(item: NotificationRecord): void {
  if (!item.onClick) return;
  if (window.getSelection()?.toString()) return;
  markNotificationRead(item.id);
  item.onClick();
  if (visibleToastNotifications.value.some((entry) => entry.id === item.id)) {
    dismissNotificationToast(item.id);
  }
}

function handleActionClick(item: NotificationRecord): void {
  if (!item.action) return;
  markNotificationRead(item.id);
  const { onClick, closeOnClick, removeOnClick } = item.action;
  onClick();
  if (removeOnClick) {
    removeNotificationById(item.id);
    return;
  }
  if (closeOnClick !== false && visibleToastNotifications.value.some((entry) => entry.id === item.id)) {
    dismissNotificationToast(item.id);
  }
}
</script>

<style scoped>
.app-notification-stack {
  position: fixed;
  right: 12px;
  bottom: 32px;
  z-index: 3500;
  pointer-events: none;
  max-width: calc(100vw - 24px);
}

.app-notification-stack__list {
  display: flex;
  flex-direction: column-reverse;
  align-items: flex-end;
  gap: 8px;
}

.app-toast-card {
  --toast-tone: var(--db-accent);
  --toast-soft: var(--db-accent-soft);
  pointer-events: auto;
  display: flex;
  align-items: flex-start;
  gap: 9px;
  max-width: min(360px, calc(100vw - 24px));
  padding: 10px 10px 10px 12px;
  border: 1px solid var(--db-border);
  border-radius: 14px;
  box-shadow: var(--db-glass-highlight), var(--db-shadow-md);
  color: var(--db-text);
  font-size: 12.5px;
  line-height: 1.42;
}

.app-toast-card.is-transient {
  align-items: center;
  gap: 8px;
  width: fit-content;
  min-width: 140px;
  padding: 7px 8px 7px 11px;
  border-radius: 12px;
}

.app-toast-card.is-normal,
.app-toast-card.is-important {
  width: min(352px, calc(100vw - 24px));
}

.app-toast-card.is-important {
  border-color: color-mix(in srgb, var(--toast-tone) 32%, var(--db-border));
}

.app-toast-card.is-clickable {
  cursor: pointer;
}

.app-toast-card.is-clickable:hover {
  border-color: color-mix(in srgb, var(--toast-tone) 46%, var(--db-border));
}

.app-toast-card.tone-success {
  --toast-tone: var(--db-success);
  --toast-soft: var(--db-success-soft);
}

.app-toast-card.tone-warning {
  --toast-tone: var(--db-warning);
  --toast-soft: var(--db-warning-soft);
}

.app-toast-card.tone-error {
  --toast-tone: var(--db-danger);
  --toast-soft: var(--db-danger-soft);
}

.app-toast-card.tone-info,
.app-toast-card.tone-running {
  --toast-tone: var(--db-accent);
  --toast-soft: var(--db-accent-soft);
}

.app-toast-card.tone-neutral {
  --toast-tone: var(--db-muted);
  --toast-soft: var(--db-control-bg);
}

.app-toast-card__icon {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  margin-top: 1px;
  border-radius: 7px;
  color: var(--toast-tone);
}

.app-toast-card.is-important .app-toast-card__icon {
  width: 24px;
  height: 24px;
  margin-top: 0;
  background: var(--toast-soft);
}

.app-toast-card.is-transient .app-toast-card__icon {
  width: 16px;
  height: 16px;
  margin-top: 0;
}

.app-toast-card__icon svg {
  width: 15px;
  height: 15px;
}

.app-toast-card__inline {
  display: inline-flex;
  min-width: 0;
  flex: 1;
  align-items: center;
  gap: 6px;
}

.app-toast-card__inline .app-toast-card__message {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.app-toast-card__body {
  display: flex;
  min-width: 0;
  flex: 1;
  flex-direction: column;
  gap: 3px;
}

.app-toast-card__header {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.app-toast-card__title {
  color: var(--db-text);
  font-size: 12.5px;
  font-weight: 600;
  letter-spacing: -0.01em;
  overflow-wrap: anywhere;
}

.app-toast-card__message {
  margin: 0;
  color: var(--db-text-secondary);
  font-size: 12px;
  line-height: 1.45;
  overflow-wrap: anywhere;
  user-select: text;
}

.app-toast-card.is-transient .app-toast-card__message {
  color: var(--db-text);
  font-size: 12.5px;
  font-weight: 500;
}

.app-toast-card__count {
  display: inline-flex;
  flex: none;
  align-items: center;
  padding: 0 6px;
  height: 17px;
  border-radius: 999px;
  background: var(--db-control-bg);
  color: var(--db-muted);
  font-size: 10.5px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.app-toast-card__actions {
  display: flex;
  align-items: center;
  margin-top: 2px;
}

.app-toast-card__action {
  height: auto;
  min-height: 26px;
  padding: 0 6px;
  font-size: 12px;
  font-weight: 550;
  transition: transform 140ms cubic-bezier(0.23, 1, 0.32, 1);
}

.app-toast-card__action:active {
  transform: scale(0.97);
}

.app-toast-card__close {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  padding: 0;
  border: 0;
  border-radius: 999px;
  background: transparent;
  color: var(--db-muted);
  cursor: pointer;
  transition: transform 140ms cubic-bezier(0.23, 1, 0.32, 1), background-color 140ms var(--db-ease), color 140ms var(--db-ease);
}

.app-toast-card__close:active {
  transform: scale(0.94);
}

.app-toast-card__close:hover,
.app-toast-card__close:focus-visible {
  background: var(--db-control-hover);
  color: var(--db-text);
  outline: none;
}

.app-toast-card__close svg {
  width: 12px;
  height: 12px;
}

.is-loading {
  animation: rotating 0.85s linear infinite;
}

.toast-stack-enter-active {
  transition: opacity 220ms cubic-bezier(0.23, 1, 0.32, 1),
              transform 240ms cubic-bezier(0.23, 1, 0.32, 1);
}

.toast-stack-leave-active {
  pointer-events: none;
  transition: opacity 160ms cubic-bezier(0.23, 1, 0.32, 1),
              transform 180ms cubic-bezier(0.23, 1, 0.32, 1);
}

.toast-stack-move {
  transition: transform 220ms cubic-bezier(0.23, 1, 0.32, 1);
}

.toast-stack-enter-from {
  opacity: 0;
  transform: translate3d(14px, 6px, 0) scale(0.96);
}

.toast-stack-leave-to {
  opacity: 0;
  transform: translate3d(18px, 0, 0) scale(0.97);
}

@media (prefers-reduced-motion: reduce) {
  .toast-stack-enter-active,
  .toast-stack-leave-active,
  .toast-stack-move {
    transition: opacity 100ms linear;
  }
  .toast-stack-enter-from,
  .toast-stack-leave-to {
    transform: none;
  }
}
</style>
