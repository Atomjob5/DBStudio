<template>
  <el-popover :visible="visible" trigger="click" placement="bottom-end" :width="width"
              popper-class="history-filter-popover" @update:visible="$emit('update:visible', $event)">
    <template #reference>
      <span class="history-filter-trigger">
        <el-tooltip :content="summary" :disabled="visible" :show-after="350" :enterable="false" popper-class="history-filter-hint">
          <el-button text circle :icon="icon" :aria-label="label" :aria-expanded="visible"
                     :aria-pressed="active" :class="['history-filter-button', { 'is-active': active }]" />
        </el-tooltip>
      </span>
    </template>
    <section class="history-filter-editor" role="dialog" :aria-label="title" @keydown.capture="keydown">
      <strong>{{ title }}</strong>
      <slot />
      <footer v-if="!hideFooter">
        <el-button size="small" text @click="$emit('update:visible', false)">取消</el-button>
        <el-button size="small" :disabled="clearDisabled" @click="$emit('clear')">清除</el-button>
        <el-button size="small" type="primary" :disabled="applyDisabled" @click="$emit('apply')">应用</el-button>
      </footer>
    </section>
  </el-popover>
</template>

<script setup lang="ts">
import type { Component } from "vue";

withDefaults(defineProps<{
  visible: boolean;
  label: string;
  title: string;
  summary: string;
  active: boolean;
  icon: Component;
  clearDisabled?: boolean;
  applyDisabled?: boolean;
  hideFooter?: boolean;
  width?: number;
}>(), {
  hideFooter: false,
  width: 280
});
const emit = defineEmits<{ "update:visible": [value: boolean]; apply: []; clear: [] }>();
function keydown(event: KeyboardEvent): void {
  if (event.key !== "Escape" && event.key !== "Esc") return;
  event.preventDefault(); event.stopPropagation(); emit("update:visible", false);
}
</script>

<style scoped>
.history-filter-trigger { display: inline-flex; }
.history-filter-button { width: 30px; height: 30px; padding: 0; color: var(--db-muted); }
.history-filter-button.is-active { color: var(--db-accent); background: var(--db-accent-soft); }
.history-filter-editor { display: flex; flex-direction: column; gap: 10px; }
.history-filter-editor > strong { color: var(--db-text); font-size: 13px; font-weight: 650; }
.history-filter-editor footer { display: flex; justify-content: flex-end; gap: 6px; margin-top: 2px; }
.history-filter-editor :deep(.el-select), .history-filter-editor :deep(.el-date-editor.el-input) { width: 100%; }
</style>
<style>
.history-filter-hint { pointer-events: none; max-width: min(360px, calc(100vw - 32px)); overflow-wrap: anywhere; }
.history-filter-popover.el-popper {
  max-width: calc(100vw - 32px);
  border-radius: 12px;
  padding: 14px;
  box-sizing: border-box;
  transform-origin: top right !important;
}
</style>
