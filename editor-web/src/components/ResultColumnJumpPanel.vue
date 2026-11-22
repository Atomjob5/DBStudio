<template>
  <aside class="column-jump-panel" aria-label="跳转列面板" @keydown.stop="handleKeydown" @pointermove.stop>
    <header>
      <el-icon><JumpColumnIcon /></el-icon><strong>跳转列</strong>
      <IconTooltip :content="pinned ? '取消固定跳转列面板' : '固定跳转列面板'">
        <el-button text :icon="pinned ? UnpinIcon : PinIcon" :type="pinned ? 'primary' : 'default'"
                   :aria-pressed="pinned" aria-label="固定跳转列面板" @click="$emit('update:pinned', !pinned)" />
      </IconTooltip>
      <el-button text :icon="CloseIcon" aria-label="关闭跳转列面板" @click="$emit('close')" />
    </header>
    <el-input :clear-icon="ClearIcon" ref="search" class="column-jump-search" :model-value="query" :prefix-icon="SearchIcon" clearable
              placeholder="搜索列/注释..." aria-label="搜索跳转列"
              @update:model-value="$emit('update:query', $event)" />
    <div ref="list" class="column-jump-list" aria-label="可跳转列">
      <button v-for="(column, index) in filteredColumns" :key="column.index" type="button"
              class="column-jump-item" :class="{ active: index === selectedIndex }"
              :data-column-index="column.index" @pointerenter="selectedIndex = index"
              @focus="selectedIndex = index" @click="$emit('jump', column.index)">
        <span class="column-jump-name" :title="column.label">{{ column.label }}</span>
        <small>#{{ column.index + 1 }}</small>
        <span v-if="column.remarks" class="column-jump-remarks" :title="column.remarks">{{ column.remarks }}</span>
      </button>
      <div v-if="!filteredColumns.length" class="column-jump-empty" role="status">没有匹配的列</div>
    </div>
  </aside>
</template>

<script setup lang="ts">
import {
  ClearIcon, CloseIcon, JumpColumnIcon, PinIcon, SearchIcon, UnpinIcon
} from "../icons";
import { computed, nextTick, ref, watch } from "vue";
import { matchesColumnQuery, type ColumnOption } from "../columnFilter";
import IconTooltip from "./IconTooltip.vue";

const props = defineProps<{ columns: ColumnOption[]; query: string; pinned: boolean }>();
const emit = defineEmits<{
  "update:query": [query: string]; "update:pinned": [pinned: boolean];
  jump: [sourceIndex: number]; close: [];
}>();
const search = ref<{ focus: () => void }>();
const list = ref<HTMLElement>();
const selectedIndex = ref(0);
const filteredColumns = computed(() => props.columns.filter(column => matchesColumnQuery(column, props.query)));

function focusSearch(): void { search.value?.focus(); }

function revealSelection(): void {
  void nextTick(() => list.value?.querySelectorAll("button")[selectedIndex.value]?.scrollIntoView?.({ block: "nearest" }));
}
function handleKeydown(event: KeyboardEvent): void {
  if (event.isComposing) return;
  if (event.key === "Escape") { event.preventDefault(); emit("close"); return; }
  // Buttons retain their native Enter behavior (including pin, close and clear).
  if (event.key === "Enter" && event.target instanceof HTMLInputElement) {
    event.preventDefault();
    const column = filteredColumns.value[selectedIndex.value];
    if (column) emit("jump", column.index);
  } else if (event.key === "ArrowDown" || event.key === "ArrowUp") {
    event.preventDefault();
    const count = filteredColumns.value.length;
    if (!count) return;
    selectedIndex.value = (selectedIndex.value + (event.key === "ArrowDown" ? 1 : -1) + count) % count;
    search.value?.focus();
    revealSelection();
  }
}
watch(() => props.query, () => { selectedIndex.value = 0; revealSelection(); });
watch(filteredColumns, columns => { selectedIndex.value = Math.min(selectedIndex.value, Math.max(0, columns.length - 1)); });
defineExpose({ focusSearch });
</script>

<style scoped>
.column-jump-panel { box-sizing: border-box; flex: 0 0 min(280px, 45%); width: 280px; min-width: 0; min-height: 0; display: flex; flex-direction: column; border-left: 1px solid var(--db-border); background: var(--db-panel); color: var(--db-text); font-size: 12px; }
header { display: flex; align-items: center; gap: 6px; padding: 4px 8px; border-bottom: 1px solid var(--db-border); }
header strong { flex: 1; font-weight: 600; }
header :deep(.el-button) { margin: 0; padding: 5px; }
.column-jump-search { box-sizing: border-box; padding: 8px; }
.column-jump-list { flex: 1; min-height: 0; overflow: auto; margin: 0 8px 8px; border: 1px solid var(--db-border); border-radius: 8px; }
.column-jump-item { display: grid; grid-template-columns: minmax(0, 1fr) auto; gap: 4px 8px; width: 100%; border: 0; padding: 8px; text-align: left; background: transparent; color: inherit; font: inherit; cursor: pointer; }
.column-jump-item.active, .column-jump-item:hover { background: var(--db-accent-soft); }
.column-jump-item:focus-visible { outline: 1px solid var(--db-accent); outline-offset: -1px; }
.column-jump-name, .column-jump-remarks { overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
.column-jump-remarks { grid-column: 1 / -1; }
small, .column-jump-remarks, .column-jump-empty { color: var(--db-text-secondary); }
small { font-variant-numeric: tabular-nums; }
.column-jump-empty { padding: 16px 8px; text-align: center; }
</style>
