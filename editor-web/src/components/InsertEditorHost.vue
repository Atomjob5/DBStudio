<template>
  <Teleport to="body">
    <TransitionGroup name="floating-window">
      <InsertValuesPanel v-for="entry in windows" :key="entry.id" :request="entry.request"
        :source-version="entry.version" :released="entry.released" :opacity="opacity"
        @close="remove(entry.id)" @update:opacity="$emit('update:opacity', $event)"
        @save-opacity="$emit('save-opacity', $event)" :ref="(panel) => setPanel(entry.id, panel)" />
    </TransitionGroup>
  </Teleport>
</template>

<script setup lang="ts">
import { onBeforeUnmount, reactive } from "vue";
import type { InsertEditorOpenRequest } from "../insertEditor";
import InsertValuesPanel from "./InsertValuesPanel.vue";

defineProps<{ opacity: number }>();
defineEmits<{ "update:opacity": [value: number]; "save-opacity": [value: number] }>();
const windows = reactive<{ id: string; request: InsertEditorOpenRequest; version: number; released: boolean }[]>([]);
type Panel = { activate: (x: number, y: number) => void; closeTransient: () => void };
const panels = new Map<string, Panel>();
function setPanel(id: string, panel: unknown): void {
  if (panel) panels.set(id, panel as Panel); else panels.delete(id);
}
function open(request: InsertEditorOpenRequest): void {
  const existing = windows.find(entry => entry.request.snapshot.modelKey === request.snapshot.modelKey
    && entry.request.read()?.statement.range.start === request.snapshot.statement.range.start);
  if (existing) { panels.get(existing.id)?.activate(request.x, request.y); request.dispose(); return; }
  closeTransient();
  windows.push({ id: crypto.randomUUID(), request, version: request.snapshot.versionId, released: false });
}
function remove(id: string): void {
  const index = windows.findIndex(entry => entry.id === id);
  if (index < 0) return;
  windows[index].request.dispose(); windows.splice(index, 1);
}
function closeTransient(): void { [...panels.values()].forEach(panel => panel.closeTransient()); }
function sourceChanged(modelKey: string, version: number): void {
  windows.filter(entry => entry.request.snapshot.modelKey === modelKey).forEach(entry => { entry.version = version; });
}
function sourceReleased(modelKey: string): void {
  windows.filter(entry => entry.request.snapshot.modelKey === modelKey).forEach(entry => { entry.released = true; });
}
onBeforeUnmount(() => windows.forEach(entry => entry.request.dispose()));
defineExpose({ open, closeTransient, sourceChanged, sourceReleased });
</script>
