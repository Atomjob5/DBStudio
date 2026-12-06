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
        <span v-if="bubblesFor(item.id).length" class="app-toast-card__bubbles" aria-hidden="true">
          <span v-for="bubble in bubblesFor(item.id)"
                :key="bubble.id"
                class="app-toast-card__bubble-track"
                :style="{
                  '--bubble-rise': `${bubble.rise}px`,
                  '--bubble-duration': `${bubble.duration}ms`
                }"
                @animationend.self="removeBubble(item.id, bubble.id)">
            <span class="app-toast-card__bubble"
                  :style="{
                    '--bubble-sway-1': `${bubble.sway1}px`,
                    '--bubble-sway-2': `${bubble.sway2}px`,
                    '--bubble-sway-3': `${bubble.sway3}px`,
                    '--bubble-tilt': `${bubble.tilt}deg`,
                    '--bubble-duration': `${bubble.duration}ms`
                  }">
              +1
            </span>
          </span>
        </span>

        <span class="app-toast-card__icon" aria-hidden="true">
          <component :is="toneIcon(item.tone)" :class="{ 'is-loading': item.tone === 'running' }" />
        </span>

        <div v-if="item.priority === 'transient'" class="app-toast-card__inline">
          <strong v-if="item.title" class="app-toast-card__title">{{ item.title }}</strong>
          <span class="app-toast-card__message">{{ item.message }}</span>
          <span v-if="item.count > 1" class="app-toast-card__sr-only">，已重复 {{ item.count }} 次</span>
          <el-button v-if="item.action" link type="primary" size="small" class="app-toast-card__action"
                     @click.stop="handleActionClick(item)">
            {{ item.action.label }}
          </el-button>
        </div>

        <div v-else class="app-toast-card__body">
          <div v-if="item.title" class="app-toast-card__header">
            <strong class="app-toast-card__title">{{ item.title }}</strong>
          </div>
          <p class="app-toast-card__message">
            {{ item.message }}<span v-if="item.count > 1" class="app-toast-card__sr-only">，已重复 {{ item.count }} 次</span>
          </p>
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
import { onBeforeUnmount, ref, watch } from "vue";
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

interface FloatingBubble {
  id: number;
  rise: number;
  duration: number;
  sway1: number;
  sway2: number;
  sway3: number;
  tilt: number;
}

const BUBBLE_MOTION_PRESETS: ReadonlyArray<Omit<FloatingBubble, "id">> = [
  { rise: 124, duration: 1480, sway1: -9, sway2: 6, sway3: -4, tilt: -5 },
  { rise: 134, duration: 1580, sway1: 8, sway2: -10, sway3: 4, tilt: 5 },
  { rise: 118, duration: 1420, sway1: -12, sway2: 4, sway3: -6, tilt: -6 },
  { rise: 130, duration: 1540, sway1: 6, sway2: -8, sway3: 5, tilt: 4 },
  { rise: 122, duration: 1460, sway1: -7, sway2: 9, sway3: -3, tilt: -4 },
  { rise: 138, duration: 1620, sway1: 9, sway2: -11, sway3: 2, tilt: 5 },
  { rise: 126, duration: 1500, sway1: -11, sway2: 7, sway3: -5, tilt: -5 },
  { rise: 132, duration: 1560, sway1: 7, sway2: -7, sway3: 6, tilt: 4 }
];
const MAX_BUBBLES_PER_TOAST = 8;
const BUBBLE_CLEANUP_BUFFER_MS = 80;

const bubbleMap = ref<Record<string, FloatingBubble[]>>({});
const previousCounts = new Map<string, number>();
const bubbleTimers = new Map<number, ReturnType<typeof globalThis.setTimeout>>();
let bubbleSeq = 0;

function bubblesFor(notificationId: string): FloatingBubble[] {
  return bubbleMap.value[notificationId] ?? [];
}

function clearBubbleTimer(bubbleId: number): void {
  const timer = bubbleTimers.get(bubbleId);
  if (timer !== undefined) {
    globalThis.clearTimeout(timer);
    bubbleTimers.delete(bubbleId);
  }
}

function removeBubble(notificationId: string, bubbleId: number): void {
  clearBubbleTimer(bubbleId);
  const current = bubbleMap.value[notificationId];
  if (!current || current.length === 0) return;
  const next = current.filter((entry) => entry.id !== bubbleId);
  if (next.length === 0) {
    const rest = { ...bubbleMap.value };
    delete rest[notificationId];
    bubbleMap.value = rest;
    return;
  }
  bubbleMap.value = { ...bubbleMap.value, [notificationId]: next };
}

function clearBubblesForToast(notificationId: string): void {
  const current = bubbleMap.value[notificationId];
  if (!current) return;
  for (const entry of current) clearBubbleTimer(entry.id);
  const rest = { ...bubbleMap.value };
  delete rest[notificationId];
  bubbleMap.value = rest;
}

function spawnBubble(notificationId: string): void {
  bubbleSeq += 1;
  const id = bubbleSeq;
  const preset = BUBBLE_MOTION_PRESETS[(id - 1) % BUBBLE_MOTION_PRESETS.length];
  const bubble: FloatingBubble = {
    id,
    ...preset
  };
  const current = bubbleMap.value[notificationId] ?? [];
  const trimmed = current.length >= MAX_BUBBLES_PER_TOAST
    ? current.slice(current.length - MAX_BUBBLES_PER_TOAST + 1)
    : current;
  if (current.length >= MAX_BUBBLES_PER_TOAST) {
    for (const evicted of current.slice(0, current.length - MAX_BUBBLES_PER_TOAST + 1)) {
      clearBubbleTimer(evicted.id);
    }
  }
  bubbleMap.value = { ...bubbleMap.value, [notificationId]: [...trimmed, bubble] };
  const timer = globalThis.setTimeout(
    () => removeBubble(notificationId, id),
    bubble.duration + BUBBLE_CLEANUP_BUFFER_MS
  );
  bubbleTimers.set(id, timer);
}

watch(
  visibleToastNotifications,
  (nextList) => {
    const activeIds = new Set(nextList.map((item) => item.id));
    for (const prevId of [...previousCounts.keys()]) {
      if (!activeIds.has(prevId)) {
        previousCounts.delete(prevId);
        clearBubblesForToast(prevId);
      }
    }
    for (const item of nextList) {
      const prevCount = previousCounts.get(item.id);
      previousCounts.set(item.id, item.count);
      if (prevCount !== undefined && item.count > prevCount) {
        const delta = Math.min(item.count - prevCount, 3);
        for (let i = 0; i < delta; i += 1) {
          spawnBubble(item.id);
        }
      }
    }
  },
  { immediate: true }
);

onBeforeUnmount(() => {
  for (const timer of bubbleTimers.values()) {
    globalThis.clearTimeout(timer);
  }
  bubbleTimers.clear();
});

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
  position: relative;
  overflow: visible;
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

.app-toast-card__bubbles {
  position: absolute;
  right: 10px;
  top: -8px;
  width: 24px;
  height: 24px;
  pointer-events: none;
  z-index: 2;
}

.app-toast-card.is-transient .app-toast-card__bubbles {
  right: 8px;
}

.app-toast-card__bubble-track {
  position: absolute;
  inset: 0;
  will-change: transform, opacity;
  animation: toast-bubble-rise var(--bubble-duration, 1500ms) cubic-bezier(0.22, 0.61, 0.36, 1) forwards;
}

.app-toast-card__bubble {
  position: absolute;
  inset: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 24px;
  height: 24px;
  padding: 0 5px;
  border-radius: 999px;
  border: 1px solid color-mix(in srgb, var(--toast-tone) 24%, var(--db-border));
  background: color-mix(in srgb, var(--db-surface-raised) 88%, var(--toast-soft));
  box-shadow: var(--db-glass-highlight), 0 3px 10px color-mix(in srgb, var(--toast-tone) 14%, rgba(0, 0, 0, 0.08));
  backdrop-filter: blur(10px) saturate(140%);
  -webkit-backdrop-filter: blur(10px) saturate(140%);
  color: var(--toast-tone);
  font-size: 11px;
  font-weight: 650;
  line-height: 1;
  letter-spacing: -0.02em;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
  user-select: none;
  will-change: transform;
  animation: toast-bubble-sway var(--bubble-duration, 1500ms) ease-in-out forwards;
}

.app-toast-card__sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}

@keyframes toast-bubble-rise {
  0% {
    opacity: 0;
    transform: translate3d(0, 8px, 0);
  }
  10% {
    opacity: 1;
  }
  68% {
    opacity: 0.94;
  }
  100% {
    opacity: 0;
    transform: translate3d(0, calc(var(--bubble-rise, 128px) * -1), 0);
  }
}

@keyframes toast-bubble-sway {
  0% {
    transform: translate3d(0, 0, 0) scale(0.88) rotate(0deg);
  }
  12% {
    transform: translate3d(calc(var(--bubble-sway-1, -8px) * 0.35), 0, 0) scale(1.04) rotate(calc(var(--bubble-tilt, -4deg) * 0.5));
  }
  26% {
    transform: translate3d(var(--bubble-sway-1, -8px), 0, 0) scale(1) rotate(var(--bubble-tilt, -4deg));
  }
  62% {
    transform: translate3d(var(--bubble-sway-2, 7px), 0, 0) scale(0.98) rotate(calc(var(--bubble-tilt, -4deg) * -0.7));
  }
  100% {
    transform: translate3d(var(--bubble-sway-3, -4px), 0, 0) scale(0.91) rotate(calc(var(--bubble-tilt, -4deg) * 0.35));
  }
}

@keyframes toast-bubble-fade {
  0% {
    opacity: 0;
  }
  22% {
    opacity: 1;
  }
  72% {
    opacity: 1;
  }
  100% {
    opacity: 0;
  }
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
  .app-toast-card__bubble-track {
    animation: toast-bubble-fade 480ms ease-out forwards;
  }
  .app-toast-card__bubble {
    animation: none;
  }
}
</style>
