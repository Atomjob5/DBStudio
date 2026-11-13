<template>
  <teleport to="body">
    <div v-if="visible" ref="host" class="file-manager-menu" @contextmenu.prevent :style="{ left: `${position.x}px`, top: `${position.y}px`, visibility: position.ready ? 'visible' : 'hidden' }">
      <el-menu ref="navigation" role="menu" aria-label="文件操作" :collapse="true" :collapse-transition="false" :default-active="''" @select="choose" @open="sortOpen = true" @close="sortOpen = false">
        <el-menu-item v-for="action in actions" :key="action.id" :index="action.id" :disabled="action.disabled"
          :class="{ 'file-menu-divider': action.id === 'delete' }">{{ action.label }}</el-menu-item>
        <el-sub-menu v-if="showSort" index="sort" popper-class="file-manager-sort-popup" :show-timeout="100" :hide-timeout="220"
          :popper-style="{ zIndex: 4001 }">
          <template #title><span>排序</span></template>
          <el-menu-item v-for="field in FILE_SORT_FIELDS" :key="field.value" :index="`field:${field.value}`"
            role="menuitemradio" :aria-checked="sortField === field.value">
            <span>{{ field.label }}</span><span class="file-menu-check" aria-hidden="true">{{ sortField === field.value ? '✓' : '' }}</span>
          </el-menu-item>
          <el-menu-item v-for="direction in directions" :key="direction.value" :index="`direction:${direction.value}`"
            :class="{ 'file-menu-divider': direction.value === 'asc' }" role="menuitemradio" :aria-checked="sortDirection === direction.value">
            <span>{{ direction.label }}</span><span class="file-menu-check" aria-hidden="true">{{ sortDirection === direction.value ? '✓' : '' }}</span>
          </el-menu-item>
        </el-sub-menu>
      </el-menu>
    </div>
  </teleport>
</template>

<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, watch } from 'vue';
import type { MenuInstance } from 'element-plus';
import { fitContextMenuPosition } from '../contextMenuPosition';
import { FILE_SORT_FIELDS, type FileSortField, type FileSortDirection } from '../files/fileTreePresentation';
const props = defineProps<{ visible: boolean; x: number; y: number; actions: Array<{ id: string; label: string; disabled?: boolean }>;
  showSort: boolean; sortField: FileSortField; sortDirection: FileSortDirection }>();
const emit = defineEmits<{ close: [restoreFocus?: boolean]; command: [command: string]; sort: [command: string] }>();
const directions = [{ value: 'asc', label: '升序' }, { value: 'desc', label: '降序' }];
const host = ref<HTMLElement>(), navigation = ref<MenuInstance>();
const position = ref({ x: 0, y: 0, ready: false });
const sortOpen = ref(false);
let version = 0;
function choose(command: string): void {
  if (command.startsWith('field:')) emit('sort', `${command.slice(6)}:${props.sortDirection}`);
  else if (command.startsWith('direction:')) emit('sort', `${props.sortField}:${command.slice(10)}`);
  else if (props.actions.some(action => action.id === command && !action.disabled)) emit('command', command);
}
function submenu(): HTMLElement | null { return document.querySelector('.file-manager-sort-popup'); }
function owns(target: EventTarget | null): boolean { return target instanceof Element && Boolean(target.closest('.file-manager-menu, .file-manager-sort-popup')); }
function outside(event: PointerEvent): void { if (!owns(event.target)) emit('close'); }
function close(): void { emit('close'); }
function scroll(event: Event): void { if (!owns(event.target)) close(); }
async function keyboard(event: KeyboardEvent): Promise<void> {
  if (!props.visible) return;
  const inSubmenu = document.activeElement?.closest('.file-manager-sort-popup');
  const title = host.value?.querySelector<HTMLElement>('.el-sub-menu__title');
  if (event.key === 'Escape' || (event.key === 'ArrowLeft' && (inSubmenu || sortOpen.value))) {
    event.preventDefault(); event.stopImmediatePropagation();
    if (sortOpen.value || inSubmenu) { navigation.value?.close('sort'); sortOpen.value = false; title?.focus(); }
    else emit('close', true);
    return;
  }
  if (!owns(document.activeElement)) return;
  if ((event.key === 'ArrowRight' || event.key === 'Enter') && document.activeElement === title) {
    event.preventDefault(); event.stopImmediatePropagation(); navigation.value?.open('sort'); sortOpen.value = true;
    await nextTick();
    await new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve())));
    if (props.visible && sortOpen.value && host.value?.isConnected) submenu()?.querySelector<HTMLElement>('[role="menuitemradio"]')?.focus();
    return;
  }
  const region = inSubmenu ? submenu() : host.value;
  const items = Array.from(region?.querySelectorAll<HTMLElement>('.el-menu-item:not(.is-disabled), .el-sub-menu__title') ?? []);
  if (['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) {
    event.preventDefault(); event.stopImmediatePropagation();
    const index = items.indexOf(document.activeElement as HTMLElement);
    const next = event.key === 'Home' ? 0 : event.key === 'End' ? items.length - 1 : (index + (event.key === 'ArrowDown' ? 1 : -1) + items.length) % items.length;
    items[next]?.focus();
  } else if (event.key === 'Enter' || event.key === ' ') {
    event.preventDefault(); event.stopImmediatePropagation(); (document.activeElement as HTMLElement)?.click();
  } else if (event.key === 'Tab') emit('close');
}
const keyboardListener = (event: Event) => { void keyboard(event as KeyboardEvent); };
function listeners(add: boolean): void {
  const method = add ? 'addEventListener' : 'removeEventListener';
  document[method]('pointerdown', outside as EventListener, true);
  document[method]('keydown', keyboardListener, true);
  window[method]('resize', close);
  window[method]('scroll', scroll, true);
}
watch(() => props.visible, async visible => {
  const current = ++version;
  listeners(false);
  if (!visible) { position.value.ready = false; return; }
  listeners(true);
  await nextTick();
  if (current !== version || !props.visible) return;
  const bounds = host.value?.getBoundingClientRect();
  position.value = { ...fitContextMenuPosition(props, { width: bounds?.width || 220, height: bounds?.height || 44 },
    { width: window.innerWidth, height: window.innerHeight }), ready: true };
  await nextTick();
  if (current !== version || !props.visible) return;
  host.value?.querySelector('.el-sub-menu__title')?.setAttribute('tabindex', '-1');
  host.value?.querySelector<HTMLElement>('.el-menu-item:not(.is-disabled), .el-sub-menu__title')?.focus({ preventScroll: true });
}, { immediate: true });
onBeforeUnmount(() => { version++; listeners(false); });
</script>

<style>
.file-manager-menu { position:fixed; z-index:4000; width:220px; max-width:calc(100vw - 16px); max-height:calc(100vh - 16px); overflow:auto; border:1px solid var(--db-border-soft); border-radius:10px; background:var(--db-content); box-shadow:0 10px 30px rgba(0,0,0,.18); }
.file-manager-menu .el-menu { width:100%; border:0; padding:5px; background:transparent; }
.file-manager-menu .el-menu-item,.file-manager-menu .el-sub-menu__title,.file-manager-sort-popup .el-menu-item { height:32px; line-height:32px; font-size:13px; border-radius:6px; color:var(--db-text); }
.file-manager-menu .el-menu-item,.file-manager-menu .el-sub-menu__title { padding:0 12px!important; }
.file-manager-menu .el-menu--collapse>.el-sub-menu>.el-sub-menu__title span { display:inline; width:auto; height:auto; overflow:visible; visibility:visible; }
.file-manager-menu .el-menu--collapse>.el-sub-menu>.el-sub-menu__title .el-sub-menu__icon-arrow { display:block; right:12px; margin-top:-6px; transform:none!important; }
.file-manager-sort-popup { transition:none!important; animation:none!important; border-radius:10px; background:var(--db-content); }
.file-manager-sort-popup .el-menu { min-width:168px; padding:5px; background:var(--db-content); }
.file-manager-sort-popup .el-menu-item { display:flex; gap:16px; justify-content:space-between; padding:0 12px!important; }
.file-menu-check { width:16px; text-align:center; color:var(--db-accent); }
.file-manager-menu .file-menu-divider,.file-manager-sort-popup .file-menu-divider { margin-top:7px; position:relative; }
.file-menu-divider::before { content:''; position:absolute; top:-4px; left:7px; right:7px; border-top:1px solid var(--db-border-soft); }
.file-manager-menu .el-menu-item:not(.is-disabled):hover,.file-manager-menu .el-sub-menu__title:hover,.file-manager-sort-popup .el-menu-item:hover { background:var(--db-control-hover); }
.file-manager-menu :is(.el-menu-item,.el-sub-menu__title):focus-visible,.file-manager-sort-popup .el-menu-item:focus-visible { outline:2px solid var(--db-accent); outline-offset:-2px; background:var(--db-control-hover); }
</style>
