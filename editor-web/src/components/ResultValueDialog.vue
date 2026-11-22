<template>
  <el-dialog :close-icon="CloseIcon" :model-value="modelValue" class="result-value-dialog" width="min(760px, 86vw)"
             append-to-body destroy-on-close :show-close="true" aria-label="查看字段值"
             @update:model-value="$emit('update:modelValue', $event)">
    <el-tabs v-if="value !== null" v-model="activeView" class="result-value-tabs">
      <el-tab-pane label="文本" name="text">
        <pre class="result-value-content">{{ displayValue }}</pre>
      </el-tab-pane>
      <el-tab-pane label="老年模式" name="reading" lazy>
        <div v-if="activeView === 'reading'">
          <div class="result-value-reading-tools" role="group" aria-label="阅读字号">
            <el-button aria-label="缩小字号" :disabled="readingFontSize <= MIN_SENIOR_MODE_FONT_SIZE" @click="readingFontSize -= SENIOR_MODE_FONT_SIZE_STEP">A−</el-button>
            <output aria-live="polite" aria-label="当前字号">{{ readingFontSize }}px</output>
            <el-button aria-label="放大字号" :disabled="readingFontSize >= MAX_SENIOR_MODE_FONT_SIZE" @click="readingFontSize += SENIOR_MODE_FONT_SIZE_STEP">A+</el-button>
          </div>
          <pre class="result-value-content result-value-reading" :style="{ fontSize: `${readingFontSize}px` }"><template v-for="(part, index) in readingParts" :key="index"><span v-if="part.group" class="result-value-reading-group" :class="{ 'result-value-reading-group--continued': part.continued }">{{ part.text }}</span><template v-else>{{ part.text }}</template></template></pre>
        </div>
      </el-tab-pane>
      <el-tab-pane v-if="formattedJson !== undefined" label="JSON" name="json">
        <pre class="result-value-content result-value-json">{{ formattedJson }}</pre>
      </el-tab-pane>
    </el-tabs>
    <pre v-else class="result-value-content">{{ displayValue }}</pre>
  </el-dialog>
</template>

<script setup lang="ts">
import {
  CloseIcon
} from "../icons";
import { computed, ref, watch } from "vue";
import { formatJsonValue } from "../resultGrid";
import { DEFAULT_SENIOR_MODE_FONT_SIZE, MAX_SENIOR_MODE_FONT_SIZE, MIN_SENIOR_MODE_FONT_SIZE,
  normalizeSeniorModeFontSize, SENIOR_MODE_FONT_SIZE_STEP } from "../seniorModeFontSize";

const props = withDefaults(defineProps<{ modelValue: boolean; value: string | null; defaultFontSize?: number }>(), {
  defaultFontSize: DEFAULT_SENIOR_MODE_FONT_SIZE
});
defineEmits<{ "update:modelValue": [value: boolean] }>();

const activeView = ref<"text" | "reading" | "json">("text");
const readingFontSize = ref(normalizeSeniorModeFontSize(props.defaultFontSize));
const displayValue = computed(() => props.value === null ? "NULL" : props.value);
const formattedJson = computed(() => formatJsonValue(props.value));
const readingParts = computed(() => {
  const parts: Array<{ text: string; group: boolean; continued: boolean }> = [];
  if (!props.modelValue || activeView.value !== "reading" || props.value === null) return parts;
  for (const match of props.value.matchAll(/([A-Za-z0-9]+)|([^A-Za-z0-9]+)/g)) {
    if (match[1] === undefined) {
      parts.push({ text: match[0], group: false, continued: false });
      continue;
    }
    for (let offset = 0; offset < match[0].length; offset += 6) {
      parts.push({ text: match[0].slice(offset, offset + 6), group: true, continued: offset > 0 });
    }
  }
  return parts;
});

watch(() => props.modelValue, (visible) => {
  if (visible) {
    activeView.value = "text";
    readingFontSize.value = normalizeSeniorModeFontSize(props.defaultFontSize);
  }
});
watch(() => props.value, () => {
  activeView.value = "text";
});
</script>

<style>
.result-value-dialog .el-dialog__header {
  height: 38px;
  padding: 0;
  border-bottom: 1px solid var(--db-border-soft);
}
.result-value-dialog .el-dialog__headerbtn { top: 16px; right: 16px; width: 38px; height: 38px; }
.result-value-dialog .el-dialog__body { padding: 0; }
.result-value-tabs .el-tabs__header {
  position: absolute;
  top: 16px;
  left: 16px;
  right: 54px;
  height: 38px;
  margin: 0;
  padding: 0 16px;
}
.result-value-tabs .el-tabs__item { height: 38px; font-size: 12px; }
.result-value-tabs .el-tabs__nav-wrap::after { display: none; }
.result-value-tabs .el-tabs__content { overflow: visible; }
.result-value-content {
  box-sizing: border-box;
  min-height: 180px;
  max-height: min(66vh, 620px);
  margin: 0;
  padding: 18px 20px;
  overflow: auto;
  color: var(--db-text);
  font: 12px/1.65 "SF Mono", Menlo, Consolas, monospace;
  overflow-wrap: anywhere;
  white-space: pre-wrap;
  user-select: text;
}
.result-value-json { white-space: pre; }
.result-value-reading-tools {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
  padding: 10px 20px 0;
  color: var(--db-text);
}
.result-value-reading-tools .el-button {
  min-width: 36px;
  height: 28px;
  margin: 0;
  padding: 0 8px;
}
.result-value-reading-tools output { min-width: 36px; text-align: center; font-size: 12px; }
.result-value-reading-tools .el-button:focus-visible { outline: 2px solid var(--db-accent); outline-offset: 2px; }
.result-value-reading { line-height: 1.8; letter-spacing: 0.12em; }
.result-value-reading-group {
  display: inline-block;
  white-space: pre;
  overflow-wrap: normal;
}
/* Visual spacing only: selection and clipboard text retain the original characters. */
.result-value-reading-group--continued { margin-inline-start: 0.75em; }
</style>
