<template>
  <el-dialog :close-icon="CloseIcon" :model-value="modelValue" class="result-value-compare-dialog"
             :data-theme="theme" modal-class="result-value-compare-overlay"
             transition="result-compare"
             width="min(1100px, 90vw)" append-to-body destroy-on-close
             @opened="createEditor" @closed="disposeEditor"
             @update:model-value="$emit('update:modelValue', $event)">
    <template #header="{ titleId }">
      <span :id="titleId" class="result-compare-sr-only">数据差异</span>
    </template>
    <div ref="container" class="result-value-diff" />
  </el-dialog>
</template>

<script setup lang="ts">
import {
  CloseIcon
} from "../icons";
import { nextTick, onBeforeUnmount, ref, watch } from "vue";
import * as monaco from "../monaco";
import EditorWorker from "monaco-editor/esm/vs/editor/editor.worker?worker";
import { comparableValue } from "../resultGrid";

const props = defineProps<{
  modelValue: boolean;
  left: string | null;
  right: string | null;
  theme: "dark" | "light";
}>();
defineEmits<{ "update:modelValue": [value: boolean] }>();

const container = ref<HTMLElement>();
let editor: monaco.editor.IStandaloneDiffEditor | undefined;
let originalModel: monaco.editor.ITextModel | undefined;
let modifiedModel: monaco.editor.ITextModel | undefined;
let initialDiffListener: monaco.IDisposable | undefined;
let highlightFrame: number | undefined;
let highlightAnimations: Animation[] = [];

function revealInitialHighlights(): void {
  // Observe only the first diff after opening, never later selection/layout updates.
  initialDiffListener?.dispose();
  initialDiffListener = undefined;
  if (window.matchMedia("(prefers-reduced-motion: reduce)").matches) return;
  // Let Monaco commit its first decoration render before capturing the opening nodes.
  highlightFrame = requestAnimationFrame(() => {
    highlightFrame = requestAnimationFrame(() => {
      highlightFrame = undefined;
      if (!props.modelValue || !container.value) return;
      const highlights = container.value.querySelectorAll<HTMLElement>(
        ".line-insert, .line-delete, .char-insert, .char-delete, .gutter-insert, .gutter-delete"
      );
      // Animate this snapshot once. Recreated Monaco nodes always use their stable style.
      highlightAnimations = Array.from(highlights, node => node.animate(
        [{ opacity: 0 }, { opacity: 1 }],
        { duration: 140, delay: 70, easing: "ease-out", fill: "backwards" }
      ));
    });
  });
}

if (typeof self !== "undefined") {
  (self as typeof self & { MonacoEnvironment?: object }).MonacoEnvironment ??= {
    getWorker: () => new EditorWorker()
  };
}

function createEditor(): void {
  if (!container.value || editor) return;
  editor = monaco.editor.createDiffEditor(container.value, {
    automaticLayout: true,
    readOnly: true,
    originalEditable: false,
    renderSideBySide: true,
    enableSplitViewResizing: true,
    fontFamily: '"SF Mono", Menlo, Consolas, monospace',
    fontSize: 12,
    lineHeight: 20,
    minimap: { enabled: false },
    scrollBeyondLastLine: false,
    renderOverviewRuler: false,
    wordWrap: "on",
    padding: { top: 10, bottom: 10 }
  });
  initialDiffListener = editor.onDidUpdateDiff(revealInitialHighlights);
  updateModels();
}

function updateModels(): void {
  if (!editor) return;
  editor.setModel(null);
  originalModel?.dispose();
  modifiedModel?.dispose();
  originalModel = monaco.editor.createModel(comparableValue(props.left), "plaintext");
  modifiedModel = monaco.editor.createModel(comparableValue(props.right), "plaintext");
  editor.setModel({ original: originalModel, modified: modifiedModel });
}

function disposeEditor(): void {
  initialDiffListener?.dispose();
  initialDiffListener = undefined;
  if (highlightFrame !== undefined) cancelAnimationFrame(highlightFrame);
  highlightFrame = undefined;
  highlightAnimations.forEach(animation => animation.cancel());
  highlightAnimations = [];
  editor?.dispose();
  originalModel?.dispose();
  modifiedModel?.dispose();
  editor = undefined;
  originalModel = undefined;
  modifiedModel = undefined;
}

watch(() => [props.left, props.right], () => {
  if (props.modelValue) void nextTick(updateModels);
});
onBeforeUnmount(disposeEditor);
</script>

<style>
.el-dialog.result-value-compare-dialog {
  padding: 32px 16px 16px;
  border: 1px solid rgba(255, 255, 255, 0.58);
  border-radius: 18px;
  background: var(--db-surface);
  box-shadow: 0 24px 64px rgba(0, 0, 0, 0.14), 0 8px 24px rgba(0, 0, 0, 0.07),
    inset 0 1px 0 rgba(255, 255, 255, 0.34);
  backdrop-filter: blur(18px) saturate(120%);
  -webkit-backdrop-filter: blur(18px) saturate(120%);
}

.result-value-compare-dialog[data-theme="dark"] {
  border-color: rgba(255, 255, 255, 0.12);
  box-shadow: 0 24px 64px rgba(0, 0, 0, 0.3), 0 8px 24px rgba(0, 0, 0, 0.18),
    inset 0 1px 0 rgba(255, 255, 255, 0.06);
}

/* Keep Element Plus focus handling and its native close button, with no header space. */
.result-value-compare-dialog .el-dialog__header {
  height: 0;
  margin: 0;
  padding: 0;
}

.result-compare-sr-only {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  overflow: hidden;
  clip-path: inset(50%);
  white-space: nowrap;
}

.result-value-compare-dialog .el-dialog__headerbtn {
  top: 5px;
  right: 5px;
  z-index: 2;
  width: 26px;
  height: 26px;
  border-radius: 50%;
  background: transparent;
  transition: background-color 120ms ease, transform 120ms ease;
}

.result-value-compare-dialog .el-dialog__headerbtn .el-dialog__close {
  color: var(--db-muted);
  font-size: 14px;
}

.result-value-compare-dialog .el-dialog__headerbtn:hover {
  background: var(--el-fill-color);
  transform: scale(1.04);
}

.result-value-compare-dialog .el-dialog__headerbtn:active { transform: scale(0.94); }
.result-value-compare-dialog .el-dialog__headerbtn:focus-visible {
  outline: 2px solid var(--db-accent);
  outline-offset: 2px;
}

.result-value-compare-dialog .el-dialog__body { padding: 0; }
.result-value-diff {
  width: 100%;
  height: min(68vh, 680px);
  border-radius: 8px;
  overflow: hidden;
}

/* Local color tokens leave the shared Monaco theme and split sash untouched. */
.result-value-diff .monaco-editor,
.result-value-diff .monaco-diff-editor {
  --vscode-diffEditor-insertedLineBackground: rgba(89, 140, 108, 0.07);
  --vscode-diffEditor-removedLineBackground: rgba(178, 111, 111, 0.07);
  --vscode-diffEditor-insertedTextBackground: rgba(89, 140, 108, 0.22);
  --vscode-diffEditor-removedTextBackground: rgba(178, 111, 111, 0.22);
  --vscode-diffEditorGutter-insertedLineBackground: rgba(89, 140, 108, 0.24);
  --vscode-diffEditorGutter-removedLineBackground: rgba(178, 111, 111, 0.24);
}

.result-value-compare-dialog[data-theme="dark"] .monaco-editor,
.result-value-compare-dialog[data-theme="dark"] .monaco-diff-editor {
  --vscode-diffEditor-insertedLineBackground: rgba(133, 178, 149, 0.09);
  --vscode-diffEditor-removedLineBackground: rgba(205, 149, 149, 0.09);
  --vscode-diffEditor-insertedTextBackground: rgba(133, 178, 149, 0.25);
  --vscode-diffEditor-removedTextBackground: rgba(205, 149, 149, 0.25);
  --vscode-diffEditorGutter-insertedLineBackground: rgba(133, 178, 149, 0.28);
  --vscode-diffEditorGutter-removedLineBackground: rgba(205, 149, 149, 0.28);
}

.el-overlay.result-value-compare-overlay {
  background: rgba(16, 20, 28, 0.14);
  backdrop-filter: blur(5px);
  -webkit-backdrop-filter: blur(5px);
}

.result-value-compare-overlay.result-compare-enter-active,
.result-value-compare-overlay.result-compare-leave-active {
  transition: opacity 200ms ease;
}

.result-compare-enter-active .result-value-compare-dialog,
.result-compare-leave-active .result-value-compare-dialog {
  transition: transform 200ms cubic-bezier(0.22, 1, 0.36, 1), opacity 200ms ease;
}

.result-value-compare-overlay.result-compare-leave-active,
.result-compare-leave-active .result-value-compare-dialog { transition-duration: 150ms; }

.result-value-compare-overlay.result-compare-enter-from,
.result-value-compare-overlay.result-compare-leave-to {
  opacity: 0;
}

.result-compare-enter-from .result-value-compare-dialog,
.result-compare-leave-to .result-value-compare-dialog {
  opacity: 0;
  transform: translateY(6px) scale(0.97);
}

@media (prefers-reduced-transparency: reduce) {
  .el-dialog.result-value-compare-dialog {
    background: var(--db-glass-solid);
    backdrop-filter: none;
    -webkit-backdrop-filter: none;
  }
  .el-overlay.result-value-compare-overlay {
    background: var(--el-mask-color);
    backdrop-filter: none;
    -webkit-backdrop-filter: none;
  }
}

@media (prefers-reduced-motion: reduce) {
  .el-overlay.result-value-compare-overlay,
  .result-value-compare-overlay .result-value-compare-dialog,
  .result-value-compare-dialog .el-dialog__headerbtn { transition: none; }
  .result-value-compare-dialog .el-dialog__headerbtn { transform: none; }
}
</style>
