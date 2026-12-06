<template>
  <section ref="root" class="insert-values-panel" :class="{ pinned, 'is-dimmed': !hovered && !focused && opacity < 94 }" :style="panelStyle"
    aria-label="INSERT 按字段编辑" tabindex="-1" @pointerdown="raise" @keydown.esc="onEscape"
    @focusin="focused = true" @focusout="focused = false" @mouseenter="hovered = true" @mouseleave="hovered = false">
    <header class="insert-titlebar" @pointerdown="startMove">
      <div class="insert-title"><b>INSERT</b><strong :title="tableName">{{ tableName }}</strong>
        <small :title="request.connectionDisplay">{{ request.connectionDisplay }}</small></div>
      <div class="insert-title-actions" @pointerdown.stop>
        <el-popover v-model:visible="opacityOpen" placement="bottom-end" :width="208" trigger="click"
          popper-class="insert-opacity-popover">
          <template #reference><button title="窗口透明度" aria-label="窗口透明度" :aria-expanded="opacityOpen"><WindowOpacityIcon /></button></template>
          <div class="insert-opacity-control"><span>窗口透明度 {{ opacity }}%</span>
            <el-slider :model-value="opacity" :min="1" :max="100" :show-tooltip="false"
              @update:model-value="$emit('update:opacity', Number($event))" @change="$emit('save-opacity', Number($event))" /></div>
        </el-popover>
        <button :title="pinned ? '取消钉住' : '钉住窗口'" :aria-label="pinned ? '取消钉住' : '钉住窗口'"
          :aria-pressed="pinned" @click="togglePin"><UnpinIcon v-if="pinned" /><PinIcon v-else /></button>
        <button title="关闭" aria-label="关闭" @click="close"><CloseIcon /></button>
      </div>
    </header>
    <div class="insert-toolbar">
      <div class="insert-search-field">
        <SearchIcon aria-hidden="true" />
        <input ref="search" class="insert-search" :value="query" placeholder="搜索字段名或注释"
          aria-label="搜索字段名或字段注释" @input="setQuery" />
        <button v-if="query" class="insert-search-clear" aria-label="清除字段搜索" @click="query = ''; search?.focus()"><ClearIcon /></button>
      </div>
      <div class="insert-toolbar-actions">
        <Transition name="single-record-navigation">
          <div v-if="view === 'single' && rows.length" class="single-record-navigation" role="group" aria-label="数据行导航">
            <IconTooltip content="上一条记录">
              <el-button text :icon="ChevronLeftIcon" aria-label="上一条记录" :disabled="rowIndex === 0" @click="navigate(rowIndex - 1)" />
            </IconTooltip>
            <IconTooltip content="下一条记录">
              <el-button text :icon="ChevronRightIcon" aria-label="下一条记录" :disabled="rowIndex >= rows.length - 1" @click="navigate(rowIndex + 1)" />
            </IconTooltip>
          </div>
        </Transition>
        <div class="insert-view-switch" role="group" aria-label="数据视图">
          <IconTooltip content="单行视图">
            <el-button text :icon="SingleRecordIcon" aria-label="单行" :aria-pressed="view === 'single'"
              :type="view === 'single' ? 'primary' : 'default'" @click="switchView('single')" />
          </IconTooltip>
          <IconTooltip content="网格视图">
            <el-button text :icon="ResultTableIcon" aria-label="网格" :aria-pressed="view === 'grid'"
              :type="view === 'grid' ? 'primary' : 'default'" @click="switchView('grid')" />
          </IconTooltip>
        </div>
      </div>
    </div>
    <div v-if="released || stale" class="insert-message warning" role="status">
      {{ released ? '来源编辑器已释放，无法应用修改' : '来源 SQL 已变化，请重新加载后编辑' }}
      <button v-if="!released" @click="reload">重新加载</button>
    </div>
    <div v-if="loading" class="insert-message" role="status">正在读取字段信息…</div>
    <div v-if="blockingError" class="insert-message error" role="alert">{{ blockingError }}</div>
    <div v-if="warning" class="insert-message warning" role="status">{{ warning }}</div>
    <div v-if="editError" class="insert-message error" role="alert">{{ editError }}</div>
    <main class="insert-values-content">
      <div v-if="!filteredColumns.length" class="insert-empty">{{ columns.length ? '没有匹配的字段' : '暂无可编辑字段' }}</div>
      <ResultSingleRecordView v-else-if="view === 'single' && rows[rowIndex]" :columns="filteredColumns"
        :row="rows[rowIndex]" :execution-id="layoutId" :header-sorting-enabled="false" :header-filtering-enabled="false"
        :editing-column-index="editing?.column" :editing-value="editingText" :cell-states="cellStates"
        @cell-dblclick="beginEdit(rowIndex, $event)" @update:editing-value="editingText = $event"
        @commit-edit="commitEdit" @cancel-edit="cancelEdit" @copy-text="copyText" />
      <ResultVirtualGrid v-else :rows="rows" :columns="gridColumns" :header-height="48" :buffer-screens="1"
        selection-mode="cells" :selected-row-sources="[]" :focused-cell-key="focusedCell"
        :editing-cell="gridEditingCell" :editing-value="editingText" :cell-states="cellStates"
        @cell-pointerdown="selectGridCell" @cell-dblclick="beginGridEdit"
        @update:editing-value="editingText = $event" @commit-edit="commitEdit" @cancel-edit="cancelEdit" />
    </main>
    <footer class="insert-footer">
      <span role="status">{{ view === 'single' && rows.length ? `第 ${rowIndex + 1}/${rows.length} 条` : `${rows.length} 条数据` }} · {{ draftCount }} 处修改</span>
      <button :disabled="!draftCount && !editing" @click="reset">重置修改</button>
      <button class="insert-apply" :disabled="!canEdit || (!draftCount && !editing)" @click="apply">应用到 SQL</button>
    </footer>
    <i v-for="edge in edges" :key="edge" class="insert-resize" :class="`resize-${edge}`" @pointerdown.stop.prevent="startResize($event, edge)" />
  </section>
</template>

<script setup lang="ts">
import { computed, h, nextTick, onBeforeUnmount, onMounted, reactive, ref, shallowRef } from "vue";
import { ElMessageBox } from "element-plus";
import { writeClipboardText } from "../clipboard";
import { notify } from "../notifications";
import { rpc } from "../bridge/rpc";
import { matchesColumnQuery, type ColumnOption } from "../columnFilter";
import type { ObjectColumnInfo, ObjectSectionPage } from "../types";
import type { ViewRow } from "../resultGrid";
import type { ResultVirtualColumn } from "../resultVirtualGrid";
import type { InsertEditorOpenRequest } from "../insertEditor";
import { nextFloatingWindowZIndex } from "../floatingWindow";
import { insertDraftEdits, validateInsertExpression } from "../sqlInsert";
import { ChevronLeftIcon, ChevronRightIcon, ClearIcon, CloseIcon, PinIcon, SearchIcon, UnpinIcon, WindowOpacityIcon, SingleRecordIcon, ResultTableIcon } from "../icons";
import IconTooltip from "./IconTooltip.vue";
import ResultSingleRecordView from "./ResultSingleRecordView.vue";
import ResultVirtualGrid from "./ResultVirtualGrid.vue";

const props = defineProps<{ request: InsertEditorOpenRequest; sourceVersion: number; released: boolean; opacity: number }>();
const emit = defineEmits<{ close: []; "update:opacity": [value: number]; "save-opacity": [value: number] }>();
const root = ref<HTMLElement>(), search = ref<HTMLInputElement>();
const snapshot = shallowRef(props.request.snapshot);
const columns = ref<ColumnOption[]>([]), query = ref(""), view = ref<"single" | "grid">("single"), rowIndex = ref(0);
const drafts = reactive<Record<string, string>>({});
const editing = ref<{ row: number; column: number }>(), editingText = ref(""), editError = ref("");
const loading = ref(false), metadataError = ref(""), warning = ref(""), pinned = ref(false), opacityOpen = ref(false);
const focused = ref(false), hovered = ref(false), focusedCell = ref<string>();
const layoutId = `insert-values:${crypto.randomUUID()}`;
const widths = reactive<Record<number, number>>({});
const width = ref(Math.min(860, innerWidth)), height = ref(Math.min(520, innerHeight));
const x = ref(clamp(props.request.x + 12, 0, innerWidth - width.value));
const y = ref(clamp(props.request.y + 12, 0, innerHeight - height.value));
const z = ref(3100), edges = ["n", "ne", "e", "se", "s", "sw", "w", "nw"];
let loadSequence = 0, cleanupPointer: (() => void) | undefined, confirming = false, focusFrame = 0;
const tableName = computed(() => snapshot.value.statement.reference?.objectName || "INSERT 语句");
const stale = computed(() => props.sourceVersion !== snapshot.value.versionId);
const blockingError = computed(() => snapshot.value.statement.error || metadataError.value);
const canEdit = computed(() => !props.released && !stale.value && !blockingError.value && !loading.value);
const draftCount = computed(() => Object.keys(drafts).length);
const panelStyle = computed(() => ({ left: `${x.value}px`, top: `${y.value}px`, width: `${width.value}px`, height: `${height.value}px`,
  zIndex: z.value, opacity: (hovered.value || focused.value ? 100 : props.opacity) / 100 }));
const filteredColumns = computed(() => columns.value.filter(column => matchesColumnQuery(column, query.value)));
const rows = computed<ViewRow[]>(() => snapshot.value.statement.rows.map((row, index) => ({ sourceIndex: index,
  cells: row.map((value, column) => drafts[`${index}:${column}`] ?? value.text) })));
const cellStates = computed(() => Object.fromEntries(Object.keys(drafts).map(key => [key, "pending" as const])));
const gridEditingCell = computed(() => editing.value ? { rowIndex: editing.value.row, columnIndex: editing.value.column } : undefined);
const gridColumns = computed<ResultVirtualColumn[]>(() => filteredColumns.value.map((column, visibleIndex) => ({
  key: `${layoutId}:${column.index}`, label: column.label, sourceIndex: column.index, visibleIndex,
  width: widths[column.index] ?? 200,
  headerRenderer: () => h("div", { class: "insert-grid-header", title: `${column.name}\n${column.remarks}` }, [
    h("strong", column.name), h("small", column.remarks || column.typeName),
    h("span", { class: "insert-column-resize", role: "separator", tabindex: 0, "aria-label": `调整 ${column.name} 列宽`,
      onPointerdown: (event: PointerEvent) => resizeColumn(event, column.index),
      onKeydown: (event: KeyboardEvent) => {
        if (event.key === "ArrowLeft" || event.key === "ArrowRight") {
          event.preventDefault(); widths[column.index] = Math.max(80, (widths[column.index] ?? 200) + (event.key === "ArrowRight" ? 16 : -16));
        }
      } })
  ])
})));

function columnOption(name: string, index: number, metadata?: ObjectColumnInfo): ColumnOption {
  return { index, name, label: name, remarks: metadata?.remarks || "", typeName: metadata?.typeName || "",
    jdbcType: 12, catalog: "", schema: "", table: tableName.value };
}
async function loadMetadata(): Promise<void> {
  const sequence = ++loadSequence, statement = snapshot.value.statement, reference = statement.reference;
  columns.value = statement.columns?.map((column, index) => columnOption(column.name, index)) ?? [];
  metadataError.value = ""; warning.value = ""; loading.value = false;
  if (statement.error || !reference) return;
  loading.value = true;
  try {
    const result = await rpc.request<ObjectSectionPage<ObjectColumnInfo>>("metadata.objectSection", {
      editorId: props.request.editorId, catalog: reference.catalog || "", schema: reference.schema || "", name: reference.objectName,
      section: statement.columns ? "columns" : "insert-columns",
    });
    if (sequence !== loadSequence) return;
    if (statement.columns) {
      columns.value = statement.columns.map((column, index) => {
        const exact = result.items.find(item => item.name === column.name);
        const candidates = result.items.filter(item => item.name.toLocaleLowerCase() === column.name.toLocaleLowerCase());
        return columnOption(column.name, index, exact ?? (!column.quoted && candidates.length === 1 ? candidates[0] : undefined));
      });
      warning.value = result.warning || "";
    } else if (!result.supported || result.nextPageToken || !result.items.length) {
      metadataError.value = result.warning || "无法确认完整的隐式插入字段顺序，请补充字段列表";
    } else {
      columns.value = result.items.map((column, index) => columnOption(column.name, index, column));
      if (statement.rows.some(row => row.length !== columns.value.length)) metadataError.value = "表字段数量与 VALUES 值数量不匹配，请补充字段列表";
    }
  } catch {
    if (sequence !== loadSequence) return;
    if (statement.columns) warning.value = "字段类型和注释暂不可用，仍可按显式字段名编辑";
    else metadataError.value = "无法读取隐式插入字段顺序，请检查连接或补充字段列表";
  } finally { if (sequence === loadSequence) loading.value = false; }
}
function beginEdit(row: number, column: number): void {
  if (!canEdit.value || !commitEdit()) return;
  rowIndex.value = row;
  editing.value = { row, column }; editingText.value = rows.value[row]?.cells[column] ?? "";
  editError.value = "";
}
function commitEdit(): boolean {
  if (!editing.value) return true;
  if (!canEdit.value) { editError.value = "来源 SQL 不可编辑，请先重新加载"; return false; }
  const text = editingText.value.trim();
  const error = validateInsertExpression(text, props.request.providerId);
  if (error) { editError.value = error; return false; }
  const { row, column } = editing.value, key = `${row}:${column}`;
  if (snapshot.value.statement.rows[row][column].text === text) delete drafts[key]; else drafts[key] = text;
  editing.value = undefined; editError.value = "";
  return true;
}
function cancelEdit(): void { editing.value = undefined; editError.value = ""; }
async function copyText(text: string, message: string): Promise<void> {
  try { await writeClipboardText(text); notify.success(message); }
  catch { notify.toastError("复制失败，请检查剪贴板权限"); }
}
function setQuery(event: Event): void {
  const input = event.target as HTMLInputElement;
  if (commitEdit()) query.value = input.value; else input.value = query.value;
}
function navigate(index: number): void {
  if (!commitEdit()) return;
  rowIndex.value = clamp(Number.isFinite(index) ? Math.trunc(index) : 0, 0, rows.value.length - 1);
}
function switchView(next: "single" | "grid"): void { if (commitEdit()) view.value = next; }
function selectGridCell(_event: PointerEvent, row: number, column: number): void {
  const source = gridColumns.value[column]?.sourceIndex;
  if (source !== undefined) { rowIndex.value = row; focusedCell.value = `${row}:${source}`; }
}
function beginGridEdit(row: number, column: number): void {
  const source = gridColumns.value[column]?.sourceIndex;
  if (source !== undefined) beginEdit(row, source);
}
function reset(): void { cancelEdit(); Object.keys(drafts).forEach(key => delete drafts[key]); }
function apply(): void {
  if (!commitEdit() || !canEdit.value) return;
  const next = props.request.apply(snapshot.value, insertDraftEdits(snapshot.value.statement, drafts));
  if (!next) { editError.value = "来源 SQL 已变化或释放，未应用修改，请重新加载"; return; }
  snapshot.value = next; reset();
  if (!pinned.value) emit("close");
}
async function confirmDiscard(): Promise<boolean> {
  if (!draftCount.value && !editing.value) return true;
  if (confirming) return false;
  confirming = true;
  try { await ElMessageBox.confirm("未应用的修改将被丢弃。", "放弃 INSERT 编辑草稿？", {
    confirmButtonText: "放弃修改", cancelButtonText: "继续编辑", type: "warning", modalClass: "insert-discard-overlay",
  }); return true; } catch { return false; } finally { confirming = false; }
}
async function reload(): Promise<void> {
  if (!await confirmDiscard()) return;
  const next = props.request.read();
  if (!next) { editError.value = "无法定位原 INSERT 语句，请关闭后重新打开"; return; }
  reset(); snapshot.value = next; rowIndex.value = Math.min(rowIndex.value, Math.max(0, next.statement.rows.length - 1));
  await loadMetadata();
}
async function close(): Promise<void> { if (await confirmDiscard()) emit("close"); }
function closeTransient(): void {
  if (!pinned.value && !draftCount.value && !editing.value && !confirming) emit("close");
}
function togglePin(): void { pinned.value = !pinned.value; }
function onEscape(event: KeyboardEvent): void {
  event.stopPropagation();
  if (opacityOpen.value) opacityOpen.value = false;
  else if (editing.value) cancelEdit();
  else if (!pinned.value) closeTransient();
}
function raise(): void { z.value = nextFloatingWindowZIndex(); }
function activate(nextX: number, nextY: number): void {
  raise(); x.value = clamp(nextX + 12, 0, innerWidth - width.value); y.value = clamp(nextY + 12, 0, innerHeight - height.value);
  focusSearch();
  window.addEventListener("pointerup", focusSearch, { once: true });
}
function focusSearch(): void {
  void nextTick(() => {
    search.value?.focus({ preventScroll: true });
    cancelAnimationFrame(focusFrame);
    focusFrame = requestAnimationFrame(() => search.value?.focus({ preventScroll: true }));
  });
}
function clamp(value: number, min: number, max: number): number { return Math.max(min, Math.min(value, Math.max(min, max))); }
function pointer(event: PointerEvent, update: (dx: number, dy: number) => void): void {
  event.preventDefault(); cleanupPointer?.();
  let lastX = event.clientX, lastY = event.clientY;
  const move = (next: PointerEvent) => { update(next.clientX - lastX, next.clientY - lastY); lastX = next.clientX; lastY = next.clientY; };
  cleanupPointer = () => { window.removeEventListener("pointermove", move); window.removeEventListener("pointerup", end); window.removeEventListener("pointercancel", end); };
  const end = () => { cleanupPointer?.(); cleanupPointer = undefined; };
  window.addEventListener("pointermove", move); window.addEventListener("pointerup", end, { once: true }); window.addEventListener("pointercancel", end, { once: true });
}
function startMove(event: PointerEvent): void {
  if (event.button !== 0) return;
  pointer(event, (dx, dy) => { x.value = clamp(x.value + dx, 0, innerWidth - 80); y.value = clamp(y.value + dy, 0, innerHeight - 40); });
}
function startResize(event: PointerEvent, edge: string): void {
  pointer(event, (dx, dy) => {
    const minWidth = Math.min(420, innerWidth), minHeight = Math.min(260, innerHeight);
    if (edge.includes("e")) width.value = clamp(width.value + dx, minWidth, innerWidth - x.value);
    if (edge.includes("s")) height.value = clamp(height.value + dy, minHeight, innerHeight - y.value);
    if (edge.includes("w")) { const next = clamp(width.value - dx, minWidth, width.value + x.value); x.value += width.value - next; width.value = next; }
    if (edge.includes("n")) { const next = clamp(height.value - dy, minHeight, height.value + y.value); y.value += height.value - next; height.value = next; }
  });
}
function resizeColumn(event: PointerEvent, column: number): void {
  event.stopPropagation(); pointer(event, dx => { widths[column] = clamp((widths[column] ?? 200) + dx, 80, 1200); });
}
function outside(event: PointerEvent): void {
  const target = event.target as HTMLElement;
  if (!root.value?.contains(target) && !target.closest(".insert-opacity-popover,.el-message-box__wrapper,.el-overlay")) closeTransient();
}
function viewportResize(): void {
  width.value = Math.min(width.value, innerWidth); height.value = Math.min(height.value, innerHeight);
  x.value = clamp(x.value, 0, innerWidth - width.value); y.value = clamp(y.value, 0, innerHeight - height.value);
}
onMounted(() => { raise(); void loadMetadata(); focusSearch();
  window.addEventListener("pointerup", focusSearch, { once: true });
  document.addEventListener("pointerdown", outside, true); window.addEventListener("resize", viewportResize); });
onBeforeUnmount(() => { loadSequence++; cleanupPointer?.(); cancelAnimationFrame(focusFrame); window.removeEventListener("pointerup", focusSearch);
  document.removeEventListener("pointerdown", outside, true); window.removeEventListener("resize", viewportResize); });
defineExpose({ activate, closeTransient });
</script>

<style scoped>
.insert-values-panel {
  position: fixed; display: flex; flex-direction: column; overflow: hidden; box-sizing: border-box;
  color: var(--db-text);
  background: var(--db-panel);
  border: 1px solid var(--db-border); border-radius: 12px;
  box-shadow: var(--db-glass-highlight), var(--db-shadow-lg);
  transition: opacity 140ms var(--ease-apple-out, cubic-bezier(0.16, 1, 0.3, 1)),
              box-shadow 180ms var(--ease-apple-out, cubic-bezier(0.16, 1, 0.3, 1));
  font-size: 12px; line-height: 1.35;
}
.insert-values-panel.is-dimmed {
  box-shadow: var(--db-shadow-sm);
  transition: opacity 260ms var(--ease-apple-out, cubic-bezier(0.16, 1, 0.3, 1)),
              box-shadow 260ms var(--ease-apple-out, cubic-bezier(0.16, 1, 0.3, 1));
}
button, input { font: inherit; color: inherit; }
button { display: inline-flex; align-items: center; justify-content: center; gap: 4px; border: 1px solid transparent; border-radius: 7px; background: transparent; padding: 5px 7px; cursor: pointer; white-space: nowrap; }
button:hover:not(:disabled) { background: var(--db-control-bg); }
button:disabled { opacity: .45; cursor: default; }
button svg { width: 15px; height: 15px; flex: none; }
button[aria-pressed="true"] { background: var(--db-accent-soft); color: var(--db-accent); }
button:focus-visible, input:focus-visible { outline: 2px solid var(--db-accent); outline-offset: -2px; }
.insert-titlebar { min-height: 42px; display: flex; align-items: center; justify-content: space-between; padding: 0 10px; gap: 8px; border-bottom: 1px solid var(--db-border); cursor: move; }
.insert-title { display: flex; align-items: center; gap: 8px; min-width: 0; }
.insert-title b { color: var(--db-accent); font-size: 11px; }
.insert-title strong, .insert-title small { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.insert-title small, .insert-footer > span { color: var(--db-muted); font-variant-numeric: tabular-nums; }
.insert-title-actions { display: flex; flex: none; }
.insert-toolbar { display: flex; flex: none; align-items: center; gap: 8px; padding: 6px 10px; border-bottom: 1px solid var(--db-border); }
.insert-search-field { flex: 0 1 240px; min-width: 100px; height: 28px; display: flex; align-items: center; gap: 5px; padding: 0 7px; border: 1px solid var(--db-border); border-radius: 7px; background: var(--db-input-bg, var(--db-control-bg)); }
.insert-search-field:focus-within { border-color: var(--db-accent); box-shadow: 0 0 0 1px var(--db-accent); }
.insert-search-field > svg { width: 13px; height: 13px; flex: none; color: var(--db-muted); }
.insert-search { width: 100%; min-width: 0; height: 26px; padding: 0; border: 0; background: transparent; outline: none; }
.insert-search:focus-visible { outline: none; }
.insert-search-clear { width: 24px; height: 24px; flex: none; margin-right: -4px; padding: 0; border-radius: 6px; color: var(--db-muted); }
.insert-search-clear svg { width: 12px; height: 12px; }
.insert-toolbar-actions { display: flex; flex: none; align-items: center; gap: 8px; margin-left: auto; }
.insert-toolbar-actions :deep(.el-button) { width: 28px; height: 28px; min-height: 28px; margin: 0; padding: 0; }
.insert-view-switch { display: flex; gap: 2px; }
.insert-message { padding: 8px 12px; overflow-wrap: anywhere; }
.insert-message.warning { color: var(--db-warning); }
.insert-message.error { color: var(--db-danger); }
.insert-values-content { flex: 1; min-height: 0; display: flex; overflow: hidden; }
.insert-values-content > :deep(*) { flex: 1; min-width: 0; min-height: 0; }
.insert-empty { padding: 24px; text-align: center; color: var(--db-muted); }
.insert-footer { display: flex; align-items: center; justify-content: flex-end; flex-wrap: wrap; gap: 8px; padding: 8px 12px; border-top: 1px solid var(--db-border); }
.insert-footer > span { margin-right: auto; }
.insert-apply { background: var(--db-accent-fill); color: #fff; }
.insert-apply:hover:not(:disabled) { background: var(--db-accent-fill-hover); }
:deep(.insert-grid-header) { box-sizing: border-box; display: flex; flex-direction: column; justify-content: center; gap: 2px; position: relative; width: 100%; min-width: 0; height: 100%; padding: 0 10px; line-height: 16px; }
:deep(.insert-grid-header strong), :deep(.insert-grid-header small) { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
:deep(.insert-grid-header strong) { font-weight: var(--db-result-header-font-weight); }
:deep(.insert-grid-header small) { color: var(--db-text-secondary); font-size: 11px; font-weight: 400; }
:deep(.insert-column-resize) { position: absolute; right: 0; top: 0; bottom: 0; width: 7px; cursor: col-resize; }
:deep(.result-single-record-view) { width: 100%; }
.insert-values-content :deep(.result-cell-readonly:not(.selected):not(.column-selected)) { background: transparent; color: var(--db-text-secondary); }
.insert-opacity-control { padding: 8px; }
.insert-resize { position: absolute; z-index: 2; }
.resize-n, .resize-s { left: 8px; right: 8px; height: 5px; cursor: ns-resize; }
.resize-n { top: 0; } .resize-s { bottom: 0; }
.resize-e, .resize-w { top: 8px; bottom: 8px; width: 5px; cursor: ew-resize; }
.resize-e { right: 0; } .resize-w { left: 0; }
.resize-ne, .resize-nw, .resize-se, .resize-sw { width: 8px; height: 8px; }
.resize-ne { top: 0; right: 0; cursor: nesw-resize; } .resize-sw { bottom: 0; left: 0; cursor: nesw-resize; }
.resize-nw { top: 0; left: 0; cursor: nwse-resize; } .resize-se { bottom: 0; right: 0; cursor: nwse-resize; }
:global(.insert-opacity-popover.el-popper) { z-index: 2147480000 !important; background: var(--db-panel); color: var(--db-text); }
:global(.insert-discard-overlay) { z-index: 2147480001 !important; }
</style>
