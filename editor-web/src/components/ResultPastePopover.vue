<template>
  <Teleport to="body">
    <section ref="host" class="result-paste-popover" role="dialog" aria-label="粘贴选项"
             :style="{ left: `${position.x}px`, top: `${position.y}px` }" @keydown.esc.prevent.stop="emit('close', true)">
      <strong>粘贴选项</strong>
      <div class="paste-controls">
        <label>方式 <select v-model="options.mode" aria-label="粘贴方式" @change="changed">
          <option value="split">按分隔符拆分</option><option value="raw">原文填充</option>
        </select></label>
        <label v-if="options.mode === 'split'">分隔符
          <input ref="delimiterInput" v-model="options.delimiter" aria-label="粘贴分隔符" placeholder="例如 , 或 ||" @input="changed" />
        </label>
        <label v-if="options.mode === 'split'"><input v-model="options.skipHeader" type="checkbox" @change="changed" />首行为列名</label>
      </div>
      <p v-if="error" role="alert" class="paste-error">{{ error }}</p>
      <template v-if="preview">
        <p role="status">源数据 {{ sourceRows }} 行 × {{ sourceColumns }} 列；目标 {{ preview.length }} 格；将新增 {{ newRowCount }} 行</p>
        <p>目标：第 {{ firstRow }}–{{ lastRow }} 行</p>
        <div ref="scroller" class="paste-preview-scroll" @scroll="updateViewport">
          <table aria-label="粘贴预览" :aria-colcount="allColumns.length + 1" :style="{ width: `${56 + allColumns.length * COLUMN_WIDTH}px` }">
            <colgroup><col style="width:56px" /><col v-if="leftSpace" :style="{width:`${leftSpace}px`}" />
              <col v-for="column in columns" :key="column.index" :style="{width:`${COLUMN_WIDTH}px`}" />
              <col v-if="rightSpace" :style="{width:`${rightSpace}px`}" /></colgroup>
            <thead><tr><th class="preview-row-label">目标行</th><th v-if="leftSpace" aria-hidden="true" class="preview-spacer" />
              <th v-for="column in columns" :key="column.index" :aria-colindex="column.position + 2">{{ column.label }}<small>{{ column.type }}</small></th>
              <th v-if="rightSpace" aria-hidden="true" class="preview-spacer" /></tr></thead>
            <tbody><tr v-for="row in rows" :key="row"><th class="preview-row-label">{{ row + 1 }}<small v-if="insertedRows.has(row)">新增</small></th>
              <td v-if="leftSpace" aria-hidden="true" class="preview-spacer" />
              <td v-for="column in columns" :key="column.index" :aria-colindex="column.position + 2">
                <div class="paste-preview-value">{{ valueAt(row, column.index) }}</div>
              </td><td v-if="rightSpace" aria-hidden="true" class="preview-spacer" />
            </tr></tbody>
          </table>
        </div>
        <p v-if="allRows.length > PREVIEW_ROWS">仅预览前 5 行，共 {{ allRows.length }} 行</p>
      </template>
      <div class="paste-actions">
        <el-button @click="emit('close', true)">取消</el-button>
        <el-button :disabled="invalid" @click="emit('preview', { ...options })">预览</el-button>
        <el-button type="primary" :disabled="invalid" @click="emit('confirm', { ...options })">确认</el-button>
      </div>
    </section>
  </Teleport>
</template>
<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from "vue";
import { pasteValueLabel, type PasteCell } from "../resultPaste";
export interface PasteOptions { mode: "split" | "raw"; delimiter: string; skipHeader: boolean }
const COLUMN_WIDTH = 180;
const PREVIEW_ROWS = 5;
const PREVIEW_CHARACTERS = 500;
const props = withDefaults(defineProps<{ position: { x: number; y: number }; preview?: PasteCell[]; error?: string;
  sourceRows?: number; sourceColumns?: number; newRowCount?: number; initialHeader?: boolean; initialDelimiter?: string }>(), { newRowCount: 0 });
const emit = defineEmits<{ close: [restoreFocus: boolean]; preview: [options: PasteOptions];
  confirm: [options: PasteOptions]; change: [] }>();
const options = reactive<PasteOptions>({ mode: "split", delimiter: props.initialDelimiter ?? "", skipHeader: props.initialHeader ?? false });
const host = ref<HTMLElement>(); const delimiterInput = ref<HTMLInputElement>(); const scroller = ref<HTMLElement>();
const scrollLeft = ref(0); const viewportWidth = ref(640);
const invalid = computed(() => options.mode === "split" && (!options.delimiter || /[\r\n"]/.test(options.delimiter)));
const allRows = computed(() => [...new Set(props.preview?.map(cell => cell.displayRow) ?? [])]);
const rows = computed(() => allRows.value.slice(0, PREVIEW_ROWS));
const insertedRows = computed(() => new Set(props.preview?.filter(cell => cell.inserted).map(cell => cell.displayRow)));
const allColumns = computed(() => [...new Map(props.preview?.map(cell => [cell.columnIndex,
  { index: cell.columnIndex, label: cell.label, type: cell.typeName }]) ?? []).values()]
  .map((column, position) => ({ ...column, position })));
const startColumn = computed(() => allColumns.value.length <= 40 ? 0 : Math.max(0, Math.floor((scrollLeft.value - 56) / COLUMN_WIDTH) - 2));
const endColumn = computed(() => allColumns.value.length <= 40 ? allColumns.value.length
  : Math.min(allColumns.value.length, startColumn.value + Math.ceil(viewportWidth.value / COLUMN_WIDTH) + 5));
const columns = computed(() => allColumns.value.slice(startColumn.value, endColumn.value));
const leftSpace = computed(() => startColumn.value * COLUMN_WIDTH);
const rightSpace = computed(() => (allColumns.value.length - endColumn.value) * COLUMN_WIDTH);
const firstRow = computed(() => (allRows.value[0] ?? 0) + 1);
const lastRow = computed(() => (allRows.value.at(-1) ?? 0) + 1);
const values = computed(() => new Map(props.preview?.filter(cell => rows.value.includes(cell.displayRow))
  .map(cell => [`${cell.displayRow}:${cell.columnIndex}`, cell.value]) ?? []));
function valueAt(row: number, column: number): string {
  const value = values.value.get(`${row}:${column}`);
  if (value === undefined) return "";
  if (value !== null && value.length > PREVIEW_CHARACTERS) return `${value.slice(0, PREVIEW_CHARACTERS)}…（预览已省略）`;
  return pasteValueLabel(value);
}
function updateViewport(): void {
  scrollLeft.value = scroller.value?.scrollLeft ?? 0;
  viewportWidth.value = scroller.value?.clientWidth || 640;
}
watch(() => props.preview, () => { scrollLeft.value = 0; void nextTick(() => {
  if (scroller.value) scroller.value.scrollLeft = 0;
  updateViewport();
}); });
function changed(): void { emit("change"); }
function outside(event: PointerEvent): void { if (!host.value?.contains(event.target as Node)) emit("close", false); }
onMounted(() => { document.addEventListener("pointerdown", outside, true); void nextTick(() => delimiterInput.value?.focus()); });
onBeforeUnmount(() => document.removeEventListener("pointerdown", outside, true));
</script>
<style scoped>
.result-paste-popover { position: fixed; z-index: 4100; width: min(680px, calc(100vw - 24px)); max-height: calc(100vh - 24px);
  overflow: auto; box-sizing: border-box; padding: 16px; color: var(--db-text); background: var(--db-content);
  border: 1px solid var(--db-border-soft); border-radius: 10px; box-shadow: 0 10px 30px rgba(0,0,0,.2); font-size: 13px; }
.paste-controls { display: flex; flex-wrap: wrap; align-items: center; gap: 12px; margin-top: 12px; }
.paste-controls label { display: flex; align-items: center; gap: 6px; }
.paste-controls input:not([type=checkbox]), .paste-controls select { background: var(--db-content); color: inherit; border: 1px solid var(--db-border-soft); padding: 6px; border-radius: 4px; }
.paste-preview-scroll { overflow: auto; max-height: 300px; }
table { table-layout: fixed; border-collapse: separate; border-spacing: 0; }
td, th { padding: 6px; border-right: 1px solid var(--db-border-soft); border-bottom: 1px solid var(--db-border-soft);
  text-align: left; white-space: pre-wrap; overflow-wrap: anywhere; vertical-align: top; }
.preview-row-label { position: sticky; left: 0; background: var(--db-content); z-index: 1; }
.preview-spacer { padding: 0; border: 0; }
.paste-preview-value { max-height: 90px; overflow: auto; }
small { display: block; font-weight: normal; opacity: .7; }.paste-error { color: var(--el-color-danger); }
.paste-actions { display: flex; justify-content: flex-end; gap: 8px; margin-top: 14px; }
</style>
