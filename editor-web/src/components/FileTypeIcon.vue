<template><component :is="visual.icon" class="file-type-icon" :style="{ '--file-icon-light': visual.light, '--file-icon-dark': visual.dark }" /></template>
<script setup lang="ts">
import { computed } from "vue";
import { fileTypeVisual } from "../files/fileTypeIcons";
const props = defineProps<{ name: string }>();
const visual = computed(() => fileTypeVisual(props.name));
</script>
<style>
.file-type-icon { color:var(--file-icon-light); width:16px; height:16px; }
html[data-theme="dark"] .file-type-icon { color:var(--file-icon-dark); }
</style>
