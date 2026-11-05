<template>
  <div class="folder-color-field">
    <el-icon :style="{ color: modelValue || inheritedColor || 'var(--db-muted)' }" :size="24"><FolderIcon /></el-icon>
    <el-color-picker :model-value="modelValue || null" :predefine="FOLDER_PALETTE" color-format="hex" :show-alpha="false" aria-label="文件夹颜色" @update:model-value="emit('update:modelValue', $event || '')" />
    <el-button text size="small" @click="emit('update:modelValue', '')">{{ root ? '恢复默认颜色' : '恢复继承颜色' }}</el-button>
  </div>
</template>
<script setup lang="ts">
import { FolderIcon } from "../icons";
import { FOLDER_PALETTE } from "../files/folderColors";
defineProps<{ modelValue: string; root?: boolean; inheritedColor?: string }>();
const emit = defineEmits<{ 'update:modelValue': [color: string] }>();
</script>
<style scoped>.folder-color-field { display:flex; align-items:center; gap:12px; }</style>
