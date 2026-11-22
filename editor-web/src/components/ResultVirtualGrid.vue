<template>
  <div ref="root" class="result-virtual-grid"
       :class="{ 'is-scrollbar-dragging': scrollbarDragging }"
       role="table" aria-busy="false" :aria-rowcount="rows.length" :aria-colcount="columns.length + 1">
    <div class="result-virtual-grid__header" role="row" :style="headerStyle">
      <span class="result-row-number result-row-number-header result-virtual-grid__gutter"
            role="columnheader" title="双击全选当前结果" @dblclick="handleHeaderDoubleClick">#</span>
      <div class="result-virtual-grid__header-viewport" :style="headerViewportStyle">
        <div ref="headerCanvas" class="result-virtual-grid__header-canvas" :style="headerCanvasStyle">
          <div v-for="entry in headerColumns" :key="entry.slot"
               class="result-virtual-grid__header-cell" role="columnheader"
               :class="{ 'result-column-jump-highlight': highlightedColumn === entry.column.sourceIndex }"
               :data-header-slot="entry.slot" :data-grid-column="entry.column.visibleIndex"
               :style="headerCellStyle(entry.index)">
            <StableHeaderRenderer :renderer="entry.column.headerRenderer" />
          </div>
        </div>
      </div>
    </div>
    <div ref="viewport" class="result-virtual-grid__viewport" role="rowgroup"
         @scroll="handleScroll" @wheel.passive="handleWheel" @pointerdown.capture="detectScrollbarPointerDown"
         @pointerdown="delegatePointerDown"
         @pointerover="delegatePointerOver" @pointermove="delegatePointerMove" @dblclick="delegateDoubleClick"
         @contextmenu="delegateContextMenu">
      <div class="result-virtual-grid__canvas" :style="canvasStyle">
        <!-- Row presentation is precomputed (one reactive read per dependency, not per cell) and
             v-memo skips re-diffing rows whose content, position and classes did not change. -->
        <div v-for="(entry, rowPosition) in visibleRows" :key="entry.slot"
             v-memo="[entry.row, entry.index, entry.cells, rowRenders[rowPosition]?.signature,
                      editingRowPosition === rowPosition ? `${editingPosition}:${editingValue ?? ''}` : '']"
             class="result-virtual-grid__row" role="row"
             :class="rowRenders[rowPosition]?.className"
             :style="entry.style">
          <span class="result-row-number result-virtual-grid__gutter"
                :class="rowRenders[rowPosition]?.selected ? 'selected' : undefined"
                role="rowheader" data-grid-kind="row" :data-grid-source="entry.row.sourceIndex"
                style="position: sticky; width: 34px"
                :title="entry.rowTitle">
            {{ entry.row.sourceIndex + 1 }}
          </span>
          <span v-for="(columnEntry, cellPosition) in entry.cells" :key="columnEntry.slot"
                class="result-cell result-virtual-grid__cell"
                :class="rowRenders[rowPosition]?.cellClasses[cellPosition]"
                role="cell" data-grid-kind="cell" :data-grid-row="entry.index"
                :data-grid-column="columnEntry.column.visibleIndex"
                :style="columnEntry.style"
                :title="columnEntry.title">
            <input v-if="editingPosition === rowPosition * EDITING_STRIDE + cellPosition" v-focus
                   class="result-cell-editor" :value="editingValue ?? ''"
                   aria-label="编辑结果值"
                   @pointerdown.stop @dblclick.stop
                   @input="$emit('update:editing-value', ($event.target as HTMLInputElement).value)"
                   @keydown.enter.prevent.stop="$emit('commit-edit', 'enter')"
                   @keydown.esc.prevent.stop="$emit('cancel-edit')"
                   @blur="$emit('commit-edit', 'blur')" />
            <template v-else>{{ columnEntry.text }}</template>
          </span>
        </div>
      </div>
    </div>
    <div v-if="hasFooter" class="result-virtual-grid__footer"><slot name="footer" /></div>
  </div>
</template>

<script setup lang="ts">
import { computed, defineComponent, nextTick, onBeforeUnmount, onMounted, ref, watch } from "vue";
import type { PropType, VNodeChild } from "vue";
import type { CellRange, ViewRow } from "../resultGrid";
import { normalizeRange } from "../resultGrid";
import {
  clampScroll, columnMetrics, containsRange, resultCellPreview, visibleColumnRange, visibleRowRange,
  type ResultGridScrollPosition, type ResultViewIdentity, type ResultVirtualColumn, type VirtualRange
} from "../resultVirtualGrid";

const ROW_HEIGHT = 32;
const GUTTER_WIDTH = 34;
const SCROLLBAR_HIT_SIZE = 8;
const MAX_RENDERED_CELLS = 800;

const StableHeaderRenderer = defineComponent({
  name: "StableHeaderRenderer",
  props: {
    renderer: { type: Function as PropType<() => VNodeChild>, required: true }
  },
  setup(componentProps) { return () => componentProps.renderer(); }
});

const props = defineProps<{
  rows: ViewRow[];
  columns: ResultVirtualColumn[];
  headerHeight: number;
  draggedHeaderSlot?: { slot: number; index: number };
  bufferScreens: number;
  selectionMode: "cells" | "rows" | "columns";
  cellRange?: CellRange;
  selectedCellKeys?: string[];
  comparisonCellKeys?: string[];
  zebraStripesEnabled?: boolean;
  focusedCellKey?: string;
  selectedColumnSources?: number[];
  selectedRowSources: number[];
  hasFooter?: boolean;
  editingCell?: { rowIndex: number; columnIndex: number };
  editingValue?: string | null;
  cellStates?: Record<string, "pending" | "posted" | "error">;
  rowClasses?: Record<number, string>;
  rowClass?: (sourceIndex: number) => string | undefined;
  scrollIdentity?: ResultViewIdentity;
  initialScrollPosition?: ResultGridScrollPosition;
}>();

const emit = defineEmits<{
  "scroll-position-change": [position: ResultGridScrollPosition, identity?: ResultViewIdentity];
  "cell-pointerdown": [event: PointerEvent, rowIndex: number, columnIndex: number];
  "cell-pointerenter": [rowIndex: number, columnIndex: number];
  "cell-contextmenu": [event: MouseEvent, rowIndex: number, columnIndex: number, row: ViewRow];
  "cell-dblclick": [rowIndex: number, columnIndex: number, row: ViewRow];
  "select-all": [];
  "update:editing-value": [value: string];
  "commit-edit": [reason: "enter" | "blur" | "viewport"];
  "cancel-edit": [];
  "row-pointerdown": [event: PointerEvent, sourceIndex: number];
  "row-pointerenter": [sourceIndex: number];
  "row-contextmenu": [event: MouseEvent, sourceIndex: number];
}>();

const viewport = ref<HTMLElement>();
const root = ref<HTMLElement>();
// While the wheel/trackpad scrolls, rows sliding under a stationary pointer would
// otherwise re-run hover styles and hit testing on every frame. Toggle the class
// directly so suspending hover never re-renders the cell tree.
const WHEEL_IDLE_MS = 160;
let wheelTimer: ReturnType<typeof setTimeout> | undefined;
function handleWheel(event: WheelEvent): void {
  if (event.buttons) return; // keep drag-selection hover tracking alive
  root.value?.classList.add("is-wheel-scrolling");
  clearTimeout(wheelTimer);
  wheelTimer = setTimeout(endWheelScroll, WHEEL_IDLE_MS);
}
function extendWheelScroll(): void {
  if (!wheelTimer) return;
  clearTimeout(wheelTimer);
  wheelTimer = setTimeout(endWheelScroll, WHEEL_IDLE_MS);
}
function endWheelScroll(): void {
  wheelTimer = undefined;
  root.value?.classList.remove("is-wheel-scrolling");
}
const headerCanvas = ref<HTMLElement>();
let lastHeaderScrollLeft = Number.NaN;
function syncHeaderScroll(): void {
  // Native scrolling owns body movement. Updating only this transform avoids
  // invalidating the entire Vue cell tree for every horizontal pixel.
  const left = viewport.value?.scrollLeft ?? 0;
  if (left === lastHeaderScrollLeft || !headerCanvas.value) return;
  lastHeaderScrollLeft = left;
  headerCanvas.value.style.transform = `translate3d(${-left}px, 0, 0)`;
}
// Capture once: later saves update the parent's position prop while this grid is active.
let pendingInitialPosition = props.initialScrollPosition ? { ...props.initialScrollPosition } : undefined;
let unmounted = false;
const highlightedColumn = ref<number>();
const highlightedRow = ref<number>();
let highlightTimer: ReturnType<typeof setTimeout> | undefined;
function highlightTarget(column?: number, row?: number): void {
  clearTimeout(highlightTimer);
  highlightedColumn.value = column;
  highlightedRow.value = row;
  highlightTimer = setTimeout(() => {
    highlightedColumn.value = undefined;
    highlightedRow.value = undefined;
  }, 1400);
}
const rowRange = ref<VirtualRange>({ start: 0, end: 0 });
const columnRange = ref<VirtualRange>({ start: 0, end: 0 });
const rowSlots = ref<RenderSlot[]>([]);
const columnSlots = ref<RenderSlot[]>([]);
const scrollbarDragging = ref(false);
const verticalScrollbarWidth = ref(0);
const columnWidths = computed(() => props.columns.map((column) => column.width));
const metrics = computed(() => columnMetrics(columnWidths.value));
const selectedRowSet = computed(() => new Set(props.selectedRowSources));
const selectedCellSet = computed(() => new Set(props.selectedCellKeys ?? []));
const comparisonCellSet = computed(() => new Set(props.comparisonCellKeys ?? []));
const selectedColumnSet = computed(() => new Set(props.selectedColumnSources ?? []));
const normalizedSelection = computed(() => props.cellRange ? normalizeRange(props.cellRange) : undefined);
type VisibleColumnEntry = RenderSlot & { column: ResultVirtualColumn; style: string };
interface VisibleCell extends VisibleColumnEntry {
  text: string;
  title?: string;
  isNull: boolean;
  isBinary: boolean;
}
// Cell presentation per source row for the current column window. Rows that stay
// in the window keep the same cells array, which lets v-memo skip them entirely.
let cellCache = new WeakMap<ViewRow, VisibleCell[]>();
let cellCacheColumns: VisibleColumnEntry[] | undefined;
function cellsFor(row: ViewRow, columns: VisibleColumnEntry[]): VisibleCell[] {
  if (cellCacheColumns !== columns) { cellCache = new WeakMap(); cellCacheColumns = columns; }
  let cells = cellCache.get(row);
  if (!cells) {
    cells = columns.map(column => {
      const value = row.cells[column.column.sourceIndex] ?? null;
      return { ...column, text: resultCellPreview(value ?? "NULL"),
        title: value !== null && value.length >= 40 ? resultCellPreview(value, 2048) : undefined,
        isNull: value === null, isBinary: value?.startsWith("0x") ?? false };
    });
    cellCache.set(row, cells);
  }
  return cells;
}
const visibleRows = computed(() => {
  const columns = visibleColumns.value;
  return rowSlots.value
    .filter((entry) => entry.index < props.rows.length)
    .map((entry) => {
      const row = props.rows[entry.index];
      return { ...entry, row,
        style: `top: ${entry.index * ROW_HEIGHT}px`,
        rowTitle: `选择第 ${row.sourceIndex + 1} 行；按住拖动可连续选择多行`,
        cells: cellsFor(row, columns) };
    });
});
const EMPTY_SET: ReadonlySet<unknown> = new Set();
// Row/cell classes for the rendered window. Every reactive dependency is read once
// here instead of once per cell during render; `signature` feeds the row v-memo.
const rowRenders = computed(() => {
  const mode = props.selectionMode;
  const range = mode === "cells" ? normalizedSelection.value : undefined;
  const selectedCells = mode === "cells" ? selectedCellSet.value : EMPTY_SET;
  const selectedColumns = mode === "columns" ? selectedColumnSet.value : EMPTY_SET;
  const selectedRows = mode === "rows" ? selectedRowSet.value : EMPTY_SET;
  const focusedKey = mode === "cells" ? props.focusedCellKey : undefined;
  const states = props.cellStates;
  const compared = comparisonCellSet.value;
  const needsKey = selectedCells.size > 0 || focusedKey !== undefined || compared.size > 0
    || (!!states && Object.keys(states).length > 0);
  const zebra = !!props.zebraStripesEnabled;
  const highlighted = highlightedRow.value;
  const rowClass = props.rowClass;
  const rowClasses = props.rowClasses;
  return visibleRows.value.map(({ row, index, cells }) => {
    const selected = selectedRows.has(row.sourceIndex);
    let className = selected ? "result-row-selected" : "";
    if (zebra && index % 2 === 1) className += " result-row-striped";
    if (highlighted === row.sourceIndex) className += " result-field-jump-highlight";
    const extra = rowClass?.(row.sourceIndex) ?? rowClasses?.[row.sourceIndex];
    if (extra) className += ` ${extra}`;
    const rowInRange = !!range && index >= range.start.row && index <= range.end.row;
    let signature = className;
    const cellClasses = cells.map(cell => {
      const column = cell.column;
      const key = needsKey ? `${row.sourceIndex}:${column.sourceIndex}` : "";
      const cellSelected = (rowInRange && column.visibleIndex >= range!.start.column && column.visibleIndex <= range!.end.column)
        || (needsKey && selectedCells.has(key));
      const columnSelected = selectedColumns.has(column.sourceIndex);
      const state = needsKey ? states?.[key] : undefined;
      let cellClass = cell.isNull ? "null-value" : cell.isBinary ? "binary-value" : "";
      if (column.readonly) cellClass += " result-cell-readonly";
      if (column.cellClass) cellClass += ` ${column.cellClass}`;
      if (!cellSelected && !columnSelected && !selected && !state && needsKey && compared.has(key)) cellClass += " result-cell-compared";
      if (columnSelected) cellClass += " column-selected";
      if (cellSelected) cellClass += " selected";
      if (needsKey && focusedKey === key) cellClass += " focused";
      if (state) cellClass += ` result-cell-${state}`;
      signature += `|${cellClass}`;
      return cellClass;
    });
    return { className, selected, cellClasses, signature };
  });
});
// Rendered position of the inline editor (rowPosition * EDITING_STRIDE + cellPosition), or -1.
const EDITING_STRIDE = 1 << 16;
const editingPosition = computed(() => {
  const editing = props.editingCell;
  if (!editing) return -1;
  const rows = visibleRows.value;
  for (let rowPosition = 0; rowPosition < rows.length; rowPosition++) {
    if (rows[rowPosition].row.sourceIndex !== editing.rowIndex) continue;
    const cellPosition = rows[rowPosition].cells.findIndex(cell => cell.column.sourceIndex === editing.columnIndex);
    return cellPosition < 0 ? -1 : rowPosition * EDITING_STRIDE + cellPosition;
  }
  return -1;
});
const editingRowPosition = computed(() => editingPosition.value < 0 ? -1 : Math.floor(editingPosition.value / EDITING_STRIDE));
const visibleColumns = computed(() => columnSlots.value
  .filter((entry) => entry.index < props.columns.length)
  .map((entry) => ({ ...entry, column: props.columns[entry.index], style: cellStyle(entry.index) })));
// Keep the native drag source mounted even when its virtual slot is recycled.
const headerColumns = computed(() => {
  const pinned = props.draggedHeaderSlot;
  const visible = visibleColumns.value;
  if (!pinned || !props.columns[pinned.index] || visible.some(entry => entry.slot === pinned.slot && entry.index === pinned.index)) return visible;
  const headers = visible.filter(entry => entry.index !== pinned.index).map(entry =>
    entry.slot === pinned.slot ? { ...entry, slot: -1 } : entry);
  return [...headers, { ...pinned, column: props.columns[pinned.index] }].sort((a, b) => a.slot - b.slot);
});
const canvasStyle = computed(() => ({
  width: `${GUTTER_WIDTH + metrics.value.totalWidth}px`,
  minWidth: "100%",
  height: `${props.rows.length * ROW_HEIGHT}px`,
  minHeight: "100%"
}));
const headerStyle = computed(() => ({
  height: `${props.headerHeight}px`
}));
const headerViewportStyle = computed(() => ({ right: `${verticalScrollbarWidth.value}px` }));
const headerCanvasStyle = computed(() => ({
  width: `${metrics.value.totalWidth}px`,
  height: `${props.headerHeight}px`
}));

let refreshFrame = 0;
let resizeObserver: ResizeObserver | undefined;
let lastPointerKey = "";
let editingCommitRequested = false;

interface RenderSlot {
  index: number;
  slot: number;
}

function reuseRenderSlots(current: RenderSlot[], range: VirtualRange): RenderSlot[] {
  const start = Math.max(0, range.start);
  const end = Math.max(start, range.end);
  const currentByIndex = new Map(current.map((entry) => [entry.index, entry.slot]));
  const kept: RenderSlot[] = [];
  const usedSlots = new Set<number>();
  for (let index = start; index < end; index++) {
    const slot = currentByIndex.get(index);
    if (slot === undefined) continue;
    kept.push({ index, slot });
    usedSlots.add(slot);
  }
  const capacity = Math.max(end - start,
    current.reduce((maximum, entry) => Math.max(maximum, entry.slot + 1), 0));
  const availableSlots: number[] = [];
  for (let slot = 0; slot < capacity; slot++) {
    if (!usedSlots.has(slot)) availableSlots.push(slot);
  }
  let availableIndex = 0;
  const result = [...kept];
  for (let index = start; index < end; index++) {
    if (currentByIndex.has(index)) continue;
    result.push({ index, slot: availableSlots[availableIndex++] });
  }
  // Keep DOM children in stable slot order: rows and cells are absolutely positioned,
  // so sorting by slot avoids parent.insertBefore() DOM moves on every scroll step.
  return result.sort((left, right) => left.slot - right.slot);
}

function rangesFor(element: HTMLElement, bufferScreens: number): {
  rows: VirtualRange;
  columns: VirtualRange;
} {
  return {
    rows: visibleRowRange(props.rows.length, ROW_HEIGHT, element.scrollTop,
      element.clientHeight, 0, bufferScreens),
    columns: visibleColumnRange(columnWidths.value, metrics.value,
      element.scrollLeft, element.clientWidth, GUTTER_WIDTH, bufferScreens)
  };
}

function budgetedRangesFor(element: HTMLElement, maximumBufferScreens: number): {
  rows: VirtualRange;
  columns: VirtualRange;
} {
  const maximum = Math.max(0, maximumBufferScreens);
  const visible = rangesFor(element, 0);
  if (maximum === 0) return visible;
  const requested = rangesFor(element, maximum);
  if (renderedCellCount(requested) <= MAX_RENDERED_CELLS) return requested;
  let low = 0;
  let high = maximum;
  let best = visible;
  for (let attempt = 0; attempt < 8; attempt++) {
    const candidateBuffer = (low + high) / 2;
    const candidate = rangesFor(element, candidateBuffer);
    if (renderedCellCount(candidate) <= MAX_RENDERED_CELLS) {
      best = candidate;
      low = candidateBuffer;
    } else {
      high = candidateBuffer;
    }
  }
  return best;
}

function renderedCellCount(ranges: { rows: VirtualRange; columns: VirtualRange }): number {
  return Math.max(0, ranges.rows.end - ranges.rows.start)
    * Math.max(0, ranges.columns.end - ranges.columns.start);
}

function applyWindow(nextRows: VirtualRange, nextColumns: VirtualRange): void {
  commitEditingCellOutside(nextRows, nextColumns);
  if (!sameRange(rowRange.value, nextRows)) {
    rowSlots.value = reuseRenderSlots(rowSlots.value, nextRows);
    rowRange.value = nextRows;
  }
  if (!sameRange(columnRange.value, nextColumns)) {
    columnSlots.value = reuseRenderSlots(columnSlots.value, nextColumns);
    columnRange.value = nextColumns;
  }
}

function commitEditingCellOutside(nextRows: VirtualRange, nextColumns: VirtualRange): void {
  const editing = props.editingCell;
  if (!editing || editingCommitRequested
      || nextRows.end <= nextRows.start || nextColumns.end <= nextColumns.start) return;
  // The edited row only needs to remain inside the rendered window. Scanning
  // a lazy projection of the entire result here defeats virtualization.
  let rowVisible = false, columnVisible = false;
  for (let index = nextRows.start; index < nextRows.end; index++) {
    if (props.rows[index]?.sourceIndex === editing.rowIndex) { rowVisible = true; break; }
  }
  for (let index = nextColumns.start; index < nextColumns.end; index++) {
    if (props.columns[index]?.sourceIndex === editing.columnIndex) { columnVisible = true; break; }
  }
  if (rowVisible && columnVisible) return;
  editingCommitRequested = true;
  emit("commit-edit", "viewport");
}

function refreshWindow(bufferScreens = props.bufferScreens): void {
  refreshFrame = 0;
  const element = viewport.value;
  if (!element) return;
  const next = budgetedRangesFor(element, bufferScreens);
  applyWindow(next.rows, next.columns);
}

function scheduleWindowRefresh(): void {
  if (!refreshFrame) refreshFrame = requestFrame(() => refreshWindow());
}

function cancelWindowRefresh(): void {
  if (refreshFrame) { cancelFrame(refreshFrame); refreshFrame = 0; }
}

function handleScroll(): void {
  const element = viewport.value;
  if (!element) return;
  if (pendingInitialPosition) { restoreInitialScrollPosition(); return; }
  scheduleScrollPositionPublish();
  syncHeaderScroll();
  extendWheelScroll();
  const visible = rangesFor(element, 0);
  if (!containsRange(rowRange.value, visible.rows)
      || !containsRange(columnRange.value, visible.columns)) {
    if (refreshFrame) {
      cancelFrame(refreshFrame);
      refreshFrame = 0;
    }
    // The viewport jumped past the rendered window (scrollbar drag, fast wheel/trackpad).
    // Render only a thin margin now so each frame stays cheap on slow machines, and
    // restore the full buffer once scrolling settles.
    refreshWindow(Math.min(props.bufferScreens, ACTIVE_SCROLL_BUFFER_SCREENS));
    scheduleBufferRestore();
    return;
  }
  if (bufferRestoreTimer) { scheduleBufferRestore(); return; }
  const safe = budgetedRangesFor(element, props.bufferScreens / 2);
  if (!containsRange(rowRange.value, safe.rows)
      || !containsRange(columnRange.value, safe.columns)) {
    scheduleWindowRefresh();
  }
}

const ACTIVE_SCROLL_BUFFER_SCREENS = 0.25;
const BUFFER_RESTORE_DELAY_MS = 140;
let bufferRestoreTimer: ReturnType<typeof setTimeout> | undefined;
function scheduleBufferRestore(): void {
  clearTimeout(bufferRestoreTimer);
  bufferRestoreTimer = setTimeout(() => {
    bufferRestoreTimer = undefined;
    if (!unmounted) refreshWindow();
  }, BUFFER_RESTORE_DELAY_MS);
}

function sameRange(left: VirtualRange, right: VirtualRange): boolean {
  return left.start === right.start && left.end === right.end;
}

function headerCellStyle(index: number): string {
  return `left: ${metrics.value.offsets[index]}px; width: ${props.columns[index].width}px`;
}

function cellStyle(index: number): string {
  return `left: ${GUTTER_WIDTH + metrics.value.offsets[index]}px; width: ${Math.max(0, props.columns[index].width - 6)}px`;
}

const vFocus = {
  mounted(element: HTMLInputElement) { element.focus(); element.select(); }
};

function delegatedTarget(event: Event): HTMLElement | undefined {
  let source = event.target instanceof Element ? event.target : null;
  if (wheelTimer && event instanceof MouseEvent) {
    // Rows ignore the pointer while wheel-scrolling; resume and resolve the real cell under it.
    clearTimeout(wheelTimer);
    endWheelScroll();
    source = document.elementFromPoint(event.clientX, event.clientY) ?? source;
  }
  const target = source ? source.closest<HTMLElement>("[data-grid-kind]") : null;
  return target && viewport.value?.contains(target) ? target : undefined;
}

function detectScrollbarPointerDown(event: PointerEvent): void {
  const element = viewport.value;
  if (event.button !== 0 || !element || !isScrollbarHit(element, event)) return;
  scrollbarDragging.value = true;
  lastPointerKey = "";
  window.removeEventListener("pointerup", finishScrollbarDrag, true);
  window.removeEventListener("pointercancel", finishScrollbarDrag, true);
  window.addEventListener("pointerup", finishScrollbarDrag, { capture: true, once: true });
  window.addEventListener("pointercancel", finishScrollbarDrag, { capture: true, once: true });
}

function isScrollbarHit(element: HTMLElement, event: PointerEvent): boolean {
  const bounds = element.getBoundingClientRect();
  const nativeVerticalWidth = Math.max(0, element.offsetWidth - element.clientWidth);
  const nativeHorizontalHeight = Math.max(0, element.offsetHeight - element.clientHeight);
  const verticalSize = Math.max(SCROLLBAR_HIT_SIZE, nativeVerticalWidth);
  const horizontalSize = Math.max(SCROLLBAR_HIT_SIZE, nativeHorizontalHeight);
  const vertical = element.scrollHeight > element.clientHeight
    && event.clientX >= bounds.right - verticalSize && event.clientX <= bounds.right;
  const horizontal = element.scrollWidth > element.clientWidth
    && event.clientY >= bounds.bottom - horizontalSize && event.clientY <= bounds.bottom;
  return vertical || horizontal;
}

function finishScrollbarDrag(): void {
  scrollbarDragging.value = false;
  lastPointerKey = "";
  window.removeEventListener("pointerup", finishScrollbarDrag, true);
  window.removeEventListener("pointercancel", finishScrollbarDrag, true);
}

function interactionsSuspended(): boolean {
  return scrollbarDragging.value;
}

function delegatePointerDown(event: PointerEvent): void {
  if (interactionsSuspended()) return;
  const target = delegatedTarget(event);
  if (!target) return;
  // A new drag may start on the same cell that was last hovered. Reset the
  // deduplication key so the first pointer-enter during the drag is not
  // swallowed by the previous gesture.
  lastPointerKey = "";
  if (target.dataset.gridKind === "row") {
    emit("row-pointerdown", event, Number(target.dataset.gridSource));
    return;
  }
  emit("cell-pointerdown", event, Number(target.dataset.gridRow), Number(target.dataset.gridColumn));
}

function delegatePointerOver(event: PointerEvent): void {
  if (interactionsSuspended()) return;
  // Synthetic pointerover (when pointer-events: none takes effect) and minor
  // pointer jitter while wheel-scrolling must not prematurely cancel wheel mode
  // or force a synchronous hit-test via elementFromPoint.
  if (wheelTimer && !event.buttons) return;
  const target = delegatedTarget(event);
  if (!target) return;
  const key = target.dataset.gridKind === "row"
    ? `r:${target.dataset.gridSource}`
    : `c:${target.dataset.gridRow}:${target.dataset.gridColumn}`;
  if (key === lastPointerKey) return;
  lastPointerKey = key;
  if (target.dataset.gridKind === "row") {
    emit("row-pointerenter", Number(target.dataset.gridSource));
    return;
  }
  emit("cell-pointerenter", Number(target.dataset.gridRow), Number(target.dataset.gridColumn));
}

function delegatePointerMove(event: PointerEvent): void {
  // Pointer capture/drag implementations do not always emit pointerover when
  // crossing a virtual cell. Reuse the same stable target delegation for
  // pointermove so rectangular selection remains continuous.
  delegatePointerOver(event);
}

function delegateContextMenu(event: MouseEvent): void {
  if (interactionsSuspended()) return;
  const target = delegatedTarget(event);
  if (!target) return;
  if (target.dataset.gridKind === "row") {
    emit("row-contextmenu", event, Number(target.dataset.gridSource));
    return;
  }
  const rowIndex = Number(target.dataset.gridRow);
  emit("cell-contextmenu", event, rowIndex, Number(target.dataset.gridColumn), props.rows[rowIndex]);
}

function delegateDoubleClick(event: MouseEvent): void {
  if (interactionsSuspended()) return;
  const target = delegatedTarget(event);
  if (!target || target.dataset.gridKind !== "cell") return;
  const rowIndex = Number(target.dataset.gridRow);
  emit("cell-dblclick", rowIndex, Number(target.dataset.gridColumn), props.rows[rowIndex]);
}

function handleHeaderDoubleClick(event: MouseEvent): void {
  if (interactionsSuspended()) return;
  if (!(event.target instanceof Element) || !event.target.closest(".result-row-number-header")) return;
  event.preventDefault();
  emit("select-all");
}

function getScrollPosition(): ResultGridScrollPosition {
  return { left: viewport.value?.scrollLeft ?? 0, top: viewport.value?.scrollTop ?? 0 };
}

const SCROLL_PUBLISH_DELAY_MS = 150;
let scrollPublishTimer: ReturnType<typeof setTimeout> | undefined;
function publishScrollPosition(): void {
  clearTimeout(scrollPublishTimer);
  scrollPublishTimer = undefined;
  if (!pendingInitialPosition) emit("scroll-position-change", getScrollPosition(), props.scrollIdentity);
}
function scheduleScrollPositionPublish(): void {
  if (pendingInitialPosition) return;
  clearTimeout(scrollPublishTimer);
  scrollPublishTimer = setTimeout(() => {
    scrollPublishTimer = undefined;
    if (!unmounted) publishScrollPosition();
  }, SCROLL_PUBLISH_DELAY_MS);
}

function restoreInitialScrollPosition(): boolean {
  const element = viewport.value;
  if (unmounted || !pendingInitialPosition || !element?.clientWidth || !element.clientHeight) return false;
  setScrollPosition(pendingInitialPosition);
  return true;
}

function setScrollPosition(position: ResultGridScrollPosition): void {
  const element = viewport.value;
  if (!element || unmounted) return;
  pendingInitialPosition = undefined;
  cancelWindowRefresh();
  element.scrollLeft = clampScroll(position.left, GUTTER_WIDTH + metrics.value.totalWidth, element.clientWidth);
  element.scrollTop = clampScroll(position.top, props.rows.length * ROW_HEIGHT, element.clientHeight);
  syncHeaderScroll();
  updateViewportMeasurements();
  refreshWindow();
  publishScrollPosition();
}

function scrollCellIntoView(rowIndex: number, columnIndex: number): void {
  const element = viewport.value;
  const column = props.columns[columnIndex];
  if (!element || rowIndex < 0 || rowIndex >= props.rows.length || !column) return;
  const rowTop = rowIndex * ROW_HEIGHT;
  const rowBottom = rowTop + ROW_HEIGHT;
  const columnLeft = metrics.value.offsets[columnIndex];
  const columnRight = columnLeft + column.width;
  const availableWidth = Math.max(0, element.clientWidth - GUTTER_WIDTH);
  let nextTop = element.scrollTop;
  let nextLeft = element.scrollLeft;
  if (rowTop < nextTop) nextTop = rowTop;
  else if (rowBottom > nextTop + element.clientHeight) nextTop = rowBottom - element.clientHeight;
  if (column.width > availableWidth || columnLeft < nextLeft) nextLeft = columnLeft;
  else if (columnRight > nextLeft + availableWidth) nextLeft = columnRight - availableWidth;
  if (nextTop === element.scrollTop && nextLeft === element.scrollLeft) return;
  setScrollPosition({ left: nextLeft, top: nextTop });
}

function scrollToColumn(columnIndex: number): void {
  const element = viewport.value;
  const column = props.columns[columnIndex];
  if (!element || !column) return;
  const availableWidth = Math.max(0, element.clientWidth - GUTTER_WIDTH);
  const left = metrics.value.offsets[columnIndex]
    - Math.max(0, (availableWidth - column.width) / 2);
  setScrollPosition({ left, top: element.scrollTop });
  highlightTarget(column.sourceIndex);
}

function scrollToRow(rowIndex: number): void {
  const element = viewport.value;
  const row = props.rows[rowIndex];
  if (!element || !row) return;
  const top = rowIndex * ROW_HEIGHT - Math.max(0, (element.clientHeight - ROW_HEIGHT) / 2);
  setScrollPosition({ left: element.scrollLeft, top });
  highlightTarget(undefined, row.sourceIndex);
}

function normalizeScrollPosition(): void {
  const element = viewport.value;
  if (!element || unmounted) return;
  if (pendingInitialPosition) { restoreInitialScrollPosition(); return; }
  cancelWindowRefresh();
  element.scrollLeft = clampScroll(element.scrollLeft,
    GUTTER_WIDTH + metrics.value.totalWidth, element.clientWidth);
  element.scrollTop = clampScroll(element.scrollTop, props.rows.length * ROW_HEIGHT, element.clientHeight);
  syncHeaderScroll();
  updateViewportMeasurements();
  refreshWindow();
  publishScrollPosition();
}

function updateViewportMeasurements(): void {
  const element = viewport.value;
  if (!element) return;
  verticalScrollbarWidth.value = element.offsetWidth > 0
    ? Math.max(0, element.offsetWidth - element.clientWidth)
    : 0;
}

function handleViewportResize(): void {
  if (restoreInitialScrollPosition()) return;
  updateViewportMeasurements();
  scheduleWindowRefresh();
}

function requestFrame(callback: FrameRequestCallback): number {
  return typeof window.requestAnimationFrame === "function"
    ? window.requestAnimationFrame(callback)
    : window.setTimeout(() => callback(performance.now()), 16);
}

function cancelFrame(frame: number): void {
  if (typeof window.cancelAnimationFrame === "function") window.cancelAnimationFrame(frame);
  else window.clearTimeout(frame);
}

watch([() => props.rows.length, () => props.columns.map((column) => `${column.key}:${column.width}`).join(","),
  () => props.headerHeight, () => props.bufferScreens], () => void nextTick(normalizeScrollPosition));
watch(() => props.editingCell, () => { editingCommitRequested = false; });

onMounted(() => {
  const element = viewport.value;
  if (typeof ResizeObserver !== "undefined" && element) {
    resizeObserver = new ResizeObserver(handleViewportResize);
    resizeObserver.observe(element);
  }
  updateViewportMeasurements();
  syncHeaderScroll();
  if (!restoreInitialScrollPosition()) refreshWindow();
  void nextTick(() => restoreInitialScrollPosition());
});

onBeforeUnmount(() => {
  publishScrollPosition();
  unmounted = true;
  clearTimeout(highlightTimer);
  clearTimeout(wheelTimer);
  clearTimeout(bufferRestoreTimer);
  resizeObserver?.disconnect();
  if (refreshFrame) cancelFrame(refreshFrame);
  finishScrollbarDrag();
});

defineExpose({ getScrollPosition, setScrollPosition, scrollCellIntoView, scrollToColumn, scrollToRow });
</script>

<style scoped>
.result-column-jump-highlight::after { content: ""; position: absolute; inset: 0; pointer-events: none; background: color-mix(in srgb, var(--db-accent) 20%, transparent); box-shadow: inset 0 0 0 2px var(--db-accent); z-index: 3; }
.result-field-jump-highlight { box-shadow: inset 0 0 0 2px var(--db-accent); }
.result-field-jump-highlight .result-cell { background: color-mix(in srgb, var(--db-accent) 18%, var(--db-result-bg)); }
.result-virtual-grid {
  position: relative;
  display: flex;
  width: 100%;
  height: 100%;
  min-height: 0;
  flex-direction: column;
}
.result-virtual-grid__viewport {
  font-family: var(--db-result-font-family);
  font-size: var(--db-result-font-size);
  font-weight: var(--db-result-cell-font-weight);
  font-style: var(--db-result-cell-font-style);
  font-variant-numeric: tabular-nums;
  position: relative;
  width: 100%;
  min-height: 0;
  flex: 1;
  overflow: auto;
  contain: layout paint style;
  scrollbar-width: thin;
  background: var(--db-result-bg);
}
.result-virtual-grid__canvas { position: relative; }
.result-virtual-grid__header {
  position: relative;
  z-index: 5;
  width: 100%;
  flex: none;
  overflow: hidden;
  background: var(--db-result-header-bg);
  color: var(--db-result-header-color);
  font-family: var(--db-result-font-family);
  font-size: var(--db-result-font-size);
  font-weight: var(--db-result-header-font-weight);
  font-style: var(--db-result-header-font-style);
}
.result-virtual-grid__header-viewport {
  position: absolute;
  top: 0;
  bottom: 0;
  left: 34px;
  overflow: hidden;
}
.result-virtual-grid__header-canvas {
  position: relative;
  transform-origin: left top;
  will-change: transform;
}
.result-virtual-grid__header-cell {
  position: absolute;
  top: 0;
  height: 100%;
  overflow: hidden;
}
.result-virtual-grid__row {
  position: absolute;
  left: 0;
  width: 100%;
  height: 32px;
  border-bottom: 1px solid var(--db-border-soft);
}
.result-virtual-grid__row.result-row-striped { background: var(--db-result-stripe-bg); }
.result-virtual-grid__row:hover { background: var(--db-result-selection-bg); }
.result-virtual-grid.is-scrollbar-dragging .result-virtual-grid__row:hover,
.result-virtual-grid.is-wheel-scrolling .result-virtual-grid__row:hover { background: transparent; }
.result-virtual-grid__row.result-row-selected,
.result-virtual-grid__row.result-row-selected:hover { background: var(--db-result-selection-bg); }
.result-virtual-grid__row.result-row-inserted { background: color-mix(in srgb, var(--el-color-success) 10%, transparent); }
.result-virtual-grid__row.result-row-inserted-applied { background: color-mix(in srgb, var(--el-color-success) 6%, transparent); }
.result-virtual-grid__row.result-row-deleted { background: color-mix(in srgb, var(--el-color-danger) 9%, transparent); opacity: .72; }
.result-virtual-grid__row.result-row-deleted .result-cell { text-decoration: line-through; }
.result-virtual-grid.is-scrollbar-dragging .result-virtual-grid__row,
.result-virtual-grid.is-wheel-scrolling .result-virtual-grid__row { pointer-events: none; }
.result-virtual-grid__gutter {
  position: sticky;
  z-index: 3;
  left: 0;
  width: 34px;
}
.result-virtual-grid__header .result-virtual-grid__gutter {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 100%;
  position: absolute;
  z-index: 6;
  top: 0;
  left: 0;
  width: 34px;
  background: color-mix(in srgb, var(--db-result-header-bg) 94%, var(--db-result-header-color) 6%);
  cursor: pointer;
}
.result-virtual-grid__row .result-virtual-grid__gutter {
  position: sticky;
  z-index: 3;
  left: 0;
  background: color-mix(in srgb, var(--db-result-bg) 97%, var(--db-result-row-number-color) 3%);
}
.result-virtual-grid__row.result-row-striped .result-virtual-grid__gutter {
  background: color-mix(in srgb, var(--db-result-stripe-bg) 97%, var(--db-result-row-number-color) 3%);
}
.result-virtual-grid__row:hover .result-virtual-grid__gutter,
.result-virtual-grid__row.result-row-selected .result-virtual-grid__gutter {
  background: color-mix(in srgb, var(--db-result-bg) 90%, var(--db-result-selection-bg) 10%);
}
.result-virtual-grid.is-scrollbar-dragging .result-virtual-grid__row:hover .result-virtual-grid__gutter,
.result-virtual-grid.is-wheel-scrolling .result-virtual-grid__row:hover .result-virtual-grid__gutter {
  background: color-mix(in srgb, var(--db-result-bg) 97%, var(--db-result-row-number-color) 3%);
}
.result-virtual-grid__gutter::after {
  position: absolute;
  top: 0;
  right: 0;
  bottom: 0;
  width: 1px;
  background: var(--db-row-gutter-divider);
  content: "";
  pointer-events: none;
}
.result-virtual-grid__cell {
  position: absolute;
  top: 2px;
}
/* A rounded overflow clip on every cell costs paint time; only round cells that draw a background.
   Doubled class outranks the shared `.result-cell` geometry rule declared later in this block. */
.result-cell.result-virtual-grid__cell { border-radius: 0; }
.result-cell.result-virtual-grid__cell:is(.selected, .column-selected, .focused, .result-cell-readonly, .result-cell-compared,
  .result-cell-pending, .result-cell-posted, .result-cell-error) {
  border-radius: 6px;
}
.result-cell-editor {
  box-sizing: border-box;
  width: 100%;
  height: 26px;
  border: 1px solid var(--db-result-selection-border);
  border-radius: 3px;
  outline: 0;
  background: var(--db-result-bg) !important;
  color: var(--db-result-cell-color) !important;
  font-family: var(--db-result-font-family) !important;
  font-size: var(--db-result-font-size) !important;
  font-weight: var(--db-result-cell-font-weight) !important;
  font-style: var(--db-result-cell-font-style) !important;
}
.result-cell-readonly {
  background: color-mix(in srgb, var(--db-result-header-bg) 72%, var(--db-result-bg) 28%);
  color: var(--db-result-header-color);
}
.result-virtual-grid__cell.result-cell.null-value {
  color: var(--db-result-null-color) !important;
  font-weight: var(--db-result-null-font-weight) !important;
  font-style: var(--db-result-null-font-style) !important;
}
.result-virtual-grid__cell.result-cell.binary-value {
  color: var(--db-result-binary-color) !important;
  font-weight: var(--db-result-binary-font-weight) !important;
  font-style: var(--db-result-binary-font-style) !important;
}
.result-virtual-grid__cell.result-cell.focused {
  outline: 2px solid var(--db-result-selection-border);
  outline-offset: -1px;
}
.result-virtual-grid__cell.result-cell.result-cell-compared {
  background: var(--db-result-compare-highlight-bg);
}
.result-cell-pending {
  background: color-mix(in srgb, var(--db-warning) 20%, transparent);
  box-shadow: inset 3px 0 0 var(--db-warning);
}
.result-cell-posted {
  background: color-mix(in srgb, var(--db-accent) 14%, transparent);
  box-shadow: inset 3px 0 0 var(--db-accent);
}
.result-cell-error {
  background: color-mix(in srgb, var(--el-color-danger) 13%, transparent);
  box-shadow: inset 0 0 0 1px var(--el-color-danger);
}
.result-virtual-grid__footer { flex: none; }
.result-virtual-grid__viewport::-webkit-scrollbar { width: 8px; height: 8px; }
.result-virtual-grid__viewport::-webkit-scrollbar-thumb {
  border: 2px solid transparent;
  border-radius: 8px;
  background: color-mix(in srgb, var(--db-muted) 48%, transparent);
  background-clip: padding-box;
}

/* Cell geometry belongs to the grid, including when rendered in floating panels. */
.result-cell {
  display: block;
  width: calc(100% - 6px);
  height: 27px;
  margin: 2px 3px;
  padding: 0 7px;
  overflow: hidden;
  border-radius: 6px;
  font-family: var(--db-result-font-family);
  font-size: var(--db-result-font-size);
  font-weight: var(--db-result-cell-font-weight);
  font-style: var(--db-result-cell-font-style);
  color: var(--db-result-cell-color);
  font-variant-numeric: tabular-nums;
  text-overflow: ellipsis;
  white-space: nowrap;
  line-height: 27px;
  cursor: cell;
  user-select: none;
}
.result-cell.selected { outline: 1.5px solid var(--db-result-selection-border); background: var(--db-result-selection-bg); }
.result-cell.column-selected { background: var(--db-result-selection-bg); }
.result-row-number {
  position: relative; display: block; width: 100%; height: 32px; margin: 0; border: 0; border-radius: 0;
  background: var(--db-row-gutter-bg);
  color: var(--db-result-row-number-color); font-family: var(--db-result-font-family); font-size: var(--db-result-font-size);
  font-weight: var(--db-result-row-number-font-weight); font-style: var(--db-result-row-number-font-style); line-height: 32px; text-align: center; user-select: none; cursor: default;
}
.result-row-number-header { background: var(--db-result-header-bg); color: var(--db-result-header-color); font-weight: var(--db-result-header-font-weight); cursor: pointer; }
.result-row-number:not(.result-row-number-header) { cursor: pointer; }
.result-virtual-grid__row:hover .result-row-number { color: var(--db-text-secondary); }
.result-row-number.selected { outline: 0; background: var(--db-row-gutter-bg); color: var(--db-accent); font-weight: 600; }
.result-row-number.selected::before {
  content: ""; position: absolute; top: 5px; bottom: 5px; left: 0; width: 2px;
  border-radius: 0 2px 2px 0; background: var(--db-accent);
}
</style>
