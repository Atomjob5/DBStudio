<template>
  <el-drawer :model-value="modelValue" aria-label="配色方案" size="700px" class="appearance-scheme-drawer"
             @update:model-value="drawerChanged">
    <template #header>
      <div class="appearance-drawer-header">
        <div class="appearance-drawer-title-group">
          <span class="appearance-drawer-title">配色方案</span>
          <el-tag v-if="activeScheme.presetId === 'custom'" size="small" type="info">已自定义</el-tag>
        </div>
        <el-radio-group v-model="mode" size="small" aria-label="配色方案模式" class="appearance-mode-switch">
          <el-radio-button value="light"><SunIcon /> 亮色</el-radio-button>
          <el-radio-button value="dark"><MoonIcon /> 深色</el-radio-button>
        </el-radio-group>
      </div>
    </template>

    <div class="appearance-scheme-shell">
      <div class="appearance-pinned-top">
        <div class="appearance-preview" :style="previewVariables">
          <div class="preview-ui-bar" aria-label="界面字体预览">
            <strong>DBStudio · 生产库 (MySQL 8.0)</strong>
            <span>查询结果 · 128 行</span>
          </div>
          <div class="appearance-preview-editor">
            <div class="preview-code" aria-label="SQL 编辑器预览">
              <div class="preview-line"><span class="preview-line-number">1</span><code><span class="preview-keyword">SELECT</span> <span class="preview-selection"><span class="preview-identifier">user_name</span></span>, <span class="preview-string">'active'</span></code></div>
              <div class="preview-line preview-current-line"><span class="preview-line-number preview-active-line-number">2</span><code><span class="preview-keyword">FROM</span> <span class="preview-quoted">`users`</span> <span class="preview-keyword">WHERE</span> id = <span class="preview-number">42</span><span class="preview-cursor" aria-hidden="true" /></code></div>
              <div class="preview-line"><span class="preview-line-number">3</span><code><span class="preview-comment">-- 查询当前用户</span></code></div>
              <div class="preview-line"><span class="preview-line-number">4</span><code><span class="preview-identifier">LIMIT</span> <span class="preview-number">100</span></code></div>
            </div>
          </div>
          <div class="preview-result" role="table" aria-label="结果集预览">
            <div class="preview-result-row preview-result-header"><span class="preview-result-row-number">#</span><span>id</span><span>status</span><span>payload</span></div>
            <div class="preview-result-row"><span class="preview-result-row-number">1</span><span>42</span><span class="preview-result-cell">active</span><span class="preview-binary">0xA1B2</span></div>
            <div class="preview-result-row preview-result-striped"><span class="preview-result-row-number">2</span><span>43</span><span class="preview-result-compared">active</span><span class="preview-null">NULL</span></div>
            <div class="preview-result-row preview-result-selected"><span class="preview-result-row-number">3</span><span>44</span><span>pending</span><span class="preview-binary">0xC3D4</span></div>

            <div class="preview-loading-overlay" :class="{ visible: hoveredLoadingAnim !== null }" aria-hidden="true">
              <template v-if="hoveredLoadingAnim === 'dbstudio'">
                <img class="preview-loading-brand"
                     :src="mode === 'dark' ? '/assets/branding/dbstudio-sql-loading-v4-dark.webp' : '/assets/branding/dbstudio-sql-loading-v4.webp'"
                     alt="" />
                <span class="preview-loading-label">查询中...</span>
              </template>
              <WavePhysicsLoader v-else-if="hoveredLoadingAnim === 'wave-physics'" :theme="mode" compact />
              <SqlExecutionTimelineLoader v-else-if="hoveredLoadingAnim === 'sql-timeline'" stage="planning"
                                          :started-at="previewStartedAt" :color="activeScheme.result.selectionBorder" compact />
            </div>
          </div>
        </div>

        <div class="appearance-tabs" role="tablist" aria-label="配色设置分类">
          <button v-for="tab in tabs" :key="tab.id" type="button" role="tab" class="appearance-tab"
                  :class="{ active: activeTab === tab.id }" :aria-selected="activeTab === tab.id"
                  @click="activeTab = tab.id">
            {{ tab.label }}
          </button>
        </div>
      </div>

      <div class="appearance-tab-body">
        <section v-show="activeTab === 'theme'" class="appearance-tab-panel" role="tabpanel" aria-label="主题与字体">
          <div class="appearance-section">
            <div class="appearance-section-heading">
              <strong>热门预设</strong>
              <span>{{ mode === "dark" ? "深色" : "亮色" }}方案 · {{ presets.length }} 套</span>
            </div>
            <div class="appearance-presets">
              <button v-for="preset in presets" :key="preset.id" type="button" class="appearance-preset"
                      :class="{ active: activeScheme.presetId === preset.id }" @click="selectPreset(preset.id)">
                <span class="appearance-preset-swatch" :style="presetSwatch(preset.scheme)">
                  <i /><i /><i />
                </span>
                <span class="appearance-preset-label">{{ preset.label }}</span>
                <el-icon v-if="activeScheme.presetId === preset.id"><CheckIcon /></el-icon>
              </button>
            </div>
          </div>

          <div class="appearance-section appearance-section-divided">
            <div class="appearance-section-heading">
              <strong>字体与排版</strong>
            </div>
            <div class="appearance-ui-font-row">
              <div class="appearance-ui-font-label">
                <span>全局界面字体</span>
                <span class="appearance-pill">亮暗共用</span>
              </div>
              <select aria-label="界面字体" :value="draft.uiFontFamily" @change="updateUiFont($event)">
                <optgroup label="界面字体">
                  <option v-for="font in uiFonts" :key="font.id" :value="font.id" :style="{ fontFamily: font.css }">{{ font.label }}</option>
                </optgroup>
                <optgroup label="等宽字体">
                  <option v-for="font in monoFonts" :key="font.id" :value="font.id" :style="{ fontFamily: font.css }">{{ font.label }}</option>
                </optgroup>
              </select>
            </div>

            <div class="appearance-fields appearance-fields-three">
              <label>编辑器字体
                <select :value="activeScheme.editor.fontFamily" @change="updateFont('editor', $event)">
                  <optgroup label="等宽字体">
                    <option v-for="font in monoFonts" :key="font.id" :value="font.id" :style="{ fontFamily: font.css }">{{ font.label }}</option>
                  </optgroup>
                  <optgroup label="界面字体">
                    <option v-for="font in uiFonts" :key="font.id" :value="font.id" :style="{ fontFamily: font.css }">{{ font.label }}</option>
                  </optgroup>
                </select>
              </label>
              <label>字号
                <el-input-number :model-value="activeScheme.editor.fontSize" :min="10" :max="24" size="small" controls-position="right"
                                 @update:model-value="activeScheme.editor.fontSize = $event ?? 13; markCustom()">
                  <template #increase-icon><ChevronUpIcon /></template>
                  <template #decrease-icon><ChevronDownIcon /></template>
                </el-input-number>
              </label>
              <label>行高
                <el-input-number :model-value="activeScheme.editor.lineHeight" :min="14" :max="36" size="small" controls-position="right"
                                 @update:model-value="activeScheme.editor.lineHeight = $event ?? 21; markCustom()">
                  <template #increase-icon><ChevronUpIcon /></template>
                  <template #decrease-icon><ChevronDownIcon /></template>
                </el-input-number>
              </label>
            </div>

            <div class="appearance-fields appearance-fields-three">
              <label>结果集字体
                <select :value="activeScheme.result.fontFamily" @change="updateFont('result', $event)">
                  <optgroup label="界面字体">
                    <option v-for="font in uiFonts" :key="font.id" :value="font.id" :style="{ fontFamily: font.css }">{{ font.label }}</option>
                  </optgroup>
                  <optgroup label="等宽字体">
                    <option v-for="font in monoFonts" :key="font.id" :value="font.id" :style="{ fontFamily: font.css }">{{ font.label }}</option>
                  </optgroup>
                </select>
              </label>
              <label>字号
                <el-input-number :model-value="activeScheme.result.fontSize" :min="10" :max="24" size="small" controls-position="right"
                                 @update:model-value="activeScheme.result.fontSize = $event ?? 12; markCustom()">
                  <template #increase-icon><ChevronUpIcon /></template>
                  <template #decrease-icon><ChevronDownIcon /></template>
                </el-input-number>
              </label>
              <div aria-hidden="true" />
            </div>
          </div>
        </section>

        <section v-show="activeTab === 'editor'" class="appearance-tab-panel" role="tabpanel" aria-label="编辑器细节">
          <div class="appearance-section">
            <div class="appearance-section-heading">
              <strong>基础颜色</strong>
            </div>
            <div class="appearance-fields appearance-fields-four">
              <ColorField label="背景" :value="activeScheme.editor.background" @update="updateColor('editor', 'background', $event)" />
              <ColorField label="普通文本" :value="activeScheme.editor.foreground" @update="updateColor('editor', 'foreground', $event)" />
              <ColorField label="选区" :value="activeScheme.editor.selection" @update="updateColor('editor', 'selection', $event)" />
              <ColorField label="当前行" :value="activeScheme.editor.lineHighlight" @update="updateColor('editor', 'lineHighlight', $event)" />
              <ColorField label="行号" :value="activeScheme.editor.lineNumber" @update="updateColor('editor', 'lineNumber', $event)" />
              <ColorField label="当前行号" :value="activeScheme.editor.activeLineNumber" @update="updateColor('editor', 'activeLineNumber', $event)" />
              <ColorField label="光标" :value="activeScheme.editor.cursor" @update="updateColor('editor', 'cursor', $event)" />
            </div>
          </div>

          <div class="appearance-section appearance-section-divided">
            <div class="appearance-section-heading">
              <strong>语法高亮</strong>
            </div>
            <div class="appearance-token-list">
              <div v-for="token in editorTokens" :key="token.key" class="appearance-token-row">
                <span class="appearance-token-label">{{ token.label }}</span>
                <div class="appearance-token-controls">
                  <ColorField :label="`${token.label}颜色`" compact :value="styleFor('editor', token.key).color"
                              @update="updateStyle('editor', token.key, 'color', $event)" />
                  <button type="button" class="appearance-style-btn appearance-style-bold"
                          :class="{ active: styleFor('editor', token.key).bold }"
                          :aria-pressed="styleFor('editor', token.key).bold"
                          :aria-label="`${token.label}粗体`"
                          @click="updateStyle('editor', token.key, 'bold', !styleFor('editor', token.key).bold)">B</button>
                  <button type="button" class="appearance-style-btn appearance-style-italic"
                          :class="{ active: styleFor('editor', token.key).italic }"
                          :aria-pressed="styleFor('editor', token.key).italic"
                          :aria-label="`${token.label}斜体`"
                          @click="updateStyle('editor', token.key, 'italic', !styleFor('editor', token.key).italic)">I</button>
                </div>
              </div>
            </div>
          </div>
        </section>

        <section v-show="activeTab === 'result'" class="appearance-tab-panel" role="tabpanel" aria-label="结果集细节">
          <div class="appearance-section">
            <div class="appearance-section-heading">
              <strong>表格颜色</strong>
            </div>
            <div class="appearance-fields appearance-fields-three-even">
              <ColorField label="表格背景" :value="activeScheme.result.background" @update="updateColor('result', 'background', $event)" />
              <ColorField label="表头背景" :value="activeScheme.result.headerBackground" @update="updateColor('result', 'headerBackground', $event)" />
              <ColorField label="选中背景" :value="activeScheme.result.selectionBackground" @update="updateColor('result', 'selectionBackground', $event)" />
              <ColorField label="选中边框" :value="activeScheme.result.selectionBorder" @update="updateColor('result', 'selectionBorder', $event)" />
              <ColorField label="斑马纹背景" :value="activeScheme.result.stripeBackground" @update="updateColor('result', 'stripeBackground', $event)" />
              <ColorField label="比较高亮" :value="activeScheme.result.compareHighlightBackground" @update="updateColor('result', 'compareHighlightBackground', $event)" />
            </div>
          </div>

          <div class="appearance-section appearance-section-divided">
            <div class="appearance-section-heading">
              <strong>单元格样式</strong>
            </div>
            <div class="appearance-token-list">
              <div v-for="token in resultTokens" :key="token.key" class="appearance-token-row">
                <span class="appearance-token-label">{{ token.label }}</span>
                <div class="appearance-token-controls">
                  <ColorField :label="`${token.label}颜色`" compact :value="styleFor('result', token.key).color"
                              @update="updateStyle('result', token.key, 'color', $event)" />
                  <button type="button" class="appearance-style-btn appearance-style-bold"
                          :class="{ active: styleFor('result', token.key).bold }"
                          :aria-pressed="styleFor('result', token.key).bold"
                          :aria-label="`${token.label}粗体`"
                          @click="updateStyle('result', token.key, 'bold', !styleFor('result', token.key).bold)">B</button>
                  <button type="button" class="appearance-style-btn appearance-style-italic"
                          :class="{ active: styleFor('result', token.key).italic }"
                          :aria-pressed="styleFor('result', token.key).italic"
                          :aria-label="`${token.label}斜体`"
                          @click="updateStyle('result', token.key, 'italic', !styleFor('result', token.key).italic)">I</button>
                </div>
              </div>
            </div>
          </div>

          <div class="appearance-section appearance-section-divided">
            <div class="appearance-section-heading">
              <strong>Loading 动画</strong>
              <span>悬停卡片在上方预览</span>
            </div>
            <div class="appearance-loading-options" role="radiogroup" aria-label="结果集 Loading 动画">
              <button v-for="option in loadingOptions" :key="option.id" type="button" class="appearance-loading-option"
                      :class="{ active: activeScheme.result.loadingAnimation === option.id }"
                      role="radio" :aria-checked="activeScheme.result.loadingAnimation === option.id"
                      :aria-label="option.ariaLabel"
                      @click="setLoadingAnimation(option.id)"
                      @mouseenter="hoveredLoadingAnim = option.id"
                      @mouseleave="hoveredLoadingAnim = null"
                      @focus="hoveredLoadingAnim = option.id"
                      @blur="hoveredLoadingAnim = null">
                <span class="appearance-loading-copy">
                  <strong>{{ option.title }}</strong>
                  <small>{{ option.desc }}</small>
                </span>
                <CheckIcon v-if="activeScheme.result.loadingAnimation === option.id" />
              </button>
            </div>
          </div>
        </section>
      </div>
    </div>

    <template #footer>
      <div class="appearance-drawer-footer">
        <button type="button" class="appearance-restore-btn" @click="restorePreset">恢复当前预设</button>
        <div class="appearance-drawer-actions">
          <el-button @click="drawerChanged(false)">取消</el-button>
          <el-button type="primary" :loading="saving" @click="save">保存</el-button>
        </div>
      </div>
    </template>
  </el-drawer>
</template>

<script setup lang="ts">
import {
  CheckIcon, ChevronDownIcon, ChevronUpIcon, MoonIcon, SunIcon
} from "../icons";
import { computed, defineComponent, h, ref, watch } from "vue";
import type { ColorSchemeSettings, AppearanceMode, ModeColorScheme, FontFamilyId, ResultLoadingAnimation, TextStyle } from "../appearance";
import { applyPreset, cloneColorSchemes, COLOR_SCHEME_PRESETS, FONT_FAMILY_OPTIONS, fontFamilyCss } from "../appearance";
import SqlExecutionTimelineLoader from "./SqlExecutionTimelineLoader.vue";
import WavePhysicsLoader from "./WavePhysicsLoader.vue";

type DrawerTab = "theme" | "editor" | "result";

const ColorField = defineComponent({
  name: "ColorField",
  props: {
    label: { type: String, required: true },
    value: { type: String, required: true },
    compact: { type: Boolean, default: false },
  },
  emits: ["update"],
  setup(props, { emit }) {
    return () => h("label", { class: ["appearance-color-field", { compact: props.compact }] }, [
      props.compact ? null : h("span", { class: "appearance-color-label" }, props.label),
      h("input", {
        type: "color",
        value: props.value,
        "aria-label": props.label,
        onInput: (event: Event) => emit("update", (event.target as HTMLInputElement).value),
      }),
    ]);
  },
});

const props = defineProps<{
  modelValue: boolean;
  schemes: ColorSchemeSettings;
  activeMode: AppearanceMode;
  saving?: boolean;
}>();
const emit = defineEmits<{ "update:modelValue": [value: boolean]; save: [value: ColorSchemeSettings]; cancel: [] }>();

function resolveInitialPreset(targetMode: AppearanceMode, presetId: string): string {
  if (COLOR_SCHEME_PRESETS.some((item) => item.mode === targetMode && item.id === presetId)) return presetId;
  return COLOR_SCHEME_PRESETS.find((item) => item.mode === targetMode)?.id ?? presetId;
}

const mode = ref<AppearanceMode>(props.activeMode);
const activeTab = ref<DrawerTab>("theme");
const hoveredLoadingAnim = ref<ResultLoadingAnimation | null>(null);
const draft = ref<ColorSchemeSettings>(cloneColorSchemes(props.schemes));
const lastPreset = ref<Record<AppearanceMode, string>>({
  light: resolveInitialPreset("light", props.schemes.light.presetId),
  dark: resolveInitialPreset("dark", props.schemes.dark.presetId),
});
const previewStartedAt = Date.now() - 1_284;

const tabs: Array<{ id: DrawerTab; label: string }> = [
  { id: "theme", label: "主题与字体" },
  { id: "editor", label: "编辑器细节" },
  { id: "result", label: "结果集细节" },
];

const loadingOptions: Array<{ id: ResultLoadingAnimation; title: string; desc: string; ariaLabel: string }> = [
  { id: "dbstudio", title: "DBStudio", desc: "品牌插画", ariaLabel: "DBStudio 动画" },
  { id: "wave-physics", title: "Wave Physics", desc: "弹跳波浪", ariaLabel: "Wave Physics 动画" },
  { id: "sql-timeline", title: "SQL Timeline", desc: "执行时间线", ariaLabel: "SQL Timeline 动画" },
];

const uiFonts = FONT_FAMILY_OPTIONS.filter((item) => item.category === "ui");
const monoFonts = FONT_FAMILY_OPTIONS.filter((item) => item.category === "mono");
const editorTokens: Array<{ key: keyof Pick<ModeColorScheme["editor"], "keyword" | "identifier" | "string" | "number" | "comment" | "quotedIdentifier">; label: string }> = [
  { key: "keyword", label: "关键字" }, { key: "identifier", label: "普通标识符" }, { key: "string", label: "字符串" },
  { key: "number", label: "数字" }, { key: "comment", label: "注释" }, { key: "quotedIdentifier", label: "引用标识符" },
];
const resultTokens: Array<{ key: keyof Pick<ModeColorScheme["result"], "cell" | "header" | "nullValue" | "binaryValue" | "rowNumber">; label: string }> = [
  { key: "cell", label: "普通值" }, { key: "header", label: "表头" }, { key: "nullValue", label: "NULL" },
  { key: "binaryValue", label: "二进制值" }, { key: "rowNumber", label: "行号" },
];
const presets = computed(() => COLOR_SCHEME_PRESETS.filter((item) => item.mode === mode.value));
const activeScheme = computed(() => draft.value[mode.value]);
const previewVariables = computed(() => {
  const scheme = activeScheme.value;
  const editor = scheme.editor;
  const result = scheme.result;
  return {
    "--preview-ui-font": fontFamilyCss(draft.value.uiFontFamily),
    "--preview-editor-bg": editor.background, "--preview-editor-fg": editor.foreground,
    "--preview-editor-font": fontFamilyCss(editor.fontFamily), "--preview-editor-size": `${editor.fontSize}px`,
    "--preview-editor-line": `${editor.lineHeight}px`, "--preview-editor-selection": editor.selection,
    "--preview-editor-line-highlight": editor.lineHighlight, "--preview-editor-line-number": editor.lineNumber,
    "--preview-editor-active-line-number": editor.activeLineNumber, "--preview-editor-cursor": editor.cursor,
    "--preview-keyword": editor.keyword.color,
    "--preview-keyword-weight": editor.keyword.bold ? "700" : "400", "--preview-keyword-style": editor.keyword.italic ? "italic" : "normal",
    "--preview-identifier": editor.identifier.color, "--preview-identifier-weight": editor.identifier.bold ? "700" : "400", "--preview-identifier-style": editor.identifier.italic ? "italic" : "normal",
    "--preview-string": editor.string.color, "--preview-string-weight": editor.string.bold ? "700" : "400", "--preview-string-style": editor.string.italic ? "italic" : "normal",
    "--preview-number": editor.number.color, "--preview-number-weight": editor.number.bold ? "700" : "400", "--preview-number-style": editor.number.italic ? "italic" : "normal",
    "--preview-comment": editor.comment.color, "--preview-comment-weight": editor.comment.bold ? "700" : "400", "--preview-comment-style": editor.comment.italic ? "italic" : "normal",
    "--preview-quoted": editor.quotedIdentifier.color, "--preview-quoted-weight": editor.quotedIdentifier.bold ? "700" : "400", "--preview-quoted-style": editor.quotedIdentifier.italic ? "italic" : "normal",
    "--preview-result-bg": result.background, "--preview-result-header-bg": result.headerBackground,
    "--preview-result-stripe": result.stripeBackground,
    "--preview-result-compare": result.compareHighlightBackground,
    "--preview-result-font": fontFamilyCss(result.fontFamily), "--preview-result-size": `${result.fontSize}px`,
    "--preview-result-cell": result.cell.color, "--preview-result-cell-weight": result.cell.bold ? "700" : "400", "--preview-result-cell-style": result.cell.italic ? "italic" : "normal",
    "--preview-result-header": result.header.color,
    "--preview-result-header-weight": result.header.bold ? "700" : "400", "--preview-result-header-style": result.header.italic ? "italic" : "normal",
    "--preview-result-null": result.nullValue.color, "--preview-result-null-weight": result.nullValue.bold ? "700" : "400", "--preview-result-null-style": result.nullValue.italic ? "italic" : "normal",
    "--preview-result-binary": result.binaryValue.color, "--preview-result-binary-weight": result.binaryValue.bold ? "700" : "400", "--preview-result-binary-style": result.binaryValue.italic ? "italic" : "normal",
    "--preview-result-row-number": result.rowNumber.color, "--preview-result-row-number-weight": result.rowNumber.bold ? "700" : "400", "--preview-result-row-number-style": result.rowNumber.italic ? "italic" : "normal",
    "--preview-result-selection": result.selectionBackground, "--preview-result-border": result.selectionBorder,
  };
});

watch(() => props.schemes, (value) => {
  draft.value = cloneColorSchemes(value);
  lastPreset.value = {
    light: resolveInitialPreset("light", value.light.presetId),
    dark: resolveInitialPreset("dark", value.dark.presetId),
  };
}, { deep: true });

watch(() => props.modelValue, (open) => {
  if (open) {
    draft.value = cloneColorSchemes(props.schemes);
    mode.value = props.activeMode;
    activeTab.value = "theme";
    hoveredLoadingAnim.value = null;
    lastPreset.value = {
      light: resolveInitialPreset("light", props.schemes.light.presetId),
      dark: resolveInitialPreset("dark", props.schemes.dark.presetId),
    };
  }
});

function styleFor(section: "editor" | "result", key: string): TextStyle {
  return (activeScheme.value[section] as unknown as Record<string, TextStyle>)[key];
}

function markCustom(): void { activeScheme.value.presetId = "custom"; }
function setLoadingAnimation(value: ResultLoadingAnimation): void { activeScheme.value.result.loadingAnimation = value; }
function updateUiFont(event: Event): void {
  draft.value.uiFontFamily = (event.target as HTMLSelectElement).value as FontFamilyId;
}
function updateFont(section: "editor" | "result", event: Event): void {
  const value = (event.target as HTMLSelectElement).value as FontFamilyId;
  activeScheme.value[section].fontFamily = value;
  markCustom();
}
function updateColor(section: "editor" | "result", key: string, value: string): void {
  (activeScheme.value[section] as unknown as Record<string, unknown>)[key] = value;
  if (section === "editor" || section === "result") markCustom();
}
function updateStyle(section: "editor" | "result", key: string, property: keyof TextStyle, value: string | boolean): void {
  const item = styleFor(section, key);
  if (item) item[property] = value as never;
  markCustom();
}
function selectPreset(id: string): void {
  lastPreset.value[mode.value] = id;
  draft.value = applyPreset(draft.value, mode.value, id);
}
function restorePreset(): void {
  const targetId = resolveInitialPreset(mode.value, lastPreset.value[mode.value]);
  draft.value = applyPreset(draft.value, mode.value, targetId);
}
function presetSwatch(scheme: ModeColorScheme): Record<string, string> {
  return { background: scheme.editor.background, color: scheme.editor.foreground, "--swatch-accent": scheme.editor.keyword.color, "--swatch-string": scheme.editor.string.color, "--swatch-comment": scheme.editor.comment.color };
}
function save(): void { emit("save", cloneColorSchemes(draft.value)); }
function drawerChanged(value: boolean): void {
  if (!value) {
    draft.value = cloneColorSchemes(props.schemes);
    mode.value = props.activeMode;
    activeTab.value = "theme";
    hoveredLoadingAnim.value = null;
    emit("cancel");
  }
  emit("update:modelValue", value);
}
</script>

<style scoped>
:global(.appearance-scheme-drawer .el-drawer__body) {
  display: flex;
  flex-direction: column;
  min-height: 0;
  overflow: hidden;
  padding-top: 8px;
  padding-bottom: 0;
}

.appearance-drawer-header {
  display: flex;
  flex: 1;
  min-width: 0;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-right: 12px;
}
.appearance-drawer-title-group {
  display: inline-flex;
  min-width: 0;
  align-items: center;
  gap: 8px;
}
.appearance-drawer-title {
  color: var(--db-text);
  font-size: 16px;
  font-weight: 650;
  letter-spacing: -0.01em;
}
.appearance-mode-switch {
  display: inline-flex;
  flex-wrap: nowrap;
  flex-shrink: 0;
  white-space: nowrap;
}
.appearance-mode-switch :deep(.el-radio-button__inner) {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  white-space: nowrap;
}

.appearance-scheme-shell {
  display: flex;
  flex: 1;
  min-height: 0;
  flex-direction: column;
  gap: 12px;
}
.appearance-pinned-top {
  display: flex;
  flex: none;
  flex-direction: column;
  gap: 12px;
}
.appearance-tab-body {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding-bottom: 16px;
}
.appearance-tab-panel {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.appearance-preview {
  display: grid;
  grid-template-columns: 1.15fr .85fr;
  min-height: 176px;
  overflow: hidden;
  border: 1px solid var(--db-border-soft);
  border-radius: 10px;
  background: var(--preview-editor-bg);
  color: var(--preview-editor-fg);
  box-shadow: var(--db-shadow-sm);
}
.preview-ui-bar {
  grid-column: 1 / -1;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 7px 12px;
  border-bottom: 1px solid color-mix(in srgb, var(--preview-result-header) 18%, transparent);
  background: var(--preview-result-header-bg);
  color: var(--preview-result-cell);
  font-family: var(--preview-ui-font);
  font-size: 12px;
}
.preview-ui-bar strong { font-weight: 600; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.preview-ui-bar span { color: var(--preview-result-header); font-size: 11px; flex: none; }
.appearance-preview-editor {
  display: flex;
  min-width: 0;
  padding: 12px 10px;
  overflow: hidden;
  font-family: var(--preview-editor-font);
  font-size: var(--preview-editor-size);
  line-height: var(--preview-editor-line);
}
.preview-code { min-width: 0; flex: 1; overflow: auto; }
.preview-line { display: flex; min-width: max-content; min-height: var(--preview-editor-line); align-items: center; white-space: pre; }
.preview-line code { position: relative; font: inherit; }
.preview-line.preview-current-line { background: var(--preview-editor-line-highlight); }
.preview-line-number { display: inline-block; width: 30px; flex: none; margin-right: 8px; color: var(--preview-editor-line-number); text-align: right; user-select: none; }
.preview-active-line-number { color: var(--preview-editor-active-line-number); }
.preview-selection { background: var(--preview-editor-selection); }
.preview-cursor { display: inline-block; height: 1.1em; margin-left: 2px; border-left: 2px solid var(--preview-editor-cursor); vertical-align: -0.15em; }
.preview-keyword { color: var(--preview-keyword); font-weight: var(--preview-keyword-weight); font-style: var(--preview-keyword-style); }
.preview-identifier { color: var(--preview-identifier); font-weight: var(--preview-identifier-weight); font-style: var(--preview-identifier-style); }
.preview-string { color: var(--preview-string); font-weight: var(--preview-string-weight); font-style: var(--preview-string-style); }
.preview-number { color: var(--preview-number); font-weight: var(--preview-number-weight); font-style: var(--preview-number-style); }
.preview-comment { color: var(--preview-comment); font-weight: var(--preview-comment-weight); font-style: var(--preview-comment-style); }
.preview-quoted { color: var(--preview-quoted); font-weight: var(--preview-quoted-weight); font-style: var(--preview-quoted-style); }

.preview-result {
  position: relative;
  display: flex;
  min-width: 0;
  flex-direction: column;
  justify-content: center;
  padding: 12px 10px;
  overflow: hidden;
  background: var(--preview-result-bg);
  font-family: var(--preview-result-font);
  font-size: var(--preview-result-size);
}
.preview-result-row {
  display: grid;
  grid-template-columns: 28px repeat(3, minmax(0, 1fr));
  min-height: 28px;
  align-items: center;
  border-bottom: 1px solid color-mix(in srgb, var(--preview-result-header) 18%, transparent);
}
.preview-result-row span {
  min-width: 0;
  padding: 0 5px;
  overflow: hidden;
  color: var(--preview-result-cell);
  font-weight: var(--preview-result-cell-weight);
  font-style: var(--preview-result-cell-style);
  text-overflow: ellipsis;
  white-space: nowrap;
}
.preview-result-header { background: var(--preview-result-header-bg); }
.preview-result-striped { background: var(--preview-result-stripe); }
.preview-result-header span { color: var(--preview-result-header); font-weight: var(--preview-result-header-weight); font-style: var(--preview-result-header-style); }
.preview-result-row-number { color: var(--preview-result-row-number) !important; font-weight: var(--preview-result-row-number-weight) !important; font-style: var(--preview-result-row-number-style) !important; text-align: right; }
.preview-result-header .preview-result-row-number { color: var(--preview-result-header) !important; font-weight: var(--preview-result-header-weight) !important; font-style: var(--preview-result-header-style) !important; }
.preview-result-selected { outline: 1px solid var(--preview-result-border); background: var(--preview-result-selection); }
.preview-result-compared { background: var(--preview-result-compare); }
.preview-null { color: var(--preview-result-null) !important; font-weight: var(--preview-result-null-weight) !important; font-style: var(--preview-result-null-style) !important; }
.preview-binary { color: var(--preview-result-binary) !important; font-weight: var(--preview-result-binary-weight) !important; font-style: var(--preview-result-binary-style) !important; }

.preview-loading-overlay {
  position: absolute;
  inset: 0;
  z-index: 2;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 12px;
  background: var(--preview-result-bg);
  opacity: 0;
  pointer-events: none;
  transition: opacity 180ms cubic-bezier(0.23, 1, 0.32, 1);
}
.preview-loading-overlay.visible {
  opacity: 1;
}
.preview-loading-brand {
  width: 84px;
  max-height: 58px;
  object-fit: contain;
}
.preview-loading-label {
  color: var(--preview-result-cell);
  font-family: var(--preview-ui-font);
  font-size: 12px;
  font-weight: 500;
}

.appearance-tabs {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 4px;
  padding: 4px;
  border: 1px solid var(--db-border-soft);
  border-radius: 10px;
  background: var(--db-panel-soft);
}
.appearance-tab {
  height: 30px;
  border: 0;
  border-radius: 7px;
  background: transparent;
  color: var(--db-muted);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  transition: transform 140ms cubic-bezier(0.23, 1, 0.32, 1), background-color 150ms ease, color 150ms ease;
}
.appearance-tab:hover { color: var(--db-text); }
.appearance-tab:active { transform: scale(0.98); }
.appearance-tab.active {
  background: var(--db-control-bg);
  color: var(--db-text);
  font-weight: 600;
  box-shadow: var(--db-shadow-sm);
}

.appearance-section { display: flex; flex-direction: column; gap: 10px; }
.appearance-section-divided { padding-top: 14px; border-top: 1px solid var(--db-border-soft); }
.appearance-section-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.appearance-section-heading strong { color: var(--db-text); font-size: 13px; font-weight: 600; }
.appearance-section-heading span { color: var(--db-muted); font-size: 12px; }

.appearance-presets { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 10px; }
.appearance-preset {
  display: flex;
  min-width: 0;
  align-items: center;
  gap: 10px;
  padding: 9px 10px;
  border: 1px solid var(--db-border-soft);
  border-radius: 10px;
  background: var(--db-panel-soft);
  color: var(--db-text);
  text-align: left;
  cursor: pointer;
  transition: transform 140ms cubic-bezier(0.23, 1, 0.32, 1), border-color 150ms ease, background-color 150ms ease;
}
.appearance-preset:hover, .appearance-preset.active { border-color: var(--db-accent); background: var(--db-accent-soft); }
.appearance-preset:active { transform: scale(0.98); }
.appearance-preset-swatch {
  display: flex;
  width: 32px;
  height: 32px;
  flex: none;
  flex-direction: column;
  justify-content: center;
  gap: 3px;
  padding: 6px;
  overflow: hidden;
  border-radius: 7px;
  box-shadow: inset 0 0 0 1px color-mix(in srgb, currentColor 18%, transparent);
}
.appearance-preset-swatch i { display: block; width: 65%; height: 3px; border-radius: 3px; background: var(--swatch-accent); }
.appearance-preset-swatch i:nth-child(2) { width: 86%; background: var(--swatch-string); }
.appearance-preset-swatch i:nth-child(3) { width: 48%; background: var(--swatch-comment); }
.appearance-preset-label {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  font-size: 12px;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.appearance-preset > .el-icon { flex: none; color: var(--db-accent); }

.appearance-ui-font-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.appearance-ui-font-label {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  color: var(--db-text);
  font-size: 12px;
}
.appearance-pill {
  padding: 2px 7px;
  border-radius: 6px;
  background: var(--db-panel-soft);
  border: 1px solid var(--db-border-soft);
  color: var(--db-muted);
  font-size: 11px;
}
.appearance-ui-font-row select {
  width: 260px;
  height: 32px;
  padding: 0 9px;
  border: 1px solid var(--db-border);
  border-radius: 8px;
  background: var(--db-control-bg);
  color: var(--db-text);
  font-size: 12px;
  outline: 0;
}

.appearance-fields { display: grid; gap: 10px; }
.appearance-fields-three { grid-template-columns: 1.5fr .75fr .75fr; }
.appearance-fields-three-even { grid-template-columns: repeat(3, minmax(0, 1fr)); }
.appearance-fields-four { grid-template-columns: repeat(4, minmax(0, 1fr)); }
.appearance-fields > label {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 6px;
  color: var(--db-muted);
  font-size: 12px;
}
.appearance-fields select {
  width: 100%;
  height: 32px;
  padding: 0 9px;
  border: 1px solid var(--db-border);
  border-radius: 8px;
  background: var(--db-control-bg);
  color: var(--db-text);
  font-size: 12px;
  outline: 0;
}
.appearance-fields :deep(.el-input-number) { width: 100%; height: 32px; }
.appearance-fields :deep(.el-input__wrapper) { min-height: 32px; }

.appearance-color-field {
  display: flex;
  min-width: 0;
  flex-direction: row !important;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 7px 10px;
  border: 1px solid var(--db-border-soft);
  border-radius: 8px;
  background: var(--db-panel-soft);
  color: var(--db-text) !important;
  font-size: 12px !important;
  cursor: pointer;
}
.appearance-color-field:hover { border-color: var(--db-border); }
.appearance-color-field.compact {
  padding: 0;
  border: 0;
  background: transparent;
}
.appearance-color-label {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.appearance-color-field input {
  width: 24px;
  height: 24px;
  flex: none;
  padding: 0;
  border: 1px solid var(--db-border);
  border-radius: 6px;
  background: transparent;
  cursor: pointer;
}

.appearance-token-list { display: flex; flex-direction: column; }
.appearance-token-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  min-height: 40px;
  padding: 4px 0;
  border-bottom: 1px solid var(--db-border-soft);
}
.appearance-token-row:last-child { border-bottom: 0; }
.appearance-token-label { color: var(--db-text); font-size: 12px; }
.appearance-token-controls { display: inline-flex; align-items: center; gap: 8px; }
.appearance-style-btn {
  width: 28px;
  height: 28px;
  border: 1px solid var(--db-border);
  border-radius: 6px;
  background: var(--db-control-bg);
  color: var(--db-muted);
  font-size: 12px;
  cursor: pointer;
  transition: transform 140ms cubic-bezier(0.23, 1, 0.32, 1), border-color 150ms ease, background-color 150ms ease, color 150ms ease;
}
.appearance-style-btn:hover { color: var(--db-text); border-color: var(--db-accent); }
.appearance-style-btn:active { transform: scale(0.96); }
.appearance-style-btn.active {
  border-color: var(--db-accent);
  background: var(--db-accent-soft);
  color: var(--db-accent);
}
.appearance-style-bold { font-weight: 700; }
.appearance-style-italic { font-style: italic; font-family: Georgia, serif; }

.appearance-loading-options { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 10px; }
.appearance-loading-option {
  display: flex;
  min-width: 0;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 10px 12px;
  border: 1px solid var(--db-border-soft);
  border-radius: 10px;
  background: var(--db-panel-soft);
  color: var(--db-text);
  text-align: left;
  cursor: pointer;
  transition: transform 140ms cubic-bezier(0.23, 1, 0.32, 1), border-color 150ms ease, background-color 150ms ease;
}
.appearance-loading-option:hover, .appearance-loading-option.active {
  border-color: var(--db-accent);
  background: var(--db-accent-soft);
}
.appearance-loading-option:active { transform: scale(0.98); }
.appearance-loading-copy { display: flex; min-width: 0; flex-direction: column; gap: 3px; }
.appearance-loading-copy strong { font-size: 12px; font-weight: 600; }
.appearance-loading-copy small { color: var(--db-muted); font-size: 11px; }
.appearance-loading-option > svg { width: 15px; flex: none; color: var(--db-accent); }

.appearance-drawer-footer {
  display: flex;
  width: 100%;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.appearance-drawer-actions { display: inline-flex; align-items: center; gap: 8px; }
.appearance-restore-btn {
  height: 32px;
  padding: 0 12px;
  border: 1px solid var(--db-border-soft);
  border-radius: 8px;
  background: transparent;
  color: var(--db-muted);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  transition: transform 140ms cubic-bezier(0.23, 1, 0.32, 1), color 150ms ease, background-color 150ms ease;
}
.appearance-restore-btn:hover { color: var(--db-text); background: var(--db-panel-soft); }
.appearance-restore-btn:active { transform: scale(0.98); }

@media (max-height: 540px) {
  :global(.appearance-scheme-drawer .el-drawer__body) { overflow: auto; }
  .appearance-tab-body { overflow-y: visible; }
}
@media (max-width: 620px) {
  .appearance-preview { grid-template-columns: 1fr; }
  .appearance-presets, .appearance-loading-options, .appearance-fields-three-even { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .appearance-fields-four { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .appearance-ui-font-row { flex-direction: column; align-items: stretch; }
  .appearance-ui-font-row select { width: 100%; }
}
</style>
