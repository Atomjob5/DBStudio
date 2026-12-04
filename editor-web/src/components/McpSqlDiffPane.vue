<template>
  <div
    class="mcp-diff-pane"
    :data-theme="theme"
    tabindex="-1"
    data-testid="mcp-sql-diff-pane"
    @keydown.esc.stop="$emit('close')"
  >
    <div class="mcp-diff-toolbar">
      <div class="mcp-diff-toolbar-leading">
        <button
          type="button"
          class="mcp-diff-source-link"
          data-testid="mcp-diff-goto-source"
          :title="`跳转到原标签「${diff.sourceTitle}」`"
          @click="$emit('gotoSource')"
        >
          {{ diff.sourceTitle }}
        </button>
        <span class="mcp-diff-origin-label">{{ userEdited ? "AI / MCP 修改 · 已手动微调" : "AI / MCP 修改" }}</span>
        <span
          class="mcp-diff-delta"
          :aria-label="`新增 ${lineDelta.added} 行，删除 ${lineDelta.removed} 行`"
        >
          <span class="mcp-diff-delta-add">+{{ lineDelta.added }}</span>
          <span class="mcp-diff-delta-sep">/</span>
          <span class="mcp-diff-delta-del">-{{ lineDelta.removed }}</span>
        </span>
      </div>

      <div class="mcp-diff-toolbar-trailing">
        <div class="mcp-diff-view-controls">
          <div class="mcp-diff-segmented" role="group" aria-label="对比视图模式">
            <button
              type="button"
              class="mcp-diff-seg-btn"
              :class="{ 'is-active': sideBySide }"
              :aria-pressed="sideBySide"
              data-testid="mcp-diff-mode-side"
              @click="sideBySide = true"
            >
              左右
            </button>
            <button
              type="button"
              class="mcp-diff-seg-btn"
              :class="{ 'is-active': !sideBySide }"
              :aria-pressed="!sideBySide"
              data-testid="mcp-diff-mode-inline"
              @click="sideBySide = false"
            >
              行内
            </button>
          </div>

          <button
            type="button"
            class="mcp-diff-btn mcp-diff-lock-btn"
            :class="{ 'is-unlocked': editable }"
            :aria-pressed="editable"
            :aria-label="editable ? '锁定对比视图为只读' : '解锁对比视图以直接修改右侧 SQL'"
            :title="editable ? '点击重新锁定为只读对比' : '解锁后可直接修改右侧 SQL，并实时同步原标签'"
            data-testid="mcp-diff-toggle-lock"
            @click="editable = !editable"
          >
            <svg
              v-if="editable"
              class="mcp-diff-btn-icon"
              viewBox="0 0 16 16"
              fill="none"
              stroke="currentColor"
              stroke-width="1.5"
              stroke-linecap="round"
              stroke-linejoin="round"
              aria-hidden="true"
            >
              <rect x="3.5" y="7.25" width="9" height="6.25" rx="1.5" />
              <path d="M5.5 7.25V5a2.5 2.5 0 0 1 4.7-1.2" />
            </svg>
            <svg
              v-else
              class="mcp-diff-btn-icon"
              viewBox="0 0 16 16"
              fill="none"
              stroke="currentColor"
              stroke-width="1.5"
              stroke-linecap="round"
              stroke-linejoin="round"
              aria-hidden="true"
            >
              <rect x="3.5" y="7.25" width="9" height="6.25" rx="1.5" />
              <path d="M5.5 7.25V5.25a2.5 2.5 0 0 1 5 0v2" />
            </svg>
            <span>{{ editable ? "编辑中" : "只读" }}</span>
          </button>
        </div>

        <div class="mcp-diff-actions">
          <button
            type="button"
            class="mcp-diff-btn mcp-diff-btn-normal"
            data-testid="mcp-diff-revert"
            title="恢复为 MCP 修改前的原稿（⌘Z）"
            @click="$emit('revert')"
          >
            <svg class="mcp-diff-btn-icon" viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M5.5 4.5 2.5 7.5l3 3" />
              <path d="M3 7.5h6.5a3.5 3.5 0 1 1 0 7H8" />
            </svg>
            <span>恢复原稿</span>
          </button>
          <button
            type="button"
            class="mcp-diff-btn mcp-diff-btn-primary"
            data-testid="mcp-diff-accept"
            @click="$emit('accept')"
          >
            保留修改
          </button>
        </div>
      </div>
    </div>

    <div v-if="sideBySide" class="mcp-diff-subheaders is-side">
      <div class="mcp-diff-subheader">{{ editable ? "原稿（只读基线）" : "原稿" }}</div>
      <div class="mcp-diff-subheader" :class="{ 'is-editable': editable }">
        {{ editable ? "MCP 修改后（可编辑 · 实时同步原标签）" : "MCP 修改后（只读）" }}
      </div>
    </div>
    <div v-else class="mcp-diff-subheaders">
      <div class="mcp-diff-subheader" :class="{ 'is-editable': editable }">
        {{ editable ? "行内对比 · 原稿 → MCP 修改后（可编辑 · 实时同步原标签）" : "行内对比 · 原稿 → MCP 修改后（只读）" }}
      </div>
    </div>

    <div ref="container" class="mcp-diff-editor-host" :class="{ 'is-editable': editable }" />
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import * as monaco from "../monaco";
import EditorWorker from "monaco-editor/esm/vs/editor/editor.worker?worker";
import type { McpSqlDiffState } from "../types";

const props = defineProps<{
  diff: McpSqlDiffState;
  theme: "dark" | "light";
}>();

const emit = defineEmits<{
  gotoSource: [];
  revert: [];
  accept: [];
  close: [];
  "update:modifiedSql": [value: string];
}>();

const container = ref<HTMLElement>();
const sideBySide = ref(true);
const editable = ref(false);
const userEdited = ref(false);

let editor: monaco.editor.IStandaloneDiffEditor | undefined;
let originalModel: monaco.editor.ITextModel | undefined;
let modifiedModel: monaco.editor.ITextModel | undefined;
let modifiedContentSub: monaco.IDisposable | undefined;
let syncingModels = false;

if (typeof self !== "undefined") {
  (self as typeof self & { MonacoEnvironment?: object }).MonacoEnvironment ??= {
    getWorker: () => new EditorWorker()
  };
}

const lineDelta = computed(() => {
  const before = props.diff.originalSql.split(/\r?\n/);
  const after = props.diff.modifiedSql.split(/\r?\n/);
  const beforeCounts = new Map<string, number>();
  for (const line of before) {
    beforeCounts.set(line, (beforeCounts.get(line) ?? 0) + 1);
  }
  let matched = 0;
  for (const line of after) {
    const remaining = beforeCounts.get(line) ?? 0;
    if (remaining > 0) {
      beforeCounts.set(line, remaining - 1);
      matched++;
    }
  }
  return {
    added: Math.max(0, after.length - matched),
    removed: Math.max(0, before.length - matched)
  };
});

function createEditor(): void {
  if (!container.value || editor) return;
  editor = monaco.editor.createDiffEditor(container.value, {
    automaticLayout: true,
    readOnly: !editable.value,
    originalEditable: false,
    renderSideBySide: sideBySide.value,
    enableSplitViewResizing: true,
    fontFamily: 'var(--db-editor-font-family, "SF Mono", Menlo, Consolas, monospace)',
    fontSize: 12.5,
    lineHeight: 20,
    minimap: { enabled: false },
    scrollBeyondLastLine: false,
    renderOverviewRuler: false,
    wordWrap: "on",
    padding: { top: 8, bottom: 8 }
  });
  updateModels();
}

function updateModels(): void {
  if (!editor) return;
  if (
    originalModel &&
    modifiedModel &&
    originalModel.getValue() === props.diff.originalSql &&
    modifiedModel.getValue() === props.diff.modifiedSql
  ) {
    return;
  }
  syncingModels = true;
  try {
    modifiedContentSub?.dispose();
    modifiedContentSub = undefined;
    editor.setModel(null);
    originalModel?.dispose();
    modifiedModel?.dispose();
    originalModel = monaco.editor.createModel(props.diff.originalSql, "sql");
    modifiedModel = monaco.editor.createModel(props.diff.modifiedSql, "sql");
    editor.setModel({ original: originalModel, modified: modifiedModel });
    if (typeof modifiedModel.onDidChangeContent === "function") {
      modifiedContentSub = modifiedModel.onDidChangeContent(() => {
        if (syncingModels || !modifiedModel) return;
        const nextSql = modifiedModel.getValue();
        userEdited.value = true;
        emit("update:modifiedSql", nextSql);
      });
    }
  } finally {
    syncingModels = false;
  }
}

function disposeEditor(): void {
  modifiedContentSub?.dispose();
  modifiedContentSub = undefined;
  editor?.setModel(null);
  originalModel?.dispose();
  modifiedModel?.dispose();
  editor?.dispose();
  originalModel = undefined;
  modifiedModel = undefined;
  editor = undefined;
}

watch(sideBySide, (value) => {
  editor?.updateOptions({ renderSideBySide: value });
});

watch(editable, (value) => {
  editor?.updateOptions({ readOnly: !value, originalEditable: false });
  if (value && typeof editor?.getModifiedEditor === "function") {
    editor.getModifiedEditor()?.focus();
  }
});

watch(
  () => [props.diff.originalSql, props.diff.modifiedSql],
  ([nextOrig, nextMod]) => {
    const externalChange =
      originalModel?.getValue() !== nextOrig || modifiedModel?.getValue() !== nextMod;
    if (externalChange) {
      userEdited.value = false;
      updateModels();
    }
  }
);

onMounted(() => {
  createEditor();
});

onBeforeUnmount(() => {
  disposeEditor();
});
</script>

<style scoped>
.mcp-diff-pane {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
  background: var(--db-surface, var(--db-bg));
  color: var(--db-text);
  outline: none;
}

.mcp-diff-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 6px 12px;
  background: var(--db-content);
  border-bottom: 1px solid var(--db-border-soft);
}

.mcp-diff-toolbar-leading {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.mcp-diff-source-link {
  border: none;
  background: transparent;
  padding: 2px 4px;
  border-radius: 4px;
  font-family: var(--db-editor-font-family, "SF Mono", Menlo, Consolas, monospace);
  font-size: 12.5px;
  font-weight: 600;
  color: var(--db-text);
  cursor: pointer;
}

.mcp-diff-source-link:hover {
  text-decoration: underline;
}

.mcp-diff-origin-label {
  font-size: 12px;
  color: var(--db-muted);
}

.mcp-diff-delta {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 2px 7px;
  border-radius: 5px;
  border: 1px solid var(--db-border-soft);
  background: var(--db-surface, var(--db-bg));
  font-family: var(--db-editor-font-family, "SF Mono", Menlo, Consolas, monospace);
  font-size: 11.5px;
  font-variant-numeric: tabular-nums;
}

.mcp-diff-delta-add {
  color: var(--db-success, #16a34a);
  font-weight: 600;
}

.mcp-diff-delta-del {
  color: var(--db-danger, #dc2626);
  font-weight: 600;
}

.mcp-diff-delta-sep {
  color: var(--db-muted);
}

.mcp-diff-toolbar-trailing {
  display: flex;
  align-items: center;
  gap: 12px;
}

.mcp-diff-view-controls {
  display: flex;
  align-items: center;
  gap: 8px;
}

.mcp-diff-lock-btn {
  border: 1px solid var(--db-border);
  background: var(--db-surface, var(--db-bg));
  color: var(--db-muted);
  font-weight: 500;
}

.mcp-diff-lock-btn:hover {
  color: var(--db-text);
  background: var(--db-hover, var(--db-content));
}

.mcp-diff-lock-btn.is-unlocked {
  border-color: color-mix(in srgb, var(--db-accent) 55%, var(--db-border));
  background: color-mix(in srgb, var(--db-accent) 14%, transparent);
  color: var(--db-accent);
  font-weight: 600;
}

.mcp-diff-segmented {
  display: inline-flex;
  align-items: center;
  height: 28px;
  padding: 2px;
  border-radius: 6px;
  border: 1px solid var(--db-border-soft);
  background: var(--db-surface, var(--db-bg));
}

.mcp-diff-seg-btn {
  height: 22px;
  padding: 0 10px;
  border: none;
  border-radius: 4px;
  background: transparent;
  color: var(--db-muted);
  font-size: 12px;
  cursor: pointer;
}

.mcp-diff-seg-btn:hover {
  color: var(--db-text);
}

.mcp-diff-seg-btn.is-active {
  background: var(--db-content);
  color: var(--db-text);
  font-weight: 550;
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.08);
}

.mcp-diff-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.mcp-diff-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  height: 28px;
  padding: 0 11px;
  border-radius: 6px;
  font-size: 12px;
  font-weight: 550;
  cursor: pointer;
  transition: opacity 0.14s ease, background-color 0.14s ease;
}

.mcp-diff-btn-normal {
  border: 1px solid var(--db-border);
  background: var(--db-surface, var(--db-bg));
  color: var(--db-text);
}

.mcp-diff-btn-normal:hover {
  background: var(--db-hover, var(--db-content));
}

.mcp-diff-btn-primary {
  border: 1px solid transparent;
  background: var(--db-accent);
  color: #fff;
}

.mcp-diff-btn-primary:hover {
  opacity: 0.9;
}

.mcp-diff-btn-icon {
  width: 14px;
  height: 14px;
  flex-shrink: 0;
}

.mcp-diff-btn:focus-visible,
.mcp-diff-seg-btn:focus-visible,
.mcp-diff-source-link:focus-visible {
  outline: 2px solid var(--db-accent);
  outline-offset: 1px;
}

.mcp-diff-subheaders {
  display: grid;
  grid-template-columns: 1fr;
  background: var(--db-sidebar, var(--db-content));
  border-bottom: 1px solid var(--db-border-soft);
}

.mcp-diff-subheaders.is-side {
  grid-template-columns: 1fr 1fr;
}

.mcp-diff-subheaders.is-side .mcp-diff-subheader:first-child {
  border-right: 1px solid var(--db-border-soft);
}

.mcp-diff-subheader {
  padding: 4px 12px;
  font-size: 11.5px;
  color: var(--db-muted);
}

.mcp-diff-subheader.is-editable {
  color: var(--db-accent);
  font-weight: 550;
}

.mcp-diff-editor-host {
  flex: 1;
  min-height: 0;
  width: 100%;
}

.mcp-diff-editor-host.is-editable :deep(.editor.modified) {
  box-shadow: inset 2px 0 0 color-mix(in srgb, var(--db-accent) 60%, transparent);
}

.mcp-diff-pane[data-theme="light"] {
  --vscode-diffEditor-insertedLineBackground: rgba(46, 160, 67, 0.10);
  --vscode-diffEditor-removedLineBackground: rgba(248, 81, 73, 0.10);
  --vscode-diffEditor-insertedTextBackground: rgba(46, 160, 67, 0.22);
  --vscode-diffEditor-removedTextBackground: rgba(248, 81, 73, 0.22);
  --vscode-diffEditorGutter-insertedLineBackground: rgba(46, 160, 67, 0.24);
  --vscode-diffEditorGutter-removedLineBackground: rgba(248, 81, 73, 0.24);
}

.mcp-diff-pane[data-theme="dark"] {
  --vscode-diffEditor-insertedLineBackground: rgba(46, 160, 67, 0.13);
  --vscode-diffEditor-removedLineBackground: rgba(248, 81, 73, 0.13);
  --vscode-diffEditor-insertedTextBackground: rgba(46, 160, 67, 0.26);
  --vscode-diffEditor-removedTextBackground: rgba(248, 81, 73, 0.26);
  --vscode-diffEditorGutter-insertedLineBackground: rgba(46, 160, 67, 0.28);
  --vscode-diffEditorGutter-removedLineBackground: rgba(248, 81, 73, 0.28);
}
</style>
