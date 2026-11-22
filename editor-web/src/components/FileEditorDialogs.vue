<template>
  <el-dialog :model-value="Boolean(conflict)" title="磁盘文件已修改" width="min(480px, calc(100vw - 32px))" append-to-body @close="resolveConflict('cancel')">
    <p>文件已被其他程序修改。请选择如何处理当前编辑内容。</p>
    <template #footer>
      <el-button @click="resolveConflict('cancel')">取消</el-button>
      <el-button @click="resolveConflict('reload')">重新加载</el-button>
      <el-button @click="resolveConflict('save-as')">另存为</el-button>
      <el-button type="warning" @click="resolveConflict('overwrite')">覆盖磁盘文件</el-button>
    </template>
  </el-dialog>
  <el-dialog :model-value="Boolean(target)" title="另存为" width="min(480px, calc(100vw - 32px))" append-to-body @close="resolveTarget()">
    <el-form label-position="top" @submit.prevent="acceptTarget">
      <el-form-item label="文件工作区"><el-select v-model="rootId"><el-option v-for="root in roots.filter(r => r.online)" :key="root.id" :label="root.name" :value="root.id" /></el-select></el-form-item>
      <el-form-item label="相对文件路径"><el-input v-model="path" placeholder="例如 scripts/query.sql" /></el-form-item>
      <p>父文件夹必须存在，目标同名文件不会覆盖。</p>
    </el-form>
    <template #footer><el-button @click="resolveTarget()">取消</el-button><el-button type="primary" :disabled="!rootId || !path.trim()" @click="acceptTarget">保存</el-button></template>
  </el-dialog>
</template>
<script setup lang="ts">
import { onBeforeUnmount, ref, shallowRef } from "vue";
import type { FileRoot } from "../files/workspaceFiles";
defineProps<{ roots: FileRoot[] }>();
export type ConflictChoice = "reload" | "overwrite" | "save-as" | "cancel";
const conflict = shallowRef<((value: ConflictChoice) => void)>();
const target = shallowRef<((value?: { rootId: string; path: string }) => void)>();
const rootId = ref(""), path = ref("");
function resolveConflict(value: ConflictChoice): void { const done = conflict.value; conflict.value = undefined; done?.(value); }
function resolveTarget(value?: { rootId: string; path: string }): void { const done = target.value; target.value = undefined; done?.(value); }
function acceptTarget(): void { if (rootId.value && path.value.trim()) resolveTarget({ rootId: rootId.value, path: path.value.trim() }); }
defineExpose({
  chooseConflict: () => { resolveConflict("cancel"); return new Promise<ConflictChoice>(resolve => { conflict.value = resolve; }); },
  chooseTarget: (initialRoot: string, initialPath: string) => {
    resolveTarget(); rootId.value = initialRoot; path.value = initialPath;
    return new Promise<{ rootId: string; path: string } | undefined>(resolve => { target.value = resolve; });
  },
});
onBeforeUnmount(() => { resolveConflict("cancel"); resolveTarget(); });
</script>
