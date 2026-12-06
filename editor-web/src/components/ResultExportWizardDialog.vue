<template>
  <el-dialog :model-value="modelValue" :close-icon="CloseIcon" width="min(520px, calc(100vw - 32px))"
             :class="['result-export-wizard-dialog', { 'is-rename-open': renamePanelOpen }]"
             append-to-body destroy-on-close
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
      <!-- STEP 1: SCOPE & TRUNCATION & SOURCE SQL -->
      <template v-if="currentStepId === 'scope'">
        <div class="wizard-stage">
          <div class="stage-cards-deck">
            <TransitionGroup name="deck-card" tag="div" class="stage-result-stack">
              <div v-for="(card, idx) in stageDataCards" :key="card.key"
                   class="stage-card-slot"
                   :style="{ zIndex: stageDataCards.length - idx }">
                <div class="stage-mini-card stage-deck-card"
                     :class="{ 'is-primary is-selected': idx === 0 }">
                  <div class="stage-mini-head">
                    <span class="stage-mini-title">{{ displayTargetName(card) }}</span>
                    <template v-if="idx === 0">
                      <span v-if="card.truncated" class="stage-tag"
                            :class="dataScope === 'full' ? 'is-full' : 'is-warn'">
                        {{ dataScope === 'full' ? '全量' : '已截断' }}
                      </span>
                      <span v-else class="mono">{{ card.rowCount }}行</span>
                    </template>
                  </div>
                  <div class="stage-mini-bars">
                    <span class="w100 is-accent" /><span class="w80" /><span class="w92" />
                    <template v-if="idx === 0 && card.truncated">
                      <div class="stage-extra-rows" :class="{ 'is-expanded': dataScope === 'full' }">
                        <span class="w84 is-success" /><span class="w72 is-success" /><span class="w100 is-success" />
                      </div>
                      <div v-if="dataScope === 'visible'" class="stage-trunc-line">
                        ··· {{ card.rowCount }} 行 ···
                      </div>
                    </template>
                  </div>
                </div>
              </div>
            </TransitionGroup>

            <div class="stage-sql-slot" :class="{ 'is-open': includeSourceSql }" :aria-hidden="!includeSourceSql">
              <div class="stage-mini-card stage-deck-card is-sql-card">
                <div class="stage-mini-head">
                  <span class="stage-mini-title">原始 SQL</span>
                  <span class="stage-tag is-sql mono">SQL</span>
                </div>
                <div class="stage-mini-bars">
                  <div class="stage-sql-snippet mono">select * from ...</div>
                  <span class="w80" /><span class="w60" /><span class="w92" />
                </div>
              </div>
            </div>
          </div>
        </div>

        <div class="wizard-controls">
          <div v-if="entryMode === 'toolbar' && candidates.length > 1" class="wizard-tile-grid cols-2">
            <button type="button" class="wizard-tile is-row" :class="{ 'is-active': resultScope === 'all' }"
                    @click="resultScope = 'all'">
              <span class="tile-title">全部结果集</span>
              <span class="tile-badge mono">{{ candidates.length }}</span>
            </button>
            <button type="button" class="wizard-tile is-row" :class="{ 'is-active': resultScope === 'current' }"
                    @click="resultScope = 'current'">
              <span class="tile-title">仅当前结果</span>
              <span class="tile-meta mono">{{ displayTargetName(activeCandidate) }}</span>
            </button>
          </div>

          <label v-if="selectedHasTruncated" class="wizard-inline-bar is-clickable">
            <span class="inline-bar-label">
              <i class="warn-dot" aria-hidden="true" />
              <span>重新加载全部数据</span>
            </span>
            <el-switch v-model="reloadAllData" size="small" aria-label="重新加载全部数据" />
          </label>

          <label class="wizard-inline-bar is-clickable">
            <span class="inline-bar-label">
              <span class="sql-pill-dot mono" aria-hidden="true">SQL</span>
              <span>附带导出原始 SQL</span>
            </span>
            <el-switch v-model="includeSourceSql" size="small" aria-label="附带导出原始 SQL" />
          </label>
        </div>
      </template>

      <!-- STEP 2: FORMAT -->
      <template v-else-if="currentStepId === 'format'">
        <div class="wizard-stage" :class="{ 'has-stage-action': format === 'excel' }">
          <button v-if="format === 'excel'" type="button" class="stage-rename-btn"
                  :class="{
                    'is-open': renamePanelOpen,
                    'is-customized': hasCustomSheetNames || hasWorkbookSplits,
                    'is-error': hasSheetNameErrors
                  }"
                  @click="toggleRenamePanel">
            <el-icon :size="13"><RenameIcon /></el-icon>
            <span>编辑</span>
            <i v-if="hasCustomSheetNames || hasWorkbookSplits || hasSheetNameErrors" class="rename-dot" aria-hidden="true" />
          </button>

          <TransitionGroup v-if="format === 'excel'" name="wb-deck-card" tag="div" class="wb-deck"
                           :class="[
                             { 'is-multi': hasWorkbookSplits },
                             `is-count-${Math.min(3, previewWorkbookDeck.length)}`
                           ]">
            <div v-for="(card, idx) in previewWorkbookDeck" :key="card.key"
                 class="wb-deck-slot"
                 :class="{ 'is-focused': hasWorkbookSplits && focusedWorkbookIndex === card.index }"
                 :data-pos="idx"
                 :tabindex="hasWorkbookSplits ? 0 : undefined"
                 :style="{ zIndex: previewWorkbookDeck.length - idx }">
              <div class="stage-workbook">
                <div class="wb-head">
                  <span class="wb-name">
                    <i class="wb-badge">X</i>
                    <span class="mono wb-file">{{ card.fileLabel }}</span>
                  </span>
                  <span class="mono wb-count">{{ card.sheetCount }} Sheet</span>
                </div>
                <div class="wb-grid">
                  <span class="c-head" /><span class="c-head" /><span class="c-head" />
                  <span /><span /><span />
                  <span /><span /><span />
                </div>
                <div class="wb-tabs">
                  <span v-for="tab in card.tabs" :key="tab.key" class="wb-tab"
                        :class="{ 'is-active': tab.active }">
                    {{ tab.name }}
                  </span>
                </div>
              </div>
            </div>
          </TransitionGroup>

          <div v-else-if="format === 'csv'" class="stage-csv">
            <span v-if="includeSourceSql" class="stage-corner-note">CSV 不包含原始 SQL</span>
            <div v-if="selectedTargets.length > 1" class="stage-zip-anim">
              <span class="zip-file f1 mono">{{ previewCsvLabels[0] }}.csv</span>
              <span class="zip-file f2 mono">{{ previewCsvLabels[1] || '结果 2' }}.csv</span>
              <span v-if="selectedTargets.length > 2" class="zip-file f3 mono">{{ previewCsvLabels[2] }}.csv</span>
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
            <div v-if="includeSourceSql" class="sql-cmt sql-source-cmt">-- 原始 SQL: {{ activeSqlFirstLine }}</div>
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
              <span class="tile-meta mono">{{ excelTileMeta }}</span>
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
                     :class="{ 'is-sub': headerMode === 'two_rows', 'is-wrapped': longCommentPolicy === 'full' }"
                     :title="zoomCommentPreview">
                  {{ zoomCommentPreview }}
                </div>
                <div v-if="longCommentPolicy === 'truncate'" class="zoom-ruler" :style="{ left: `${rulerPercent}%` }" />
                <span v-if="showExcelNoteStage" class="zoom-note-tri" />
              </div>
              <div class="zoom-data mono">C</div>
            </div>

            <div v-if="showExcelNoteStage" class="stage-note-card">
              <div class="note-card-head"><i /><span>Excel 批注</span></div>
              <div class="note-card-body" :title="longestCommentClean">{{ longestCommentClean }}</div>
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
          <button v-if="hasSheetNameErrors" type="button" class="wizard-footer-error"
                  @click="focusRenameError">
            Sheet 名称存在错误，请修改
          </button>
          <el-button type="primary" class="wizard-footer-btn"
                     :disabled="primaryActionBlocked"
                     @click="handleRightAction">
            {{ isLastStep ? '立即导出' : '下一步 →' }}
          </el-button>
        </div>
      </div>
    </template>

    <!-- SIDE-BY-SIDE SHEET EDIT PANEL -->
    <Transition name="rename-panel-slide">
      <aside v-if="renamePanelOpen" class="rename-float-panel" aria-label="编辑">
        <div class="rename-panel-head">
          <span class="rename-panel-title">编辑</span>
          <button type="button" class="rename-close-btn" aria-label="收起编辑面板"
                  @click="renamePanelOpen = false">
            <el-icon :size="13"><CloseIcon /></el-icon>
          </button>
        </div>

        <div class="rename-panel-body">
          <div class="rename-section">
            <div class="rename-section-head">
              <span>批量识别</span>
            </div>
            <div class="rename-card is-batch">
              <el-input v-model="batchRenameText" type="textarea" :rows="4" resize="none"
                        class="rename-textarea"
                        placeholder="粘贴名称清单（支持换行、序号或逗号分隔）"
                        aria-label="批量 Sheet 名称清单" />
              <div class="rename-batch-bar">
                <span class="rename-batch-hint" :class="{ 'is-empty': !batchMatchHint }">
                  {{ batchMatchHint || `支持最多 ${selectedTargets.length} 项顺序识别` }}
                </span>
                <button type="button" class="rename-parse-btn"
                        :disabled="!batchRenameText.trim()"
                        @click="applyBatchSheetNames">
                  一键识别
                </button>
              </div>
            </div>
          </div>

          <div class="rename-section is-grow">
            <div class="rename-section-head">
              <span class="rename-section-title">
                <span>Sheet 名称</span>
                <span v-if="hasWorkbookSplits" class="rename-wb-badge mono">{{ excelWorkbookCount }} 工作簿</span>
              </span>
              <button v-if="hasCustomSheetNames || hasWorkbookSplits" type="button" class="rename-link-btn"
                      @click="resetCustomSheetNames">
                恢复默认
              </button>
              <span v-else-if="selectedTargets.length > 1" class="rename-section-hint">悬停行间可拆分</span>
            </div>
            <div class="rename-card is-list">
              <div v-if="hasWorkbookSplits" class="rename-wb-head">
                <span class="rename-wb-tag">工作簿 1</span>
                <span class="rename-wb-count mono">{{ excelWorkbookGroups[0]?.sheetCount ?? 1 }} Sheet</span>
              </div>
              <template v-for="(target, idx) in selectedTargets" :key="target.key">
                <div class="rename-row"
                     :class="{
                       'is-focused': focusedSheetKey === target.key,
                       'is-error': Boolean(sheetNameErrors[target.key]),
                       'is-before-split': idx < selectedTargets.length - 1 && isSplitAfter(target.key),
                       'is-last-in-list': idx === selectedTargets.length - 1
                     }">
                  <div class="rename-row-main">
                    <span class="rename-item-origin">{{ target.label }}</span>
                    <el-input v-model="customSheetNames[target.key]" size="small" maxlength="31"
                              class="rename-input"
                              :placeholder="target.label"
                              :aria-label="`Sheet 名称：${target.label}`"
                              @focus="focusedSheetKey = target.key"
                              @blur="focusedSheetKey = null" />
                  </div>
                  <div v-if="sheetNameErrors[target.key]" class="rename-item-error">
                    {{ sheetNameErrors[target.key] }}
                  </div>
                </div>
                <button v-if="idx < selectedTargets.length - 1" type="button"
                        class="rename-split-slot"
                        :class="{ 'is-split': isSplitAfter(target.key) }"
                        :aria-pressed="isSplitAfter(target.key)"
                        :aria-label="isSplitAfter(target.key) ? `取消在 ${target.label} 后拆分工作簿` : `在 ${target.label} 后拆分为新工作簿`"
                        @click="toggleWorkbookSplit(target.key)">
                  <template v-if="isSplitAfter(target.key)">
                    <span class="rename-split-wb-info">
                      <span class="rename-wb-tag">工作簿 {{ (workbookIndexByKey[selectedTargets[idx + 1].key] ?? 0) + 1 }}</span>
                      <span class="rename-wb-count mono">{{ excelWorkbookGroups[workbookIndexByKey[selectedTargets[idx + 1].key] ?? 0]?.sheetCount ?? 1 }} Sheet</span>
                    </span>
                    <span class="rename-split-merge">取消拆分</span>
                  </template>
                  <template v-else>
                    <span class="rename-split-line" aria-hidden="true" />
                    <span class="rename-split-pill">拆分工作簿</span>
                  </template>
                </button>
              </template>
            </div>
          </div>
        </div>
      </aside>
    </Transition>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from "vue";
import { CloseIcon, RenameIcon } from "../icons";
import {
  cleanCommentText,
  formatExportComment,
  loadAdvancedExportPrefs,
  parseSheetNamesInput,
  pickLongestCommentColumn,
  pickPreviewColumns,
  saveAdvancedExportPrefs,
  validateExcelSheetNames,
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
  sql?: string;
  sheetName?: string;
  workbookIndex?: number;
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
  includeSourceSql: boolean;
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

const currentStepId = ref<WizardStepId>("scope");
const slideDir = ref<"next" | "prev">("next");
const resultScope = ref<"all" | "current">("all");
const dataScope = ref<"visible" | "full">("visible");
const reloadAllData = computed({
  get: () => dataScope.value === "full",
  set: (value: boolean) => {
    dataScope.value = value ? "full" : "visible";
  }
});
const includeSourceSql = ref<boolean>(false);
const format = ref<ResultExportFormat>("excel");
const headerMode = ref<ResultExportHeaderMode>("name_comment");
const longCommentPolicy = ref<ResultExportLongCommentPolicy>("smart");
const maxCommentLength = ref<number>(20);
const attachExcelNote = ref<boolean>(true);
const activeSheetAnim = ref(0);
const renamePanelOpen = ref(false);
const batchRenameText = ref("");
const batchMatchHint = ref("");
const focusedSheetKey = ref<string | null>(null);
const customSheetNames = reactive<Record<string, string>>({});
const workbookSplitAfterKeys = reactive<Record<string, boolean>>({});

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
const stageDataCards = computed<ExportWizardCandidate[]>(() => {
  if (props.entryMode === "selection" || resultScope.value === "current" || props.candidates.length <= 1) {
    return props.candidates.length ? [primaryCandidate.value] : [];
  }
  return [primaryCandidate.value, ...otherCandidates.value].slice(0, 3);
});

const selectedHasTruncated = computed(() => selectedTargets.value.some((item) => item.truncated));
const sqlSupportedCount = computed(() => selectedTargets.value.filter((item) => item.sqlSupported).length);

const steps = computed<Array<{ id: WizardStepId; label: string }>>(() => {
  const list: Array<{ id: WizardStepId; label: string }> = [
    { id: "scope", label: "范围" },
    { id: "format", label: "格式" }
  ];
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

function displayTargetName(candidate: ExportWizardCandidate): string {
  if (format.value === "excel") {
    const custom = customSheetNames[candidate.key]?.trim();
    if (custom) return custom;
  }
  return candidate.label;
}

const hasCustomSheetNames = computed(() => selectedTargets.value.some(
  (item) => Boolean(customSheetNames[item.key]?.trim())
));

interface ExcelWorkbookGroup {
  index: number;
  targets: ExportWizardCandidate[];
  sheetCount: number;
}

function isSplitAfter(key: string): boolean {
  return Boolean(workbookSplitAfterKeys[key]);
}

function toggleWorkbookSplit(afterKey: string): void {
  if (workbookSplitAfterKeys[afterKey]) {
    delete workbookSplitAfterKeys[afterKey];
  } else {
    workbookSplitAfterKeys[afterKey] = true;
  }
}

const excelWorkbookGroups = computed<ExcelWorkbookGroup[]>(() => {
  const targets = selectedTargets.value;
  if (!targets.length) return [];
  const groups: ExcelWorkbookGroup[] = [];
  let current: ExportWizardCandidate[] = [];
  for (let i = 0; i < targets.length; i++) {
    const target = targets[i];
    current.push(target);
    const shouldSplit = i < targets.length - 1 && Boolean(workbookSplitAfterKeys[target.key]);
    if (shouldSplit || i === targets.length - 1) {
      groups.push({
        index: groups.length,
        targets: current,
        sheetCount: current.length + (includeSourceSql.value ? 1 : 0)
      });
      current = [];
    }
  }
  return groups;
});

const workbookIndexByKey = computed<Record<string, number>>(() => {
  const map: Record<string, number> = {};
  for (const group of excelWorkbookGroups.value) {
    for (const target of group.targets) {
      map[target.key] = group.index;
    }
  }
  return map;
});

const excelWorkbookCount = computed(() => excelWorkbookGroups.value.length);
const hasWorkbookSplits = computed(() => excelWorkbookGroups.value.length > 1);
const focusedWorkbookIndex = computed(() => (focusedSheetKey.value
  ? (workbookIndexByKey.value[focusedSheetKey.value] ?? -1)
  : -1));

const sheetNameErrors = computed<Record<string, string>>(() => {
  if (format.value !== "excel") return {};
  return validateExcelSheetNames(
    selectedTargets.value.map((item) => ({
      key: item.key,
      defaultLabel: item.label,
      customName: customSheetNames[item.key] ?? "",
      workbookIndex: workbookIndexByKey.value[item.key] ?? 0
    })),
    includeSourceSql.value
  );
});

const hasSheetNameErrors = computed(() => Object.keys(sheetNameErrors.value).length > 0);
const primaryActionBlocked = computed(() => currentStepId.value !== "scope" && hasSheetNameErrors.value);

const excelSheetCount = computed(() => selectedTargets.value.length + (includeSourceSql.value ? 1 : 0));

const excelTileMeta = computed(() => {
  if (hasWorkbookSplits.value) {
    return `${excelWorkbookCount.value} 工作簿 · ZIP`;
  }
  return excelSheetCount.value > 1 ? `${excelSheetCount.value} Sheet` : ".xlsx";
});

function resolveWorkbookFileLabel(group: ExcelWorkbookGroup): string {
  const firstCustom = group.targets
    .map((item) => customSheetNames[item.key]?.trim() ?? "")
    .find((name) => name.length > 0);
  if (firstCustom) {
    return `${firstCustom}.xlsx`;
  }
  if (group.targets.length === 1) {
    return `${group.targets[0].label}.xlsx`;
  }
  return `工作簿 ${group.index + 1}.xlsx`;
}

const previewWorkbookDeck = computed(() => {
  const groups = excelWorkbookGroups.value;
  if (!hasWorkbookSplits.value) {
    const firstKey = groups[0]?.targets[0]?.key ?? selectedTargets.value[0]?.key ?? "0";
    return [{
      key: `wb-${firstKey}`,
      index: 0,
      fileLabel: selectedTargets.value.length > 1 ? "results.xlsx" : "result.xlsx",
      sheetCount: excelSheetCount.value,
      tabs: previewWorkbookTabs.value.map((tab) => ({
        key: tab.key,
        name: tab.name,
        active: tab.key === highlightedSheetKey.value
      }))
    }];
  }
  let visible = groups.slice(0, 3);
  if (groups.length > 3 && focusedWorkbookIndex.value >= 3) {
    const start = Math.max(0, Math.min(focusedWorkbookIndex.value - 1, groups.length - 3));
    visible = groups.slice(start, start + 3);
  }
  return visible.map((group, pos) => {
    const items = group.targets.map((item) => ({
      key: item.key,
      name: displayTargetName(item)
    }));
    let tabs = items.slice(0, 3);
    if (items.length > 3 && focusedSheetKey.value) {
      const fIdx = items.findIndex((item) => item.key === focusedSheetKey.value);
      if (fIdx >= 3) {
        const start = Math.max(0, Math.min(fIdx - 1, items.length - 3));
        tabs = items.slice(start, start + 3);
      }
    }
    return {
      key: `wb-${group.targets[0]?.key ?? group.index}`,
      index: group.index,
      fileLabel: resolveWorkbookFileLabel(group),
      sheetCount: group.sheetCount,
      tabs: tabs.map((tab, ti) => ({
        key: tab.key,
        name: tab.name,
        active: focusedSheetKey.value
          ? tab.key === focusedSheetKey.value
          : (pos === 0 && ti === 0)
      }))
    };
  });
});

const previewWorkbookTabs = computed(() => {
  const items = selectedTargets.value.map((item) => ({
    key: item.key,
    name: displayTargetName(item)
  }));
  if (items.length <= 3) return items;
  if (focusedSheetKey.value) {
    const focusedIndex = items.findIndex((item) => item.key === focusedSheetKey.value);
    if (focusedIndex >= 3) {
      const start = Math.max(0, Math.min(focusedIndex - 1, items.length - 3));
      return items.slice(start, start + 3);
    }
  }
  return items.slice(0, 3);
});

const highlightedSheetKey = computed(() => {
  if (focusedSheetKey.value && previewWorkbookTabs.value.some((item) => item.key === focusedSheetKey.value)) {
    return focusedSheetKey.value;
  }
  const tabs = previewWorkbookTabs.value;
  if (!tabs.length) return "";
  return tabs[activeSheetAnim.value % tabs.length]?.key ?? "";
});

const previewCsvLabels = computed(() => selectedTargets.value.slice(0, 3).map((item) => item.label));

const activeSqlFirstLine = computed(() => {
  const raw = (activeCandidate.value.sql || "").replace(/\s+/g, " ").trim();
  if (!raw) return "SELECT * FROM ...";
  return raw.length > 34 ? `${raw.slice(0, 34)}…` : raw;
});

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
  if (props.modelValue && currentStepId.value === "format" && format.value === "excel"
    && previewWorkbookTabs.value.length > 1 && !focusedSheetKey.value) {
    sheetTimer = setInterval(() => {
      activeSheetAnim.value = (activeSheetAnim.value + 1) % Math.max(1, previewWorkbookTabs.value.length);
    }, 1500);
  }
}

function clearSheetRenameState(): void {
  renamePanelOpen.value = false;
  batchRenameText.value = "";
  batchMatchHint.value = "";
  focusedSheetKey.value = null;
  for (const key of Object.keys(customSheetNames)) {
    delete customSheetNames[key];
  }
  for (const key of Object.keys(workbookSplitAfterKeys)) {
    delete workbookSplitAfterKeys[key];
  }
}

function toggleRenamePanel(): void {
  renamePanelOpen.value = !renamePanelOpen.value;
}

function resetCustomSheetNames(): void {
  for (const target of selectedTargets.value) {
    delete customSheetNames[target.key];
    delete workbookSplitAfterKeys[target.key];
  }
  batchMatchHint.value = "";
}

function applyBatchSheetNames(): void {
  const parsed = parseSheetNamesInput(batchRenameText.value, selectedTargets.value.length);
  if (!parsed.length) {
    batchMatchHint.value = "未识别到有效名称";
    return;
  }
  const applyCount = Math.min(parsed.length, selectedTargets.value.length);
  for (let i = 0; i < applyCount; i++) {
    customSheetNames[selectedTargets.value[i].key] = parsed[i].slice(0, 31);
  }
  batchMatchHint.value = parsed.length > selectedTargets.value.length
    ? `已填入前 ${applyCount}/${selectedTargets.value.length} 项（忽略多余项）`
    : `已识别并填入 ${applyCount}/${selectedTargets.value.length} 项`;
}

function focusRenameError(): void {
  if (currentStepId.value !== "format") {
    slideDir.value = "prev";
    currentStepId.value = "format";
  }
  renamePanelOpen.value = true;
}

watch(() => props.modelValue, (open) => {
  if (!open) {
    stopSheetAnim();
    renamePanelOpen.value = false;
    return;
  }
  clearSheetRenameState();
  const prefs = loadAdvancedExportPrefs();
  headerMode.value = prefs.mode;
  longCommentPolicy.value = prefs.longCommentPolicy;
  maxCommentLength.value = prefs.maxCommentLength;
  attachExcelNote.value = prefs.attachExcelNote;
  includeSourceSql.value = prefs.includeSourceSql;
  resultScope.value = props.entryMode === "toolbar" && props.candidates.length > 1 ? "all" : "current";
  dataScope.value = "visible";
  format.value = props.initialFormat && (props.initialFormat !== "sql" || sqlSupportedCount.value > 0)
    ? props.initialFormat : "excel";
  slideDir.value = "next";
  currentStepId.value = "scope";
  activeSheetAnim.value = 0;
  syncSheetAnim();
}, { immediate: true });

watch([currentStepId, format, () => previewWorkbookTabs.value.length, focusedSheetKey], syncSheetAnim);

watch([currentStepId, format], ([step, fmt]) => {
  if (step !== "format" || fmt !== "excel") {
    renamePanelOpen.value = false;
    focusedSheetKey.value = null;
  }
});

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
  if (nextIdx > 1 && hasSheetNameErrors.value) return;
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
  if (primaryActionBlocked.value) return;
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
    attachExcelNote: attachExcelNote.value,
    includeSourceSql: includeSourceSql.value
  });
  const effectiveTargets = selectedTargets.value.map((target) => {
    const customName = format.value === "excel" ? customSheetNames[target.key]?.trim() : undefined;
    const workbookIndex = format.value === "excel" && hasWorkbookSplits.value
      ? (workbookIndexByKey.value[target.key] ?? 0)
      : undefined;
    if (!customName && typeof workbookIndex !== "number") {
      return target;
    }
    return {
      ...target,
      ...(customName ? { sheetName: customName } : {}),
      ...(typeof workbookIndex === "number" ? { workbookIndex } : {})
    };
  });
  emit("confirm", {
    format: format.value,
    dataScope: selectedHasTruncated.value ? dataScope.value : "visible",
    targets: effectiveTargets,
    headerOptions,
    includeSourceSql: format.value !== "csv" && includeSourceSql.value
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
.wizard-stage.has-stage-action {
  padding-top: 30px;
  box-sizing: border-box;
}

.mono {
  font-family: var(--db-editor-font-family, "SF Mono", Menlo, Consolas, monospace);
}

/* Stage 1: Scope */
.stage-cards-deck {
  position: relative;
  width: 100%;
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 12px 14px 0;
  box-sizing: border-box;
}

.stage-result-stack {
  display: flex;
  align-items: center;
}

.stage-card-slot {
  position: relative;
  flex-shrink: 0;
  width: 132px;
  height: 106px;
}

.stage-card-slot + .stage-card-slot {
  margin-left: -102px;
}

.stage-sql-slot {
  position: relative;
  flex-shrink: 0;
  width: 0;
  height: 106px;
  margin-left: 0;
  opacity: 0;
  pointer-events: none;
  visibility: hidden;
  transition: width 300ms cubic-bezier(0.23, 1, 0.32, 1),
    margin-left 300ms cubic-bezier(0.23, 1, 0.32, 1),
    opacity 220ms ease,
    visibility 0s linear 300ms;
}
.stage-sql-slot.is-open {
  width: 132px;
  margin-left: 18px;
  opacity: 1;
  pointer-events: auto;
  visibility: visible;
  transition: width 300ms cubic-bezier(0.23, 1, 0.32, 1),
    margin-left 300ms cubic-bezier(0.23, 1, 0.32, 1),
    opacity 220ms ease 40ms,
    visibility 0s linear 0s;
}
.stage-sql-slot > .stage-mini-card {
  transform: translateX(22px) scale(0.94);
}
.stage-sql-slot.is-open > .stage-mini-card {
  transform: translateX(0) scale(1);
}

.stage-mini-card {
  position: relative;
  flex-shrink: 0;
  width: 132px;
  height: 106px;
  display: flex;
  flex-direction: column;
  border-radius: 10px;
  background: var(--db-panel);
  border: 1.5px solid var(--db-border);
  box-shadow: var(--db-shadow-sm);
  overflow: hidden;
  transition: transform 260ms cubic-bezier(0.23, 1, 0.32, 1),
    box-shadow 220ms ease,
    border-color 200ms ease;
}

.stage-mini-card.is-selected {
  border-color: var(--db-accent);
}
.stage-mini-card.is-sql-card {
  border-color: color-mix(in srgb, var(--db-accent) 72%, var(--db-border));
}

.stage-card-slot:hover > .stage-mini-card,
.stage-sql-slot.is-open:hover > .stage-mini-card {
  transform: translateY(-22px);
  border-color: var(--db-accent);
  box-shadow: var(--db-shadow-md, 0 10px 24px rgba(0, 0, 0, 0.14));
}

.deck-card-enter-active,
.deck-card-leave-active {
  transition: transform 260ms cubic-bezier(0.23, 1, 0.32, 1), opacity 220ms ease;
}
.deck-card-move {
  transition: transform 260ms cubic-bezier(0.23, 1, 0.32, 1);
}
.deck-card-enter-from,
.deck-card-leave-to {
  opacity: 0;
  transform: translateX(24px) scale(0.94);
}
.deck-card-leave-active {
  position: absolute;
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
.stage-mini-title {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.stage-sql-snippet {
  padding: 3px 6px;
  border-radius: 5px;
  background: var(--db-accent-soft);
  color: var(--db-accent);
  font-size: 9.5px;
  line-height: 1.35;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.stage-tag {
  padding: 1px 5px;
  border-radius: 4px;
  font-size: 9.5px;
  font-weight: 600;
  flex-shrink: 0;
}
.stage-tag.is-warn { background: var(--db-warning-soft); color: var(--db-warning); }
.stage-tag.is-full { background: var(--db-success-soft); color: var(--db-success); }
.stage-tag.is-sql { background: var(--db-accent-soft); color: var(--db-accent); }

.stage-mini-bars {
  flex: 1;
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
  margin-top: auto;
  border-top: 1px dashed var(--db-warning);
  padding-top: 4px;
  text-align: center;
  font-size: 9.5px;
  color: var(--db-warning);
}

/* Stage 2: Format */
.wb-deck {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  padding: 0 14px;
  box-sizing: border-box;
}
.wb-deck-slot {
  position: relative;
  flex-shrink: 0;
  width: 280px;
  transition: width 240ms cubic-bezier(0.23, 1, 0.32, 1),
    margin-left 240ms cubic-bezier(0.23, 1, 0.32, 1);
}
.wb-deck.is-count-2 .wb-deck-slot {
  width: 256px;
}
.wb-deck.is-count-2 .wb-deck-slot[data-pos="1"] {
  margin-left: -176px;
}
.wb-deck.is-count-3 .wb-deck-slot {
  width: 244px;
}
.wb-deck.is-count-3 .wb-deck-slot[data-pos="1"],
.wb-deck.is-count-3 .wb-deck-slot[data-pos="2"] {
  margin-left: -174px;
}

.stage-workbook {
  width: 100%;
  border-radius: 10px;
  background: var(--db-panel);
  border: 1.5px solid var(--db-border);
  box-shadow: var(--db-shadow-sm);
  overflow: hidden;
  transform-origin: center bottom;
  transition: transform 220ms cubic-bezier(0.23, 1, 0.32, 1),
    box-shadow 200ms ease,
    border-color 160ms ease,
    opacity 180ms ease;
}
.wb-deck.is-multi .wb-deck-slot[data-pos="1"] > .stage-workbook {
  transform: scale(0.97);
  opacity: 0.96;
}
.wb-deck.is-multi .wb-deck-slot[data-pos="2"] > .stage-workbook {
  transform: scale(0.94);
  opacity: 0.92;
}
.wb-deck.is-multi .wb-deck-slot.is-focused {
  z-index: 15 !important;
}
.wb-deck.is-multi .wb-deck-slot.is-focused > .stage-workbook {
  transform: translateY(-6px) scale(1);
  border-color: var(--db-accent);
  box-shadow: var(--db-shadow-md, 0 10px 24px rgba(0, 0, 0, 0.14));
  opacity: 1;
}
@media (hover: hover) and (pointer: fine) {
  .wb-deck.is-multi .wb-deck-slot:hover {
    z-index: 20 !important;
  }
  .wb-deck.is-multi .wb-deck-slot:hover > .stage-workbook {
    transform: translateY(-18px) scale(1);
    border-color: var(--db-accent);
    box-shadow: var(--db-shadow-md, 0 10px 24px rgba(0, 0, 0, 0.14));
    opacity: 1;
  }
}
.wb-deck.is-multi .wb-deck-slot:focus-visible {
  outline: none;
  z-index: 20 !important;
}
.wb-deck.is-multi .wb-deck-slot:focus-visible > .stage-workbook {
  transform: translateY(-18px) scale(1);
  border-color: var(--db-accent);
  box-shadow: var(--db-shadow-md, 0 10px 24px rgba(0, 0, 0, 0.14));
  opacity: 1;
}

.wb-deck-card-enter-active {
  transition: transform 240ms cubic-bezier(0.23, 1, 0.32, 1), opacity 200ms ease;
}
.wb-deck-card-leave-active {
  position: absolute;
  transition: transform 170ms cubic-bezier(0.23, 1, 0.32, 1), opacity 150ms ease;
}
.wb-deck-card-move {
  transition: transform 240ms cubic-bezier(0.23, 1, 0.32, 1);
}
.wb-deck-card-enter-from {
  opacity: 0;
  transform: translateX(20px) scale(0.95);
}
.wb-deck-card-leave-to {
  opacity: 0;
  transform: translateX(14px) scale(0.95);
}

.wb-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 11px;
  background: var(--db-result-header-bg);
  border-bottom: 1px solid var(--db-border-soft);
  font-size: 11px;
  font-weight: 600;
}
.wb-name {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}
.wb-file {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.wb-badge {
  width: 16px;
  height: 16px;
  border-radius: 4px;
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  background: var(--db-success-fill);
  color: #ffffff;
  font-style: normal;
  font-size: 10px;
  font-weight: 700;
}
.wb-count { color: var(--db-muted); font-size: 10px; flex-shrink: 0; }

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
  min-height: 28px;
}
.wb-tab {
  max-width: 84px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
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

.stage-rename-btn {
  position: absolute;
  top: 8px;
  right: 10px;
  z-index: 30;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 9px;
  border-radius: 7px;
  border: 1px solid var(--db-border);
  background: var(--db-panel);
  color: var(--db-text);
  font-size: 11px;
  font-weight: 500;
  cursor: pointer;
  box-shadow: var(--db-shadow-sm);
  transition: border-color 140ms ease, background-color 140ms ease, color 140ms ease, transform 130ms cubic-bezier(0.23, 1, 0.32, 1);
}
.stage-rename-btn:hover {
  border-color: var(--db-accent);
  color: var(--db-accent);
}
.stage-rename-btn:active { transform: scale(0.97); }
.stage-rename-btn.is-open,
.stage-rename-btn.is-customized {
  border-color: var(--db-accent);
  background: var(--db-accent-soft);
  color: var(--db-accent);
}
.stage-rename-btn.is-error {
  border-color: var(--db-danger);
  background: color-mix(in srgb, var(--db-danger) 10%, var(--db-panel));
  color: var(--db-danger);
}
.rename-dot {
  width: 6px;
  height: 6px;
  border-radius: 999px;
  background: currentColor;
}

.stage-corner-note {
  position: absolute;
  top: 10px;
  right: 12px;
  padding: 2px 8px;
  border-radius: 6px;
  background: var(--db-panel-soft);
  border: 1px solid var(--db-border-soft);
  color: var(--db-muted);
  font-size: 10.5px;
}

.sql-source-cmt {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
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
  font-family: var(--db-ui-font-family);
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
  table-layout: fixed;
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
  align-items: center;
  justify-content: center;
  gap: 10px;
  width: 100%;
  max-width: 396px;
  max-height: 100%;
}
.stage-zoom-cell {
  flex: 0 0 216px;
  width: 216px;
  max-width: 100%;
  max-height: 168px;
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
.zoom-col-name {
  font-size: 11px;
  margin-bottom: 3px;
  color: var(--db-text);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.zoom-col-text {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.zoom-col-text.is-sub { font-weight: 400; color: var(--db-text-secondary); }
.zoom-col-text.is-wrapped {
  white-space: normal;
  line-height: 1.4;
  overflow-wrap: anywhere;
  word-break: break-word;
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 4;
  overflow: hidden;
}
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
  max-height: 164px;
  flex-shrink: 0;
  padding: 9px 10px;
  border-radius: 9px;
  background: var(--db-warning-soft);
  border: 1px solid var(--db-border);
  font-size: 10.5px;
  line-height: 1.4;
  color: var(--db-text);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  box-sizing: border-box;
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
  flex-shrink: 0;
}
.note-card-head i {
  width: 6px;
  height: 6px;
  border-radius: 999px;
  background: var(--db-danger);
}
.note-card-body {
  overflow-wrap: anywhere;
  word-break: break-word;
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 5;
  overflow: hidden;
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
.sql-pill-dot {
  padding: 1px 5px;
  border-radius: 4px;
  background: var(--db-accent-soft);
  color: var(--db-accent);
  font-size: 9.5px;
  font-weight: 700;
}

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
.wizard-footer-error {
  border: 0;
  padding: 0;
  background: transparent;
  color: var(--db-danger);
  font-size: 12px;
  cursor: pointer;
}
.wizard-footer-error:hover {
  text-decoration: underline;
}

/* Side-by-side Sheet Rename Floating Panel */
.rename-float-panel {
  position: absolute;
  left: calc(100% + 12px);
  top: 0;
  bottom: 0;
  width: 312px;
  border-radius: 16px;
  background: var(--db-glass-solid);
  border: 1px solid var(--db-border);
  box-shadow: var(--db-glass-highlight), var(--db-shadow-lg);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  z-index: 10;
}
@supports ((-webkit-backdrop-filter: blur(20px)) or (backdrop-filter: blur(20px))) {
  .rename-float-panel {
    background: var(--db-glass);
    -webkit-backdrop-filter: saturate(160%) blur(20px);
    backdrop-filter: saturate(160%) blur(20px);
  }
}
.rename-panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16px 18px 8px;
}
.rename-panel-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--db-text);
}
.rename-link-btn {
  border: 0;
  padding: 2px 4px;
  background: transparent;
  color: var(--db-accent);
  font-size: 11.5px;
  font-weight: 500;
  cursor: pointer;
  transition: transform 140ms cubic-bezier(0.23, 1, 0.32, 1), opacity 140ms ease;
}
.rename-link-btn:hover { text-decoration: underline; }
.rename-link-btn:active { transform: scale(0.96); }
.rename-close-btn {
  width: 24px;
  height: 24px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--db-muted);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: background-color 140ms ease, color 140ms ease, transform 140ms cubic-bezier(0.23, 1, 0.32, 1);
}
.rename-close-btn:hover {
  background: var(--db-control-bg);
  color: var(--db-text);
}
.rename-close-btn:active {
  transform: scale(0.94);
}

.rename-panel-body {
  flex: 1;
  min-height: 0;
  padding: 6px 16px 16px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.rename-section {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.rename-section.is-grow {
  flex: 1;
  min-height: 0;
}
.rename-section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 0 4px;
  font-size: 11.5px;
  font-weight: 500;
  color: var(--db-muted);
}
.rename-section-title {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.rename-wb-badge {
  padding: 1px 6px;
  border-radius: 999px;
  background: var(--db-accent-soft);
  color: var(--db-accent);
  font-size: 10px;
  font-weight: 600;
}
.rename-section-hint {
  font-size: 10.5px;
  font-weight: 400;
  color: var(--db-muted);
  opacity: 0.85;
}
.rename-card {
  border-radius: 12px;
  background: var(--db-panel);
  border: 1px solid var(--db-border-soft);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  transition: border-color 140ms ease, box-shadow 140ms ease;
}
.rename-card.is-batch:focus-within {
  border-color: var(--db-accent);
  box-shadow: 0 0 0 3px var(--db-accent-soft);
}
.rename-textarea :deep(.el-textarea__inner) {
  border: 0 !important;
  box-shadow: none !important;
  background: transparent !important;
  padding: 10px 12px;
  font-size: 12.5px;
  line-height: 1.5;
  color: var(--db-text);
}
.rename-batch-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 7px 10px 7px 12px;
  background: var(--db-panel-soft);
  border-top: 1px solid var(--db-border-soft);
}
.rename-batch-hint {
  font-size: 11px;
  color: var(--db-accent);
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.rename-batch-hint.is-empty {
  color: var(--db-muted);
}
.rename-parse-btn {
  flex-shrink: 0;
  padding: 4px 11px;
  border-radius: 7px;
  border: 1px solid color-mix(in srgb, var(--db-accent) 26%, transparent);
  background: var(--db-accent-soft);
  color: var(--db-accent);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  transition: background-color 140ms ease, border-color 140ms ease, transform 140ms cubic-bezier(0.23, 1, 0.32, 1);
}
.rename-parse-btn:hover:not(:disabled) {
  border-color: var(--db-accent);
  background: color-mix(in srgb, var(--db-accent) 16%, transparent);
}
.rename-parse-btn:active:not(:disabled) {
  transform: scale(0.97);
}
.rename-parse-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}
.rename-card.is-list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 0;
}
.rename-row {
  transition: background-color 140ms ease;
}
.rename-row.is-focused {
  background: color-mix(in srgb, var(--db-accent-soft) 55%, transparent);
}
.rename-row.is-error {
  background: color-mix(in srgb, var(--db-danger) 6%, transparent);
}
.rename-wb-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 5px 12px;
  background: var(--db-panel-soft);
  border-bottom: 1px solid var(--db-border-soft);
}
.rename-wb-tag {
  font-size: 10.5px;
  font-weight: 600;
  color: var(--db-accent);
}
.rename-wb-count {
  font-size: 10px;
  color: var(--db-muted);
}
.rename-split-slot {
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 11px;
  margin: -5px 0;
  padding: 0;
  border: 0;
  background: transparent;
  cursor: pointer;
  z-index: 2;
}
.rename-split-line {
  width: 100%;
  height: 1px;
  background: var(--db-border-soft);
  transition: background-color 140ms ease;
}
.rename-split-pill {
  position: absolute;
  padding: 1px 8px;
  border-radius: 999px;
  background: var(--db-panel);
  border: 1px solid var(--db-accent);
  color: var(--db-accent);
  font-size: 10px;
  font-weight: 500;
  line-height: 1.5;
  box-shadow: var(--db-shadow-sm);
  opacity: 0;
  transform: scale(0.92);
  pointer-events: none;
  transition: opacity 140ms ease, transform 140ms cubic-bezier(0.23, 1, 0.32, 1);
}
.rename-split-slot:hover .rename-split-line,
.rename-split-slot:focus-visible .rename-split-line {
  height: 0;
  background: transparent;
  border-top: 1px dashed var(--db-accent);
}
.rename-split-slot:hover .rename-split-pill,
.rename-split-slot:focus-visible .rename-split-pill {
  opacity: 1;
  transform: scale(1);
}
.rename-split-slot:focus-visible {
  outline: none;
}
.rename-split-slot.is-split {
  height: auto;
  margin: 0;
  padding: 5px 12px;
  justify-content: space-between;
  background: color-mix(in srgb, var(--db-accent-soft) 55%, var(--db-panel-soft));
  border-top: 1px dashed color-mix(in srgb, var(--db-accent) 45%, var(--db-border));
  border-bottom: 1px solid var(--db-border-soft);
  transition: background-color 140ms ease;
}
.rename-split-slot.is-split:hover,
.rename-split-slot.is-split:focus-visible {
  background: var(--db-accent-soft);
}
.rename-split-wb-info {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.rename-split-merge {
  font-size: 10.5px;
  color: var(--db-muted);
  transition: color 140ms ease;
}
.rename-split-slot.is-split:hover .rename-split-merge,
.rename-split-slot.is-split:focus-visible .rename-split-merge {
  color: var(--db-accent);
}
.rename-row-main {
  display: grid;
  grid-template-columns: 60px minmax(0, 1fr);
  align-items: center;
  gap: 8px;
  min-height: 36px;
  padding: 3px 10px 3px 12px;
}
.rename-item-origin {
  font-size: 12px;
  font-weight: 500;
  color: var(--db-text-secondary);
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.rename-input :deep(.el-input__wrapper) {
  background: transparent !important;
  box-shadow: none !important;
  padding: 0 4px;
}
.rename-input :deep(.el-input__wrapper:hover),
.rename-input :deep(.el-input__wrapper.is-focus) {
  background: transparent !important;
  box-shadow: none !important;
}
.rename-input :deep(.el-input__inner) {
  font-size: 12.5px;
  color: var(--db-text);
}
.rename-item-error {
  padding: 0 12px 6px 80px;
  font-size: 11px;
  color: var(--db-danger);
}

.rename-panel-slide-enter-active {
  transition: opacity 200ms ease, transform 220ms cubic-bezier(0.23, 1, 0.32, 1);
}
.rename-panel-slide-leave-active {
  transition: opacity 140ms ease, transform 150ms cubic-bezier(0.23, 1, 0.32, 1);
}
.rename-panel-slide-enter-from,
.rename-panel-slide-leave-to {
  opacity: 0;
  transform: translateX(-8px) scale(0.98);
}

@media (max-width: 900px) {
  .rename-float-panel {
    position: static;
    width: 100%;
    max-height: 280px;
    margin-top: 10px;
  }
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
  .stage-workbook,
  .wb-deck-slot,
  .stage-sql-slot,
  .stage-extra-rows,
  .zoom-ruler,
  .deck-card-enter-active,
  .deck-card-leave-active,
  .deck-card-move,
  .wb-deck-card-enter-active,
  .wb-deck-card-leave-active,
  .wb-deck-card-move,
  .rename-panel-slide-enter-active,
  .rename-panel-slide-leave-active {
    transition: none !important;
  }
}
</style>

<style>
.result-export-wizard-dialog {
  position: relative;
  overflow: visible !important;
  transition: transform 240ms cubic-bezier(0.23, 1, 0.32, 1);
}
@media (min-width: 901px) {
  .result-export-wizard-dialog.is-rename-open {
    transform: translateX(-162px);
  }
}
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
