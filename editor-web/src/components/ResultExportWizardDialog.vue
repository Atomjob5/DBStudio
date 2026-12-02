<template>
  <el-dialog :model-value="modelValue" :close-icon="CloseIcon" width="min(520px, calc(100vw - 32px))"
             class="result-export-wizard-dialog" append-to-body destroy-on-close
             @update:model-value="emit('update:modelValue', $event)">
    <template #header>
      <div class="wizard-header">
        <div class="wizard-title-row">
          <span class="wizard-title">高级导出</span>
        </div>
        <nav class="wizard-steps" aria-label="导出步骤">
          <template v-for="(step, idx) in steps" :key="step.id">
            <button type="button" class="wizard-step-pill"
                    :class="{ 'is-active': idx === currentStepIndex, 'is-done': idx < currentStepIndex }"
                    @click="goToStep(step.id)">
              <span class="wizard-step-num">{{ idx < currentStepIndex ? '✓' : idx + 1 }}</span>
              <span>{{ step.label }}</span>
            </button>
            <span v-if="idx < steps.length - 1" class="wizard-step-line" aria-hidden="true" />
          </template>
        </nav>
      </div>
    </template>

    <div class="wizard-body" :class="slideDir === 'prev' ? 'is-slide-prev' : 'is-slide-next'" :key="currentStepId">
      <!-- STEP 1: SCOPE & TRUNCATION -->
      <template v-if="currentStepId === 'scope'">
        <div class="wizard-stage">
          <div v-if="candidates.length > 1" class="stage-cards-fan">
            <div v-if="candidates.length > 1" class="stage-mini-card is-back is-left"
                 :class="resultScope === 'all' ? 'is-selected' : 'is-dimmed'">
              <div class="stage-mini-head">
                <span>{{ backLeftCandidate.label }}</span>
                <span class="mono">{{ backLeftCandidate.rowCount }}行</span>
              </div>
              <div class="stage-mini-bars">
                <span class="w80" /><span class="w60" /><span class="w100" />
              </div>
            </div>

            <div v-if="candidates.length > 2" class="stage-mini-card is-back is-right"
                 :class="resultScope === 'all' ? 'is-selected' : 'is-dimmed'">
              <div class="stage-mini-head">
                <span>{{ backRightCandidate.label }}</span>
                <span class="mono">{{ backRightCandidate.rowCount }}行</span>
              </div>
              <div class="stage-mini-bars">
                <span class="w75" /><span class="w100" /><span class="w65" />
              </div>
            </div>

            <div class="stage-mini-card is-primary is-selected"
                 :class="{ 'is-zoomed': resultScope === 'current' }">
              <div class="stage-mini-head">
                <span>{{ primaryCandidate.label }}</span>
                <span v-if="primaryCandidate.truncated" class="stage-tag"
                      :class="dataScope === 'full' ? 'is-full' : 'is-warn'">
                  {{ dataScope === 'full' ? '全量' : '已截断' }}
                </span>
                <span v-else class="mono">{{ primaryCandidate.rowCount }}行</span>
              </div>
              <div class="stage-mini-bars">
                <span class="w100 is-accent" /><span class="w80" /><span class="w92" />
                <div class="stage-extra-rows" :class="{ 'is-expanded': dataScope === 'full' && selectedHasTruncated }">
                  <span class="w84 is-success" /><span class="w72 is-success" /><span class="w100 is-success" />
                </div>
                <div v-if="primaryCandidate.truncated && dataScope === 'visible'" class="stage-trunc-line">
                  ··· {{ primaryCandidate.rowCount }} 行 ···
                </div>
              </div>
            </div>
          </div>

          <div v-else class="stage-cards-fan">
            <div class="stage-mini-card is-primary is-selected is-zoomed">
              <div class="stage-mini-head">
                <span>{{ primaryCandidate.label }}</span>
                <span class="stage-tag" :class="dataScope === 'full' ? 'is-full' : 'is-warn'">
                  {{ dataScope === 'full' ? '全量' : '已截断' }}
                </span>
              </div>
              <div class="stage-mini-bars">
                <span class="w100 is-accent" /><span class="w80" /><span class="w92" />
                <div class="stage-extra-rows" :class="{ 'is-expanded': dataScope === 'full' }">
                  <span class="w84 is-success" /><span class="w72 is-success" /><span class="w100 is-success" />
                </div>
                <div v-if="dataScope === 'visible'" class="stage-trunc-line">
                  ··· {{ primaryCandidate.rowCount }} 行 ···
                </div>
              </div>
            </div>
          </div>
        </div>

        <div class="wizard-controls">
          <div v-if="candidates.length > 1" class="wizard-tile-grid cols-2">
            <button type="button" class="wizard-tile is-row" :class="{ 'is-active': resultScope === 'all' }"
                    @click="resultScope = 'all'">
              <span class="tile-title">全部结果集</span>
              <span class="tile-badge mono">{{ candidates.length }}</span>
            </button>
            <button type="button" class="wizard-tile is-row" :class="{ 'is-active': resultScope === 'current' }"
                    @click="resultScope = 'current'">
              <span class="tile-title">仅当前结果</span>
              <span class="tile-meta mono">{{ activeCandidate.label }}</span>
            </button>
          </div>

          <label v-if="selectedHasTruncated" class="wizard-inline-bar is-clickable">
            <span class="inline-bar-label">
              <i class="warn-dot" aria-hidden="true" />
              <span>重新加载全部数据</span>
            </span>
            <el-switch v-model="reloadAllData" size="small" aria-label="重新加载全部数据" />
          </label>
        </div>
      </template>

      <!-- STEP 2: FORMAT -->
      <template v-else-if="currentStepId === 'format'">
        <div class="wizard-stage">
          <div v-if="format === 'excel'" class="stage-workbook">
            <div class="wb-head">
              <span class="wb-name">
                <i class="wb-badge">X</i>
                <span class="mono">{{ selectedTargets.length > 1 ? 'results.xlsx' : 'result.xlsx' }}</span>
              </span>
              <span class="mono wb-count">{{ selectedTargets.length }} Sheet</span>
            </div>
            <div class="wb-grid">
              <span class="c-head" /><span class="c-head" /><span class="c-head" />
              <span /><span /><span />
              <span /><span /><span />
            </div>
            <div class="wb-tabs">
              <span v-for="(item, idx) in previewSheetLabels" :key="idx" class="wb-tab"
                    :class="{ 'is-active': idx === activeSheetAnim % previewSheetLabels.length }">
                {{ item }}
              </span>
            </div>
          </div>

          <div v-else-if="format === 'csv'" class="stage-csv">
            <div v-if="selectedTargets.length > 1" class="stage-zip-anim">
              <span class="zip-file f1 mono">{{ previewSheetLabels[0] }}.csv</span>
              <span class="zip-file f2 mono">{{ previewSheetLabels[1] || '结果 2' }}.csv</span>
              <span v-if="selectedTargets.length > 2" class="zip-file f3 mono">{{ previewSheetLabels[2] }}.csv</span>
              <div class="zip-core">
                <span class="zip-icon">ZIP</span>
                <div>
                  <div class="mono zip-title">results.zip</div>
                  <div class="mono zip-sub">{{ selectedTargets.length }} × .csv</div>
                </div>
              </div>
            </div>
            <div v-else class="stage-csv-single mono">
              <div class="csv-head">{{ previewColumns.map((c) => c.label).join(',') }}</div>
              <div class="csv-row">1001,SALES_0001,C</div>
              <div class="csv-row">1002,SALES_0002,E</div>
            </div>
          </div>

          <div v-else class="stage-sql mono">
            <div class="sql-cmt">-- {{ activeCandidate.label }}</div>
            <div class="sql-line l1"><b>insert into</b> {{ sqlSampleTable }}({{ previewColumns[0]?.label || 'ID' }})</div>
            <div class="sql-line l2"><b>values</b>(1001);</div>
            <div v-if="selectedTargets.length > 1" class="sql-chips">
              <span v-for="(t, idx) in selectedTargets.slice(0, 4)" :key="idx" class="sql-chip"
                    :class="t.sqlSupported ? 'is-ok' : 'is-skip'">
                {{ t.sqlSupported ? '✓' : '✕' }} {{ t.label }}
              </span>
            </div>
          </div>
        </div>

        <div class="wizard-controls">
          <div class="wizard-tile-grid cols-3" role="radiogroup" aria-label="导出格式">
            <button type="button" class="wizard-tile is-center" :class="{ 'is-active': format === 'excel' }"
                    @click="format = 'excel'">
              <span class="tile-title">Excel</span>
              <span class="tile-meta mono">{{ selectedTargets.length > 1 ? `${selectedTargets.length} Sheet` : '.xlsx' }}</span>
            </button>
            <button type="button" class="wizard-tile is-center" :class="{ 'is-active': format === 'csv' }"
                    @click="format = 'csv'">
              <span class="tile-title">CSV</span>
              <span class="tile-meta mono">{{ selectedTargets.length > 1 ? 'ZIP 打包' : '.csv' }}</span>
            </button>
            <button type="button" class="wizard-tile is-center" :class="{ 'is-active': format === 'sql' }"
                    :disabled="sqlSupportedCount === 0" @click="format = 'sql'">
              <span class="tile-title">SQL</span>
              <span class="tile-meta mono">{{ sqlTileMeta }}</span>
            </button>
          </div>
        </div>
      </template>

      <!-- STEP 3: HEADER DISPLAY MODE -->
      <template v-else-if="currentStepId === 'header'">
        <div class="wizard-stage px-stage">
          <div class="stage-table-card">
            <table>
              <thead>
                <tr class="row-1">
                  <th v-for="(col, idx) in previewHeaderCells" :key="`${headerMode}-${idx}`" class="hdr-blur-in">
                    <span v-if="headerMode === 'name_comment' && col.commentText" class="hdr-mix">
                      <b class="mono">{{ col.name }}</b>
                      <small>({{ col.commentText }})</small>
                    </span>
                    <span v-else :class="{ mono: headerMode !== 'comment' || col.fallback }">
                      {{ col.row1 }}
                    </span>
                  </th>
                </tr>
                <tr v-if="headerMode === 'two_rows'" class="row-2 row2-slide-in">
                  <th v-for="(col, idx) in previewHeaderCells" :key="idx">
                    <span v-if="col.row2">{{ col.row2 }}</span>
                    <span v-else class="empty-dash">—</span>
                  </th>
                </tr>
              </thead>
              <tbody>
                <tr v-if="headerMode === 'two_rows'"><td :colspan="previewHeaderCells.length" class="freeze-cell"><div class="freeze-line" /></td></tr>
                <tr class="mono"><td>1001</td><td>SALES_0001</td><td>C</td></tr>
                <tr class="mono"><td>1002</td><td>SALES_0002</td><td>E</td></tr>
              </tbody>
            </table>
          </div>
        </div>

        <div class="wizard-controls">
          <div class="wizard-tile-grid cols-2" role="radiogroup" aria-label="表头展示方式">
            <button type="button" class="wizard-tile is-row-icon" :class="{ 'is-active': headerMode === 'name' }"
                    @click="headerMode = 'name'">
              <span class="hdr-badge mono">A</span>
              <span class="tile-title">字段名称</span>
            </button>
            <button type="button" class="wizard-tile is-row-icon" :class="{ 'is-active': headerMode === 'comment' }"
                    @click="headerMode = 'comment'">
              <span class="hdr-badge">注</span>
              <span class="tile-title">字段注释</span>
            </button>
            <button type="button" class="wizard-tile is-row-icon" :class="{ 'is-active': headerMode === 'name_comment' }"
                    @click="headerMode = 'name_comment'">
              <span class="hdr-badge is-sm">A+注</span>
              <span class="tile-title">字段名称 + 注释</span>
            </button>
            <button type="button" class="wizard-tile is-row-icon" :class="{ 'is-active': headerMode === 'two_rows' }"
                    @click="headerMode = 'two_rows'">
              <span class="hdr-badge is-lines"><i /><i /></span>
              <span class="tile-title">两行表头</span>
            </button>
          </div>
        </div>
      </template>

      <!-- STEP 4: LONG COMMENT PROTECTION -->
      <template v-else>
        <div class="wizard-stage px-stage">
          <div class="stage-comment-wrap">
            <div class="stage-zoom-cell">
              <div class="zoom-head" :class="{ 'is-wrapped': longCommentPolicy === 'full' }">
                <div v-if="headerMode === 'two_rows'" class="zoom-col-name mono">{{ longestCommentColumn.label }}</div>
                <div class="zoom-col-text hdr-blur-in" :key="`${longCommentPolicy}-${maxCommentLength}-${headerMode}`"
                     :class="{ 'is-sub': headerMode === 'two_rows', 'is-wrapped': longCommentPolicy === 'full' }">
                  {{ zoomCommentPreview }}
                </div>
                <div v-if="longCommentPolicy === 'truncate'" class="zoom-ruler" :style="{ left: `${rulerPercent}%` }" />
                <span v-if="showExcelNoteStage" class="zoom-note-tri" />
              </div>
              <div class="zoom-data mono">C</div>
            </div>

            <div v-if="showExcelNoteStage" class="stage-note-card">
              <div class="note-card-head"><i /><span>Excel 批注</span></div>
              <div class="note-card-body">{{ longestCommentClean }}</div>
            </div>
          </div>
        </div>

        <div class="wizard-controls">
          <div class="wizard-tile-grid cols-3" role="radiogroup" aria-label="长注释处理">
            <button type="button" class="wizard-tile is-center" :class="{ 'is-active': longCommentPolicy === 'smart' }"
                    @click="longCommentPolicy = 'smart'">
              <span class="tile-title">智能精简</span>
              <span class="tile-meta is-accent">推荐</span>
            </button>
            <button type="button" class="wizard-tile is-center" :class="{ 'is-active': longCommentPolicy === 'truncate' }"
                    @click="longCommentPolicy = 'truncate'">
              <span class="tile-title">定长截断</span>
              <span class="tile-meta mono">{{ maxCommentLength }} 字</span>
            </button>
            <button type="button" class="wizard-tile is-center" :class="{ 'is-active': longCommentPolicy === 'full' }"
                    @click="longCommentPolicy = 'full'">
              <span class="tile-title">完整保留</span>
              <span class="tile-meta">自动折行</span>
            </button>
          </div>

          <div v-if="longCommentPolicy === 'truncate'" class="wizard-inline-bar">
            <span class="inline-bar-label">截断上限</span>
            <div class="wizard-segmented cols-3" role="radiogroup" aria-label="截断字数上限">
              <button v-for="n in [16, 20, 32]" :key="n" type="button" class="seg-btn mono"
                      :class="{ 'is-active': maxCommentLength === n }" @click="maxCommentLength = n">
                {{ n }}
              </button>
            </div>
          </div>

          <label v-if="format === 'excel' && longCommentPolicy !== 'full'" class="wizard-inline-bar is-clickable">
            <span class="inline-bar-label">
              <span class="mini-note-tri" aria-hidden="true" />
              <span>Excel 批注保留完整原文</span>
            </span>
            <el-switch v-model="attachExcelNote" size="small" aria-label="Excel 批注保留完整原文" />
          </label>
        </div>
      </template>
    </div>

    <template #footer>
      <div class="wizard-footer">
        <el-button class="wizard-footer-btn" @click="handleLeftAction">
          {{ isFirstStep ? '取消' : '上一步' }}
        </el-button>
        <div class="wizard-footer-right">
          <el-button type="primary" class="wizard-footer-btn" @click="handleRightAction">
            {{ isLastStep ? '立即导出' : '下一步 →' }}
          </el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { CloseIcon } from "../icons";
import {
  cleanCommentText,
  formatExportComment,
  loadAdvancedExportPrefs,
  pickLongestCommentColumn,
  pickPreviewColumns,
  saveAdvancedExportPrefs,
  type ExportPreviewColumn
} from "../resultExport";
import type {
  ResultExportFormat,
  ResultExportHeaderMode,
  ResultExportHeaderOptions,
  ResultExportLongCommentPolicy
} from "../types";

export interface ExportWizardCandidate {
  key: string;
  label: string;
  executionId: string;
  resultIndex: number;
  rowCount: number;
  truncated: boolean;
  sqlSupported: boolean;
  tableName?: string;
  columns: ExportPreviewColumn[];
  rowIndices: number[];
  columnIndices: number[];
  columnRemarks: string[];
}

export interface ExportWizardConfirmPayload {
  format: ResultExportFormat;
  dataScope: "visible" | "full";
  targets: ExportWizardCandidate[];
  headerOptions: ResultExportHeaderOptions;
}

const props = defineProps<{
  modelValue: boolean;
  entryMode: "toolbar" | "selection";
  candidates: ExportWizardCandidate[];
  activeCandidateKey?: string;
  initialFormat?: ResultExportFormat;
}>();

const emit = defineEmits<{
  "update:modelValue": [value: boolean];
  confirm: [payload: ExportWizardConfirmPayload];
}>();

type WizardStepId = "scope" | "format" | "header" | "comment";

const currentStepId = ref<WizardStepId>("format");
const slideDir = ref<"next" | "prev">("next");
const resultScope = ref<"all" | "current">("all");
const dataScope = ref<"visible" | "full">("visible");
const reloadAllData = computed({
  get: () => dataScope.value === "full",
  set: (value: boolean) => {
    dataScope.value = value ? "full" : "visible";
  }
});
const format = ref<ResultExportFormat>("excel");
const headerMode = ref<ResultExportHeaderMode>("name_comment");
const longCommentPolicy = ref<ResultExportLongCommentPolicy>("smart");
const maxCommentLength = ref<number>(20);
const attachExcelNote = ref<boolean>(true);
const activeSheetAnim = ref(0);

let sheetTimer: ReturnType<typeof setInterval> | undefined;

const activeCandidate = computed<ExportWizardCandidate>(() => {
  return props.candidates.find((item) => item.key === props.activeCandidateKey)
    ?? props.candidates[0]
    ?? {
      key: "empty",
      label: "结果 1",
      executionId: "",
      resultIndex: 0,
      rowCount: 0,
      truncated: false,
      sqlSupported: false,
      columns: [],
      rowIndices: [],
      columnIndices: [],
      columnRemarks: []
    };
});

const selectedTargets = computed<ExportWizardCandidate[]>(() => {
  if (props.entryMode === "selection" || resultScope.value === "current" || props.candidates.length <= 1) {
    return props.candidates.length ? [activeCandidate.value] : [];
  }
  return props.candidates;
});

const primaryCandidate = computed(() => activeCandidate.value);
const otherCandidates = computed(() => props.candidates.filter((item) => item.key !== primaryCandidate.value.key));
const backLeftCandidate = computed(() => otherCandidates.value[0] ?? primaryCandidate.value);
const backRightCandidate = computed(() => otherCandidates.value[1] ?? backLeftCandidate.value);

const anyTruncated = computed(() => props.candidates.some((item) => item.truncated));
const selectedHasTruncated = computed(() => selectedTargets.value.some((item) => item.truncated));
const showScopeStep = computed(() => props.entryMode === "toolbar"
  && (props.candidates.length > 1 || anyTruncated.value));

const sqlSupportedCount = computed(() => selectedTargets.value.filter((item) => item.sqlSupported).length);

const steps = computed<Array<{ id: WizardStepId; label: string }>>(() => {
  const list: Array<{ id: WizardStepId; label: string }> = [];
  if (showScopeStep.value) list.push({ id: "scope", label: "范围" });
  list.push({ id: "format", label: "格式" });
  if (format.value !== "sql") {
    list.push({ id: "header", label: "表头" });
    if (headerMode.value !== "name") {
      list.push({ id: "comment", label: "长注释" });
    }
  }
  return list;
});

const currentStepIndex = computed(() => {
  const idx = steps.value.findIndex((item) => item.id === currentStepId.value);
  return idx >= 0 ? idx : 0;
});
const isFirstStep = computed(() => currentStepIndex.value === 0);
const isLastStep = computed(() => currentStepIndex.value === steps.value.length - 1);

const previewSheetLabels = computed(() => selectedTargets.value.slice(0, 3).map((item) => item.label));

const sqlSampleTable = computed(() => {
  const match = selectedTargets.value.find((item) => item.sqlSupported);
  return match?.tableName || "TARGET_TABLE";
});

const sqlTileMeta = computed(() => {
  if (sqlSupportedCount.value === 0) return "不可用";
  if (selectedTargets.value.length > 1) return `${sqlSupportedCount.value}/${selectedTargets.value.length} 表`;
  return ".sql";
});

const previewColumns = computed(() => pickPreviewColumns(activeCandidate.value.columns, 3));

const previewHeaderCells = computed(() => previewColumns.value.map((col) => {
  const formatted = formatExportComment(col.remarks, longCommentPolicy.value, maxCommentLength.value);
  const commentText = formatted.displayText;
  if (headerMode.value === "name") {
    return { name: col.label, commentText: "", row1: col.label, row2: null, fallback: false };
  }
  if (headerMode.value === "comment") {
    return { name: col.label, commentText, row1: commentText || col.label, row2: null, fallback: !commentText };
  }
  if (headerMode.value === "name_comment") {
    return {
      name: col.label,
      commentText,
      row1: commentText ? `${col.label} (${commentText})` : col.label,
      row2: null,
      fallback: false
    };
  }
  return { name: col.label, commentText, row1: col.label, row2: commentText, fallback: false };
}));

const longestCommentColumn = computed(() => pickLongestCommentColumn(activeCandidate.value.columns));
const longestCommentClean = computed(() => cleanCommentText(longestCommentColumn.value.remarks)
  || "状态 (A-草稿, C-已确认, E-已生效, I-已失效)");

const zoomCommentPreview = computed(() => {
  const formatted = formatExportComment(longestCommentClean.value, longCommentPolicy.value, maxCommentLength.value);
  if (headerMode.value === "name_comment") {
    return `${longestCommentColumn.value.label} (${formatted.displayText})`;
  }
  return formatted.displayText;
});

const showExcelNoteStage = computed(() => format.value === "excel"
  && longCommentPolicy.value !== "full"
  && attachExcelNote.value);

const rulerPercent = computed(() => (maxCommentLength.value <= 16 ? 54 : maxCommentLength.value <= 20 ? 68 : 84));

function stopSheetAnim(): void {
  if (sheetTimer !== undefined) {
    clearInterval(sheetTimer);
    sheetTimer = undefined;
  }
}

function syncSheetAnim(): void {
  stopSheetAnim();
  if (props.modelValue && currentStepId.value === "format" && format.value === "excel" && selectedTargets.value.length > 1) {
    sheetTimer = setInterval(() => {
      activeSheetAnim.value = (activeSheetAnim.value + 1) % Math.max(1, previewSheetLabels.value.length);
    }, 1500);
  }
}

watch(() => props.modelValue, (open) => {
  if (!open) {
    stopSheetAnim();
    return;
  }
  const prefs = loadAdvancedExportPrefs();
  headerMode.value = prefs.mode;
  longCommentPolicy.value = prefs.longCommentPolicy;
  maxCommentLength.value = prefs.maxCommentLength;
  attachExcelNote.value = prefs.attachExcelNote;
  resultScope.value = props.entryMode === "toolbar" && props.candidates.length > 1 ? "all" : "current";
  dataScope.value = "visible";
  format.value = props.initialFormat && (props.initialFormat !== "sql" || sqlSupportedCount.value > 0)
    ? props.initialFormat : "excel";
  slideDir.value = "next";
  currentStepId.value = showScopeStep.value ? "scope" : "format";
  activeSheetAnim.value = 0;
  syncSheetAnim();
}, { immediate: true });

watch([currentStepId, format, () => selectedTargets.value.length], syncSheetAnim);

watch(steps, (nextSteps) => {
  if (!nextSteps.some((step) => step.id === currentStepId.value)) {
    currentStepId.value = nextSteps[0]?.id ?? "format";
  }
});

watch(sqlSupportedCount, (count) => {
  if (count === 0 && format.value === "sql") {
    format.value = "excel";
  }
});

onBeforeUnmount(stopSheetAnim);

function goToStep(id: WizardStepId): void {
  const oldIdx = currentStepIndex.value;
  const nextIdx = steps.value.findIndex((item) => item.id === id);
  if (nextIdx < 0 || nextIdx === oldIdx) return;
  slideDir.value = nextIdx > oldIdx ? "next" : "prev";
  currentStepId.value = id;
}

function handleLeftAction(): void {
  if (isFirstStep.value) {
    emit("update:modelValue", false);
    return;
  }
  const prev = steps.value[currentStepIndex.value - 1];
  if (prev) {
    slideDir.value = "prev";
    currentStepId.value = prev.id;
  }
}

function handleRightAction(): void {
  if (!isLastStep.value) {
    const next = steps.value[currentStepIndex.value + 1];
    if (next) {
      slideDir.value = "next";
      currentStepId.value = next.id;
    }
    return;
  }
  const headerOptions: ResultExportHeaderOptions = {
    mode: format.value === "sql" ? "name" : headerMode.value,
    longCommentPolicy: longCommentPolicy.value,
    maxCommentLength: maxCommentLength.value,
    attachExcelNote: attachExcelNote.value
  };
  saveAdvancedExportPrefs({
    mode: headerMode.value,
    longCommentPolicy: longCommentPolicy.value,
    maxCommentLength: maxCommentLength.value,
    attachExcelNote: attachExcelNote.value
  });
  emit("confirm", {
    format: format.value,
    dataScope: selectedHasTruncated.value ? dataScope.value : "visible",
    targets: selectedTargets.value,
    headerOptions
  });
  emit("update:modelValue", false);
}
</script>

<style scoped>
.wizard-header {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.wizard-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.wizard-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--db-text);
}

.wizard-steps {
  display: flex;
  align-items: center;
  gap: 6px;
}

.wizard-step-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: 999px;
  border: 0;
  background: transparent;
  color: var(--db-muted);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  transition: background-color 140ms ease, color 140ms ease, transform 140ms cubic-bezier(0.23, 1, 0.32, 1);
}

.wizard-step-pill:active { transform: scale(0.97); }
.wizard-step-pill.is-active {
  background: var(--db-accent-soft);
  color: var(--db-accent);
}
.wizard-step-pill.is-done {
  color: var(--db-text);
}

.wizard-step-num {
  width: 16px;
  height: 16px;
  border-radius: 999px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 10px;
  font-weight: 600;
  background: var(--db-control-bg);
  color: var(--db-muted);
}

.wizard-step-pill.is-active .wizard-step-num {
  background: var(--db-accent-fill);
  color: #ffffff;
}
.wizard-step-pill.is-done .wizard-step-num {
  background: var(--db-success-fill);
  color: #ffffff;
}

.wizard-step-line {
  flex: 1;
  height: 1px;
  background: var(--db-border-soft);
}

.wizard-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.wizard-body.is-slide-next {
  animation: wizardSlideNext 220ms cubic-bezier(0.23, 1, 0.32, 1) both;
}
.wizard-body.is-slide-prev {
  animation: wizardSlidePrev 220ms cubic-bezier(0.23, 1, 0.32, 1) both;
}

@keyframes wizardSlideNext {
  from { opacity: 0; transform: translateX(14px); }
  to { opacity: 1; transform: translateX(0); }
}
@keyframes wizardSlidePrev {
  from { opacity: 0; transform: translateX(-14px); }
  to { opacity: 1; transform: translateX(0); }
}

.wizard-stage {
  position: relative;
  height: 196px;
  border-radius: 12px;
  background: var(--db-bg);
  border: 1px solid var(--db-border-soft);
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
}

.wizard-stage.px-stage {
  padding: 0 16px;
}

.mono {
  font-family: var(--db-editor-font-family, "SF Mono", Menlo, Consolas, monospace);
}

/* Stage 1: Scope */
.stage-cards-fan {
  position: relative;
  width: 100%;
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
}

.stage-mini-card {
  position: absolute;
  width: 124px;
  border-radius: 10px;
  background: var(--db-panel);
  border: 1.5px solid var(--db-border);
  box-shadow: var(--db-shadow-sm);
  overflow: hidden;
  transition: transform 320ms cubic-bezier(0.23, 1, 0.32, 1), opacity 240ms ease, border-color 200ms ease;
}

.stage-mini-card.is-selected {
  border-color: var(--db-accent);
}
.stage-mini-card.is-dimmed {
  opacity: 0.24;
  filter: grayscale(0.5);
}
.stage-mini-card.is-back.is-left {
  transform: translateX(-118px) translateY(6px) scale(0.92);
  z-index: 1;
}
.stage-mini-card.is-back.is-left.is-dimmed {
  transform: translateX(-56px) translateY(10px) scale(0.82);
}
.stage-mini-card.is-back.is-right {
  transform: translateX(118px) translateY(6px) scale(0.92);
  z-index: 1;
}
.stage-mini-card.is-back.is-right.is-dimmed {
  transform: translateX(56px) translateY(10px) scale(0.82);
}
.stage-mini-card.is-primary {
  width: 142px;
  transform: translateY(-4px) scale(1);
  z-index: 3;
}
.stage-mini-card.is-primary.is-zoomed {
  transform: translateY(-2px) scale(1.06);
}

.stage-mini-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 6px 9px;
  border-bottom: 1px solid var(--db-border-soft);
  background: var(--db-result-header-bg);
  font-size: 11px;
  font-weight: 600;
  color: var(--db-text);
}

.stage-tag {
  padding: 1px 5px;
  border-radius: 4px;
  font-size: 9.5px;
  font-weight: 600;
}
.stage-tag.is-warn { background: var(--db-warning-soft); color: var(--db-warning); }
.stage-tag.is-full { background: var(--db-success-soft); color: var(--db-success); }

.stage-mini-bars {
  padding: 8px;
  display: flex;
  flex-direction: column;
  gap: 5px;
}
.stage-mini-bars span {
  display: block;
  height: 7px;
  border-radius: 4px;
  background: var(--db-control-bg);
}
.stage-mini-bars span.is-accent { background: var(--db-accent-soft); }
.stage-mini-bars span.is-success { background: var(--db-success-soft); }
.w100 { width: 100%; }
.w92 { width: 92%; }
.w84 { width: 84%; }
.w80 { width: 80%; }
.w75 { width: 75%; }
.w72 { width: 72%; }
.w65 { width: 65%; }
.w60 { width: 60%; }

.stage-extra-rows {
  display: flex;
  flex-direction: column;
  gap: 5px;
  max-height: 0;
  opacity: 0;
  overflow: hidden;
  transition: max-height 300ms cubic-bezier(0.23, 1, 0.32, 1), opacity 220ms ease;
}
.stage-extra-rows.is-expanded {
  max-height: 44px;
  opacity: 1;
}

.stage-trunc-line {
  border-top: 1px dashed var(--db-warning);
  padding-top: 4px;
  text-align: center;
  font-size: 9.5px;
  color: var(--db-warning);
}

/* Stage 2: Format */
.stage-workbook {
  width: 280px;
  border-radius: 10px;
  background: var(--db-panel);
  border: 1px solid var(--db-border);
  box-shadow: var(--db-shadow-sm);
  overflow: hidden;
}

.wb-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 11px;
  background: var(--db-result-header-bg);
  border-bottom: 1px solid var(--db-border-soft);
  font-size: 11px;
  font-weight: 600;
}
.wb-name { display: inline-flex; align-items: center; gap: 6px; }
.wb-badge {
  width: 16px;
  height: 16px;
  border-radius: 4px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  background: var(--db-success-fill);
  color: #ffffff;
  font-style: normal;
  font-size: 10px;
  font-weight: 700;
}
.wb-count { color: var(--db-muted); font-size: 10px; }

.wb-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 6px;
  padding: 12px;
}
.wb-grid span {
  height: 9px;
  border-radius: 4px;
  background: var(--db-control-bg);
}
.wb-grid span.c-head {
  height: 11px;
  background: var(--db-accent-soft);
}

.wb-tabs {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 10px;
  background: var(--db-panel-soft);
  border-top: 1px solid var(--db-border-soft);
}
.wb-tab {
  padding: 2px 8px;
  border-radius: 5px;
  font-size: 10.5px;
  color: var(--db-muted);
  transition: background-color 200ms ease, color 200ms ease;
}
.wb-tab.is-active {
  background: var(--db-panel);
  color: var(--db-success);
  font-weight: 600;
  box-shadow: var(--db-shadow-sm);
}

.stage-zip-anim {
  position: relative;
  width: 300px;
  height: 140px;
  display: flex;
  align-items: center;
  justify-content: center;
}
.zip-file {
  position: absolute;
  padding: 4px 9px;
  border-radius: 8px;
  background: var(--db-panel);
  border: 1px solid var(--db-border);
  font-size: 10.5px;
  animation: zipPack 2.4s cubic-bezier(0.23, 1, 0.32, 1) infinite;
}
.zip-file.f1 { --tx: -96px; --ty: -26px; }
.zip-file.f2 { --tx: 96px; --ty: -22px; animation-delay: 140ms; }
.zip-file.f3 { --tx: -88px; --ty: 32px; animation-delay: 260ms; }
@keyframes zipPack {
  0%, 15% { opacity: 1; transform: translate(var(--tx), var(--ty)) scale(1); }
  48%, 72% { opacity: 0; transform: translate(0, 0) scale(0.55); }
  88%, 100% { opacity: 1; transform: translate(var(--tx), var(--ty)) scale(1); }
}

.zip-core {
  position: relative;
  z-index: 2;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 14px;
  border-radius: 12px;
  background: var(--db-panel);
  border: 1.5px solid var(--db-accent);
  box-shadow: var(--db-shadow-sm);
  animation: zipPulse 2.4s cubic-bezier(0.23, 1, 0.32, 1) infinite;
}
@keyframes zipPulse {
  0%, 42% { transform: scale(1); }
  52% { transform: scale(1.06); }
  68%, 100% { transform: scale(1); }
}
.zip-icon {
  width: 30px;
  height: 30px;
  border-radius: 8px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  background: var(--db-accent-soft);
  color: var(--db-accent);
  font-size: 11px;
  font-weight: 700;
}
.zip-title { font-size: 12px; font-weight: 600; }
.zip-sub { font-size: 10.5px; color: var(--db-muted); }

.stage-csv-single {
  width: 280px;
  padding: 12px 14px;
  border-radius: 10px;
  background: var(--db-panel);
  border: 1px solid var(--db-border);
  font-size: 11px;
  line-height: 1.7;
}
.csv-head { color: var(--db-accent); font-weight: 600; }
.csv-row { color: var(--db-text-secondary); }

.stage-sql {
  width: 320px;
  padding: 12px 14px;
  border-radius: 10px;
  background: #1b1d23;
  color: #e6ebf5;
  font-size: 11px;
  line-height: 1.65;
}
.sql-cmt { opacity: 0.6; }
.sql-line {
  clip-path: inset(0 100% 0 0);
  animation: clipReveal 460ms cubic-bezier(0.23, 1, 0.32, 1) forwards;
}
.sql-line.l2 { padding-left: 12px; animation-delay: 110ms; }
.sql-line b { color: #64d2ff; font-weight: 600; }
@keyframes clipReveal {
  to { clip-path: inset(0 0 0 0); }
}
.sql-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 8px;
}
.sql-chip {
  padding: 2px 7px;
  border-radius: 5px;
  font-family: -apple-system, BlinkMacSystemFont, sans-serif;
  font-size: 10.5px;
}
.sql-chip.is-ok { background: rgba(50, 215, 75, 0.18); color: #5ce070; }
.sql-chip.is-skip { background: rgba(255, 179, 64, 0.18); color: #ffb340; text-decoration: line-through; }

/* Stage 3: Header */
.stage-table-card {
  width: 100%;
  max-width: 404px;
  border-radius: 10px;
  background: var(--db-panel);
  border: 1px solid var(--db-border);
  box-shadow: var(--db-shadow-sm);
  overflow: hidden;
}
.stage-table-card table {
  width: 100%;
  border-collapse: collapse;
  font-size: 11.5px;
}
.stage-table-card th,
.stage-table-card td {
  padding: 7px 10px;
  text-align: left;
  border-right: 1px solid var(--db-border-soft);
  border-bottom: 1px solid var(--db-border-soft);
  white-space: nowrap;
  max-width: 148px;
  overflow: hidden;
  text-overflow: ellipsis;
}
.stage-table-card th:last-child,
.stage-table-card td:last-child { border-right: 0; }
.stage-table-card tbody tr:last-child td { border-bottom: 0; }
.stage-table-card tr.row-1 th {
  background: var(--db-result-header-bg);
  color: var(--db-text);
  font-weight: 600;
}
.stage-table-card tr.row-2 th {
  background: var(--db-accent-soft);
  color: var(--db-text-secondary);
  font-weight: 400;
  padding-top: 5px;
  padding-bottom: 5px;
}
.stage-table-card tbody td { color: var(--db-text-secondary); font-size: 11px; }
.hdr-mix small { font-weight: 400; color: var(--db-text-secondary); margin-left: 3px; }
.empty-dash { color: var(--db-muted); opacity: 0.45; }
.hdr-blur-in {
  animation: hdrBlurIn 200ms cubic-bezier(0.23, 1, 0.32, 1) both;
}
@keyframes hdrBlurIn {
  from { opacity: 0.35; filter: blur(2px); transform: translateY(3px); }
  to { opacity: 1; filter: blur(0); transform: translateY(0); }
}
.row2-slide-in {
  animation: row2Slide 240ms cubic-bezier(0.23, 1, 0.32, 1) both;
}
@keyframes row2Slide {
  from { opacity: 0; transform: translateY(-6px); }
  to { opacity: 1; transform: translateY(0); }
}
.stage-table-card td.freeze-cell { padding: 0; border-bottom: 0; }
.freeze-line {
  height: 2px;
  background: var(--db-accent);
  clip-path: inset(0 100% 0 0);
  animation: clipReveal 340ms cubic-bezier(0.23, 1, 0.32, 1) 100ms forwards;
}

/* Stage 4: Comment */
.stage-comment-wrap {
  display: flex;
  align-items: flex-start;
  justify-content: center;
  gap: 10px;
  width: 100%;
  max-width: 396px;
}
.stage-zoom-cell {
  flex: 0 0 216px;
  width: 216px;
  max-width: 100%;
  min-width: 0;
  border-radius: 10px;
  background: var(--db-panel);
  border: 1px solid var(--db-border);
  box-shadow: var(--db-shadow-sm);
  overflow: hidden;
}
.zoom-head {
  position: relative;
  padding: 10px 12px;
  background: var(--db-result-header-bg);
  border-bottom: 1px solid var(--db-border-soft);
  font-size: 12px;
  font-weight: 600;
}
.zoom-col-name { font-size: 11px; margin-bottom: 3px; color: var(--db-text); }
.zoom-col-text {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.zoom-col-text.is-sub { font-weight: 400; color: var(--db-text-secondary); }
.zoom-col-text.is-wrapped { white-space: normal; line-height: 1.4; }
.zoom-data { padding: 8px 12px; font-size: 11px; color: var(--db-text-secondary); }

.zoom-ruler {
  position: absolute;
  top: 0;
  bottom: 0;
  width: 2px;
  background: var(--db-accent);
  box-shadow: 0 0 0 3px var(--db-accent-soft);
  transition: left 240ms cubic-bezier(0.23, 1, 0.32, 1);
}
.zoom-note-tri, .mini-note-tri {
  width: 0;
  height: 0;
  border-style: solid;
  border-color: transparent var(--db-danger) transparent transparent;
}
.zoom-note-tri {
  position: absolute;
  top: 0;
  right: 0;
  border-width: 0 10px 10px 0;
  transform-origin: top right;
  animation: triPop 280ms cubic-bezier(0.23, 1, 0.32, 1) both;
}
.mini-note-tri {
  display: inline-block;
  border-width: 0 9px 9px 0;
}
@keyframes triPop {
  0% { transform: scale(0.4); opacity: 0; }
  65% { transform: scale(1.25); opacity: 1; }
  100% { transform: scale(1); opacity: 1; }
}

.stage-note-card {
  width: 162px;
  flex-shrink: 0;
  padding: 9px 10px;
  border-radius: 9px;
  background: var(--db-warning-soft);
  border: 1px solid var(--db-border);
  font-size: 10.5px;
  line-height: 1.4;
  color: var(--db-text);
  animation: noteUnfold 280ms cubic-bezier(0.23, 1, 0.32, 1) 100ms both;
}
@keyframes noteUnfold {
  from { opacity: 0; transform: translateY(-5px) scale(0.96); }
  to { opacity: 1; transform: translateY(0) scale(1); }
}
.note-card-head {
  display: flex;
  align-items: center;
  gap: 5px;
  font-weight: 600;
  margin-bottom: 4px;
}
.note-card-head i {
  width: 6px;
  height: 6px;
  border-radius: 999px;
  background: var(--db-danger);
}

/* Bottom Controls */
.wizard-controls {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.wizard-tile-grid {
  display: grid;
  gap: 9px;
}
.wizard-tile-grid.cols-2 { grid-template-columns: repeat(2, minmax(0, 1fr)); }
.wizard-tile-grid.cols-3 { grid-template-columns: repeat(3, minmax(0, 1fr)); }

.wizard-tile {
  border: 1.5px solid var(--db-border-soft);
  background: var(--db-panel);
  border-radius: 10px;
  padding: 10px 12px;
  color: var(--db-text);
  cursor: pointer;
  transition: border-color 140ms ease, background-color 140ms ease, transform 140ms cubic-bezier(0.23, 1, 0.32, 1), box-shadow 140ms ease;
}
.wizard-tile:hover:not(:disabled) {
  border-color: var(--db-border);
  background: var(--db-panel-soft);
}
.wizard-tile:active:not(:disabled) { transform: scale(0.975); }
.wizard-tile:disabled { opacity: 0.45; cursor: not-allowed; }
.wizard-tile.is-active {
  border-color: var(--db-accent);
  background: var(--db-accent-soft);
  box-shadow: 0 0 0 1px var(--db-accent);
}

.wizard-tile.is-row { display: flex; align-items: center; justify-content: space-between; }
.wizard-tile.is-row-icon { display: flex; align-items: center; gap: 9px; }
.wizard-tile.is-center { display: flex; flex-direction: column; align-items: center; gap: 2px; }

.tile-title { font-size: 13px; font-weight: 500; }
.tile-meta { font-size: 11px; color: var(--db-muted); }
.tile-meta.is-accent { color: var(--db-accent); font-weight: 500; }
.tile-badge {
  padding: 1px 6px;
  border-radius: 5px;
  background: var(--db-accent-soft);
  color: var(--db-accent);
  font-size: 11px;
  font-weight: 600;
}

.hdr-badge {
  width: 24px;
  height: 24px;
  border-radius: 6px;
  background: var(--db-control-bg);
  color: var(--db-text);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 11px;
  font-weight: 700;
  flex-shrink: 0;
}
.hdr-badge.is-sm { font-size: 10px; }
.hdr-badge.is-lines { flex-direction: column; gap: 2.5px; }
.hdr-badge.is-lines i {
  width: 12px;
  height: 3px;
  border-radius: 1.5px;
  background: currentColor;
}
.hdr-badge.is-lines i:last-child { opacity: 0.45; }

.wizard-inline-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 12px;
  border-radius: 10px;
  background: var(--db-panel-soft);
  border: 1px solid var(--db-border-soft);
  font-size: 12px;
}
.wizard-inline-bar.is-clickable { cursor: pointer; }
.inline-bar-label { display: inline-flex; align-items: center; gap: 7px; font-weight: 500; color: var(--db-text); }
.warn-dot { width: 6px; height: 6px; border-radius: 999px; background: var(--db-warning); }

.wizard-segmented {
  display: inline-grid;
  padding: 2.5px;
  border-radius: 8px;
  background: var(--db-segment-bg);
  gap: 2px;
}
.wizard-segmented.cols-3 { grid-template-columns: repeat(3, auto); }
.seg-btn {
  border: 0;
  border-radius: 6px;
  padding: 4px 10px;
  background: transparent;
  color: var(--db-text-secondary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  transition: background-color 150ms ease, color 150ms ease, transform 130ms cubic-bezier(0.23, 1, 0.32, 1);
}
.seg-btn:active { transform: scale(0.97); }
.seg-btn.is-active {
  background: var(--db-segment-thumb);
  color: var(--db-text);
  box-shadow: var(--db-segment-shadow);
}

.wizard-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.wizard-footer-right {
  display: flex;
  align-items: center;
  gap: 10px;
}

@media (prefers-reduced-motion: reduce) {
  .wizard-body.is-slide-next,
  .wizard-body.is-slide-prev,
  .hdr-blur-in,
  .row2-slide-in,
  .freeze-line,
  .zip-file,
  .zip-core,
  .sql-line,
  .zoom-note-tri,
  .stage-note-card {
    animation: none !important;
  }
  .stage-mini-card,
  .stage-extra-rows,
  .zoom-ruler {
    transition: none !important;
  }
}
</style>

<style>
.result-export-wizard-dialog .el-dialog__header {
  padding: 16px 20px 12px;
  margin-right: 0;
  border-bottom: 1px solid var(--db-border-soft);
}
.result-export-wizard-dialog .el-dialog__body {
  padding: 16px 20px;
}
.result-export-wizard-dialog .el-dialog__footer {
  padding: 12px 20px 16px;
  border-top: 1px solid var(--db-border-soft);
}
</style>
