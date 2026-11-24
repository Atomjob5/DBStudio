<template>
  <div ref="root" class="result-tabs el-tabs el-tabs--top" @wheel="emit('wheel', $event)">
    <div class="el-tabs__header is-top">
      <div class="el-tabs__nav-wrap is-top" :class="{ 'is-scrollable': scrollable }">
        <span v-if="scrollable" class="el-tabs__nav-prev" :class="{ 'is-disabled': !canScrollPrev }"
              role="button" aria-label="向左滚动结果页签" @click="scrollPrev">
          <el-icon><ChevronLeftIcon /></el-icon>
        </span>
        <span v-if="scrollable" class="el-tabs__nav-next" :class="{ 'is-disabled': !canScrollNext }"
              role="button" aria-label="向右滚动结果页签" @click="scrollNext">
          <el-icon><ChevronRightIcon /></el-icon>
        </span>
        <div ref="navScroll" class="el-tabs__nav-scroll" @scroll.passive="syncScrollState">
          <div ref="nav" class="el-tabs__nav is-top" role="tablist"
               @wheel="handleNavWheel" @keydown="handleTablistKeydown">
            <div v-for="tab in tabs" :key="tab.key"
                 :id="`tab-${tab.key}`"
                 class="el-tabs__item is-top"
                 :class="{
                   'is-active': tab.key === activeKey,
                   'is-closable': tab.closable,
                   'is-error': tab.error,
                   'is-summary': tab.kind === 'summary'
                 }"
                 role="tab"
                 :aria-selected="tab.key === activeKey ? 'true' : 'false'"
                 :tabindex="tab.key === activeKey ? 0 : -1"
                 @click="selectTab(tab.key)"
                 @keydown="handleItemKeydown($event, tab)">
              {{ tab.label }}
              <el-icon v-if="tab.closable" class="is-icon-close" title="关闭结果"
                       @click.stop="emit('tab-remove', tab.key)">
                <CloseIcon />
              </el-icon>
            </div>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { ChevronLeftIcon, ChevronRightIcon, CloseIcon } from "../icons";
import type { ResultTabDescriptor } from "../resultTabs";

const props = defineProps<{
  tabs: ResultTabDescriptor[];
  modelValue: string | number;
}>();

const emit = defineEmits<{
  "update:modelValue": [value: string];
  "tab-click": [tabKey: string];
  "tab-remove": [tabKey: string];
  wheel: [event: WheelEvent];
}>();

const root = ref<HTMLElement>();
const navScroll = ref<HTMLElement>();
const nav = ref<HTMLElement>();
const scrollable = ref(false);
const canScrollPrev = ref(false);
const canScrollNext = ref(false);

let resizeObserver: ResizeObserver | undefined;
let measureFrame: number | undefined;

const activeKey = computed(() => {
  const current = String(props.modelValue);
  if (props.tabs.some((tab) => tab.key === current)) return current;
  return props.tabs[0]?.key ?? current;
});

function selectTab(key: string): void {
  if (key !== String(props.modelValue)) emit("update:modelValue", key);
  emit("tab-click", key);
}

function syncScrollState(): void {
  const scroller = navScroll.value;
  if (!scroller) {
    scrollable.value = false;
    canScrollPrev.value = false;
    canScrollNext.value = false;
    return;
  }
  const maxScroll = Math.max(0, scroller.scrollWidth - scroller.clientWidth);
  const nextScrollable = maxScroll > 1;
  const becameScrollable = !scrollable.value && nextScrollable;
  scrollable.value = nextScrollable;
  if (!nextScrollable) {
    if (scroller.scrollLeft !== 0) scroller.scrollLeft = 0;
    canScrollPrev.value = false;
    canScrollNext.value = false;
    return;
  }
  canScrollPrev.value = scroller.scrollLeft > 1;
  canScrollNext.value = scroller.scrollLeft < maxScroll - 1;
  if (becameScrollable) {
    void nextTick(() => scrollToActiveTab());
  }
}

function scheduleMeasure(): void {
  if (measureFrame !== undefined) return;
  if (typeof window.requestAnimationFrame === "function") {
    measureFrame = window.requestAnimationFrame(() => {
      measureFrame = undefined;
      syncScrollState();
    });
  } else {
    syncScrollState();
  }
}

function scrollPrev(): void {
  const scroller = navScroll.value;
  if (!scroller) return;
  const step = Math.max(60, scroller.clientWidth);
  scroller.scrollLeft = Math.max(0, scroller.scrollLeft - step);
  syncScrollState();
}

function scrollNext(): void {
  const scroller = navScroll.value;
  if (!scroller) return;
  const maxScroll = Math.max(0, scroller.scrollWidth - scroller.clientWidth);
  const step = Math.max(60, scroller.clientWidth);
  scroller.scrollLeft = Math.min(maxScroll, scroller.scrollLeft + step);
  syncScrollState();
}

function scrollToActiveTab(): void {
  const scroller = navScroll.value;
  const list = nav.value;
  if (!scroller || !list) return;
  const index = props.tabs.findIndex((tab) => tab.key === activeKey.value);
  if (index < 0) return;
  const item = list.children[index] as HTMLElement | undefined;
  if (!item) return;
  const maxScroll = Math.max(0, scroller.scrollWidth - scroller.clientWidth);
  if (maxScroll <= 1) {
    syncScrollState();
    return;
  }
  const itemLeft = item.offsetLeft;
  const itemRight = itemLeft + item.offsetWidth;
  const viewLeft = scroller.scrollLeft;
  const viewRight = viewLeft + scroller.clientWidth;
  if (itemLeft < viewLeft) {
    scroller.scrollLeft = Math.max(0, itemLeft);
  } else if (itemRight > viewRight) {
    scroller.scrollLeft = Math.min(maxScroll, itemRight - scroller.clientWidth);
  }
  syncScrollState();
}

function handleNavWheel(event: WheelEvent): void {
  const scroller = navScroll.value;
  if (!scroller || !scrollable.value) return;
  const delta = event.deltaX !== 0 ? event.deltaX : 0;
  if (delta === 0) return;
  const maxScroll = Math.max(0, scroller.scrollWidth - scroller.clientWidth);
  if (maxScroll <= 1) return;
  const next = Math.max(0, Math.min(maxScroll, scroller.scrollLeft + delta));
  if (next !== scroller.scrollLeft) {
    scroller.scrollLeft = next;
    syncScrollState();
    event.preventDefault();
  }
}

function handleTablistKeydown(event: KeyboardEvent): void {
  if (event.key !== "ArrowLeft" && event.key !== "ArrowRight") return;
  if (props.tabs.length < 2) return;
  const currentIndex = props.tabs.findIndex((tab) => tab.key === activeKey.value);
  if (currentIndex < 0) return;
  event.preventDefault();
  const step = event.key === "ArrowLeft" ? -1 : 1;
  const nextIndex = (currentIndex + step + props.tabs.length) % props.tabs.length;
  const target = props.tabs[nextIndex];
  selectTab(target.key);
  void nextTick(() => {
    const item = nav.value?.children[nextIndex] as HTMLElement | undefined;
    item?.focus({ preventScroll: true });
    scrollToActiveTab();
  });
}

function handleItemKeydown(event: KeyboardEvent, tab: ResultTabDescriptor): void {
  if (!tab.closable) return;
  if (event.key === "Delete" || event.key === "Backspace") {
    event.preventDefault();
    emit("tab-remove", tab.key);
  }
}

watch(() => props.tabs, () => {
  void nextTick(() => scheduleMeasure());
});

watch(activeKey, () => {
  void nextTick(() => scrollToActiveTab());
});

onMounted(() => {
  syncScrollState();
  if (typeof ResizeObserver !== "undefined" && root.value) {
    resizeObserver = new ResizeObserver(() => scheduleMeasure());
    resizeObserver.observe(root.value);
  }
});

onBeforeUnmount(() => {
  resizeObserver?.disconnect();
  if (measureFrame !== undefined && typeof window.cancelAnimationFrame === "function") {
    window.cancelAnimationFrame(measureFrame);
  }
});

const tabNavRef = { scrollToActiveTab };

defineExpose({
  scrollToActiveTab,
  tabNavRef
});
</script>

<style scoped>
.result-tabs {
  min-width: 100px;
  max-width: 38%;
  overflow: hidden;
}
.result-tabs .el-tabs__header {
  height: 37px;
  margin: 0;
  padding: 0;
  position: relative;
}
.result-tabs .el-tabs__nav-wrap {
  position: relative;
  overflow: hidden;
  height: 37px;
}
.result-tabs .el-tabs__nav-wrap.is-scrollable {
  padding: 0 20px;
  box-sizing: border-box;
}
.result-tabs .el-tabs__nav-prev,
.result-tabs .el-tabs__nav-next {
  position: absolute;
  top: 0;
  z-index: 2;
  width: 20px;
  height: 37px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  color: var(--db-text-secondary);
  font-size: 12px;
  user-select: none;
  transition: color 150ms var(--db-ease, ease);
}
.result-tabs .el-tabs__nav-prev { left: 0; }
.result-tabs .el-tabs__nav-next { right: 0; }
.result-tabs .el-tabs__nav-prev:hover:not(.is-disabled),
.result-tabs .el-tabs__nav-next:hover:not(.is-disabled) {
  color: var(--db-text);
}
.result-tabs .el-tabs__nav-prev.is-disabled,
.result-tabs .el-tabs__nav-next.is-disabled {
  color: var(--db-muted);
  opacity: 0.45;
}
.result-tabs .el-tabs__nav-scroll {
  overflow-x: auto;
  overflow-y: hidden;
  scrollbar-width: none;
  height: 37px;
}
.result-tabs .el-tabs__nav-scroll::-webkit-scrollbar {
  display: none;
}
.result-tabs .el-tabs__nav {
  position: relative;
  display: inline-flex;
  align-items: center;
  white-space: nowrap;
  height: 37px;
  float: none;
}
.result-tabs.el-tabs--top .el-tabs__nav .el-tabs__item.is-top {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  flex: none;
  float: none;
  height: 37px;
  padding: 0 10px;
  font-size: 12px;
  font-weight: 500;
  color: var(--db-text-secondary);
  cursor: pointer;
  user-select: none;
  white-space: nowrap;
  box-sizing: border-box;
  outline: none;
}
.result-tabs .el-tabs__item:hover {
  color: var(--db-text);
}
.result-tabs .el-tabs__item.is-active {
  color: var(--db-text);
}
.result-tabs .el-tabs__item.is-active::after {
  content: "";
  position: absolute;
  left: 10px;
  right: 10px;
  bottom: 0;
  height: 2px;
  border-radius: 1px;
  background: var(--db-accent);
}
.result-tabs .el-tabs__item.is-error:not(.is-active) {
  color: var(--el-color-danger);
}
.result-tabs .el-tabs__item:focus-visible {
  box-shadow: inset 0 0 0 1.5px var(--db-accent);
  border-radius: 4px;
}
.result-tabs .el-tabs__item .is-icon-close {
  width: 14px;
  height: 14px;
  margin-left: 2px;
  border-radius: 50%;
  font-size: 11px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  color: var(--db-muted);
  transition: background-color 140ms ease, color 140ms ease;
}
.result-tabs .el-tabs__item .is-icon-close:hover {
  background: var(--db-hover, rgba(128, 128, 128, 0.16));
  color: var(--db-text);
}
</style>
