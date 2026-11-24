<template>
  <el-dialog v-model="visible" title="帮助中心" class="db-help-dialog" modal-class="db-help-backdrop"
             :show-close="false" @opened="focusHeading" align-center append-to-body destroy-on-close
             @closed="$emit('closed')">
    <template #header="{ titleId, titleClass, close }">
      <div class="help-heading">
        <h2 ref="heading" :id="titleId" :class="titleClass" tabindex="-1">帮助中心</h2>
        <div class="help-heading-actions">
          <select v-model="filter" aria-label="筛选功能版本" @change="alignSelection">
            <option value="">全部版本</option>
            <option v-for="version in versions" :key="version" :value="version">{{ version }}</option>
          </select>
          <el-button text circle :icon="CloseIcon" aria-label="关闭帮助中心" @click="close" />
        </div>
      </div>
    </template>
    <div class="help-layout">
      <nav class="help-outline" aria-label="帮助目录">
        <details v-for="section in sections" :key="section.title" :open="section.title === group.title">
          <summary>{{ section.title }}</summary>
          <button v-for="entry in section.topics" :key="entry.title" type="button"
                  :aria-current="entry === article ? 'page' : undefined" @click="choose(section, entry)">
            {{ entry.title }}
          </button>
        </details>
      </nav>
      <label class="help-picker">目录
        <select :value="article.title" @change="pick">
          <optgroup v-for="section in sections" :key="section.title" :label="section.title">
            <option v-for="entry in section.topics" :key="entry.title" :value="entry.title">{{ entry.title }}</option>
          </optgroup>
        </select>
      </label>
      <article ref="reader" class="help-reader" tabindex="0" :aria-label="article.title">
        <div class="help-tip">
          <div class="help-tip-copy">
            <header><h2>{{ article.title }}</h2><el-tag round size="small" effect="plain">{{ article.version }}</el-tag></header>
            <p class="help-summary">{{ article.summary }}</p>
          </div>
          <HelpIllustration :key="article.title" :topic="article" :active="visible" />
        </div>
        <ol><li v-for="step in article.steps" :key="step.text" :class="{ matched: filter === step.version }">{{ step.text }}
          <el-tag v-if="step.version !== article.version || filter === step.version" round size="small" effect="plain">{{ step.version }}</el-tag>
        </li></ol>
      </article>
    </div>
  </el-dialog>
</template>
<script setup lang="ts">
import { computed, ref, shallowRef, watch } from "vue";
import { availableHelpVersions, helpCatalog, type HelpTopic } from "../helpCatalog";
import { CloseIcon } from "../icons";
import HelpIllustration from "./HelpIllustration.vue";
const props = withDefaults(defineProps<{ initialVersion?: string }>(), { initialVersion: "" });
const visible = defineModel<boolean>({ required: true });
defineEmits<{ closed: [] }>();
const group = shallowRef(helpCatalog[0]);
const article = shallowRef<HelpTopic>(helpCatalog[0].topics[0]);
const filter = ref("");
const versions = availableHelpVersions;
const sections = computed(() => !filter.value ? helpCatalog : helpCatalog.map(section => ({
  title: section.title,
  topics: section.topics.filter(topic => topic.version === filter.value || topic.steps.some(step => step.version === filter.value)),
})).filter(section => section.topics.length));
function alignSelection() {
  if (sections.value.some(section => section.topics.includes(article.value))) return;
  const first = sections.value[0];
  choose(first, first.topics[0]);
}
const reader = ref<HTMLElement>();
function choose(section: typeof helpCatalog[number], entry: HelpTopic) {
  group.value = section;
  article.value = entry;
  if (reader.value) reader.value.scrollTop = 0;
}
const heading = ref<HTMLElement>();
function focusHeading() {
  const container = heading.value?.closest(".el-dialog");
  if (container && (!container.contains(document.activeElement) || document.activeElement === container)) {
    heading.value?.focus({ preventScroll: true });
  }
}
function reset() {
  filter.value = props.initialVersion && versions.includes(props.initialVersion) ? props.initialVersion : "";
  const first = sections.value[0] ?? helpCatalog[0];
  choose(first, first.topics[0]);
}
watch([visible, () => props.initialVersion], ([open]) => {
  if (open) reset();
}, { immediate: true });
function pick(event: Event) {
  const title = (event.target as HTMLSelectElement).value;
  for (const section of sections.value) {
    const entry = section.topics.find(item => item.title === title);
    if (entry) { choose(section, entry); return; }
  }
}
</script>
<style>
.db-help-backdrop { background: rgba(20, 24, 32, .24); -webkit-backdrop-filter: blur(7px); backdrop-filter: blur(7px); }
.el-dialog.db-help-dialog { width: min(60rem, calc(100vw - 2rem)); padding: 0; color: var(--db-text); }
.db-help-dialog .el-dialog__body { padding: 0; }
.db-help-dialog .el-dialog__header { border-bottom: 1px solid var(--db-border-soft); padding: .75rem 1rem .75rem 1.25rem; }
.help-heading { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: .5rem; }
.help-heading h2 { margin: 0; }
.help-heading h2:focus { outline: none; }
.help-heading-actions { display: flex; align-items: center; gap: 8px; margin-inline-start: auto; font-size: .85rem; }
.help-heading-actions :is(select, button):focus-visible { outline: 2px solid var(--db-accent); outline-offset: 2px; }
.help-heading select { color: var(--db-text); background: var(--db-glass-solid); border: 1px solid var(--db-border); border-radius: .45rem; font: inherit; padding: .3rem; }
.help-reader li.matched { background: var(--db-accent-soft); border-radius: .35rem; padding: .2rem .4rem; }
.help-layout { display: grid; grid-template-columns: minmax(10rem, 25%) minmax(0, 1fr); height: min(38rem, 74dvh); }
.help-outline, .help-reader { overflow: auto; overscroll-behavior: contain; min-height: 0; }
.help-outline { padding: .75rem; background: var(--db-glass); border-right: 1px solid var(--db-border-soft); }
.help-outline summary { padding: .5rem; font-size: .875rem; font-weight: 600; color: var(--db-text); cursor: pointer; }
.help-outline button { display: block; width: 100%; padding: .4rem .6rem .4rem 1.6rem; border: 0; border-radius: .5rem; background: transparent; color: var(--db-text); font: inherit; font-size: .875rem; text-align: start; cursor: pointer; }
.help-outline button:hover { background: var(--db-control-hover); }
.help-outline button[aria-current] { background: var(--db-accent-soft); font-weight: 650; }
.help-picker { display: none; }
.help-reader { background: var(--db-glass-solid); padding: clamp(1.25rem, 3vw, 2.5rem); font-size: 1rem; line-height: 1.65; color: var(--db-text); overflow-wrap: anywhere; }
.help-reader:focus-visible { outline-offset: -3px; }
.help-reader { container-type: inline-size; }
.help-tip { display: grid; grid-template-columns: minmax(0,1fr) minmax(9rem,32%); align-items: center;
  gap: 1.25rem; padding: 1.25rem; margin: 0 0 1.5rem; border-radius: 1.25rem; background: #eaeaec; }
html[data-theme="dark"] .help-tip { background: #2b2b2e; }
.help-reader header { display: flex; flex-wrap: wrap; align-items: center; gap: .55rem; }
.help-reader h2 { font-size: 1.4rem; letter-spacing: -.025em; line-height: 1.3; margin: 0; }
.help-summary { margin: .4rem 0 0; color: var(--db-text-secondary); line-height: 1.55; }
@container (max-width: 27rem) {
  .help-tip { grid-template-columns: minmax(0,1fr); gap: .6rem; }
  .help-tip .help-demo { justify-self: center; max-width: 11rem; }
}
.help-reader ol { padding-inline-start: 1.6rem; margin: 0; }
.help-reader li { padding-inline-start: .25rem; margin-bottom: .7rem; }
.help-reader li::marker { font-weight: 650; }
.help-reader li .el-tag { vertical-align: middle; }
@media (max-width: 680px) {
  .help-layout { grid-template-columns: minmax(0, 1fr); grid-template-rows: auto minmax(0, 1fr); }
  .help-outline { display: none; }
  .help-picker { display: flex; align-items: center; gap: .8rem; padding: .6rem 1.25rem; color: var(--db-text); }
  .help-picker select { flex: 1; min-width: 0; font: inherit; padding: .35rem; border-radius: .4rem; color: var(--db-text); background: var(--db-glass-solid); border: 1px solid var(--db-border); }
}
@media (prefers-reduced-transparency: reduce) {
  .db-help-backdrop { -webkit-backdrop-filter: none; backdrop-filter: none; }
  .help-outline { background: var(--db-glass-solid); }
}
</style>
