<template>
  <el-dialog :model-value="modelValue" title="网格截图" :close-icon="CloseIcon"
             width="min(1100px, 96vw)" class="result-snapshot-dialog" append-to-body destroy-on-close
             :close-on-click-modal="!exporting" :close-on-press-escape="!exporting" :show-close="!exporting"
             @update:model-value="close" @closed="clearFeedback">
    <div v-if="source" class="result-snapshot-layout">
      <div class="result-snapshot-main">
        <div class="result-snapshot-preview" aria-label="截图预览">
          <div ref="exportRoot" class="result-snapshot-export" :data-snapshot-theme="options.theme">
            <div class="result-snapshot-card" :class="{ 'is-compact': options.compact, 'is-wrapped': options.wrapCells }">
              <div v-if="options.windowControls || options.title.trim()" class="result-snapshot-bar">
                <span v-if="options.windowControls" class="result-snapshot-lights" aria-hidden="true">
                  <i /><i /><i />
                </span>
                <span class="result-snapshot-title">{{ options.title.trim() }}</span>
              </div>
              <table class="result-snapshot-table">
                <thead v-if="options.transpose || options.fieldNames">
                  <tr>
                    <th v-if="options.rowNumbers" class="snapshot-number">#</th>
                    <template v-if="options.transpose">
                      <th v-if="options.fieldNames">字段名</th>
                      <th v-for="(_, index) in source.rows" :key="index">#{{ index + 1 }}</th>
                    </template>
                    <template v-else>
                      <th v-for="(column, index) in source.columns" :key="index">
                        <span class="snapshot-field-name">{{ column.label }}</span>
                        <span v-if="options.columnTypes && column.typeName" class="snapshot-meta">{{ column.typeName }}</span>
                        <span v-if="options.columnDetails && column.remarks" class="snapshot-meta">{{ column.remarks }}</span>
                      </th>
                    </template>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="(row, rowIndex) in displayRows" :key="rowIndex">
                    <td v-if="options.rowNumbers" class="snapshot-number">{{ rowIndex + 1 }}</td>
                    <th v-if="options.transpose && options.fieldNames" scope="row">
                      <span class="snapshot-field-name">{{ source.columns[rowIndex].label }}</span>
                      <span v-if="options.columnTypes && source.columns[rowIndex].typeName" class="snapshot-meta">{{ source.columns[rowIndex].typeName }}</span>
                      <span v-if="options.columnDetails && source.columns[rowIndex].remarks" class="snapshot-meta">{{ source.columns[rowIndex].remarks }}</span>
                    </th>
                    <td v-for="(value, columnIndex) in row" :key="columnIndex"
                        :class="{ 'snapshot-null': value === null }">{{ value === null ? 'NULL' : value }}</td>
                  </tr>
                </tbody>
              </table>
            </div>
          </div>
        </div>
        <div class="result-snapshot-counts">
          <span>{{ source.rows.length }} 行</span><span>{{ source.columns.length }} 列</span>
          <span>{{ source.selectedCellCount }} 个单元格</span>
        </div>
      </div>
      <div class="result-snapshot-settings" aria-label="截图设置">
        <section>
          <h3>外观</h3>
          <label>主题</label>
          <div class="result-snapshot-themes">
            <el-button :icon="SunIcon" :aria-pressed="options.theme === 'light'" :disabled="exporting"
                       @click="options.theme = 'light'">浅色</el-button>
            <el-button :icon="MoonIcon" :aria-pressed="options.theme === 'dark'" :disabled="exporting"
                       @click="options.theme = 'dark'">深色</el-button>
          </div>
          <div class="result-snapshot-setting">
            <span>窗口按钮</span><el-switch v-model="options.windowControls" aria-label="窗口按钮" :disabled="exporting" />
          </div>
        </section>
        <section>
          <h3>布局</h3>
          <div v-for="setting in layoutSettings" :key="setting.key" class="result-snapshot-setting">
            <span>{{ setting.label }}</span>
            <el-switch v-model="options[setting.key]" :aria-label="setting.label" :disabled="exporting" />
          </div>
        </section>
        <section>
          <h3>字段元数据</h3>
          <div class="result-snapshot-setting">
            <span>字段类型</span><el-switch v-model="options.columnTypes" aria-label="字段类型"
                :disabled="exporting || !options.fieldNames || !hasTypes" />
          </div>
          <div class="result-snapshot-setting">
            <span>字段描述</span><el-switch v-model="options.columnDetails" aria-label="字段描述"
                :disabled="exporting || !options.fieldNames || !hasDetails" />
          </div>
        </section>
        <label class="result-snapshot-title-input">
          标题（可选）
          <el-input v-model="options.title" aria-label="截图标题" :disabled="exporting" placeholder="输入截图标题" />
        </label>
      </div>
    </div>
    <template #footer>
      <div class="result-snapshot-footer">
        <el-button :icon="RefreshIcon" :disabled="exporting" @click="reset">重置</el-button>
        <div>
          <el-button :disabled="exporting" @click="close(false)">关闭</el-button>
          <el-button :icon="copied ? CheckIcon : CopyIcon" :disabled="exporting || !source"
                     @click="exportImage('clipboard')">{{ copied ? '已复制' : '复制到剪贴板' }}</el-button>
          <el-button type="primary" :icon="ExportDataIcon" :loading="exporting" :disabled="!source"
                     @click="exportImage('file')">保存 PNG</el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from "vue";
import { ElMessage } from "element-plus";
import { CheckIcon, CloseIcon, CopyIcon, ExportDataIcon, MoonIcon, RefreshIcon, SunIcon } from "../icons";
import { copySnapshotPng, defaultSnapshotOptions, downloadSnapshotPng, resultSnapshotPng,
  type ResultSnapshotSource } from "../resultSnapshot";

const props = defineProps<{ modelValue: boolean; source: ResultSnapshotSource | null; theme: "light" | "dark" }>();
const emit = defineEmits<{ "update:modelValue": [value: boolean] }>();
const options = ref(defaultSnapshotOptions(props.theme, props.source?.title ?? ""));
const exportRoot = ref<HTMLElement>();
const exporting = ref(false);
const copied = ref(false);
let feedbackTimer: ReturnType<typeof setTimeout> | undefined;
const layoutSettings = [
  { key: "transpose", label: "转置" }, { key: "fieldNames", label: "字段名" },
  { key: "rowNumbers", label: "行号" }, { key: "wrapCells", label: "单元格自动换行" },
  { key: "compact", label: "紧凑单元格" }
] as const;
const hasTypes = computed(() => props.source?.columns.some(column => Boolean(column.typeName.trim())));
const hasDetails = computed(() => props.source?.columns.some(column => Boolean(column.remarks.trim())));
const displayRows = computed(() => {
  const source = props.source;
  if (!source) return [];
  return options.value.transpose ? source.columns.map((_, index) => source.rows.map(row => row[index])) : source.rows;
});

function clearFeedback(): void {
  clearTimeout(feedbackTimer);
  copied.value = false;
}
function reset(): void {
  options.value = defaultSnapshotOptions(props.theme, props.source?.title ?? "");
  clearFeedback();
}
function close(value: boolean): void {
  if (!exporting.value) emit("update:modelValue", value);
}
watch(() => props.modelValue, open => { if (open) reset(); }, { immediate: true });
watch([() => options.value.fieldNames, hasTypes, hasDetails], ([fields, types, details]) => {
  if (!fields || !types) options.value.columnTypes = false;
  if (!fields || !details) options.value.columnDetails = false;
});
watch(options, clearFeedback, { deep: true });
onBeforeUnmount(clearFeedback);

async function exportImage(kind: "clipboard" | "file"): Promise<void> {
  const element = exportRoot.value;
  if (!element || exporting.value) return;
  clearFeedback();
  exporting.value = true;
  // Flush pending title/switch changes before capturing, while clipboard.write itself
  // still starts in this click's activation scope.
  const render = async () => { await nextTick(); return resultSnapshotPng(element); };
  try {
    if (kind === "clipboard") {
      await copySnapshotPng(render);
      copied.value = true;
      feedbackTimer = setTimeout(clearFeedback, 2000);
      ElMessage.success("已复制图片到剪贴板");
    } else {
      downloadSnapshotPng(await render(), options.value.title);
      ElMessage.success("已开始下载 PNG");
    }
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : "截图失败，请重试");
  } finally { exporting.value = false; }
}
</script>

<style>
.result-snapshot-dialog { --el-dialog-margin-top: 5vh; max-height: 90vh; display: flex; flex-direction: column; }
.result-snapshot-dialog .el-dialog__body { display: flex; flex: 1; min-height: 0; overflow: hidden; }
.result-snapshot-dialog .el-dialog__footer { border-top: 1px solid var(--db-border-soft); padding-top: 16px; }
.result-snapshot-layout { display: flex; gap: 20px; width: 100%; min-height: 0; }
.result-snapshot-main { display: flex; flex: 1; flex-direction: column; min-width: 0; min-height: 0; }
.result-snapshot-preview { overflow: auto; flex: 1; min-height: 180px; height: min(600px, 65vh); border: 1px solid var(--db-border-soft); border-radius: 8px; background: var(--db-surface-secondary, var(--db-content)); }
.result-snapshot-counts { display: flex; flex-wrap: wrap; gap: 16px; padding-top: 10px; color: var(--el-text-color-secondary); font-size: 12px; }
.result-snapshot-settings { width: 240px; flex-shrink: 0; overflow-y: auto; }
.result-snapshot-settings section { padding: 0 0 12px; margin-bottom: 12px; border-bottom: 1px solid var(--db-border-soft); }
.result-snapshot-settings h3 { margin: 0 0 10px; color: var(--el-text-color-secondary); font-size: 12px; font-weight: 500; }
.result-snapshot-settings label { display: block; font-size: 13px; }
.result-snapshot-themes { display: flex; gap: 8px; margin: 8px 0; }
.result-snapshot-themes .el-button { flex: 1; margin: 0; }
.result-snapshot-themes [aria-pressed="true"] { border-color: var(--el-color-primary); color: var(--el-color-primary); }
.result-snapshot-setting { display: flex; align-items: center; justify-content: space-between; gap: 12px; min-height: 32px; font-size: 13px; }
.result-snapshot-title-input .el-input { margin-top: 8px; }
.result-snapshot-footer { display: flex; justify-content: space-between; gap: 12px; }
.result-snapshot-footer > div { display: flex; gap: 8px; }
.result-snapshot-footer .el-button + .el-button { margin-left: 0; }
@media (max-width: 700px) {
  .result-snapshot-layout { flex-direction: column; overflow-y: auto; }
  .result-snapshot-preview { flex: none; height: 32vh; }
  .result-snapshot-settings { width: 100%; overflow: visible; }
  .result-snapshot-footer, .result-snapshot-footer > div { flex-wrap: wrap; }
}
</style>

<style scoped>
.result-snapshot-export {
  --snapshot-bg: #fff; --snapshot-bar: #f6f8fa; --snapshot-text: #24292f; --snapshot-muted: #57606a;
  --snapshot-border: #d0d7de; --snapshot-header: #efefef; --snapshot-stripe: #f0f0f0; --snapshot-number: #fff;
  display: inline-block; width: max-content; padding: 20px; vertical-align: top;
  color: var(--snapshot-text); font: 13px/1.4 -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif;
  text-align: left; color-scheme: light;
}
.result-snapshot-export[data-snapshot-theme="dark"] {
  --snapshot-bg: #0d1117; --snapshot-bar: #161b22; --snapshot-text: #e6edf3; --snapshot-muted: #8b949e;
  --snapshot-border: #30363d; --snapshot-header: #202022; --snapshot-stripe: #28282b; --snapshot-number: #23252a;
  color-scheme: dark;
}
.result-snapshot-export, .result-snapshot-export * { box-sizing: border-box; }
.result-snapshot-card { border: 1px solid var(--snapshot-border); border-radius: 8px; overflow: hidden; background: var(--snapshot-bg); box-shadow: 0 6px 14px #0004; }
.result-snapshot-bar { display: flex; align-items: center; gap: 12px; padding: 10px 14px; border-bottom: 1px solid var(--snapshot-border); background: var(--snapshot-bar); color: var(--snapshot-muted); }
.result-snapshot-lights { display: flex; flex: none; gap: 8px; }
.result-snapshot-lights i { display: block; width: 12px; height: 12px; border-radius: 50%; background: #ff5f57; }
.result-snapshot-lights i:nth-child(2) { background: #febc2e; }
.result-snapshot-lights i:nth-child(3) { background: #28c840; }
.result-snapshot-title { white-space: pre; font-size: 12px; font-weight: 500; }
.result-snapshot-table { border-collapse: separate; border-spacing: 0; width: 100%; font-size: inherit; line-height: 1.4; }
.result-snapshot-table th, .result-snapshot-table td { border-right: 1px solid var(--snapshot-border); border-bottom: 1px solid var(--snapshot-border); padding: 4px 12px; text-align: left; vertical-align: top; white-space: pre; }
.result-snapshot-table th { background: var(--snapshot-header); font-weight: 600; padding: 6px 8px; }
.result-snapshot-table tr > :last-child { border-right: 0; }
.result-snapshot-table tbody tr:last-child > * { border-bottom: 0; }
.result-snapshot-table tbody tr:nth-child(even) { background: var(--snapshot-stripe); }
.result-snapshot-table .snapshot-number { min-width: 42px; width: 1%; text-align: right; color: var(--snapshot-muted); font-variant-numeric: tabular-nums; }
.result-snapshot-table td.snapshot-number { background: var(--snapshot-number); }
.snapshot-field-name, .snapshot-meta { display: block; }
.snapshot-meta { font-size: 10px; line-height: 1.3; font-weight: 400; color: var(--snapshot-muted); }
.snapshot-null { font-style: italic; color: var(--snapshot-muted); }
.is-compact { font-size: 12px; }
.is-compact th, .is-compact td { padding: 3px 8px; }
.is-wrapped td:not(.snapshot-number) { max-width: 420px; white-space: pre-wrap; overflow-wrap: anywhere; }
</style>
