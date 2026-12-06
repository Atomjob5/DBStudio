<template>
  <section class="result-panel fill">
    <template v-if="resultTabs.length">
      <div class="result-header">
        <ResultTabBar ref="resultTabBar" v-model="activeIndex" :tabs="resultTabs" @tab-remove="closeResultTab"
                      @click.capture="handleResultArrowClick" @tab-click="emitResultTabClick" @wheel="emitTabsWheel" />
        <div class="result-meta" aria-live="polite">
          <span>{{ summary }}</span>
          <el-tag v-if="execution?.historical" size="small" type="info" effect="plain"
                  title="该结果仅保留本地快照，继续操作前请重新执行查询">断线前快照</el-tag>
          <el-tag v-if="activeResult?.truncated" size="small" type="warning" effect="plain">已截断</el-tag>
        </div>
        <div v-if="!isPlan && !isSummary" class="result-actions" aria-label="结果操作">
          <template v-if="showResultEditActions">
            <Transition name="result-action-burst">
              <div v-if="resultEditUnlocked" class="result-action-burst result-edit-operations"
                   role="group" aria-label="结果编辑操作">
                <span class="result-action-burst-item result-edit-operation">
                  <IconTooltip :content="applyResultChangesTooltip">
                    <el-button text :icon="ApplyChangesIcon" aria-label="应用更改"
                               :type="canApplyResultChanges ? 'success' : 'default'"
                               :disabled="!canApplyResultChanges" @click="$emit('apply-result-changes')" />
                  </IconTooltip>
                </span>
                <span class="result-action-burst-item result-edit-operation">
                  <IconTooltip content="撤销上一次编辑，整次粘贴一起撤销">
                    <el-button text :icon="UndoDraftIcon" aria-label="撤销结果草稿"
                               :disabled="!canUndoDraft" @click="undoResultDraft" />
                  </IconTooltip>
                </span>
                <span class="result-action-burst-item result-edit-operation">
                  <IconTooltip content="新增一条本地草稿记录">
                    <el-button text :icon="AddRowIcon" aria-label="新增行"
                               :disabled="!activeResult?.mutationTarget?.insertSupported"
                               @click="addResultRow" />
                  </IconTooltip>
                </span>
                <span class="result-action-burst-item result-edit-operation">
                  <IconTooltip content="将所选记录标记为待删除">
                    <el-button text :icon="RemoveRowIcon" aria-label="删除行"
                               :disabled="!canDeleteSelectedRows" @click="deleteSelectedResultRows" />
                  </IconTooltip>
                </span>
                <span class="result-action-burst-item result-edit-operation">
                  <IconTooltip content="查看旧值、新值和参数化 SQL">
                    <el-button text :icon="ChangeListIcon" aria-label="变更清单"
                               :disabled="editDraftCount + editAppliedCount === 0" @click="openChangesDialog" />
                  </IconTooltip>
                </span>
              </div>
            </Transition>
            <IconTooltip :content="resultEditTooltip">
              <el-button text class="result-edit-mode" :type="resultEditUnlocked ? 'primary' : 'default'"
                         :icon="EditResultIcon" :disabled="!canToggleResultEdit"
                         :aria-pressed="resultEditUnlocked" aria-label="切换结果编辑模式"
                         @click="$emit('toggle-result-edit')">
                {{ resultEditUnlocked ? "编辑中" : "编辑模式" }}
              </el-button>
            </IconTooltip>
            <span class="result-action-divider" aria-hidden="true" />
          </template>
          <IconTooltip v-if="showRestoreLayout" :content="restoreLayoutTitle">
            <el-button text :icon="RestoreColumnsIcon" aria-label="复原列布局" @click="restoreLayout" />
          </IconTooltip>
          <el-select :suffix-icon="ChevronDownIcon" :clear-icon="ClearIcon" v-model="selectedColumnIndices" multiple filterable clearable collapse-tags collapse-tags-tooltip
                     fit-input-width
                     :max-collapse-tags="1" :filter-method="filterColumns" placeholder="筛选字段" size="small"
                     aria-label="筛选展示字段">
            <el-option v-for="column in filteredColumnOptions" :key="column.index" :label="column.label" :value="column.index">
              <div class="column-option">
                <span :title="column.label">{{ column.label }}</span>
                <small v-if="optionDetail(column)" :title="optionDetail(column)">{{ optionDetail(column) }}</small>
              </div>
            </el-option>
          </el-select>
          <Transition name="single-record-navigation">
            <div v-if="singleRecordMode" class="single-record-navigation" role="group" aria-label="单记录导航">
              <IconTooltip content="上一条记录">
                <el-button text :icon="ChevronLeftIcon" aria-label="上一条记录"
                           :disabled="!canNavigatePrevious" @click="navigateSingleRecord(-1)" />
              </IconTooltip>
              <IconTooltip content="下一条记录">
                <el-button text :icon="ChevronRightIcon" aria-label="下一条记录"
                           :disabled="!canNavigateNext" @click="navigateSingleRecord(1)" />
              </IconTooltip>
            </div>
          </Transition>
          <IconTooltip content="跳转列" placement="top">
            <el-button text class="column-jump-button" :icon="JumpColumnIcon" aria-label="跳转列"
                       :aria-expanded="columnJumpOpen && canJumpColumn" :type="columnJumpOpen && canJumpColumn ? 'primary' : 'default'"
                       :disabled="!canJumpColumn" @click="toggleColumnJumpPanel" />
          </IconTooltip>
          <IconTooltip :content="singleRecordTitle" placement="top">
            <el-button text class="single-record-button" :icon="singleRecordMode ? ResultTableIcon : SingleRecordIcon"
                       :type="singleRecordMode ? 'primary' : 'default'"
                       :disabled="!canViewSingleRecord"
                       :aria-label="singleRecordMode ? '返回结果表格' : '单个记录查看'"
                       :aria-pressed="singleRecordMode"
                       @click="toggleSingleRecordView" />
          </IconTooltip>
          <div class="record-compare-control" role="group" aria-label="比较记录">
            <IconTooltip :content="recordComparisonTitle" placement="top">
              <el-button text class="record-compare-button" :icon="CompareRecordsIcon"
                         :type="recordComparisonEnabled ? 'primary' : 'default'"
                         :disabled="!canToggleRecordComparison"
                         :aria-pressed="recordComparisonEnabled" aria-label="比较记录"
                         @click="toggleRecordComparison" />
            </IconTooltip>
            <el-dropdown trigger="click" :disabled="singleRecordMode || !activeResult?.columns.length"
                         @command="recordComparisonCommand">
              <IconTooltip content="比较记录选项" placement="top">
                <el-button text class="record-compare-options" :icon="ChevronDownIcon" aria-label="比较记录选项" />
              </IconTooltip>
              <template #dropdown>
                <el-dropdown-menu class="record-compare-menu">
                  <el-dropdown-item command="highlight-identical">
                    <el-icon><CheckIcon v-if="settings.compareHighlightMode === 'identical'" /></el-icon>高亮显示相同
                  </el-dropdown-item>
                  <el-dropdown-item command="highlight-different">
                    <el-icon><CheckIcon v-if="settings.compareHighlightMode === 'different'" /></el-icon>高亮显示差异
                  </el-dropdown-item>
                  <el-dropdown-item divided command="scope-column">
                    <el-icon><CheckIcon v-if="settings.compareScope === 'column'" /></el-icon>比较单列
                  </el-dropdown-item>
                  <el-dropdown-item command="scope-record">
                    <el-icon><CheckIcon v-if="settings.compareScope === 'record'" /></el-icon>比较完整记录
                  </el-dropdown-item>
                  <el-dropdown-item divided command="toggle-case-sensitive">
                    <el-icon><CheckIcon v-if="settings.compareCaseSensitive" /></el-icon>区分大小写
                  </el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </div>
          <IconTooltip :content="copySelectionTitle" placement="top">
            <el-button text :icon="CopyIcon" :aria-label="copySelectionTitle" :disabled="!hasDataSelection" @click="copyCurrentSelection()" />
          </IconTooltip>
          <div class="result-export-control">
            <el-dropdown :disabled="!exportableResultTabs.length" @command="exportCommand">
              <IconTooltip :content="exportToolbarTooltip" placement="top">
                <el-button text :icon="ExportDataIcon" :aria-label="exportToolbarTooltip" />
              </IconTooltip>
              <template #dropdown>
                <el-dropdown-menu class="result-export-dropdown-menu">
                  <el-dropdown-item command="csv">
                    {{ multiExportable ? '导出全部 CSV' : '导出为 CSV' }}
                  </el-dropdown-item>
                  <el-dropdown-item command="excel">
                    {{ multiExportable ? '导出全部 Excel' : '导出为 Excel' }}
                  </el-dropdown-item>
                  <el-dropdown-item command="sql" :disabled="!canExportToolbarSql">
                    {{ multiExportable ? '导出全部 SQL' : '导出为 SQL 文件' }}
                  </el-dropdown-item>
                  <el-dropdown-item divided command="advanced" class="result-export-advanced-item">
                    高级导出…
                  </el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
            <el-popconfirm v-model:visible="exportPromptVisible"
                           title="当前结果已截断，请选择导出范围"
                           confirm-button-text="导出可见数据" cancel-button-text="导出全部数据"
                           :hide-icon="true" @confirm="exportPromptDecision('visible')"
                           @cancel="exportPromptDecision('full')">
              <template #reference><span class="result-export-popconfirm-anchor" aria-hidden="true" /></template>
            </el-popconfirm>
          </div>
        </div>
        <ExecutionSummaryToolbar v-if="isSummary && !showExecutionLoading && activeSummaryResults.length"
                                 v-model:status-filter="summaryStatusFilter"
                                 v-model:keyword="summaryKeyword"
                                 :stats="activeSummaryStats" />
        <ExecutionPlanToolbar v-if="isPlan && !execution?.busy && !showExecutionLoading && activeResult?.plan"
                              :key="activeTab?.key" :plan="activeResult.plan" />
      </div>
      <div v-if="showExecutionLoading" class="result-loading" role="status" aria-live="polite"
           :aria-label="resultLoadingAnimation === 'sql-timeline' ? undefined : '正在执行 SQL'">
        <SqlExecutionTimelineLoader v-if="resultLoadingAnimation === 'sql-timeline'"
                                    :stage="timelineStage" :started-at="executionStartedAt"
                                    :color="resultSelectionBorder" />
        <WavePhysicsLoader v-else-if="resultLoadingAnimation === 'wave-physics'" :theme="app.theme" />
        <img v-else class="result-loading__image" :src="executionLoadingImage" alt="" aria-hidden="true" />
        <SqlExecutionTimer v-if="resultLoadingAnimation !== 'sql-timeline'" :started-at="executionStartedAt" />
      </div>
      <ExecutionSummaryView v-else-if="isSummary && activeSummaryResults.length"
                            :execution-id="execution?.executionId || ''"
                            :results="activeSummaryResults"
                            :status-filter="summaryStatusFilter"
                            :keyword="summaryKeyword"
                            :zebra-stripes-enabled="settings.zebraStripesEnabled"
                            @select-result="selectSummaryResult"
                            @copy-text="copyText" />
      <el-alert v-else-if="activeResult?.errorMessage" :title="activeResult.errorMessage" type="error" show-icon :closable="false" />
      <div v-else-if="isPlan && !activeResult?.plan" class="plan-message">{{ execution?.cancelled ? '执行计划已取消' : '未获取到执行计划' }}</div>
      <template v-else-if="isPlan" />
      <div v-else-if="activeResult?.columns.length" class="result-content">
      <div ref="tableHost" class="table-host" tabindex="0"
           @keydown="tableKeydown" @paste="tablePaste" @copy="tableCopy" @scroll.capture="updatePasteAnchor" @pointermove="autoScrollSelection"
           @dragenter="trackColumnDrag" @dragover="trackColumnDrag" @dragleave="leaveColumnDrag" @drop="dropAtHeaderEdge">
        <Transition name="record-view" @before-leave="deactivateRecordView">
          <div v-if="singleRecordMode && selectedRecordRow" key="detail" class="record-view record-view--detail">
            <ResultSingleRecordView ref="singleRecordView"
                                    :columns="visibleColumnOptions" :row="selectedRecordRow"
                                    :buffer-screens="settings.scrollOptimizationBufferScreens"
                                    :copy-separator="settings.copySeparator"
                                    :layout-scope="settings.columnLayoutScope"
                                    :execution-id="execution?.executionId || ''"
                                    :editor-id="execution?.editorId || ''"
                                    :result-index="activeResult?.resultIndex ?? 0"
                                    :header-sorting-enabled="settings.headerSortingEnabled"
                                    :header-filtering-enabled="settings.headerFilteringEnabled"
                                    :zebra-stripes-enabled="settings.zebraStripesEnabled"
                                    :initial-selection="singleRecordInitialSelection"
                                    :editing-column-index="editingCell?.rowIndex === selectedRecordRow.sourceIndex
                                      ? editingCell.columnIndex : undefined"
                                    :editing-value="editingCell?.value" :cell-states="resultCellStates"
                                    @cell-contextmenu="handleSingleRecordContextmenu"
                                    @row-contextmenu="handleSingleRecordRowContextmenu"
                                    @selection-change="handleSingleRecordSelectionChange"
                                    @layout-dirty="singleRecordLayoutDirty = $event"
                                    @copy-text="copyText"
                                    @cell-dblclick="handleSingleRecordDoubleClick"
                                    @update:editing-value="updateEditingValue"
                                    @commit-edit="commitCellEdit" @cancel-edit="cancelCellEdit" />
                  </div>
          <div v-else key="grid" class="record-view record-view--grid">
            <ResultVirtualGrid :key="scrollKey" ref="virtualGrid"
                               :scroll-identity="scrollIdentity" :initial-scroll-position="initialScrollPosition"
                               @scroll-position-change="queries.rememberResultScrollPosition"
                               :rows="displayRows" :columns="virtualColumns" :header-height="headerHeight" :dragged-header-slot="draggedHeaderSlot"
                               :buffer-screens="settings.scrollOptimizationBufferScreens"
                               :selection-mode="selectionMode" :cell-range="cellRange"
                               :selected-cell-keys="selectedCellKeys"
                               :focused-cell-key="focusedCellKey"
                               :selected-column-sources="selectedColumnSources"
                               :selected-row-sources="selectedRowSources"
                               :zebra-stripes-enabled="settings.zebraStripesEnabled"
                               :comparison-cell-keys="recordComparisonCellKeys"
                               :editing-cell="resultEditUnlocked ? editingCell : undefined" :editing-value="editingCell?.value"
                               :cell-states="resultCellStates"
                               :row-class="resultRowClass"
                               :has-footer="!!sumSummary"
                               @cell-pointerdown="startCellSelection" @cell-pointerenter="extendCellSelection"
                               @cell-contextmenu="openCellMenu" @cell-dblclick="handleCellDoubleClick"
                               @select-all="selectAllResult"
                               @update:editing-value="updateEditingValue"
                               @commit-edit="commitCellEdit" @cancel-edit="cancelCellEdit"
                               @row-pointerdown="selectResultRow" @row-pointerenter="extendRowSelection"
                               @row-contextmenu="openRowMenu">
              <template #footer>
                <ResultSummaryFooter v-if="sumSummary" :total="sumSummary.total" :count="sumSummary.count"
                                     @close="sumSummary = undefined" />
              </template>
            </ResultVirtualGrid>
          </div>
        </Transition>
      </div>
      <ResultPastePopover v-if="pasteDialog" :key="pasteDialog.id" :anchor="pasteAnchor"
                          :preview="pastePreview?.cells" :new-row-count="pastePreview?.inserts.length ?? 0" :error="pasteError" :source-rows="pasteSourceRows"
                          :source-columns="pasteSourceColumns" :initial-header="!!pasteDialog.data?.headers"
                          :initial-delimiter="pasteDialog.delimiter" @close="closePaste" @change="clearPastePreview"
                          @preview="previewPaste" @confirm="confirmPaste" />
      <ResultColumnJumpPanel v-if="columnJumpOpen && canJumpColumn" :key="resultKey" ref="columnJumpPanel"
                             v-model:query="columnJumpQuery" :columns="columnOptions"
                             :pinned="settings.columnJumpPanelPinned"
                             @update:pinned="$emit('update-column-jump-panel-pinned', $event)"
                             @jump="jumpToColumn" @close="columnJumpOpen = false" />
      </div>
      <el-result v-else icon="success" title="语句执行完成" :sub-title="`影响行数：${activeResult?.updateCount ?? 0}`" />
      <ExecutionPlanView v-for="tab in planTabs" :key="tab.key" :plan="tab.result!.plan!"
                         v-show="tab.key === activeTab?.key && !showExecutionLoading && !tab.result?.errorMessage" />
    </template>
    <div v-else-if="showExecutionLoading" class="result-loading" role="status" aria-live="polite"
         :aria-label="resultLoadingAnimation === 'sql-timeline' ? undefined : '正在执行 SQL'">
      <SqlExecutionTimelineLoader v-if="resultLoadingAnimation === 'sql-timeline'"
                                  :stage="timelineStage" :started-at="executionStartedAt"
                                  :color="resultSelectionBorder" />
      <WavePhysicsLoader v-else-if="resultLoadingAnimation === 'wave-physics'" :theme="app.theme" />
      <img v-else class="result-loading__image" :src="executionLoadingImage" alt="" aria-hidden="true" />
      <SqlExecutionTimer v-if="resultLoadingAnimation !== 'sql-timeline'" :started-at="executionStartedAt" />
    </div>
    <el-empty v-else class="result-empty" description="执行查询后在这里查看结果">
      <template #image><el-icon><EmptyResultIcon /></el-icon></template>
    </el-empty>
    <span v-if="announceTimelineSuccess" class="sql-timeline-success-announcement" role="status" aria-live="polite">
      Success: result set received
    </span>
    <ResultHeaderContextMenu :visible="headerMenu.visible" :x="headerMenu.x" :y="headerMenu.y"
                             :can-copy-data="canCopyHeaderData" :can-in="canCopyHeaderIn"
                             :can-move-left="canMoveSelectionLeft"
                             :can-move-right="canMoveSelectionRight" :can-sum="canSumHeaderData"
                             :can-export-csv="canExportHeader" :can-export-excel="canExportHeader"
                             :can-export-sql="canExportHeaderSql" :can-filter-only="canFilterOnly"
                             :can-filter-exclude="canFilterExclude"
                             @close="closeHeaderMenu"
                             @command="headerMenuCommand" />
    <ResultDataContextMenu :visible="dataMenu.visible" :x="dataMenu.x" :y="dataMenu.y" :mode="dataMenu.mode"
                           :can-in="canCopyIn" :can-select="canCopySelect" :can-equals="canCopyEquals"
                           :can-insert="canCopyInsert" :can-update="canCopyUpdate"
                           :can-delete="canCopyDelete" :can-compare="canCompareCells" :can-sum="canSumCells"
                           :can-set-null="canSetSelectedCellNull"
                           :can-export-csv="canExportDataSelection" :can-export-excel="canExportDataSelection"
                           :can-export-sql="canExportDataSelectionSql"
                           :show-paste="resultEditUnlocked && !singleRecordMode" :show-clone="resultEditUnlocked" :can-clone="canCloneSelectedRows"
                           :clone-busy="cloneBusy"
                           :show-snapshot="!singleRecordMode" :can-snapshot="canSnapshotSelection"
                           @close="closeDataMenu" @command="dataMenuCommand" />
    <ResultSnapshotDialog v-if="snapshotSource" v-model="snapshotVisible" :source="snapshotSource" :theme="app.theme" />
    <ResultExportWizardDialog v-model="exportWizardVisible"
                              :entry-mode="exportWizardEntryMode"
                              :candidates="exportWizardCandidates"
                              :active-candidate-key="exportWizardActiveKey"
                              @confirm="confirmAdvancedExport" />
    <ResultValueDialog v-model="valueDialog.visible" :value="valueDialog.value"
                       :default-font-size="settings.seniorModeFontSize" />
    <ResultValueCompareDialog v-model="compareDialog" :left="compareValues.left" :right="compareValues.right"
                              :theme="app.theme" />
    <ResultLargeValueDialog v-if="largeValueEditor && execution && activeResult"
                            v-model="largeValueEditor.visible" :family="largeValueEditor.family"
                            :value="activeResult.rows[largeValueEditor.rowIndex]?.[largeValueEditor.columnIndex] ?? null"
                            :text-draft="largeValueTextDraft"
                            :max-bytes="settings.maxResultLobBytes" :editor-id="execution.editorId"
                            :execution-id="execution.executionId" :result-index="activeResult.resultIndex"
                            :row-id="resultRowId(largeValueEditor.rowIndex)"
                            :column-index="largeValueEditor.columnIndex"
                            :column-name="activeResult.columns[largeValueEditor.columnIndex]"
                            @save="saveLargeValueDraft" />
    <el-dialog :close-icon="CloseIcon" v-model="changesDialogVisible" title="结果变更清单" width="min(760px, calc(100vw - 32px))" append-to-body>
      <div class="result-change-summary">
        <span>目标表：{{ activeResult?.mutationTarget?.qualifiedName || "—" }}</span>
        <span>锁策略：{{ activeResult?.mutationTarget?.lockMode || "WAIT" }}</span>
        <span>草稿 {{ editDraftCount }} 项，已应用 {{ editAppliedCount }} 项</span>
      </div>
      <el-table :data="changeListRows" max-height="360" empty-text="没有结果变更">
        <el-table-column prop="kindLabel" label="操作" width="82" />
        <el-table-column prop="rowLabel" label="记录" width="88" />
        <el-table-column prop="changes" label="旧值 → 新值" min-width="210" show-overflow-tooltip />
        <el-table-column prop="sql" label="参数化 SQL" min-width="290" show-overflow-tooltip />
      </el-table>
      <el-alert v-if="previewError" class="result-change-preview-error" :title="previewError"
                type="warning" :closable="false" show-icon />
      <template #footer><el-button @click="changesDialogVisible = false">关闭</el-button></template>
    </el-dialog>
  </section>
</template>

<script setup lang="ts">
import {
  AddRowIcon, ApplyChangesIcon, ChangeListIcon, CheckIcon, ChevronDownIcon, ChevronLeftIcon,
  ChevronRightIcon, ClearIcon, CloseIcon, CompareRecordsIcon, CopyIcon, EditResultIcon, EmptyResultIcon, ExportDataIcon,
  JumpColumnIcon, RemoveRowIcon, RestoreColumnsIcon, ResultTableIcon, SingleRecordIcon, UndoDraftIcon
} from "../icons";
import { computed, h, nextTick, onBeforeUnmount, ref, watch } from "vue";
import ExecutionPlanView from "./ExecutionPlanView.vue";
import ExecutionPlanToolbar from "./ExecutionPlanToolbar.vue";
import ExecutionSummaryToolbar from "./ExecutionSummaryToolbar.vue";
import ExecutionSummaryView from "./ExecutionSummaryView.vue";
import ResultTabBar from "./ResultTabBar.vue";
import { notify } from "../notifications";
import {
  buildResultTabs, findActiveResultTab, summarizeNonQueryResults,
  type ExecutionSummaryStatusFilter, type ResultTabDescriptor
} from "../resultTabs";
import type { QueryColumn, QueryExecutionState, QueryResult, ResultExportFormat, ResultExportRequest,
  ExecutionTimelineStage, SelectedResultColumn } from "../types";
import { matchesColumnQuery, resultColumnOptions, type ColumnOption } from "../columnFilter";
import { autoColumnWidth, clampColumnWidth, columnIdentityKeys, defaultColumnWidth, moveColumnsToEdge, sameColumnSet,
  type ColumnEdge, type DropSide } from "../columnLayout";
import { useColumnLayoutStore } from "../stores/columnLayout";
import { useSettingsStore } from "../stores/settings";
import { useAppStore } from "../stores/app";
import { useQueryStore } from "../stores/query";
import { useResultEditStore, type ResultMutationValue } from "../stores/resultEdits";
import { resultColumnRemarksText, resultCopyText, type ResultCopyMode } from "../resultCopy";
import { writeClipboardText, writeGridClipboard, readClipboardContent } from "../clipboard";
import { checkClipboardSize, gridClipboardHtml, readGridClipboard, hasTabDelimiter, parsePasteText,
  planPaste, type GridClipboard, type PasteCell, type PasteContext, type PastePlan } from "../resultPaste";
import type { PasteAnchorRect } from "../pastePopoverPosition";
import ResultPastePopover, { type PasteOptions } from "./ResultPastePopover.vue";
import { appendVisibleRows, canonicalColumnIndex, cellSelectionKey, copyCellSql, copyEqualsSql, copyGrid,
  copyInPredicate, copyRowSql, copySelectSql, normalizeRange, selectRows, siblingColumnIndices,
  sumDecimalValues, uniqueMutationColumns, visibleRows, type CellPoint, type CellRange, type DecimalSumResult,
  type ResultFilter, type ResultSort, type ResultSqlColumn, type SelectedCell, type SelectedRowColumns, type ViewRow } from "../resultGrid";
import { resultScrollKey, type ResultGridScrollPosition, type ResultVirtualColumn } from "../resultVirtualGrid";
import { ResultViewIndex } from "../resultViewIndex";
import { comparisonCellKeys, type ResultCompareHighlightMode, type ResultCompareScope } from "../resultCompare";
import ResultHeaderContextMenu, { type HeaderMenuCommand } from "./ResultHeaderContextMenu.vue";
import ResultHeaderTools from "./ResultHeaderTools.vue";
import IconTooltip from "./IconTooltip.vue";
import ResultDataContextMenu, { type DataMenuCommand } from "./ResultDataContextMenu.vue";
import ResultExportWizardDialog, {
  type ExportWizardCandidate,
  type ExportWizardConfirmPayload
} from "./ResultExportWizardDialog.vue";
import ResultSnapshotDialog from "./ResultSnapshotDialog.vue";
import { createResultSnapshot, snapshotTableTitle, type ResultSnapshotSource } from "../resultSnapshot";
import ResultSingleRecordView, { type SingleRecordSelectionState } from "./ResultSingleRecordView.vue";
import ResultVirtualGrid from "./ResultVirtualGrid.vue";
import ResultColumnJumpPanel from "./ResultColumnJumpPanel.vue";
import ResultSummaryFooter from "./ResultSummaryFooter.vue";
import ResultValueDialog from "./ResultValueDialog.vue";
import ResultValueCompareDialog from "./ResultValueCompareDialog.vue";
import ResultLargeValueDialog from "./ResultLargeValueDialog.vue";
import SqlExecutionTimer from "./SqlExecutionTimer.vue";
import SqlExecutionTimelineLoader from "./SqlExecutionTimelineLoader.vue";
import WavePhysicsLoader from "./WavePhysicsLoader.vue";
import { shortcutTooltip } from "../shortcuts";
import { rpc } from "../bridge/rpc";

const props = withDefaults(defineProps<{
  execution?: QueryExecutionState;
  executions?: QueryExecutionState[];
  activeResultIndex: string | number;
  executing?: boolean;
  executionStartedAt?: number;
  executionTimelineStage?: ExecutionTimelineStage;
  showResultEditActions?: boolean;
  resultEditUnlocked?: boolean;
  canToggleResultEdit?: boolean;
  resultEditTooltip?: string;
  canApplyResultChanges?: boolean;
  applyResultChangesTooltip?: string;
}>(), { executing: false, showResultEditActions: false, resultEditUnlocked: false,
  canToggleResultEdit: false, resultEditTooltip: "当前结果不可编辑",
  canApplyResultChanges: false, applyResultChangesTooltip: "没有待应用的本地草稿" });
const emit = defineEmits<{
  "export-result": [request: ResultExportRequest];
  "close-result": [executionId: string];
  "tabs-wheel": [event: WheelEvent];
  "result-tab-click": [tabKey: string | number];
  "select-summary-result": [payload: { executionId: string; result: QueryResult }];
  "update:active-result-index": [resultIndex: string | number];
  "selected-column": [column: SelectedResultColumn | undefined];
  "selected-row-count": [count: number];
  "selected-status-text": [text: string];
  "toggle-result-edit": [];
  "apply-result-changes": [];
  "update-compare-highlight-mode": [value: ResultCompareHighlightMode];
  "update-compare-scope": [value: ResultCompareScope];
  "update-compare-case-sensitive": [value: boolean];
  "update-column-jump-panel-pinned": [value: boolean];
}>();
const columnLayouts = useColumnLayoutStore();
const settings = useSettingsStore();
const app = useAppStore();
const queries = useQueryStore();
const resultEdits = useResultEditStore();
const tableHost = ref<HTMLElement>();
const resultTabBar = ref<InstanceType<typeof ResultTabBar>>();
let clickedArrow: Element | undefined;
let arrowClicks = 0;
let previousArrowClickTime = 0;
let arrowFeedback: Animation | undefined;

function resetArrowClicks(): void {
  clickedArrow = undefined;
  arrowClicks = 0;
  document.removeEventListener("click", resetIfOutsideArrow, true);
}

function resetIfOutsideArrow(event: MouseEvent): void {
  if (!(event.target instanceof Node) || !clickedArrow?.contains(event.target)) resetArrowClicks();
}

function playArrowFeedback(arrow: Element, direction: number): void {
  const icon = arrow.querySelector(".el-icon");
  if (!icon) return;
  arrowFeedback?.cancel();
  const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  const frames = reducedMotion
    ? [{ color: "var(--db-accent)", offset: 0 }, { color: "var(--db-accent)", offset: 0.65 }, { color: "inherit" }]
    : [{ transform: "none" }, { transform: "scale(0.86)", offset: 0.18 },
       { transform: `translateX(${direction * 4}px) scale(1.08)`, offset: 0.45 },
       { transform: `translateX(${-direction}px)`, offset: 0.75 }, { transform: "none" }];
  arrowFeedback = icon.animate(frames, { duration: 320, easing: "ease-in-out" });
}

function handleResultArrowClick(event: MouseEvent): void {
  if (!settings.jumpToLastOnFiveClicks || resultTabs.value.length < 2) return;
  const arrow = event.target instanceof Element && event.target.closest(".el-tabs__nav-prev, .el-tabs__nav-next");
  if (!arrow) return;
  if (!arrowClicks) document.addEventListener("click", resetIfOutsideArrow, true);
  const now = performance.now();
  arrowClicks = clickedArrow === arrow && now - previousArrowClickTime <= 500 ? arrowClicks + 1 : 1;
  clickedArrow = arrow;
  previousArrowClickTime = now;
  if (arrowClicks < 5) return;
  resetArrowClicks();
  event.stopPropagation();
  const backwards = arrow.classList.contains("el-tabs__nav-prev");
  const tab = resultTabs.value[backwards ? 0 : resultTabs.value.length - 1];
  activeIndex.value = tab.key;
  emit("result-tab-click", tab.key);
  playArrowFeedback(arrow, backwards ? -1 : 1);
  void nextTick(() => resultTabBar.value?.tabNavRef?.scrollToActiveTab());
}

function emitTabsWheel(event: WheelEvent): void {
  emit("tabs-wheel", event);
}

function emitResultTabClick(tabKey: string): void {
  emit("result-tab-click", tabKey);
}

function selectSummaryResult(result: QueryResult): void {
  const currentExecution = execution.value;
  if (!currentExecution) return;
  emit("select-summary-result", { executionId: currentExecution.executionId, result });
}
const virtualGrid = ref<{
  getScrollPosition: () => ResultGridScrollPosition;
  setScrollPosition: (position: ResultGridScrollPosition) => void;
  scrollCellIntoView: (rowIndex: number, columnIndex: number) => void;
  scrollToColumn: (columnIndex: number) => void;
}>();
const singleRecordView = ref<{
  scrollToField: (sourceIndex: number) => Promise<void>;
  getCopyText: (includeHeaders?: boolean, escape?: boolean) => string | undefined;
  getSelectionState: () => SingleRecordSelectionState;
  clearSelection: () => void;
  handleKeydown: (event: KeyboardEvent) => void;
  isLayoutDirty: () => boolean;
  resetLayout: () => void;
}>();
const activeLayout = ref<{ layoutKey: string; viewKey: string; identities: string[] }>();
const dropTarget = ref<{ identity: string; side: DropSide }>();
const resizing = ref<{ identity: string; startX: number; startWidth: number }>();
const headerMenu = ref({ visible: false, x: 0, y: 0 });
const dataMenu = ref<{ visible: boolean; x: number; y: number; mode: "cells" | "rows" }>(
  { visible: false, x: 0, y: 0, mode: "cells" });
const snapshotVisible = ref(false);
const snapshotSource = ref<ResultSnapshotSource | null>(null);
const exportPromptVisible = ref(false);
const pendingExportFormat = ref<ResultExportFormat>();
const exportWizardVisible = ref(false);
const exportWizardEntryMode = ref<"toolbar" | "selection">("toolbar");
const exportWizardCandidates = ref<ExportWizardCandidate[]>([]);
const exportWizardActiveKey = ref<string>();
// A synthetic metadata cell in the single-record adapter can still use the
// ordinary data menu for copying, but it must not expose SQL-generation
// commands that would silently target the source value column.
const singleRecordSqlAllowed = ref(true);
const singleRecordSelection = ref<SingleRecordSelectionState>();
const singleRecordSourceIndex = ref<number>();
const singleRecordInitialSelection = ref<{ mode: "cells" | "rows"; fields: number[] }>({ mode: "cells", fields: [] });
const singleRecordEntryMode = ref<"cells" | "rows">("cells");
const singleRecordEntryColumns = ref<number[]>([]);
const singleRecordLayoutDirty = ref(false);
const singleRecordSyntheticColumns: QueryColumn[] = ["字段名", "字段值", "字段备注", "字段类型"].map((label) => ({
  label, name: label, remarks: "", catalog: "", schema: "", table: "", typeName: "VARCHAR", jdbcType: 12
}));

function resetStoredSingleRecordLayout(): void {
  const currentExecution = execution.value;
  const result = activeResult.value;
  if (!currentExecution || !result) return;
  const synthetic: QueryResult = {
    resultIndex: result.resultIndex, sql: "", type: "QUERY", columns: singleRecordSyntheticColumns.map((column) => column.label),
    columnDetails: singleRecordSyntheticColumns, rows: [], updateCount: -1, truncated: false, durationMs: 0, complete: true
  };
  const state = columnLayouts.ensure({
    scope: settings.columnLayoutScope, executionId: currentExecution.executionId, editorId: currentExecution.editorId,
    result: synthetic, defaultWidths: [180, 300, 220, 160], namespace: "single-record"
  });
  columnLayouts.reset(state.layoutKey, state.viewKey, state.identities, [180, 300, 220, 160]);
}
const SCROLL_EDGE = 26;
const draggedHeaderSlot = ref<{ slot: number; index: number }>();
let columnScrollFrame: number | undefined;
let columnDragPoint: { x: number; y: number } | undefined;
let dragPreview: HTMLElement | undefined;
let measureContext: CanvasRenderingContext2D | null | undefined;
let singleRecordReturnPosition: ResultGridScrollPosition | undefined;
const activeIndex = computed({
  get: () => props.activeResultIndex,
  set: (value: string | number) => {
    const tab = resultTabs.value.find((item) => item.key === String(value));
    emit("update:active-result-index", !props.executions?.length && visibleExecutions.value.length === 1
      && tab?.result ? tab.result.resultIndex : value);
  }
});
const selectedColumns = ref<Record<string, number[]>>({});
interface FieldVisibilityTemplate {
  identities: string[];
  /** Undefined means every identity in the matching field set is visible. */
  visibleIdentities?: string[];
}
const fieldVisibilityTemplates = ref<Record<string, FieldVisibilityTemplate>>({});
const columnQuery = ref("");
const sorts = ref<Record<string, ResultSort | undefined>>({});
const filters = ref<Record<string, ResultFilter[]>>({});
const cellRange = ref<CellRange>();
const cellAnchor = ref<CellPoint>();
const selectedCells = ref<SelectedCell[]>([]);
const focusedCell = ref<{ sourceRow: number; sourceColumn: number }>();
const selectedColumnIndex = ref<number>();
const selectingCells = ref(false);
const selectingRows = ref(false);
const selectingColumns = ref(false);
const columnSelectionAnchor = ref<string>();
const columnSelectionBase = ref<string[]>([]);
const columnSelectionMode = ref<"replace" | "add" | "remove">("replace");
const columnPointerState = ref<{ identity: string; wasSelected: boolean }>();
const suppressNextColumnClick = ref(false);
const rowDragAnchor = ref<number>();
const rowDragBase = ref<number[]>([]);
const rowDragMode = ref<"replace" | "add" | "remove">("replace");
const selectedRowSources = ref<number[]>([]);
const rowAnchor = ref<number>();
const selectionMode = ref<"cells" | "rows" | "columns">("cells");
const singleRecordMode = ref(false);
const valueDialog = ref<{ visible: boolean; value: string | null }>({ visible: false, value: null });
const compareDialog = ref(false);
const recordComparisonEnabled = ref(false);
const largeValueEditor = ref<{ visible: boolean; rowIndex: number; columnIndex: number;
  family: "raw" | "clob" | "blob" }>();
const cloneBusy = ref(false);
const editingCell = ref<{
  rowIndex: number;
  columnIndex: number;
  value: string | null;
  valueAtOpen: string | null;
}>();
const sumSummary = ref<{ total: string; count: number }>();
const executionLoadingImage = computed(() => app.theme === "dark"
  ? "/assets/branding/dbstudio-sql-loading-v4-dark.webp"
  : "/assets/branding/dbstudio-sql-loading-v4.webp");
const resultLoadingAnimation = computed(() => settings.colorSchemes[app.theme].result.loadingAnimation);
const resultSelectionBorder = computed(() => settings.colorSchemes[app.theme].result.selectionBorder);
const timelineStage = computed<ExecutionTimelineStage>(() => props.executionTimelineStage
  ?? (props.executing ? "thinking" : "preparing-result"));
const visibleExecutions = computed(() => props.executions?.length ? props.executions
  : props.execution ? [props.execution] : []);
const resultTabs = computed<ResultTabDescriptor[]>(() => buildResultTabs(visibleExecutions.value));
const activeTab = computed(() => findActiveResultTab(resultTabs.value, activeIndex.value,
  visibleExecutions.value.length === 1));
const execution = computed(() => activeTab.value?.execution);
watch([() => execution.value?.editorId, () => settings.jumpToLastOnFiveClicks], resetArrowClicks, { flush: "sync" });
const isPlan = computed(() => execution.value?.displayType === "execution-plan" || activeResult.value?.displayType === "execution-plan");
const isSummary = computed(() => activeTab.value?.kind === "summary");
const activeSummaryResults = computed(() => activeTab.value?.summaryResults ?? []);
const activeSummaryStats = computed(() => summarizeNonQueryResults(activeSummaryResults.value));
const summaryStatusFilter = ref<ExecutionSummaryStatusFilter>("all");
const summaryKeyword = ref("");
const planTabs = computed(() => resultTabs.value.filter(tab => tab.result?.plan));
const showExecutionLoading = computed(() => props.executions?.length
  ? Boolean((isPlan.value && activeTab.value?.execution.busy) || (props.executing && !activeTab.value?.execution.busy
      && !visibleExecutions.value.some(item => item.busy && item.displayType === "execution-plan"))
    || (activeTab.value?.execution.busy && !activeTab.value?.result && !activeTab.value?.summaryResults?.length))
  : Boolean(props.executing && (!props.execution?.busy || props.execution.results.length === 0)));
const activeResult = computed(() => activeTab.value?.result);
const announceTimelineSuccess = computed(() => resultLoadingAnimation.value === "sql-timeline"
  && props.executionTimelineStage === "success" && Boolean(activeResult.value));
const activeEditSession = computed(() => {
  const currentExecution = execution.value;
  const result = activeResult.value;
  return currentExecution && result
    ? resultEdits.session(currentExecution.editorId, currentExecution.executionId, result.resultIndex)
    : undefined;
});
const largeValueTextDraft = computed(() => {
  const edit = largeValueEditor.value;
  if (!edit || edit.family !== "clob") return undefined;
  const rowId = resultRowId(edit.rowIndex);
  const session = activeEditSession.value;
  const insert = session?.inserts.find(item => item.rowId === rowId && item.status === "draft");
  const cell = session?.cells.find(item => item.rowId === rowId && item.columnIndex === edit.columnIndex);
  const mutation = insert?.values.find(item => item.columnIndex === edit.columnIndex)?.value ?? cell?.draftMutation;
  if (mutation?.kind === "text") return { value: mutation.value };
  if (mutation?.kind === "null") return { value: null };
  if (cell && cell.draftValue !== cell.confirmedValue) return { value: cell.draftValue };
  return undefined;
});
const resultEditUnlocked = computed(() => !execution.value?.historical && activeEditSession.value?.unlocked === true);
const editDraftCount = computed(() => activeEditSession.value
  ? resultEdits.operations(activeEditSession.value).length : 0);
const canUndoDraft = computed(() => Boolean(execution.value && activeResult.value && resultEdits.canUndo(
  execution.value.editorId, execution.value.executionId, activeResult.value.resultIndex)));
const editAppliedCount = computed(() => {
  const current = activeEditSession.value;
  if (!current) return 0;
  return current.inserts.filter((item) => item.status === "applied").length
    + current.deletes.filter((item) => item.status === "applied").length
    + new Set(current.cells.filter((cell) => cell.appliedMutation || cell.confirmedValue !== cell.originalValue)
      .map((cell) => cell.rowId || cell.rowIndex)).size;
});
const editedRowClasses = computed(() => {
  const values = new Map<string, string>();
  for (const inserted of activeEditSession.value?.inserts ?? []) {
    values.set(inserted.rowId, inserted.status === "applied" ? "result-row-inserted-applied" : "result-row-inserted");
  }
  for (const deleted of activeEditSession.value?.deletes ?? []) values.set(deleted.rowId, "result-row-deleted");
  return values;
});
function resultRowClass(sourceIndex: number): string | undefined {
  const classes = editedRowClasses.value;
  if (!classes.size) return undefined;
  const rowId = activeResult.value?.rowIds?.[sourceIndex];
  return rowId ? classes.get(rowId) : undefined;
}
const canDeleteSelectedRows = computed(() => Boolean(resultEditUnlocked.value
  && activeResult.value?.mutationTarget?.deleteSupported && selectedRowSources.value.length));
const canCloneSelectedRows = computed(() => {
  const currentExecution = execution.value;
  const result = activeResult.value;
  if (!currentExecution || !result || !resultEditUnlocked.value || !result.mutationTarget?.insertSupported
      || cloneBusy.value || !selectedRowsInDisplayOrder.value.length) return false;
  return selectedRowsInDisplayOrder.value.every((row) => !resultEdits.isDeleted(
    currentExecution.editorId, currentExecution.executionId, result.resultIndex, resultRowId(row.sourceIndex)));
});
const changesDialogVisible = ref(false);
const changePreviews = ref<Array<{ operationId: string; sql: string; binds: string[] }>>([]);
const previewError = ref("");
const changeListRows = computed(() => {
  const current = activeEditSession.value;
  const result = activeResult.value;
  if (!current || !result) return [];
  const previews = new Map(changePreviews.value.map((item) => [item.operationId, item]));
  return resultEdits.operations(current, false).map((operation) => {
    const preview = previews.get(operation.operationId);
    const cells = operation.kind === "update" ? current.cells.filter((cell) =>
      (operation.rowId ? cell.rowId === operation.rowId : cell.rowIndex === operation.rowIndex)) : [];
    const changes = operation.kind === "insert"
      ? operation.values.map((item) => `${result.columns[item.columnIndex]}=${mutationValueText(item.value)}`).join("，")
      : operation.kind === "delete" ? "整行删除"
        : cells.map((cell) => `${result.columns[cell.columnIndex]}: ${cell.originalValue ?? "NULL"} → ${cell.draftValue ?? "NULL"}`).join("，");
    const insertOrigin = operation.kind === "insert"
      ? current.inserts.find((item) => item.operationId === operation.operationId)?.origin : undefined;
    return { operationId: operation.operationId,
      kindLabel: operation.kind === "insert" ? insertOrigin === "clone" ? "克隆新增" : "新增"
        : operation.kind === "delete" ? "删除" : "更新",
      rowLabel: operation.kind === "insert" ? insertOrigin === "clone" ? "克隆行" : "新增行"
        : `第 ${operation.rowIndex + 1} 行`, changes,
      sql: preview ? `${preview.sql}  [${preview.binds.join(", ")}]` : "已应用到当前事务" };
  });
});
const resultCellStates = computed<Record<string, "pending" | "posted" | "error">>(() => {
  const currentExecution = execution.value;
  const result = activeResult.value;
  if (!currentExecution || !result) return {};
  const values: Record<string, "pending" | "posted" | "error"> = {};
  for (const cell of activeEditSession.value?.cells ?? []) {
    const state = resultEdits.cellState(currentExecution.editorId, currentExecution.executionId,
      result.resultIndex, cell.rowIndex, cell.columnIndex);
    if (state) {
      for (const columnIndex of siblingColumnIndices(result.mutationTarget, cell.columnIndex)) {
        values[`${cell.rowIndex}:${columnIndex}`] = state;
      }
    }
  }
  return values;
});
const headerHeight = computed(() => settings.showColumnRemarksInHeader ? 48 : 32);
const resultKey = computed(() => `${execution.value?.executionId ?? "result"}:${activeResult.value?.resultIndex ?? 0}`);
const scrollIdentity = computed(() => execution.value && activeResult.value ? {
  editorId: execution.value.editorId, executionId: execution.value.executionId,
  resultIndex: activeResult.value.resultIndex
} : undefined);
const scrollKey = computed(() => scrollIdentity.value ? resultScrollKey(scrollIdentity.value) : undefined);
const inSingleRecordView = computed(() => singleRecordMode.value && !!selectedRecordRow.value);
const initialScrollPosition = computed<ResultGridScrollPosition | undefined>(() =>
  !inSingleRecordView.value && scrollKey.value ? queries.resultScrollPositions[scrollKey.value] : undefined);
const columnJumpOpen = ref(false);
const columnJumpPanel = ref<InstanceType<typeof ResultColumnJumpPanel>>();
const canJumpColumn = computed(() => !!activeResult.value?.columns.length
  && !isPlan.value && !activeResult.value?.errorMessage && !showExecutionLoading.value);
const columnJumpQuery = computed({
  get: () => queries.columnJumpQueries[resultKey.value] ?? "",
  set: (value: string) => { queries.columnJumpQueries[resultKey.value] = value; }
});
watch([resultKey, canJumpColumn], () => {
  columnJumpOpen.value = canJumpColumn.value && settings.columnJumpPanelPinned;
}, { immediate: true });
watch(() => settings.columnJumpPanelPinned, pinned => {
  if (pinned && canJumpColumn.value) columnJumpOpen.value = true;
});

async function toggleColumnJumpPanel(): Promise<void> {
  columnJumpOpen.value = !columnJumpOpen.value;
  if (!columnJumpOpen.value) return;
  const key = resultKey.value;
  await nextTick();
  if (columnJumpOpen.value && canJumpColumn.value && resultKey.value === key) columnJumpPanel.value?.focusSearch();
}

async function jumpToColumn(sourceIndex: number): Promise<void> {
  if (!canJumpColumn.value || !columnOptions.value.some(column => column.index === sourceIndex)) return;
  const key = resultKey.value;
  if (!visibleColumnOptions.value.some(column => column.index === sourceIndex)) {
    selectedColumnIndices.value = [...selectedColumnIndices.value, sourceIndex];
  }
  await nextTick();
  if (key !== resultKey.value || !canJumpColumn.value) return;
  if (singleRecordMode.value) await singleRecordView.value?.scrollToField(sourceIndex);
  else {
    const visibleIndex = visibleColumnOptions.value.findIndex(column => column.index === sourceIndex);
    if (visibleIndex >= 0) virtualGrid.value?.scrollToColumn(visibleIndex);
  }
}
function fieldVisibilityTemplateKey(currentExecution = execution.value, result = activeResult.value): string | undefined {
  if (!currentExecution || settings.columnLayoutScope !== "editor" || currentExecution.temporary === true
      || result?.sourceStartOffset === undefined) return undefined;
  return `${currentExecution.editorId}:${result.sourceStartOffset}:${result.resultIndex}`;
}

function rememberFieldVisibility(selected: number[]): void {
  const currentExecution = execution.value;
  const result = activeResult.value;
  const active = activeLayout.value;
  if (!currentExecution || !result || !active) return;
  const identities = selected.map((index) => active.identities[index])
    .filter((identity): identity is string => !!identity);
  selectedColumns.value = { ...selectedColumns.value, [resultKey.value]: selected };
  const templateKey = fieldVisibilityTemplateKey(currentExecution, result);
  if (!templateKey) return;
  const visibleIdentities = identities.length && identities.length < active.identities.length ? identities : undefined;
  fieldVisibilityTemplates.value = { ...fieldVisibilityTemplates.value,
    [templateKey]: { identities: [...active.identities], visibleIdentities } };
}

function inheritedFieldVisibility(currentExecution: QueryExecutionState, result: QueryResult,
                                  identities: string[]): number[] | undefined {
  const templateKey = fieldVisibilityTemplateKey(currentExecution, result);
  if (!templateKey) return undefined;
  const template = fieldVisibilityTemplates.value[templateKey];
  if (!template || !sameColumnSet(template.identities, identities)) return undefined;
  if (!template.visibleIdentities) return [];
  const visible = new Set(template.visibleIdentities);
  return identities.map((identity, index) => visible.has(identity) ? index : -1).filter((index) => index >= 0);
}
const activeSort = computed(() => sorts.value[resultKey.value]);
const activeFilters = computed(() => filters.value[resultKey.value] ?? []);
const selectedColumnIndices = computed<number[]>({
  get: () => selectedColumns.value[resultKey.value] ?? [],
  set: (value) => rememberFieldVisibility(value)
});
const columnOptions = computed(() => resultColumnOptions(activeResult.value?.columns ?? [], activeResult.value?.columnDetails));
const filteredColumnOptions = computed(() => columnOptions.value.filter((column) => matchesColumnQuery(column, columnQuery.value)));
const selectedVisibleColumnOptions = computed(() => {
  if (!selectedColumnIndices.value.length) return columnOptions.value;
  const selected = new Set(selectedColumnIndices.value);
  return columnOptions.value.filter((column) => selected.has(column.index));
});
const defaultWidths = computed(() => columnOptions.value.map((column) => defaultColumnWidth(column.label)));
const currentIdentities = computed(() => activeLayout.value?.identities
  ?? columnIdentityKeys(activeResult.value?.columns ?? [], activeResult.value?.columnDetails));
const visibleIdentities = computed(() => selectedVisibleColumnOptions.value.map((column) => currentIdentities.value[column.index]));
const visibleColumnOptions = computed(() => {
  const active = activeLayout.value;
  if (!active) return selectedVisibleColumnOptions.value;
  const byIdentity = new Map(selectedVisibleColumnOptions.value.map((column) => [currentIdentities.value[column.index], column]));
  return columnLayouts.displayedOrder(active.layoutKey, active.viewKey, visibleIdentities.value,
    selectedColumnIndices.value.length > 0).map((identity) => byIdentity.get(identity)).filter((column): column is ColumnOption => !!column);
});
const selectedColumnSources = computed(() => {
  if (selectionMode.value !== "columns" || !activeLayout.value) return [];
  const selected = new Set(columnLayouts.view(activeLayout.value.viewKey).selected);
  return visibleColumnOptions.value
    .filter((column) => selected.has(currentIdentities.value[column.index]))
    .map((column) => column.index);
});
const summary = computed(() => {
  if (isPlan.value) return execution.value?.busy ? "正在获取执行计划…" : `估算计划 · ${activeResult.value?.durationMs ?? 0} ms`;
  if (isSummary.value) {
    return `${activeSummaryStats.value.durationMs} ms`;
  }
  const result = activeResult.value;
  if (!result) return "";
  if (execution.value?.busy) return "正在执行…";
  if (!result.columns.length) return `${result.updateCount} 行受影响 · ${result.durationMs} ms`;
  return displayRows.value.length === result.rows.length ? `${result.rows.length} 行 · ${result.durationMs} ms`
    : `显示 ${displayRows.value.length} / 已加载 ${result.rows.length} 行 · ${result.durationMs} ms`;
});

watch(() => execution.value?.executionId, () => {
  editingCell.value = undefined;
  clearSelection();
  sumSummary.value = undefined;
  compareDialog.value = false;
  recordComparisonEnabled.value = false;
  valueDialog.value.visible = false;
  sorts.value = {}; filters.value = {};
  summaryStatusFilter.value = "all";
  summaryKeyword.value = "";
  columnQuery.value = "";
  exportPromptVisible.value = false;
  pendingExportFormat.value = undefined;
  singleRecordLayoutDirty.value = false;
  closeHeaderMenu(); closeDataMenu();
});
watch(activeIndex, () => {
  editingCell.value = undefined;
  clearSelection(); sumSummary.value = undefined; compareDialog.value = false; recordComparisonEnabled.value = false;
  valueDialog.value.visible = false;
  columnQuery.value = ""; closeHeaderMenu(); closeDataMenu();
  exportPromptVisible.value = false;
  pendingExportFormat.value = undefined;
  singleRecordLayoutDirty.value = false;
});
watch(() => activeResult.value?.columnDetails, () => emitSelectedColumn());
watch([
  () => execution.value?.executionId,
  () => execution.value?.editorId,
  () => activeResult.value?.resultIndex,
  () => activeResult.value?.columns,
  () => activeResult.value?.columnDetails,
  () => settings.columnLayoutScope
], activateLayout, { immediate: true });
watch([() => activeLayout.value?.viewKey, () => selectedColumnIndices.value.join(",")], syncVisibleFilter);
watch(() => visibleColumnOptions.value.map((column) => column.index).join(","), () => {
  reconcileViewState(); detachCellRange(); reconcileSelectedColumn();
});
watch(() => settings.headerSortingEnabled, (enabled) => { if (!enabled) { sorts.value = {}; detachCellRange(); } });
watch(() => settings.headerFilteringEnabled, (enabled) => {
  if (!enabled) { filters.value = {}; detachCellRange(); sumSummary.value = undefined; }
});
let displayRowsCache: { rows: Array<Array<string | null>>; count: number; config: string; value: ViewRow[];
  index: ResultViewIndex } | undefined;
const displayRows = computed(() => {
  const result = activeResult.value;
  if (!result) { displayRowsCache = undefined; return []; }
  const rows = result.rows;
  const sort = settings.headerSortingEnabled ? activeSort.value : undefined;
  const filters = settings.headerFilteringEnabled ? activeFilters.value : [];
  const pinnedIds = new Set(activeEditSession.value?.inserts.filter(item => item.pasteCreated && item.status === "draft")
    .map(item => item.rowId) ?? []);
  const config = JSON.stringify({ result: resultKey.value, sort, filters, pinnedIds: [...pinnedIds],
    columns: columnOptions.value.map((column) => [column.index, column.label, column.jdbcType]) });
  const cached = displayRowsCache;
  if (cached?.config === config && cached.rows === rows) return cached.value;
  const identityOrder = !sort && !filters.length && !pinnedIds.size;
  if (identityOrder) {
    const value = visibleRows(rows, columnOptions.value, undefined, []);
    const index = cached?.index ?? new ResultViewIndex(value, true);
    index.update(value, false, true);
    displayRowsCache = { rows, count: rows.length, config, value, index };
    return value;
  }
  if (!pinnedIds.size && cached?.config === config && rows.length > cached.count) {
    const appended = Array.from({ length: rows.length - cached.count }, (_, index) => rows[cached.count + index]);
    const value = appendVisibleRows(cached.value, appended, cached.count, columnOptions.value, sort, filters);
    cached.index.update(value, !sort);
    displayRowsCache = { rows, count: rows.length, config, value, index: cached.index };
    return value;
  }
  let value = visibleRows(rows, columnOptions.value, sort, filters);
  if (pinnedIds.size) {
    const pinnedSources = new Set<number>();
    for (let i = 0; i < rows.length; i++) if (pinnedIds.has(result.rowIds?.[i] ?? "")) pinnedSources.add(i);
    const normal = value.filter(row => !pinnedSources.has(row.sourceIndex));
    const pinned = [...pinnedSources].map(sourceIndex => ({ sourceIndex, cells: rows[sourceIndex] }));
    value = [...normal, ...pinned];
  }
  displayRowsCache = { rows, count: rows.length, config, value, index: new ResultViewIndex(value) };
  return value;
});
function displayRowPosition(sourceIndex: number): number {
  if (!displayRows.value.length) return -1;
  return displayRowsCache?.index.position(sourceIndex) ?? -1;
}
function displayRowsForSources(sources: Iterable<number>): ViewRow[] {
  const selected = new Set(sources);
  if (!selected.size) return [];
  const rows = displayRows.value;
  const positions: number[] = [];
  for (const source of selected) {
    const position = displayRowsCache?.index.position(source);
    if (position !== undefined) positions.push(position);
  }
  positions.sort((a, b) => a - b);
  return positions.map(position => rows[position]);
}
const selectedCellKeySet = computed(() => new Set(selectedCells.value.map((cell) =>
  cellSelectionKey(cell.sourceRow, cell.sourceColumn))));
const selectedCellKeys = computed(() => [...selectedCellKeySet.value]);
const focusedCellKey = computed(() => focusedCell.value
  ? cellSelectionKey(focusedCell.value.sourceRow, focusedCell.value.sourceColumn)
  : undefined);
const selectedCellsInView = computed<SelectedCell[]>(() => {
  if (!selectedCells.value.length) return [];
  // Evaluate the display cache before reading its shared, lazily materialized index.
  if (!displayRows.value.length) return [];
  const rowPositions = displayRowsCache?.index;
  const columnPositions = new Map(visibleColumnOptions.value.map((column, index) => [column.index, index]));
  return selectedCells.value.map((cell) => {
    const row = rowPositions?.position(cell.sourceRow);
    const column = columnPositions.get(cell.sourceColumn);
    if (row === undefined || column === undefined) return undefined;
    return {
      row,
      sourceRow: cell.sourceRow,
      column,
      sourceColumn: cell.sourceColumn,
      value: activeResult.value?.rows[cell.sourceRow]?.[cell.sourceColumn] ?? null
    };
  }).filter((cell): cell is SelectedCell => !!cell);
});
const recordComparisonAnchor = computed(() => {
  if (singleRecordMode.value || !focusedCell.value) return undefined;
  const rowVisible = displayRowPosition(focusedCell.value.sourceRow) >= 0;
  const columnVisible = visibleColumnOptions.value.some((column) => column.index === focusedCell.value?.sourceColumn);
  return rowVisible && columnVisible ? focusedCell.value : undefined;
});
const canToggleRecordComparison = computed(() => recordComparisonEnabled.value
  || Boolean(recordComparisonAnchor.value && displayRows.value.length > 1));
const recordComparisonCellKeys = computed(() => {
  const anchor = recordComparisonAnchor.value;
  if (!recordComparisonEnabled.value || !anchor) return [];
  return comparisonCellKeys(displayRows.value, visibleColumnOptions.value.map((column) => column.index), anchor, {
    highlightMode: settings.compareHighlightMode,
    scope: settings.compareScope,
    caseSensitive: settings.compareCaseSensitive
  });
});
watch([recordComparisonAnchor, () => displayRows.value.length], ([anchor, rowCount]) => {
  if (recordComparisonEnabled.value && (!anchor || rowCount < 2)) recordComparisonEnabled.value = false;
});
watch(() => activeResult.value?.rows, (rows, previous) => {
  if (previous && rows !== previous) sumSummary.value = undefined;
});
const virtualColumns = computed<ResultVirtualColumn[]>(() => visibleColumnOptions.value.map((column, visibleIndex) => {
  const identity = currentIdentities.value[column.index];
  const headerRenderer = () => renderHeader(column, identity);
  return {
    key: `c${column.index}`,
    label: column.label,
    sourceIndex: column.index,
    visibleIndex,
    width: resultColumnWidth(column, identity),
    headerRenderer,
    headerCellRenderer: headerRenderer,
    cellRenderer: ({ rowData, rowIndex }) => virtualCellRenderer(rowData, rowIndex, column, visibleIndex)
  };
}));

function virtualCellRenderer(rowData: ViewRow, rowIndex: number, column: ColumnOption, visiblePosition: number) {
  const cellData = rowData.cells[column.index] ?? null;
  const selected = selectedCellKeySet.value.has(cellSelectionKey(rowData.sourceIndex, column.index));
  const focused = focusedCellKey.value === cellSelectionKey(rowData.sourceIndex, column.index);
  if (editingCell.value?.rowIndex === rowData.sourceIndex
      && editingCell.value.columnIndex === column.index) {
    return h("input", {
      class: "result-cell-editor",
      value: editingCell.value.value ?? "",
      "aria-label": "编辑结果值",
      autofocus: true,
      onInput: (event: Event) => updateEditingValue((event.target as HTMLInputElement).value),
      onKeydown: (event: KeyboardEvent) => {
        if (event.key === "Enter") { event.preventDefault(); commitCellEdit("enter"); }
        else if (event.key === "Escape") { event.preventDefault(); cancelCellEdit(); }
      },
      onBlur: () => commitCellEdit("blur")
    });
  }
  const editState = resultCellStates.value[`${rowData.sourceIndex}:${column.index}`];
  return h("span", {
    class: ["result-cell", cellData === null ? "null-value" : cellData.startsWith?.("0x") ? "binary-value" : "",
      selectionMode.value === "columns" && isColumnSelected(column.index) ? "column-selected" : "",
      selectionMode.value === "cells" && selected ? "selected" : "",
      selectionMode.value === "cells" && focused ? "focused" : "",
      editState === "pending" ? "result-cell-pending" : "",
      editState === "posted" ? "result-cell-posted" : "",
      editState === "error" ? "result-cell-error" : ""],
    title: cellData !== null && cellData.length >= 40 ? cellData : undefined,
    onPointerdown: (event: PointerEvent) => startCellSelection(event, rowIndex, visiblePosition),
    onPointerenter: () => extendCellSelection(rowIndex, visiblePosition),
    onContextmenu: (event: MouseEvent) => openCellMenu(event, rowIndex, visiblePosition, rowData),
    onDblclick: () => handleCellDoubleClick(rowIndex, visiblePosition, rowData)
  }, cellData === null ? "NULL" : cellData);
}

function resultColumnWidth(column: ColumnOption, identity: string): number {
  const stored = activeLayout.value ? columnLayouts.layout(activeLayout.value.layoutKey) : undefined;
  return stored?.widths[identity] ?? defaultColumnWidth(column.label);
}

function isColumnSelected(sourceIndex: number): boolean {
  const active = activeLayout.value;
  return selectionMode.value === "columns" && !!active
    && columnLayouts.view(active.viewKey).selected.includes(currentIdentities.value[sourceIndex]);
}

function clearCellAndRowSelection(): void {
  window.removeEventListener("pointerup", finishCellSelection);
  window.removeEventListener("pointerup", finishRowSelection);
  selectingCells.value = false;
  selectingRows.value = false;
  cellRange.value = undefined;
  cellAnchor.value = undefined;
  selectedCells.value = [];
  focusedCell.value = undefined;
  selectedRowSources.value = [];
  rowAnchor.value = undefined;
  selectedColumnIndex.value = undefined;
  emit("selected-column", undefined);
}

function selectAllResult(): void {
  if (singleRecordMode.value) return;
  clearColumnHeaderSelection();
  clearCellAndRowSelection();
  selectionMode.value = "rows";
  selectedRowSources.value = displayRows.value.map((row) => row.sourceIndex);
  rowAnchor.value = selectedRowSources.value[0];
  tableHost.value?.focus({ preventScroll: true });
}

function activateColumnSelection(): void {
  clearCellAndRowSelection();
  selectionMode.value = "columns";
}

function clearColumnHeaderSelection(): void {
  const active = activeLayout.value;
  if (active) columnLayouts.clearSelection(active.viewKey);
  selectingColumns.value = false;
  columnSelectionAnchor.value = undefined;
  columnSelectionBase.value = [];
  columnPointerState.value = undefined;
  suppressNextColumnClick.value = false;
  window.removeEventListener("pointerup", finishColumnSelection);
}

function activateLayout(): void {
  const result = activeResult.value;
  const currentExecution = execution.value;
  if (!result || !currentExecution) { activeLayout.value = undefined; return; }
  activeLayout.value = columnLayouts.ensure({
    scope: settings.columnLayoutScope, executionId: currentExecution.executionId, editorId: currentExecution.editorId,
    result, defaultWidths: columnOptions.value.map((column) => defaultColumnWidth(column.label))
  });
  const key = resultKey.value;
  if (!Object.prototype.hasOwnProperty.call(selectedColumns.value, key)) {
    const inherited = inheritedFieldVisibility(currentExecution, result, activeLayout.value.identities);
    selectedColumns.value = { ...selectedColumns.value, [key]: inherited ?? [] };
  }
  syncVisibleFilter();
}

function syncVisibleFilter(): void {
  const active = activeLayout.value;
  if (!active) return;
  columnLayouts.setFilter(active.viewKey, visibleIdentities.value, selectedColumnIndices.value.length > 0);
}

function renderHeader(column: ColumnOption, identity: string) {
  const active = activeLayout.value;
  const view = active ? columnLayouts.view(active.viewKey) : undefined;
  const selected = !!view?.selected.includes(identity);
  const order = visibleColumnOptions.value.map((item) => currentIdentities.value[item.index]);
  const firstSelected = view?.selected.find((item) => order.includes(item));
  const drop = dropTarget.value?.identity === identity ? dropTarget.value.side : undefined;
  return h("div", {
    class: ["result-column-header", selected ? "selected" : "", drop ? `drop-${drop}` : ""],
    style: { flex: "1 1 auto", alignSelf: "stretch", width: "100%", minWidth: 0 },
    "data-column-identity": identity,
    role: "button", tabindex: 0, draggable: !resizing.value,
    "aria-selected": String(selected), "aria-label": `列 ${column.label}`,
    title: settings.copyHeaderOnDoubleClick
      ? "单击选择；拖动框选；已选列再次拖动改变位置；双击复制列名；右键打开菜单"
      : "单击选择；拖动框选；已选列再次拖动改变位置；右键打开菜单",
    onPointerdown: (event: PointerEvent) => startColumnSelection(event, identity),
    onPointerenter: () => extendColumnSelection(identity),
    onClick: (event: MouseEvent) => selectColumnHeader(event, identity),
    onKeydown: (event: KeyboardEvent) => keyboardSelectHeader(event, identity),
    onContextmenu: (event: MouseEvent) => openHeaderMenu(event, identity),
    onDragstart: (event: DragEvent) => startColumnDrag(event, identity),
    onDragover: (event: DragEvent) => overColumn(event, identity),
    onDrop: (event: DragEvent) => dropColumn(event, identity),
    onDragend: endColumnDrag
  }, [
    h("span", {
      class: "result-column-labels",
      onDblclick: (event: MouseEvent) => copyDoubleClickedHeader(event, column)
    }, [
      h("span", { class: "result-column-title" }, column.label),
      settings.showColumnRemarksInHeader && column.remarks
        ? h("span", { class: "result-column-remarks", title: column.remarks }, column.remarks) : undefined
    ]),
    selected && view && view.selected.length > 1 && firstSelected === identity
      ? h("span", { class: "column-selection-count" }, `${view.selected.length}列`) : undefined,
    h(ResultHeaderTools, {
      column, columnIndex: column.index,
      sort: activeSort.value?.columnIndex === column.index ? activeSort.value : undefined,
      filter: activeFilters.value.find((item) => item.columnIndex === column.index),
      sortingEnabled: settings.headerSortingEnabled,
      filteringEnabled: settings.headerFilteringEnabled,
      onSort: () => cycleSort(column.index),
      onApply: (filter: ResultFilter) => applyFilter(filter),
      onClear: () => clearFilter(column.index)
    }),
    h("span", {
      class: "column-resize-handle", role: "separator", tabindex: 0,
      "aria-label": `调整 ${column.label} 列宽`, title: "拖动调整列宽，双击自动匹配",
      onClick: (event: MouseEvent) => event.stopPropagation(),
      onPointerdown: (event: PointerEvent) => startColumnResize(event, identity),
      onDblclick: (event: MouseEvent) => fitColumnWidth(event, column, identity),
      onKeydown: (event: KeyboardEvent) => keyboardResizeColumn(event, column, identity)
    })
  ]);
}

function selectColumnHeader(event: MouseEvent, identity: string): void {
  const active = activeLayout.value;
  if (!active || resizing.value) return;
  if (suppressNextColumnClick.value) {
    suppressNextColumnClick.value = false;
    return;
  }
  activateColumnSelection();
  const order = visibleColumnOptions.value.map((column) => currentIdentities.value[column.index]);
  columnLayouts.choose(active.viewKey, order, identity, event.ctrlKey || event.metaKey, event.shiftKey);
}

function startColumnSelection(event: PointerEvent, identity: string): void {
  if (event.button !== 0 || resizing.value) return;
  const active = activeLayout.value;
  if (!active) return;
  tableHost.value?.focus({ preventScroll: true });
  const view = columnLayouts.view(active.viewKey);
  const wasSelected = view.selected.includes(identity);
  columnPointerState.value = { identity, wasSelected };
  if (wasSelected) return;
  event.preventDefault();
  const order = visibleColumnOptions.value.map((column) => currentIdentities.value[column.index]);
  const previousSelected = [...view.selected];
  const previousAnchor = view.anchor;
  clearCellAndRowSelection();
  selectionMode.value = "columns";
  columnSelectionBase.value = previousSelected;
  columnSelectionMode.value = event.ctrlKey || event.metaKey
    ? previousSelected.includes(identity) ? "remove" : "add" : "replace";
  columnSelectionAnchor.value = event.shiftKey && previousAnchor && order.includes(previousAnchor)
    ? previousAnchor : identity;
  applyColumnSelection(identity);
  suppressNextColumnClick.value = true;
  selectingColumns.value = true;
  window.removeEventListener("pointerup", finishColumnSelection);
  window.addEventListener("pointerup", finishColumnSelection, { once: true });
}

function applyColumnSelection(identity: string): void {
  const active = activeLayout.value;
  const anchor = columnSelectionAnchor.value;
  if (!active || !anchor) return;
  const order = visibleColumnOptions.value.map((column) => currentIdentities.value[column.index]);
  const start = order.indexOf(anchor); const end = order.indexOf(identity);
  if (start < 0 || end < 0) return;
  const range = order.slice(Math.min(start, end), Math.max(start, end) + 1);
  const base = new Set(columnSelectionBase.value);
  if (columnSelectionMode.value === "add") range.forEach((item) => base.add(item));
  else if (columnSelectionMode.value === "remove") range.forEach((item) => base.delete(item));
  else {
    base.clear();
    range.forEach((item) => base.add(item));
  }
  columnLayouts.setSelection(active.viewKey, order.filter((item) => base.has(item)), anchor);
}

function extendColumnSelection(identity: string): void {
  if (!selectingColumns.value) return;
  applyColumnSelection(identity);
}

function finishColumnSelection(): void {
  selectingColumns.value = false;
  columnPointerState.value = undefined;
  window.removeEventListener("pointerup", finishColumnSelection);
  window.setTimeout(() => { suppressNextColumnClick.value = false; }, 0);
}

function keyboardSelectHeader(event: KeyboardEvent, identity: string): void {
  if (event.key === "ContextMenu" || (event.shiftKey && event.key === "F10")) {
    event.preventDefault();
    openHeaderMenu(event as unknown as MouseEvent, identity, event.currentTarget as HTMLElement);
    return;
  }
  if (event.key !== " " && event.key !== "Enter") return;
  event.preventDefault();
  selectColumnHeader(event as unknown as MouseEvent, identity);
}

function openHeaderMenu(event: MouseEvent, identity: string, keyboardTarget?: HTMLElement): void {
  const active = activeLayout.value;
  if (!active) return;
  event.preventDefault();
  clearCellAndRowSelection();
  selectionMode.value = "columns";
  const view = columnLayouts.view(active.viewKey);
  if (!view.selected.includes(identity)) columnLayouts.selectOnly(active.viewKey, identity);
  const bounds = keyboardTarget?.getBoundingClientRect();
  const requestedX = bounds ? bounds.left + 16 : event.clientX;
  const requestedY = bounds ? bounds.bottom : event.clientY;
  headerMenu.value = {
    visible: true,
    x: Math.max(8, Math.min(requestedX, window.innerWidth - 188)),
    // Reserve the fully expanded copy submenu height so opening it never leaves the viewport.
    y: Math.max(8, Math.min(requestedY, window.innerHeight - 392))
  };
}

function closeHeaderMenu(): void { headerMenu.value = { ...headerMenu.value, visible: false }; }

function selectedOrderedColumns(): ColumnOption[] {
  const active = activeLayout.value;
  if (!active) return [];
  const selected = new Set(columnLayouts.view(active.viewKey).selected);
  return visibleColumnOptions.value.filter((column) => selected.has(currentIdentities.value[column.index]));
}

function selectedHeaderColumnIndices(): number[] {
  return selectedOrderedColumns().map((column) => column.index);
}

const canFilterOnly = computed(() => selectedHeaderColumnIndices().length > 0);
const canFilterExclude = computed(() => {
  const selectedCount = selectedHeaderColumnIndices().length;
  return selectedCount > 0 && selectedCount < visibleColumnOptions.value.length;
});

function filterSelectedColumns(mode: "only" | "exclude"): void {
  const active = activeLayout.value;
  if (!active) return;
  const selected = selectedHeaderColumnIndices();
  if (!selected.length) return;
  const selectedSet = new Set(selected);
  const visible = selectedVisibleColumnOptions.value
    .filter((column) => mode === "only" ? selectedSet.has(column.index) : !selectedSet.has(column.index))
    .map((column) => column.index);
  if (!visible.length) return;
  rememberFieldVisibility(visible);
  detachCellRange();
  sumSummary.value = undefined;
}

function canExportSqlForResult(result: QueryResult | undefined, indices: number[], blocked = false): boolean {
  const target = result?.mutationTarget;
  const reason = target?.reasonCode?.trim() ?? "";
  if (blocked || !target || !indices.length || !target.qualifiedName.trim()
      || (reason && !["FOR_UPDATE_REQUIRED", "FOR_UPDATE_UNSUPPORTED", "NO_SAFE_ROW_KEY", "NON_TRANSACTIONAL_TABLE"].includes(reason))) return false;
  const mapped = new Map((target.columns ?? []).map((column) => [column.resultIndex, column]));
  return indices.every((index) => {
    const column = mapped.get(index);
    return !!column?.name?.trim() && !!column.quotedName?.trim();
  });
}

function canExportSqlColumns(indices: number[]): boolean {
  return canExportSqlForResult(activeResult.value, indices, serverExportBlocked.value);
}

const canCopyHeaderData = computed(() => selectedOrderedColumns().length > 0 && displayRows.value.length > 0);
const serverExportBlocked = computed(() => {
  const currentExecution = execution.value;
  return !currentExecution || currentExecution.historical === true || resultEdits.hasChanges(currentExecution.editorId);
});
const exportableResultTabs = computed(() => resultTabs.value.filter((tab) =>
  tab.kind === "result"
  && !!tab.result?.columns.length
  && !tab.result.errorMessage
  && tab.execution.historical !== true
  && !resultEdits.hasChanges(tab.execution.editorId)));
const multiExportable = computed(() => exportableResultTabs.value.length >= 2);
const exportToolbarTooltip = computed(() => multiExportable.value
  ? `导出结果（共 ${exportableResultTabs.value.length} 个结果集）`
  : "导出结果");
const canExportHeader = computed(() => !serverExportBlocked.value && selectedOrderedColumns().length > 0);
const canExportHeaderSql = computed(() => canExportSqlColumns(selectedOrderedColumns().map((column) => column.index)));
const canExportToolbarSql = computed(() => exportableResultTabs.value.some((tab) =>
  canExportSqlForResult(tab.result, tab.result?.columns.map((_column, index) => index) ?? [])));
const canCopyHeaderIn = computed(() => selectionMode.value === "columns" && !!headerInPredicate());
const canMoveSelectionLeft = computed(() => canMoveSelection("left"));
const canMoveSelectionRight = computed(() => canMoveSelection("right"));

function canMoveSelection(edge: ColumnEdge): boolean {
  const active = activeLayout.value;
  if (!active) return false;
  const order = visibleColumnOptions.value.map((column) => currentIdentities.value[column.index]);
  const selected = columnLayouts.view(active.viewKey).selected;
  return moveColumnsToEdge(order, selected, edge) !== order;
}

function headerMenuCommand(command: HeaderMenuCommand): void {
  if (command === "filter-only" || command === "filter-exclude") {
    filterSelectedColumns(command === "filter-only" ? "only" : "exclude");
    return;
  }
  if (command === "export-csv" || command === "export-excel" || command === "export-sql") {
    emitVisibleExport(command.replace("export-", "") as ResultExportFormat,
      displayRows.value.map((row) => row.sourceIndex), selectedOrderedColumns().map((column) => column.index));
    return;
  }
  if (command === "export-advanced") {
    openSelectionAdvancedExport(displayRows.value.map((row) => row.sourceIndex),
      selectedOrderedColumns().map((column) => column.index));
    return;
  }
  if (command === "copy-headers-with-remarks") {
    void copySelectedColumnRemarks();
    return;
  }
  if (command === "sum") {
    applySum(headerSumResult.value);
    return;
  }
  if (command === "move-left" || command === "move-right") {
    moveSelectedColumns(command === "move-left" ? "left" : "right");
    return;
  }
  if (command === "copy-in") {
    const text = headerInPredicate();
    if (text) void copyText(text, "已复制 IN 语句");
    return;
  }
  const escape = command === "copy-data-escaped" || command === "copy-all-escaped";
  const mode: ResultCopyMode = command === "copy-headers" ? "headers"
    : command === "copy-data" || command === "copy-data-escaped" ? "data" : "headers-and-data";
  void copySelectedColumns(mode, escape);
}

function moveSelectedColumns(edge: ColumnEdge): void {
  const active = activeLayout.value;
  if (!active) return;
  const order = visibleColumnOptions.value.map((column) => currentIdentities.value[column.index]);
  columnLayouts.moveToEdge(active.layoutKey, active.viewKey, order, edge, selectedColumnIndices.value.length > 0);
}

async function copySelectedColumns(mode: ResultCopyMode, escape = false): Promise<void> {
  const columns = selectedOrderedColumns();
  if (!columns.length) return;
  const text = resultCopyText(columns.map((column) => ({ label: column.label, index: column.index })),
    displayRows.value.map((row) => row.cells), mode, settings.copySeparator, { escape });
  const label = mode === "headers" ? "已复制列名"
    : mode === "data" ? (escape ? "已复制列数据（转义）" : "已复制列数据")
      : (escape ? "已复制列名和数据（转义）" : "已复制列名和数据");
  await copyText(text, label);
}

async function copySelectedColumnRemarks(): Promise<void> {
  const columns = selectedOrderedColumns();
  if (!columns.length) return;
  const text = resultColumnRemarksText(columns.map((column) => ({
    label: column.label,
    remarks: column.remarks,
  })), settings.copySeparator);
  await copyText(text, "已复制列名和注释");
}

function copyDoubleClickedHeader(event: MouseEvent, column: ColumnOption): void {
  event.preventDefault(); event.stopPropagation();
  if (!settings.copyHeaderOnDoubleClick) return;
  void copyText(resultCopyText([{ label: column.label, index: column.index }], [], "headers", settings.copySeparator), "已复制列名");
}

function startColumnDrag(event: DragEvent, identity: string): void {
  const active = activeLayout.value;
  if (!active || resizing.value || !event.dataTransfer) { event.preventDefault(); return; }
  if (columnPointerState.value?.identity === identity && !columnPointerState.value.wasSelected) {
    event.preventDefault();
    endColumnDrag();
    return;
  }
  if (!columnPointerState.value && !columnLayouts.view(active.viewKey).selected.includes(identity)) {
    activateColumnSelection();
    columnLayouts.selectOnly(active.viewKey, identity);
  }
  const source = (event.currentTarget as HTMLElement | null)?.closest<HTMLElement>("[data-header-slot]");
  if (source) draggedHeaderSlot.value = { slot: Number(source.dataset.headerSlot), index: Number(source.dataset.gridColumn) };
  const count = columnLayouts.view(active.viewKey).selected.length;
  event.dataTransfer.effectAllowed = "move";
  event.dataTransfer.setData("text/plain", identity);
  dragPreview = document.createElement("div");
  dragPreview.className = "column-drag-preview";
  dragPreview.textContent = count > 1 ? `移动 ${count} 列` : "移动列";
  document.body.appendChild(dragPreview);
  event.dataTransfer.setDragImage(dragPreview, 12, 12);
}

function columnDropSide(header: HTMLElement, x: number): DropSide {
  const bounds = header.getBoundingClientRect();
  return x < bounds.left + bounds.width / 2 ? "before" : "after";
}

function overColumn(event: DragEvent, identity: string): void {
  if (!dragPreview || !event.dataTransfer) return;
  event.preventDefault();
  event.dataTransfer.dropEffect = "move";
  dropTarget.value = { identity, side: columnDropSide(event.currentTarget as HTMLElement, event.clientX) };
}

function stopColumnScroll(): void {
  if (columnScrollFrame !== undefined) cancelAnimationFrame(columnScrollFrame);
  columnScrollFrame = undefined;
  columnDragPoint = undefined;
}

function leaveColumnDrag(event: DragEvent): void {
  if (event.relatedTarget instanceof Node && tableHost.value?.contains(event.relatedTarget)) return;
  stopColumnScroll();
  dropTarget.value = undefined;
}

function trackColumnDrag(event: DragEvent): void {
  if (!dragPreview) return;
  const header = event.target instanceof Element && event.target.closest(".result-virtual-grid__header");
  if (!header) {
    stopColumnScroll();
    dropTarget.value = undefined;
    return;
  }
  event.preventDefault();
  if (event.dataTransfer) event.dataTransfer.dropEffect = "move";
  if (event.target instanceof Element && !event.target.closest(".result-column-header")) {
    const viewport = header.querySelector(".result-virtual-grid__header-viewport");
    const target = viewport && headerAtPoint(viewport, event.clientX, event.clientY);
    dropTarget.value = target?.dataset.columnIdentity
      ? { identity: target.dataset.columnIdentity, side: columnDropSide(target, event.clientX) } : undefined;
  }
  columnDragPoint = { x: event.clientX, y: event.clientY };
  if (columnScrollFrame === undefined) columnScrollFrame = requestAnimationFrame(scrollDraggedColumn);
}

function scrollDraggedColumn(): void {
  columnScrollFrame = undefined;
  const point = columnDragPoint;
  const scroller = tableHost.value?.querySelector<HTMLElement>(".result-virtual-grid__viewport");
  const header = tableHost.value?.querySelector(".result-virtual-grid__header-viewport");
  if (!point || !scroller || !header) return;
  const bounds = header.getBoundingClientRect();
  const direction = point.x < bounds.left + SCROLL_EDGE ? -1 : point.x > bounds.right - SCROLL_EDGE ? 1 : 0;
  if (!direction) return;
  const left = Math.max(0, Math.min(scroller.scrollWidth - scroller.clientWidth, scroller.scrollLeft + direction * 12));
  if (left === scroller.scrollLeft) return;
  virtualGrid.value?.setScrollPosition({ left, top: scroller.scrollTop });
  void nextTick(() => {
    if (columnDragPoint !== point) return;
    const target = headerAtPoint(header, point.x, point.y);
    const identity = target?.dataset.columnIdentity;
    dropTarget.value = target && identity
      ? { identity, side: columnDropSide(target, point.x) } : undefined;
  });
  columnScrollFrame = requestAnimationFrame(scrollDraggedColumn);
}

function headerAtPoint(viewport: Element, x: number, y: number): HTMLElement | undefined {
  const bounds = viewport.getBoundingClientRect();
  if (y < bounds.top || y >= bounds.bottom || !bounds.width) return;
  // Over the fixed row-number gutter, use the first exposed pixel of the data header.
  const hitX = Math.max(bounds.left + 1, Math.min(x, bounds.right - 1));
  const target = document.elementFromPoint(hitX, y)?.closest<HTMLElement>(".result-column-header");
  return target && viewport.contains(target) ? target : undefined;
}

function dropAtHeaderEdge(event: DragEvent): void {
  if (!dragPreview || !(event.target instanceof Element) || !event.target.closest(".result-virtual-grid__header")) return;
  const viewport = tableHost.value?.querySelector(".result-virtual-grid__header-viewport");
  const target = viewport && headerAtPoint(viewport, event.clientX, event.clientY);
  if (target?.dataset.columnIdentity) dropColumn(event, target.dataset.columnIdentity, target);
}

function dropColumn(event: DragEvent, identity: string, header = event.currentTarget as HTMLElement): void {
  if (!dragPreview) return;
  event.preventDefault();
  const active = activeLayout.value;
  const viewport = header instanceof Element ? header.closest(".result-virtual-grid__header-viewport") : null;
  const hit = viewport && headerAtPoint(viewport, event.clientX, event.clientY);
  if (hit?.dataset.columnIdentity) {
    header = hit;
    identity = hit.dataset.columnIdentity;
  }
  const side = columnDropSide(header, event.clientX);
  if (active) {
    const order = visibleColumnOptions.value.map((column) => currentIdentities.value[column.index]);
    columnLayouts.reorder(active.layoutKey, active.viewKey, order, identity, side, selectedColumnIndices.value.length > 0);
  }
  endColumnDrag();
}

function endColumnDrag(): void {
  draggedHeaderSlot.value = undefined;
  stopColumnScroll();
  dropTarget.value = undefined;
  columnPointerState.value = undefined;
  dragPreview?.remove();
  dragPreview = undefined;
}

function startColumnResize(event: PointerEvent, identity: string): void {
  const active = activeLayout.value;
  if (!active) return;
  event.preventDefault(); event.stopPropagation();
  const stored = columnLayouts.layout(active.layoutKey);
  resizing.value = { identity, startX: event.clientX, startWidth: stored?.widths[identity] ?? 120 };
  window.addEventListener("pointermove", resizeColumn);
  window.addEventListener("pointerup", finishColumnResize, { once: true });
}

function resizeColumn(event: PointerEvent): void {
  const active = activeLayout.value;
  const state = resizing.value;
  if (!active || !state) return;
  columnLayouts.setWidth(active.layoutKey, state.identity,
    clampColumnWidth(state.startWidth + event.clientX - state.startX));
}

function finishColumnResize(): void {
  window.removeEventListener("pointermove", resizeColumn);
  resizing.value = undefined;
}

function fitColumnWidth(event: MouseEvent, column: ColumnOption, identity: string): void {
  event.preventDefault(); event.stopPropagation();
  const active = activeLayout.value;
  const rows = activeResult.value?.rows;
  if (!active || !rows) return;
  columnLayouts.setWidth(active.layoutKey, identity,
    autoColumnWidth(column.label, rows, column.index, measureText));
}

function keyboardResizeColumn(event: KeyboardEvent, column: ColumnOption, identity: string): void {
  const active = activeLayout.value;
  if (!active) return;
  if (event.key === "Enter") {
    fitColumnWidth(event as unknown as MouseEvent, column, identity);
    return;
  }
  if (event.key !== "ArrowLeft" && event.key !== "ArrowRight") return;
  event.preventDefault(); event.stopPropagation();
  const width = columnLayouts.layout(active.layoutKey)?.widths[identity] ?? defaultColumnWidth(column.label);
  columnLayouts.setWidth(active.layoutKey, identity,
    clampColumnWidth(width + (event.key === "ArrowRight" ? 10 : -10)));
}

function measureText(text: string): number {
  if (measureContext === undefined) {
    const canvas = document.createElement("canvas");
    measureContext = canvas.getContext("2d");
  }
  if (!measureContext) return Array.from(text).length * 8;
  measureContext.font = tableHost.value ? getComputedStyle(tableHost.value).font : "12px sans-serif";
  return measureContext.measureText(text).width;
}

const showRestoreLayout = computed(() => !!activeLayout.value
  && ((selectedColumnIndices.value.length > 0
      && selectedColumnIndices.value.length < activeLayout.value.identities.length)
    || columnLayouts.dirty(activeLayout.value.layoutKey, activeLayout.value.identities, defaultWidths.value)
    || singleRecordLayoutDirty.value));
const restoreLayoutTitle = computed(() =>
  shortcutTooltip("复原列顺序、宽度、字段和单记录视图", "result.restoreLayout", settings.shortcuts));

function restoreLayout(): void {
  if (!showRestoreLayout.value) return;
  const active = activeLayout.value;
  if (active && columnLayouts.dirty(active.layoutKey, active.identities, defaultWidths.value)) {
    columnLayouts.reset(active.layoutKey, active.viewKey, active.identities, defaultWidths.value);
  }
  rememberFieldVisibility([]);
  sorts.value = { ...sorts.value, [resultKey.value]: undefined };
  filters.value = { ...filters.value, [resultKey.value]: [] };
  sumSummary.value = undefined;
  if (singleRecordView.value) singleRecordView.value.resetLayout();
  else if (singleRecordLayoutDirty.value) resetStoredSingleRecordLayout();
  singleRecordLayoutDirty.value = false;
  notify.success("已复原列布局");
}

function filterColumns(query: string): void { columnQuery.value = query; }
function optionDetail(column: ColumnOption): string {
  const values: string[] = [];
  if (column.name && column.name !== column.label) values.push(column.name);
  if (column.remarks) values.push(column.remarks);
  return values.join(" · ");
}

function cycleSort(columnIndex: number): void {
  const current = activeSort.value;
  const next: ResultSort | undefined = current?.columnIndex !== columnIndex
    ? { columnIndex, direction: "asc" }
    : current.direction === "asc" ? { columnIndex, direction: "desc" } : undefined;
  sorts.value = { ...sorts.value, [resultKey.value]: next };
  detachCellRange();
}

function applyFilter(filter: ResultFilter): void {
  const next = activeFilters.value.filter((item) => item.columnIndex !== filter.columnIndex);
  next.push(filter);
  filters.value = { ...filters.value, [resultKey.value]: next };
  detachCellRange();
  sumSummary.value = undefined;
}

function clearFilter(columnIndex: number): void {
  filters.value = { ...filters.value,
    [resultKey.value]: activeFilters.value.filter((item) => item.columnIndex !== columnIndex) };
  detachCellRange();
  sumSummary.value = undefined;
}

function reconcileViewState(): void {
  const visible = new Set(visibleColumnOptions.value.map((column) => column.index));
  const sort = activeSort.value;
  if (sort && !visible.has(sort.columnIndex)) sorts.value = { ...sorts.value, [resultKey.value]: undefined };
  const nextFilters = activeFilters.value.filter((filter) => visible.has(filter.columnIndex));
  if (nextFilters.length !== activeFilters.value.length) filters.value = { ...filters.value, [resultKey.value]: nextFilters };
}

function clearSelection(): void {
  clearCellAndRowSelection();
  clearColumnHeaderSelection();
  selectionMode.value = "cells";
  singleRecordSqlAllowed.value = true;
  singleRecordMode.value = false;
  singleRecordReturnPosition = undefined;
  singleRecordSourceIndex.value = undefined;
  singleRecordSelection.value = undefined;
}

function detachCellRange(): void {
  selectingCells.value = false;
  cellRange.value = undefined;
  cellAnchor.value = undefined;
  window.removeEventListener("pointerup", finishCellSelection);
}

function startCellSelection(event: PointerEvent, row: number, column: number): void {
  if (event.button !== 0) return;
  event.preventDefault();
  tableHost.value?.focus();
  clearColumnHeaderSelection();
  selectionMode.value = "cells";
  selectedRowSources.value = [];
  rowAnchor.value = undefined;
  const point = { row, column };
  if (event.ctrlKey || event.metaKey) {
    const selected = selectedCellAt(row, column);
    if (!selected) return;
    const key = cellSelectionKey(selected.sourceRow, selected.sourceColumn);
    selectedCells.value = selectedCellKeySet.value.has(key)
      ? selectedCells.value.filter((cell) => cellSelectionKey(cell.sourceRow, cell.sourceColumn) !== key)
      : [...selectedCells.value, selected];
    const nextFocus = selectedCells.value.some((cell) =>
      cell.sourceRow === selected.sourceRow && cell.sourceColumn === selected.sourceColumn)
      ? selected : selectedCellsInView.value.at(-1);
    focusedCell.value = nextFocus
      ? { sourceRow: nextFocus.sourceRow, sourceColumn: nextFocus.sourceColumn }
      : undefined;
    cellAnchor.value = nextFocus ? { row: nextFocus.row, column: nextFocus.column } : undefined;
    cellRange.value = undefined;
    selectingCells.value = false;
    if (selectedCells.value.length) selectStatusColumn(column);
    else {
      selectedColumnIndex.value = undefined;
      emit("selected-column", undefined);
    }
    return;
  }
  focusCellAt(point);
  if (event.shiftKey && cellAnchor.value) {
    cellRange.value = { start: cellAnchor.value, end: point };
  } else {
    cellAnchor.value = point;
    cellRange.value = { start: point, end: point };
  }
  selectedCells.value = cellsInRange(cellRange.value);
  selectingCells.value = true;
  selectStatusColumn(column);
  window.removeEventListener("pointerup", finishCellSelection);
  window.addEventListener("pointerup", finishCellSelection, { once: true });
}

function extendCellSelection(row: number, column: number): void {
  if (!selectingCells.value || !cellAnchor.value) return;
  const point = { row, column };
  cellRange.value = { start: cellAnchor.value, end: point };
  selectedCells.value = cellsInRange(cellRange.value);
  focusCellAt(point);
}

function finishCellSelection(): void {
  selectingCells.value = false;
  window.removeEventListener("pointerup", finishCellSelection);
}

function selectResultRow(event: PointerEvent, sourceIndex: number): void {
  if (event.button !== 0) return;
  event.preventDefault(); event.stopPropagation();
  tableHost.value?.focus();
  clearColumnHeaderSelection();
  selectionMode.value = "rows";
  selectedColumnIndex.value = undefined;
  emit("selected-column", undefined);
  cellRange.value = undefined; cellAnchor.value = undefined; selectedCells.value = [];
  focusedCell.value = undefined;
  const order = displayRows.value.map((row) => row.sourceIndex);
  const before = [...selectedRowSources.value];
  const rangeAnchor = event.shiftKey && rowAnchor.value !== undefined ? rowAnchor.value : sourceIndex;
  const toggle = event.ctrlKey || event.metaKey;
  rowDragBase.value = toggle ? before : [];
  rowDragMode.value = toggle ? (before.includes(sourceIndex) ? "remove" : "add") : "replace";
  rowDragAnchor.value = rangeAnchor;
  const selected = selectRows(order, before,
    rowAnchor.value, sourceIndex, event.ctrlKey || event.metaKey, event.shiftKey);
  selectedRowSources.value = selected.selected;
  rowAnchor.value = selected.anchor;
  selectingRows.value = true;
  window.removeEventListener("pointerup", finishRowSelection);
  window.addEventListener("pointerup", finishRowSelection, { once: true });
}

function extendRowSelection(sourceIndex: number): void {
  const anchor = rowDragAnchor.value;
  if (!selectingRows.value || anchor === undefined) return;
  const order = displayRows.value.map((row) => row.sourceIndex);
  const start = order.indexOf(anchor); const end = order.indexOf(sourceIndex);
  if (start < 0 || end < 0) return;
  const range = new Set(order.slice(Math.min(start, end), Math.max(start, end) + 1));
  const base = new Set(rowDragBase.value);
  if (rowDragMode.value === "add") range.forEach((value) => base.add(value));
  else if (rowDragMode.value === "remove") range.forEach((value) => base.delete(value));
  else { base.clear(); range.forEach((value) => base.add(value)); }
  selectedRowSources.value = order.filter((value) => base.has(value));
}

function finishRowSelection(): void {
  selectingRows.value = false;
  window.removeEventListener("pointerup", finishRowSelection);
}

function openCellMenu(event: MouseEvent, row: number, column: number, rowData: ViewRow): void {
  openCellMenuWithSqlPermission(event, row, column, rowData, true);
}

function openCellMenuWithSqlPermission(event: MouseEvent, row: number, column: number,
                                       rowData: ViewRow, sqlAllowed: boolean): void {
  event.preventDefault(); event.stopPropagation();
  singleRecordSqlAllowed.value = sqlAllowed;
  if (selectionMode.value === "rows" && selectedRowSources.value.includes(rowData.sourceIndex)) {
    openDataMenu(event, "rows");
    return;
  }
  clearColumnHeaderSelection();
  selectionMode.value = "cells";
  selectedRowSources.value = [];
  selectStatusColumn(column);
  const sourceColumn = visibleColumnOptions.value[column]?.index;
  const key = sourceColumn === undefined ? "" : cellSelectionKey(rowData.sourceIndex, sourceColumn);
  if (!selectedCellKeySet.value.has(key)) {
    const point = { row, column };
    cellAnchor.value = point; cellRange.value = { start: point, end: point };
    selectedCells.value = cellsInRange(cellRange.value);
  }
  focusCellAt({ row, column });
  openDataMenu(event, "cells");
}

function openRowMenu(event: MouseEvent, sourceIndex: number): void {
  event.preventDefault(); event.stopPropagation();
  singleRecordSqlAllowed.value = true;
  clearColumnHeaderSelection();
  selectionMode.value = "rows";
  selectedColumnIndex.value = undefined;
  emit("selected-column", undefined);
  cellRange.value = undefined; cellAnchor.value = undefined; selectedCells.value = [];
  focusedCell.value = undefined;
  if (!selectedRowSources.value.includes(sourceIndex)) {
    selectedRowSources.value = [sourceIndex]; rowAnchor.value = sourceIndex;
  }
  openDataMenu(event, "rows");
}

function selectedCellAt(row: number, column: number): SelectedCell | undefined {
  const viewRow = displayRows.value[row];
  const viewColumn = visibleColumnOptions.value[column];
  if (!viewRow || !viewColumn) return undefined;
  return {
    row,
    sourceRow: viewRow.sourceIndex,
    column,
    sourceColumn: viewColumn.index,
    value: viewRow.cells[viewColumn.index] ?? null
  };
}

function focusCellAt(point: CellPoint): SelectedCell | undefined {
  const cell = selectedCellAt(point.row, point.column);
  focusedCell.value = cell
    ? { sourceRow: cell.sourceRow, sourceColumn: cell.sourceColumn }
    : undefined;
  return cell;
}

function focusedCellInView(): SelectedCell | undefined {
  const focused = focusedCell.value;
  if (focused) {
    const row = displayRowPosition(focused.sourceRow);
    const column = visibleColumnOptions.value.findIndex((item) => item.index === focused.sourceColumn);
    if (row >= 0 && column >= 0) return selectedCellAt(row, column);
  }
  return selectedCellsInView.value.at(-1);
}

function cellsInRange(range: CellRange | undefined): SelectedCell[] {
  if (!range) return [];
  const normalized = normalizeRange(range);
  const result: SelectedCell[] = [];
  for (let row = normalized.start.row; row <= normalized.end.row; row++) {
    for (let column = normalized.start.column; column <= normalized.end.column; column++) {
      const cell = selectedCellAt(row, column);
      if (cell) result.push(cell);
    }
  }
  return result;
}

function selectStatusColumn(column: number): void {
  selectedColumnIndex.value = visibleColumnOptions.value[column]?.index;
  emitSelectedColumn();
}

function reconcileSelectedColumn(): void {
  const selected = selectedColumnIndex.value;
  if (selected === undefined || visibleColumnOptions.value.some((column) => column.index === selected)) return;
  const fallback = selectedCellsInView.value.at(-1)?.sourceColumn;
  selectedColumnIndex.value = fallback;
  if (fallback === undefined) emit("selected-column", undefined);
  else emitSelectedColumn();
}

function emitSelectedColumn(): void {
  const index = selectedColumnIndex.value;
  if (index === undefined) return;
  const column = columnOptions.value.find((item) => item.index === index);
  if (!column) { emit("selected-column", undefined); return; }
  emit("selected-column", {
    label: column.label, name: column.name, remarks: column.remarks, typeName: column.typeName,
    precision: column.precision, scale: column.scale,
    catalog: column.catalog, schema: column.schema, table: column.table
  });
}

function openDataMenu(event: MouseEvent, mode: "cells" | "rows"): void {
  dataMenu.value = { visible: true, mode, x: event.clientX, y: event.clientY };
}

function closeDataMenu(): void { dataMenu.value = { ...dataMenu.value, visible: false }; }

const selectedCellBounds = computed(() => {
  const cells = selectedCellsInView.value;
  if (selectionMode.value !== "cells" || !cells.length) {
    return { columns: [] as ColumnOption[], rows: [] as ViewRow[], complete: false };
  }
  const startRow = Math.min(...cells.map((cell) => cell.row));
  const endRow = Math.max(...cells.map((cell) => cell.row));
  const startColumn = Math.min(...cells.map((cell) => cell.column));
  const endColumn = Math.max(...cells.map((cell) => cell.column));
  const rows = displayRows.value.slice(startRow, endRow + 1);
  const columns = visibleColumnOptions.value.slice(startColumn, endColumn + 1);
  const selected = new Set(cells.map((cell) => cellSelectionKey(cell.sourceRow, cell.sourceColumn)));
  const complete = rows.length * columns.length === cells.length
    && rows.every((row) => columns.every((column) =>
      selected.has(cellSelectionKey(row.sourceIndex, column.index))));
  return { columns, rows, complete };
});
const selectedCellInPredicateSelection = computed(() => {
  const cells = selectedCellsInView.value;
  if (selectionMode.value !== "cells" || !cells.length) return undefined;

  const columnsByRow = new Map<number, Set<number>>();
  for (const cell of cells) {
    const columns = columnsByRow.get(cell.sourceRow) ?? new Set<number>();
    columns.add(cell.sourceColumn);
    columnsByRow.set(cell.sourceRow, columns);
  }
  const firstColumns = columnsByRow.values().next().value as Set<number> | undefined;
  if (!firstColumns?.size) return undefined;

  // A tuple IN predicate is only unambiguous when every selected row has the
  // same set of selected fields. The fields themselves may be non-contiguous.
  for (const columns of columnsByRow.values()) {
    if (columns.size !== firstColumns.size || [...firstColumns].some((column) => !columns.has(column))) {
      return undefined;
    }
  }

  const columns = visibleColumnOptions.value.filter((column) => firstColumns.has(column.index));
  const rows = displayRowsForSources(columnsByRow.keys());
  return columns.length && rows.length ? { columns, rows } : undefined;
});
const selectedRowsInDisplayOrder = computed(() => displayRowsForSources(selectedRowSources.value));
const canSnapshotSelection = computed(() => !singleRecordMode.value && (dataMenu.value.mode === "rows"
  ? selectedRowsInDisplayOrder.value.length > 0 && visibleColumnOptions.value.length > 0
  : selectedCellsInView.value.length > 0));

function openSnapshot(): void {
  if (!canSnapshotSelection.value) return;
  const rowsSelected = dataMenu.value.mode === "rows";
  const columns = rowsSelected ? visibleColumnOptions.value : selectedCellBounds.value.columns;
  const rows = rowsSelected ? selectedRowsInDisplayOrder.value : selectedCellBounds.value.rows;
  if (!columns.length || !rows.length) return;
  snapshotSource.value = createResultSnapshot(columns, rows, snapshotTableTitle(columnOptions.value),
    rowsSelected ? undefined : selectedCellKeySet.value);
  snapshotVisible.value = true;
}
const selectedRecordRow = computed<ViewRow | undefined>(() => {
  if (singleRecordMode.value && singleRecordSourceIndex.value !== undefined) {
    return displayRows.value[displayRowPosition(singleRecordSourceIndex.value)];
  }
  if (selectionMode.value === "rows") {
    return selectedRowsInDisplayOrder.value.length === 1 ? selectedRowsInDisplayOrder.value[0] : undefined;
  }
  const sourceRows = new Set(selectedCellsInView.value.map((cell) => cell.sourceRow));
  if (sourceRows.size !== 1) return undefined;
  const sourceIndex = sourceRows.values().next().value;
  return sourceIndex === undefined ? undefined : displayRows.value[displayRowPosition(sourceIndex)];
});
const selectedRecordPosition = computed(() => {
  const row = selectedRecordRow.value;
  return row ? displayRowPosition(row.sourceIndex) : -1;
});
const canViewSingleRecord = computed(() => selectedRecordRow.value !== undefined);
const singleRecordTitle = computed(() => shortcutTooltip(
  singleRecordMode.value ? "返回结果表格" : "单个记录查看",
  "result.toggleSingleRecord",
  settings.shortcuts,
));
const recordComparisonTitle = computed(() => shortcutTooltip(
  recordComparisonEnabled.value ? "关闭记录比较" : "比较记录",
  "result.toggleRecordComparison",
  settings.shortcuts,
));
const canNavigatePrevious = computed(() => singleRecordMode.value && selectedRecordPosition.value > 0);
const canNavigateNext = computed(() => singleRecordMode.value
  && selectedRecordPosition.value >= 0 && selectedRecordPosition.value < displayRows.value.length - 1);
const selectedRowCount = computed(() => selectionMode.value === "cells"
  ? new Set(selectedCellsInView.value.map((cell) => cell.sourceRow)).size
  : selectionMode.value === "rows" ? selectedRowsInDisplayOrder.value.length : 0);
const hasDataSelection = computed(() => singleRecordMode.value
  ? Boolean(singleRecordSelection.value?.hasSelection)
  : selectionMode.value === "cells"
    ? selectedCellsInView.value.length > 0
    : selectionMode.value === "rows" ? selectedRowsInDisplayOrder.value.length > 0
      : selectedOrderedColumns().length > 0 && displayRows.value.length > 0);
const copySelectionTitle = computed(() => shortcutTooltip(
  singleRecordMode.value && singleRecordSelection.value?.hasSelection ? "复制单记录选区"
    : selectionMode.value === "rows" ? "复制选中行" : selectionMode.value === "columns" ? "复制选中列" : "复制选中单元格",
  "result.copySelection",
  settings.shortcuts,
));

const selectedStatusText = computed(() => singleRecordMode.value
  ? singleRecordSelection.value?.hasSelection ? singleRecordSelection.value.statusText : ""
  : selectedRowCount.value > 0 ? `已选中 ${selectedRowCount.value} 行` : "");
watch([selectedRowCount, selectedStatusText], ([count, text]) => {
  emit("selected-row-count", count);
  emit("selected-status-text", text);
}, { immediate: true });
watch(selectedRecordRow, (row) => {
  if (!row && singleRecordMode.value) {
    const fallback = displayRows.value[0];
    if (fallback) singleRecordSourceIndex.value = fallback.sourceIndex;
    else void leaveSingleRecordView();
  }
  else if (!row) singleRecordReturnPosition = undefined;
});

function deactivateRecordView(element: Element): void {
  element.setAttribute("inert", "");
  element.setAttribute("aria-hidden", "true");
}

async function leaveSingleRecordView(): Promise<void> {
  const key = scrollKey.value;
  const position = singleRecordReturnPosition;
  const sourceIndex = singleRecordSourceIndex.value;
  const entryMode = singleRecordEntryMode.value;
  const entryColumns = [...singleRecordEntryColumns.value];
  singleRecordMode.value = false;
  singleRecordSqlAllowed.value = true;
  singleRecordReturnPosition = undefined;
  singleRecordSourceIndex.value = undefined;
  singleRecordSelection.value = undefined;
  await nextTick();
  if (key !== scrollKey.value) return;
  if (position) restoreScrollPosition(position);
  if (sourceIndex === undefined) return;
  const targetPosition = displayRowPosition(sourceIndex);
  if (targetPosition < 0) return;
  if (entryMode === "rows") {
    clearColumnHeaderSelection(); cellRange.value = undefined; cellAnchor.value = undefined;
    selectedCells.value = []; focusedCell.value = undefined; selectedRowSources.value = [sourceIndex];
    selectionMode.value = "rows"; rowAnchor.value = sourceIndex;
    return;
  }
  clearColumnHeaderSelection(); selectedRowSources.value = []; selectionMode.value = "cells";
  const nextCells = entryColumns.map((sourceColumn) => {
    const column = visibleColumnOptions.value.findIndex((item) => item.index === sourceColumn);
    return column < 0 ? undefined : selectedCellAt(targetPosition, column);
  }).filter((cell): cell is SelectedCell => !!cell);
  selectedCells.value = nextCells;
  const first = nextCells[0];
  cellRange.value = first ? { start: { row: first.row, column: first.column }, end: { row: first.row, column: first.column } } : undefined;
  cellAnchor.value = first ? { row: first.row, column: first.column } : undefined;
  focusedCell.value = first ? { sourceRow: first.sourceRow, sourceColumn: first.sourceColumn } : undefined;
}

function toggleSingleRecordView(): void {
  if (singleRecordMode.value) { void leaveSingleRecordView(); return; }
  if (!selectedRecordRow.value) return;
  recordComparisonEnabled.value = false;
  singleRecordReturnPosition = currentScrollPosition();
  singleRecordSourceIndex.value = selectedRecordRow.value.sourceIndex;
  singleRecordEntryMode.value = selectionMode.value === "rows" ? "rows" : "cells";
  singleRecordEntryColumns.value = selectionMode.value === "cells"
    ? [...new Set(selectedCellsInView.value.map((cell) => cell.sourceColumn))]
    : visibleColumnOptions.value.map((column) => column.index);
  singleRecordInitialSelection.value = {
    mode: singleRecordEntryMode.value,
    fields: singleRecordEntryMode.value === "rows"
      ? visibleColumnOptions.value.map((column) => column.index) : singleRecordEntryColumns.value
  };
  singleRecordSelection.value = undefined;
  singleRecordSqlAllowed.value = selectionMode.value === "cells";
  singleRecordMode.value = true;
}

function toggleRecordComparison(): void {
  if (recordComparisonEnabled.value) {
    recordComparisonEnabled.value = false;
    return;
  }
  if (canToggleRecordComparison.value) recordComparisonEnabled.value = true;
}

type RecordComparisonCommand = "highlight-identical" | "highlight-different" | "scope-column"
  | "scope-record" | "toggle-case-sensitive";
function recordComparisonCommand(command: RecordComparisonCommand): void {
  if (command === "highlight-identical" || command === "highlight-different") {
    emit("update-compare-highlight-mode", command === "highlight-identical" ? "identical" : "different");
    return;
  }
  if (command === "scope-column" || command === "scope-record") {
    emit("update-compare-scope", command === "scope-column" ? "column" : "record");
    return;
  }
  emit("update-compare-case-sensitive", !settings.compareCaseSensitive);
}

function navigateSingleRecord(delta: -1 | 1): void {
  const position = selectedRecordPosition.value;
  const target = displayRows.value[position + delta];
  if (!singleRecordMode.value || position < 0 || !target) return;
  singleRecordSourceIndex.value = target.sourceIndex;
}

function selectedCopyText(includeHeaders = false, escape = false): string {
  if (singleRecordMode.value) {
    const text = singleRecordView.value?.getCopyText(includeHeaders, escape);
    if (text !== undefined) return text;
  }
  if (selectionMode.value === "rows") {
    return copyGrid(visibleColumnOptions.value, selectedRowsInDisplayOrder.value, includeHeaders, settings.copySeparator, escape);
  }
  if (selectionMode.value === "columns") {
    const columns = selectedOrderedColumns();
    return copyGrid(columns, displayRows.value, includeHeaders, settings.copySeparator, escape);
  }
  const bounds = selectedCellBounds.value;
  const selected = new Set(selectedCellsInView.value.map((cell) =>
    cellSelectionKey(cell.sourceRow, cell.sourceColumn)));
  const sparseRows = bounds.rows.map((row) => ({
    sourceIndex: row.sourceIndex,
    cells: row.cells.map((value, sourceColumn) =>
      selected.has(cellSelectionKey(row.sourceIndex, sourceColumn)) ? value : "")
  }));
  return copyGrid(bounds.columns, sparseRows, includeHeaders, settings.copySeparator, escape);
}

async function copyCurrentSelection(includeHeaders = false, escape = false): Promise<void> {
  if (!hasDataSelection.value) return;
  const label = includeHeaders
    ? (escape ? "已复制列名和数据（转义）" : "已复制列名和数据")
    : (escape ? "已复制数据（转义）" : "已复制数据");
  if (singleRecordMode.value) { await copyText(selectedCopyText(includeHeaders, escape), label); return; }
  try {
    const full = await writeGridClipboard(selectedCopyText(includeHeaders, escape), gridClipboardHtml(copyGridData(includeHeaders)));
    if (full) notify.success(label);
    else notify.toastWarning("仅复制文本，NULL 类型信息未保留");
  } catch (error) { notify.toastError(error instanceof Error ? error.message : "复制失败"); }
}

function inPredicate(): string | undefined {
  const selection = selectedCellInPredicateSelection.value;
  if (!selection) return undefined;
  return copyInPredicate(selection.columns.map((column) => ({ index: column.index,
    label: column.label, jdbcType: column.jdbcType ?? 12 })), selection.rows,
    activeResult.value?.dialectId);
}

function headerInPredicate(): string | undefined {
  const columns = selectedOrderedColumns();
  return copyInPredicate(columns.map((column) => ({ index: column.index,
    label: column.label, jdbcType: column.jdbcType ?? 12 })), displayRows.value,
    activeResult.value?.dialectId);
}

function rowSql(mode: "insert" | "update" | "delete"): string | undefined {
  return copyRowSql(mode, activeResult.value?.mutationTarget,
    visibleColumnOptions.value.map((column) => column.index), selectedRowsInDisplayOrder.value,
    activeResult.value?.dialectId);
}

const selectedCellSqlRows = computed<SelectedRowColumns[]>(() => {
  if (singleRecordMode.value) {
    const row = selectedRecordRow.value;
    const cells = selectedSingleRecordCells.value;
    return row && cells.length ? [{ row, columnIndices: [...new Set(cells.map((cell) => cell.sourceColumn))] }] : [];
  }
  if (selectionMode.value !== "cells" || !selectedCellsInView.value.length) return [];
  const columnsByRow = new Map<number, Set<number>>();
  for (const cell of selectedCellsInView.value) {
    const columns = columnsByRow.get(cell.sourceRow) ?? new Set<number>();
    columns.add(cell.sourceColumn);
    columnsByRow.set(cell.sourceRow, columns);
  }
  return displayRowsForSources(columnsByRow.keys()).map((row) => ({
    row, columnIndices: [...(columnsByRow.get(row.sourceIndex) ?? [])]
  }));
});

function cellSql(mode: "update" | "delete"): string | undefined {
  return copyCellSql(mode, activeResult.value?.mutationTarget, selectedCellSqlRows.value,
    activeResult.value?.dialectId);
}

function equalityColumns(): ResultSqlColumn[] {
  return visibleColumnOptions.value.map((column) => ({ index: column.index, name: column.name, label: column.label,
    jdbcType: column.jdbcType ?? 12 }));
}

function equalsSql(): string | undefined {
  return copyEqualsSql(equalityColumns(), selectedCellSqlRows.value, activeResult.value?.dialectId);
}

function selectSql(): string | undefined {
  return copySelectSql(activeResult.value?.mutationTarget, selectedCellSqlRows.value,
    activeResult.value?.dialectId, visibleColumnOptions.value.map((column) => column.index));
}

const selectedSingleRecordCells = computed<SelectedCell[]>(() => {
  const state = singleRecordSelection.value;
  const row = selectedRecordRow.value;
  if (!singleRecordMode.value || !state?.sourceCells.length || !row) return [];
  return state.sourceCells.map((cell) => ({
    row: singleRecordRowPosition(), sourceRow: row.sourceIndex,
    column: visibleColumnOptions.value.findIndex((column) => column.index === cell.sourceColumn),
    sourceColumn: cell.sourceColumn, value: cell.value
  })).filter((cell) => cell.column >= 0);
});

function singleRecordInPredicate(): string | undefined {
  const sourceCells = selectedSingleRecordCells.value;
  const row = selectedRecordRow.value;
  if (!row || !sourceCells.length) return undefined;
  const selected = new Set(sourceCells.map((cell) => cell.sourceColumn));
  const columns = visibleColumnOptions.value.filter((column) => selected.has(column.index))
    .map((column) => ({ index: column.index, label: column.label, jdbcType: column.jdbcType ?? 12 }));
  return copyInPredicate(columns, [row], activeResult.value?.dialectId);
}

function singleRecordCellSql(mode: "update" | "delete"): string | undefined {
  const row = selectedRecordRow.value;
  const cells = selectedSingleRecordCells.value;
  if (!row || !cells.length) return undefined;
  return copyCellSql(mode, activeResult.value?.mutationTarget, [{ row,
    columnIndices: [...new Set(cells.map((cell) => cell.sourceColumn))] }], activeResult.value?.dialectId);
}

const canCopyIn = computed(() => singleRecordMode.value
  ? Boolean(singleRecordSelection.value?.sqlAllowed && singleRecordInPredicate())
  : singleRecordSqlAllowed.value && selectionMode.value === "cells" && !!inPredicate());
const canCopySelect = computed(() => singleRecordMode.value
  ? Boolean(singleRecordSelection.value?.sqlAllowed && selectSql())
  : singleRecordSqlAllowed.value && selectionMode.value === "cells" && !!selectSql());
const canCopyEquals = computed(() => singleRecordMode.value
  ? Boolean(singleRecordSelection.value?.sqlAllowed && equalsSql())
  : singleRecordSqlAllowed.value && selectionMode.value === "cells" && !!equalsSql());
const canCopyInsert = computed(() => !singleRecordMode.value && singleRecordSqlAllowed.value
  && selectionMode.value === "rows" && !!rowSql("insert"));
const canCopyUpdate = computed(() => singleRecordMode.value
  ? Boolean(singleRecordSelection.value?.sqlAllowed && singleRecordCellSql("update"))
  : singleRecordSqlAllowed.value && (selectionMode.value === "rows"
    ? !!rowSql("update") : selectionMode.value === "cells" && !!cellSql("update")));
const canCopyDelete = computed(() => singleRecordMode.value
  ? Boolean(singleRecordSelection.value?.sqlAllowed && singleRecordCellSql("delete"))
  : singleRecordSqlAllowed.value && (selectionMode.value === "rows"
    ? !!rowSql("delete") : selectionMode.value === "cells" && !!cellSql("delete")));
const compareValues = computed(() => ({
  left: (singleRecordMode.value ? selectedSingleRecordCells.value : selectedCellsInView.value)[0]?.value ?? null,
  right: (singleRecordMode.value ? selectedSingleRecordCells.value : selectedCellsInView.value)[1]?.value ?? null
}));
const canCompareCells = computed(() =>
  (singleRecordMode.value ? singleRecordSelection.value?.mode === "cells" : selectionMode.value === "cells")
  && (singleRecordMode.value ? selectedSingleRecordCells.value.length : selectedCellsInView.value.length) === 2);
const cellSumResult = computed(() =>
  sumDecimalValues((singleRecordMode.value ? selectedSingleRecordCells.value : selectedCellsInView.value).map((cell) => cell.value)));
const canSumCells = computed(() => (singleRecordMode.value ? singleRecordSelection.value?.mode === "cells" : selectionMode.value === "cells")
  && (singleRecordMode.value ? selectedSingleRecordCells.value.length : selectedCellsInView.value.length) >= 2
  && cellSumResult.value.valid && cellSumResult.value.count > 0);
const canSetSelectedCellNull = computed(() => resultEditUnlocked.value
  && (singleRecordMode.value ? selectedSingleRecordCells.value.length : selectedCellsInView.value.length) > 0
  && (singleRecordMode.value ? selectedSingleRecordCells.value : selectedCellsInView.value)
    .every((cell) => isCellEditable(cell.sourceRow, cell.sourceColumn)));
const headerSumResult = computed(() => sumDecimalValues(selectedOrderedColumns().flatMap((column) =>
  displayRows.value.map((row) => row.cells[column.index] ?? null))));
const canSumHeaderData = computed(() => selectedOrderedColumns().length > 0
  && headerSumResult.value.valid && headerSumResult.value.count > 0);
const exportDataRows = computed(() => {
  if (singleRecordMode.value) return [] as number[];
  if (selectionMode.value === "rows") return selectedRowsInDisplayOrder.value.map((row) => row.sourceIndex);
  if (selectionMode.value !== "cells" || !selectedCellBounds.value.complete) return [] as number[];
  return selectedCellBounds.value.rows.map((row) => row.sourceIndex);
});
const exportDataColumns = computed(() => {
  if (singleRecordMode.value) return [] as number[];
  if (selectionMode.value === "rows") return visibleColumnOptions.value.map((column) => column.index);
  if (selectionMode.value !== "cells" || !selectedCellBounds.value.complete) return [] as number[];
  return selectedCellBounds.value.columns.map((column) => column.index);
});
const canExportDataSelection = computed(() => !serverExportBlocked.value
  && exportDataRows.value.length > 0 && exportDataColumns.value.length > 0);
const canExportDataSelectionSql = computed(() => canExportDataSelection.value
  && canExportSqlColumns(exportDataColumns.value));

function dataMenuCommand(command: DataMenuCommand): void {
  if (command === "snapshot") { openSnapshot(); return; }
  if (command === "paste" || command === "paste-delimited") { void pasteFromMenu(command === "paste-delimited"); return; }
  if (command === "export-csv" || command === "export-excel" || command === "export-sql") {
    emitVisibleExport(command.replace("export-", "") as ResultExportFormat,
      exportDataRows.value, exportDataColumns.value);
    return;
  }
  if (command === "export-advanced") {
    openSelectionAdvancedExport(exportDataRows.value, exportDataColumns.value);
    return;
  }
  if (command === "clone") {
    void cloneSelectedResultRows();
    return;
  }
  if (command === "set-null") {
    setSelectedCellsNull();
    return;
  }
  if (command === "compare") {
    if (canCompareCells.value) compareDialog.value = true;
    return;
  }
  if (command === "sum") {
    applySum(cellSumResult.value);
    return;
  }
  if (command === "copy-data") { void copyCurrentSelection(false, false); return; }
  if (command === "copy-data-escaped") { void copyCurrentSelection(false, true); return; }
  if (command === "copy-all") { void copyCurrentSelection(true, false); return; }
  if (command === "copy-all-escaped") { void copyCurrentSelection(true, true); return; }
  if (command === "copy-select") {
    const text = selectSql();
    if (text) void copyText(text, "已复制 SELECT 语句");
    return;
  }
  if (command === "copy-equals") {
    const text = equalsSql();
    if (text) void copyText(text, "已复制 = 语句");
    return;
  }
  if (command === "copy-in") {
    const text = singleRecordMode.value ? singleRecordInPredicate() : inPredicate();
    if (text) void copyText(text, "已复制 IN 语句"); return;
  }
  const mode = command.replace("copy-", "") as "insert" | "update" | "delete";
  const text = singleRecordMode.value
    ? mode === "insert" ? undefined : singleRecordCellSql(mode)
    : mode === "insert" ? rowSql(mode) : selectionMode.value === "cells" ? cellSql(mode) : rowSql(mode);
  if (text) void copyText(text, `已复制 ${mode.toUpperCase()} 语句`);
}

function applySum(result: DecimalSumResult): void {
  if (!result.valid) {
    notify.toastWarning(`无法求和：包含非数字值${result.invalidValue ? `“${result.invalidValue}”` : ""}`);
    return;
  }
  if (!result.count) {
    notify.toastWarning("没有可求和的数字");
    return;
  }
  sumSummary.value = { total: result.total, count: result.count };
}

function openCellValue(_row: number, column: number, rowData: ViewRow): void {
  const sourceColumn = visibleColumnOptions.value[column]?.index;
  if (sourceColumn === undefined) return;
  valueDialog.value = { visible: true, value: rowData.cells[sourceColumn] ?? null };
}

function handleCellDoubleClick(row: number, column: number, rowData: ViewRow): void {
  const sourceColumn = visibleColumnOptions.value[column]?.index;
  if (sourceColumn === undefined) return;
  if (resultEditUnlocked.value) {
    startEditCell(rowData.sourceIndex, sourceColumn);
    return;
  }
  openCellValue(row, column, rowData);
}

function handleSingleRecordDoubleClick(fieldIndex: number): void {
  if (resultEditUnlocked.value) {
    if (singleRecordSourceIndex.value !== undefined) startEditCell(singleRecordSourceIndex.value, fieldIndex);
    return;
  }
  valueDialog.value = { visible: true, value: activeResult.value?.rows[singleRecordSourceIndex.value ?? -1]?.[fieldIndex] ?? null };
}

function singleRecordRowPosition(): number {
  const row = selectedRecordRow.value;
  return row ? displayRowPosition(row.sourceIndex) : -1;
}

function singleRecordColumnPosition(fieldIndex: number): number {
  return visibleColumnOptions.value.findIndex((column) => column.index === fieldIndex);
}

function handleSingleRecordSelectionChange(state: SingleRecordSelectionState): void {
  singleRecordSelection.value = state;
  singleRecordSqlAllowed.value = state.sqlAllowed;
}

function handleSingleRecordContextmenu(event: MouseEvent, fieldIndex: number, _columnIndex: number,
                                       isValueCell: boolean): void {
  if (!isValueCell) singleRecordSqlAllowed.value = false;
  event.preventDefault(); event.stopPropagation(); openDataMenu(event, "cells");
}

function handleSingleRecordRowContextmenu(event: MouseEvent, _fieldIndex: number): void {
  event.preventDefault(); event.stopPropagation(); singleRecordSqlAllowed.value = false;
  openDataMenu(event, "rows");
}

function resultRowId(rowIndex: number): string {
  const result = activeResult.value;
  return result?.rowIds?.[rowIndex] ?? `${execution.value?.executionId ?? "result"}:${result?.resultIndex ?? 0}:${rowIndex}`;
}

function mutationValueText(value: { kind: string; value?: string }): string {
  if (value.kind === "null") return "NULL";
  if (value.kind === "default") return "DEFAULT";
  if (value.kind === "largeValueToken") return "<大字段草稿>";
  return value.value ?? "";
}

function currentDraftMutation(rowIndex: number, columnIndex: number): ResultMutationValue | undefined {
  const current = activeEditSession.value;
  const canonical = canonicalColumnIndex(activeResult.value?.mutationTarget, columnIndex);
  const rowId = resultRowId(rowIndex);
  const inserted = current?.inserts.find((item) => item.rowId === rowId && item.status === "draft");
  const insertedValue = inserted?.values.find((item) => item.columnIndex === canonical)?.value;
  if (inserted) return insertedValue ? { ...insertedValue } : { kind: "default" };
  const cell = current?.cells.find((item) => (item.rowId ? item.rowId === rowId : item.rowIndex === rowIndex)
    && item.columnIndex === canonical);
  if (!cell) return undefined;
  if (cell.draftMutation) return { ...cell.draftMutation };
  if (cell.draftValue !== cell.confirmedValue) {
    return cell.draftValue === null ? { kind: "null" } : { kind: "text", value: cell.draftValue };
  }
  return undefined;
}

async function cleanupPreparedCloneValues(editorId: string, executionId: string, resultIndex: number,
                                          values: Array<{ columnIndex: number; token: string }>): Promise<void> {
  await Promise.allSettled(values.map((value) => rpc.deleteResultLargeValueDraft(
    editorId, executionId, resultIndex, value.columnIndex, value.token)));
}

async function cloneSelectedResultRows(): Promise<void> {
  const currentExecution = execution.value;
  const result = activeResult.value;
  const target = result?.mutationTarget;
  if (!currentExecution || !result || !target || !canCloneSelectedRows.value || cloneBusy.value) return;
  const selected = selectedRowsInDisplayOrder.value.map((row) => ({
    sourceIndex: row.sourceIndex, cells: [...row.cells]
  }));
  const editableColumns = uniqueMutationColumns(target, (column) => !column.generated && column.editable !== false);
  const seeds = selected.map((row) => ({
    rowId: `draft:${crypto.randomUUID()}`,
    sourceIndex: row.sourceIndex,
    row: Array.from({ length: result.columns.length }, () => null as string | null),
    values: [] as Array<{ columnIndex: number; value: ResultMutationValue }>
  }));
  const largeSources: Array<{ cloneId: string; columnIndex: number;
    source: { kind: "row"; rowId: string } | { kind: "draft"; token: string } }> = [];

  for (let seedIndex = 0; seedIndex < seeds.length; seedIndex++) {
    const seed = seeds[seedIndex];
    const source = selected[seedIndex];
    for (const column of editableColumns) {
      const columnIndex = column.resultIndex;
      const mutation = currentDraftMutation(source.sourceIndex, columnIndex);
      const large = column.typeFamily === "raw" || column.typeFamily === "clob" || column.typeFamily === "blob";
      if (large && !mutation && source.cells[columnIndex] !== null) {
        largeSources.push({ cloneId: seed.rowId, columnIndex,
          source: { kind: "row", rowId: resultRowId(source.sourceIndex) } });
        for (const sibling of siblingColumnIndices(target, columnIndex)) {
          seed.row[sibling] = source.cells[columnIndex] ?? null;
        }
        continue;
      }
      if (large && mutation?.kind === "largeValueToken") {
        largeSources.push({ cloneId: seed.rowId, columnIndex,
          source: { kind: "draft", token: mutation.value } });
        for (const sibling of siblingColumnIndices(target, columnIndex)) {
          seed.row[sibling] = source.cells[columnIndex] ?? null;
        }
        continue;
      }
      const value = mutation ?? (source.cells[columnIndex] === null
        ? { kind: "null" } as const
        : { kind: "text", value: source.cells[columnIndex] as string } as const);
      seed.values.push({ columnIndex, value: { ...value } });
      for (const sibling of siblingColumnIndices(target, columnIndex)) {
        seed.row[sibling] = value.kind === "text" ? value.value : null;
      }
    }
  }

  cloneBusy.value = true;
  let prepared: Array<{ cloneId: string; columnIndex: number; token: string; size: number;
    typeFamily: string }> = [];
  try {
    if (largeSources.length) {
      prepared = (await rpc.cloneResultLargeValues(currentExecution.editorId, currentExecution.executionId,
        result.resultIndex, largeSources)).values;
    }
    const preparedByCell = new Map(prepared.map((item) => [`${item.cloneId}:${item.columnIndex}`, item]));
    for (const source of largeSources) {
      const value = preparedByCell.get(`${source.cloneId}:${source.columnIndex}`);
      if (!value) throw new Error("服务端未返回完整的大字段克隆结果");
      const seed = seeds.find((item) => item.rowId === source.cloneId);
      seed?.values.push({ columnIndex: source.columnIndex,
        value: { kind: "largeValueToken", value: value.token } });
    }
    if (execution.value?.executionId !== currentExecution.executionId
        || activeResult.value?.resultIndex !== result.resultIndex || !resultEditUnlocked.value) {
      throw new Error("结果编辑状态已经变化，请重新选择需要克隆的行");
    }
    const firstRowIndex = activeResult.value.rows.length;
    const editableIndices = editableColumns.map((column) => column.resultIndex);
    for (let index = 0; index < seeds.length; index++) {
      const seed = seeds[index];
      seed.values.sort((left, right) => left.columnIndex - right.columnIndex);
      const rowIndex = firstRowIndex + index;
      resultEdits.addInsert(currentExecution.editorId, currentExecution.executionId, result.resultIndex,
        seed.rowId, rowIndex, editableIndices, { origin: "clone", values: seed.values });
      queries.appendDraftRow(currentExecution.editorId, result.resultIndex, seed.rowId, seed.row, currentExecution.executionId);
    }
    selectedRowSources.value = seeds.map((_, index) => firstRowIndex + index);
    selectionMode.value = "rows";
    rowAnchor.value = selectedRowSources.value[0];
    notify.success(`已克隆 ${seeds.length} 行`);
  } catch (error) {
    await cleanupPreparedCloneValues(currentExecution.editorId, currentExecution.executionId, result.resultIndex, prepared);
    notify.toastError(error instanceof Error ? error.message : String(error));
  } finally {
    cloneBusy.value = false;
  }
}

function addResultRow(): void {
  const currentExecution = execution.value;
  const result = activeResult.value;
  const target = result?.mutationTarget;
  if (!currentExecution || !result || !resultEditUnlocked.value || !target?.insertSupported) return;
  const rowId = `draft:${crypto.randomUUID()}`;
  const rowIndex = result.rows.length;
  const editable = uniqueMutationColumns(target, (column) => !column.generated && (column.editable !== false || Boolean(column.autoIncrement)))
    .map((column) => column.resultIndex);
  resultEdits.addInsert(currentExecution.editorId, currentExecution.executionId, result.resultIndex, rowId, rowIndex, editable);
  queries.appendDraftRow(currentExecution.editorId, result.resultIndex, rowId,
    Array.from({ length: result.columns.length }, () => null), currentExecution.executionId);
  selectedRowSources.value = [rowIndex];
  selectionMode.value = "rows";
  if (editable.length) nextTick(() => startEditCell(rowIndex, editable[0]));
}

function deleteSelectedResultRows(): void {
  const currentExecution = execution.value;
  const result = activeResult.value;
  if (!currentExecution || !result || !canDeleteSelectedRows.value) return;
  const selected = [...selectedRowSources.value].sort((left, right) => right - left);
  for (const rowIndex of selected) {
    const rowId = resultRowId(rowIndex);
    const action = resultEdits.markDelete(currentExecution.editorId, currentExecution.executionId, result.resultIndex,
      rowId, rowIndex, result.rows[rowIndex] ?? []);
    if (action === "cancelled-insert") {
      queries.removeRowById(currentExecution.editorId, result.resultIndex, rowId, currentExecution.executionId);
    }
  }
  clearSelection();
}

function undoResultDraft(): void {
  const currentExecution = execution.value;
  const result = activeResult.value;
  if (!currentExecution || !result) return;
  const undone = resultEdits.undo(currentExecution.editorId, currentExecution.executionId, result.resultIndex);
  if (!undone) return;
  if (undone.kind === "batch") queries.undoLocalPaste(currentExecution.editorId, result.resultIndex,
    undone, currentExecution.executionId);
  if (undone.kind === "cell") queries.updateCells(currentExecution.editorId, result.resultIndex, [{
    rowIndex: undone.rowIndex, columnIndex: undone.columnIndex, value: undone.value
  }], currentExecution.executionId);
  if (undone.kind === "cell" && undone.largeValueToken) void rpc.deleteResultLargeValueDraft(
    currentExecution.editorId, currentExecution.executionId, result.resultIndex, undone.columnIndex, undone.largeValueToken);
  else if (undone.kind === "insert") {
    queries.removeRowById(currentExecution.editorId, result.resultIndex, undone.rowId, currentExecution.executionId);
    for (const value of undone.largeValues) void rpc.deleteResultLargeValueDraft(
      currentExecution.editorId, currentExecution.executionId, result.resultIndex, value.columnIndex, value.token);
  }
}

async function openChangesDialog(): Promise<void> {
  const currentExecution = execution.value;
  const result = activeResult.value;
  const current = activeEditSession.value;
  if (!currentExecution || !result || !current) return;
  changesDialogVisible.value = true;
  previewError.value = "";
  const operations = resultEdits.operations(current);
  if (!operations.length) { changePreviews.value = []; return; }
  try {
    const response = await rpc.request<{ previews: Array<{ operationId: string; sql: string; binds: string[] }> }>(
      "query.previewChanges", { editorId: currentExecution.editorId, executionId: currentExecution.executionId,
        resultIndex: result.resultIndex,
        operations: operations.map(({ sequence: _sequence, ...operation }) => operation) });
    changePreviews.value = response.previews;
  } catch (error) {
    previewError.value = error instanceof Error ? error.message : String(error);
  }
}

function copyGridData(includeHeaders: boolean): GridClipboard {
  const bounds = selectedCellBounds.value;
  const columns = selectionMode.value === "rows" ? visibleColumnOptions.value
    : selectionMode.value === "columns" ? selectedOrderedColumns() : bounds.columns;
  const rows = selectionMode.value === "rows" ? selectedRowsInDisplayOrder.value
    : selectionMode.value === "columns" ? displayRows.value : bounds.rows;
  return { version: 1, rectangular: selectionMode.value !== "cells" || bounds.complete,
    headers: includeHeaders ? columns.map(column => column.label) : undefined,
    rows: rows.map(row => columns.filter(column => selectionMode.value !== "cells" || bounds.complete
      || selectedCellKeySet.value.has(cellSelectionKey(row.sourceIndex, column.index)))
      .map(column => row.cells[column.index] ?? null)) };
}
function nativeTextTarget(target: EventTarget | null): boolean {
  return target instanceof Element && !!target.closest("input, textarea, select, [contenteditable='true']");
}
function tableCopy(event: ClipboardEvent): void {
  if (singleRecordMode.value || nativeTextTarget(event.target) || !hasDataSelection.value || !event.clipboardData) return;
  event.preventDefault();
  event.clipboardData.setData("text/plain", selectedCopyText(false, false));
  event.clipboardData.setData("text/html", gridClipboardHtml(copyGridData(false)));
}
const pasteDialog = ref<{ id: number; text: string; data?: GridClipboard; delimiter: string;
  key: string; context: PasteContext; signature: string }>();
const pastePreview = ref<PastePlan>();
const pasteError = ref("");
const pasteAnchor = ref<PasteAnchorRect>({ left: 0, top: 0, right: 0, bottom: 0 });
let pasteAnchorObserver: ResizeObserver | undefined;
const pasteSourceRows = ref(0); const pasteSourceColumns = ref(0);
let pasteRequest = 0; let nextPasteDelimited = false;
const pasteSignature = computed(() => JSON.stringify({ key: resultKey.value, mode: selectionMode.value,
  single: singleRecordMode.value, unlocked: resultEditUnlocked.value, executing: props.executing,
  cells: selectedCellsInView.value.map(cell => [cell.sourceRow, cell.sourceColumn, cell.row, cell.column]),
  columns: visibleColumnOptions.value.map(column => column.index) }));
watch([pasteSignature, displayRows], () => { if (pasteDialog.value) closePaste(false); nextPasteDelimited = false; pasteRequest++; });
watch(() => resultEdits.historyTruncated, () => notify.info("撤销历史已达上限，最旧的操作已移除"));
function pasteContext(): PasteContext {
  if (singleRecordMode.value || !resultEditUnlocked.value || selectionMode.value !== "cells") throw new Error("请选择目标单元格");
  return { rows: displayRows.value.map(row => ({ ...row, rowId: resultRowId(row.sourceIndex) })),
    columns: visibleColumnOptions.value, selected: selectedCellsInView.value.map(cell => ({ row: cell.row, column: cell.column })),
    editable: isCellEditable, metadata: activeResult.value?.mutationTarget?.columns ?? [],
    emptyStringIsNull: activeResult.value?.mutationTarget?.emptyStringIsNull,
    insertSupported: activeResult.value?.mutationTarget?.insertSupported,
    sourceRowCount: activeResult.value?.rows.length, columnCount: activeResult.value?.columns.length,
    maxLobBytes: settings.maxResultLobBytes };
}
function clearPastePreview(): void { pastePreview.value = undefined; pasteError.value = ""; }
function closePaste(restoreFocus = false): void {
  pasteDialog.value = undefined; clearPastePreview();
  if (restoreFocus) tableHost.value?.focus({ preventScroll: true });
}
function updatePasteAnchor(): void {
  const pending = pasteDialog.value; if (!pending) return;
  const row = Math.min(...pending.context.selected.map(cell => cell.row));
  const column = Math.min(...pending.context.selected.map(cell => cell.column));
  const anchor = tableHost.value?.querySelector<HTMLElement>(`[data-grid-kind="cell"][data-grid-row="${row}"][data-grid-column="${column}"]`);
  const rect = anchor?.getBoundingClientRect();
  const viewport = tableHost.value?.querySelector(".result-virtual-grid__viewport")?.getBoundingClientRect();
  if (!rect || !viewport || rect.bottom <= viewport.top || rect.top >= viewport.bottom
      || rect.right <= viewport.left || rect.left >= viewport.right) { closePaste(false); return; }
  pasteAnchor.value = { left: rect.left, top: rect.top, right: rect.right, bottom: rect.bottom };
}
function getPasteMatrix(options: PasteOptions): (string | null)[][] {
  const pending = pasteDialog.value!;
  if (options.mode === "raw") return [[pending.text]];
  if (pending.data) {
    if (!pending.data.rectangular) throw new Error("请重新复制连续矩形区域");
    return options.skipHeader || !pending.data.headers ? pending.data.rows : [pending.data.headers, ...pending.data.rows];
  }
  const rows = parsePasteText(pending.text, options.delimiter);
  return options.skipHeader ? rows.slice(1) : rows;
}
function preparePaste(options: PasteOptions): PastePlan {
  const pending = pasteDialog.value!;
  if (pending.key !== resultKey.value || pending.signature !== pasteSignature.value) throw new Error("目标选区已变化，请重新粘贴");
  const matrix = getPasteMatrix(options);
  pasteSourceRows.value = matrix.length; pasteSourceColumns.value = matrix[0]?.length ?? 0;
  const plan = planPaste(matrix, pending.context);
  const result = activeResult.value;
  for (const cell of plan.cells) if (!cell.inserted && (resultRowId(cell.rowIndex) !== cell.rowId
      || (result?.rows[cell.rowIndex]?.[cell.columnIndex] ?? null) !== cell.previous))
    throw new Error("目标数据已变化，请重新粘贴");
  return plan;
}
function previewPaste(options: PasteOptions): void {
  try { pastePreview.value = preparePaste(options); pasteError.value = ""; }
  catch (error) { pastePreview.value = undefined; pasteError.value = (error as Error).message; }
}
function pasteDraftChange(cell: PasteCell) {
  return { ...cell, currentValue: cell.previous, mutation: cell.clob
    ? (cell.value === null ? { kind: "null" as const } : { kind: "text" as const, value: cell.value }) : undefined };
}
function applyPasteCells(plan: PastePlan): void {
  const current = execution.value!; const result = activeResult.value!;
  closePaste(false);
  const changed = plan.cells.filter(cell => cell.inserted || resultEdits.wouldStage(
    current.editorId, current.executionId, result.resultIndex, pasteDraftChange(cell)));
  resultEdits.stageBatch(current.editorId, current.executionId, result.resultIndex,
    changed.map(pasteDraftChange), plan.inserts);
  queries.applyLocalPaste(current.editorId, result.resultIndex, changed, plan.inserts, current.executionId);
  // Parent props publish the immutable result on the next render, including newly appended row identities.
  const key = resultKey.value;
  void nextTick(() => {
    if (resultKey.value !== key) return;
    const positions = new Map(displayRows.value.map((row, index) => [resultRowId(row.sourceIndex), index]));
    selectedCells.value = plan.cells.flatMap(cell => {
      const row = positions.get(cell.rowId);
      const column = visibleColumnOptions.value[cell.displayColumn]
        ? cell.displayColumn
        : visibleColumnOptions.value.findIndex(item => item.index === cell.columnIndex);
      return row === undefined || column < 0 ? [] : [{ row, column, sourceRow: cell.rowIndex,
        sourceColumn: visibleColumnOptions.value[column].index, value: cell.value }];
    });
    cellRange.value = undefined;
    const first = selectedCells.value[0];
    if (first) { cellAnchor.value = { row: first.row, column: first.column }; focusCellAt(cellAnchor.value); }
    tableHost.value?.focus({ preventScroll: true });
  });
  notify.success(`已粘贴 ${changed.length} 个单元格${plan.inserts.length ? `，新增 ${plan.inserts.length} 行` : ""}，尚未应用`);
}
function confirmPaste(options: PasteOptions): void {
  try { applyPasteCells(preparePaste(options)); }
  catch (error) { pasteError.value = (error as Error).message; }
}
async function receivePaste(text: string, html: string, forceDelimited = false): Promise<void> {
  const request = ++pasteRequest;
  closePaste(false); checkClipboardSize(text, html);
  const context = pasteContext(); if (!context.selected.length) throw new Error("请选择目标单元格");
  const data = readGridClipboard(html);
  if (data && !data.rectangular) throw new Error("请重新复制连续矩形区域");
  const tab = hasTabDelimiter(text);
  const multiColumn = new Set(context.selected.map(cell => cell.column)).size > 1;
  if (!forceDelimited && (data || tab || !multiColumn)) {
    const matrix = data?.rows ?? (!tab && !/[\r\n]/.test(text) ? [[text]] : parsePasteText(text, tab ? "\t" : null));
    applyPasteCells(planPaste(matrix, context)); return;
  }
  const signature = pasteSignature.value;
  scrollCellIntoView({ row: Math.min(...context.selected.map(cell => cell.row)), column: Math.min(...context.selected.map(cell => cell.column)) });
  await nextTick();
  if (request !== pasteRequest || signature !== pasteSignature.value) return;
  pasteDialog.value = { id: request, text, data, delimiter: tab || data ? "\t" : "", key: resultKey.value, context, signature };
  updatePasteAnchor();
}
function tablePaste(event: ClipboardEvent): void {
  if (singleRecordMode.value || !resultEditUnlocked.value || nativeTextTarget(event.target) || !event.clipboardData) return;
  event.preventDefault();
  const force = nextPasteDelimited; nextPasteDelimited = false;
  void receivePaste(event.clipboardData.getData("text/plain"), event.clipboardData.getData("text/html"), force)
    .catch(error => notify.toastWarning(error.message));
}
async function pasteFromMenu(delimited: boolean): Promise<void> {
  const request = ++pasteRequest;
  const signature = pasteSignature.value;
  try {
    const content = await readClipboardContent();
    if (signature !== pasteSignature.value || request !== pasteRequest) return;
    await receivePaste(content.text, content.html, delimited);
  } catch (error) {
    if (error instanceof DOMException || error instanceof TypeError) {
      nextPasteDelimited = delimited; tableHost.value?.focus({ preventScroll: true });
      notify.info("无法读取剪贴板，请在表格按 Ctrl/Cmd+V");
    } else notify.toastWarning((error as Error).message);
  }
}
watch(() => pasteDialog.value?.id, () => {
  pasteAnchorObserver?.disconnect();
  pasteAnchorObserver = undefined;
  if (!pasteDialog.value || !tableHost.value) return;
  pasteAnchorObserver = new ResizeObserver(updatePasteAnchor);
  pasteAnchorObserver.observe(tableHost.value);
}, { flush: "post" });
window.addEventListener("resize", updatePasteAnchor);

function startEditCell(rowIndex: number, columnIndex: number): void {
  const result = activeResult.value;
  if (!resultEditUnlocked.value || !result) return;
  if (!isCellEditable(rowIndex, columnIndex)) {
    notify.toastWarning("该字段类型或行唯一键不支持直接修改");
    return;
  }
  const family = result.mutationTarget?.columns.find((item) => item.resultIndex === columnIndex)?.typeFamily;
  if (family === "raw" || family === "clob" || family === "blob") {
    largeValueEditor.value = { visible: true, rowIndex,
      columnIndex: canonicalColumnIndex(result.mutationTarget, columnIndex), family };
    return;
  }
  const value = result.rows[rowIndex]?.[columnIndex] ?? null;
  editingCell.value = { rowIndex, columnIndex, value, valueAtOpen: value };
}

function saveLargeValueDraft(value: ResultMutationValue): void {
  const edit = largeValueEditor.value;
  const currentExecution = execution.value;
  const result = activeResult.value;
  if (!edit || !currentExecution || !result) return;
  const columnIndex = canonicalColumnIndex(result.mutationTarget, edit.columnIndex);
  const current = result.rows[edit.rowIndex]?.[columnIndex] ?? null;
  const rowId = resultRowId(edit.rowIndex);
  if (value.kind === "text") {
    resultEdits.stageBatch(currentExecution.editorId, currentExecution.executionId, result.resultIndex,
      [{ rowIndex: edit.rowIndex, columnIndex, currentValue: current, value: value.value,
        rowId, mutation: edit.family === "clob" ? value : undefined }]);
    queries.updateCells(currentExecution.editorId, result.resultIndex, [{ rowIndex: edit.rowIndex,
      columnIndex, value: value.value }], currentExecution.executionId);
  } else {
    resultEdits.stageMutation(currentExecution.editorId, currentExecution.executionId, result.resultIndex,
      edit.rowIndex, columnIndex, current, value, rowId);
  }

}

function updateEditingValue(value: string): void {
  if (editingCell.value) editingCell.value.value = value;
}

function commitCellEdit(reason: "enter" | "blur" | "viewport" = "blur"): void {
  const edit = editingCell.value;
  const currentExecution = execution.value;
  const result = activeResult.value;
  if (!edit || !currentExecution || !result) return;
  editingCell.value = undefined;
  if (reason === "enter") restoreTableFocusAfterEdit();
  if (edit.value === edit.valueAtOpen) return;
  const columnIndex = canonicalColumnIndex(result.mutationTarget, edit.columnIndex);
  resultEdits.stage(currentExecution.editorId, currentExecution.executionId, result.resultIndex,
    edit.rowIndex, columnIndex, edit.valueAtOpen, edit.value, resultRowId(edit.rowIndex));
  queries.updateCells(currentExecution.editorId, result.resultIndex, [{
    rowIndex: edit.rowIndex, columnIndex, value: edit.value
  }], currentExecution.executionId);
}

function restoreTableFocusAfterEdit(): void {
  void nextTick(() => {
    if (editingCell.value) return;
    tableHost.value?.focus({ preventScroll: true });
  });
}

function cancelCellEdit(): void { editingCell.value = undefined; }

function setSelectedCellsNull(): void {
  const currentExecution = execution.value;
  const result = activeResult.value;
  if (!currentExecution || !result || !canSetSelectedCellNull.value) return;
  const updates: Array<{ rowIndex: number; columnIndex: number; value: null }> = [];
  const seen = new Set<string>();
  const cells = singleRecordMode.value ? selectedSingleRecordCells.value : selectedCellsInView.value;
  for (const cell of cells) {
    const columnIndex = canonicalColumnIndex(result.mutationTarget, cell.sourceColumn);
    const dedupKey = `${cell.sourceRow}:${columnIndex}`;
    if (seen.has(dedupKey)) continue;
    seen.add(dedupKey);
    const current = result.rows[cell.sourceRow]?.[columnIndex] ?? null;
    if (current === null) continue;
    updates.push({ rowIndex: cell.sourceRow, columnIndex, value: null });
  }
  resultEdits.stageBatch(currentExecution.editorId, currentExecution.executionId, result.resultIndex,
    updates.map(cell => ({ ...cell, rowId: resultRowId(cell.rowIndex), currentValue: result.rows[cell.rowIndex]?.[cell.columnIndex] ?? null })));
  queries.updateCells(currentExecution.editorId, result.resultIndex, updates, currentExecution.executionId);
}

function isCellEditable(rowIndex: number, columnIndex: number): boolean {
  if (execution.value?.historical) return false;
  const result = activeResult.value;
  const target = result?.mutationTarget;
  const row = result?.rows[rowIndex];
  const column = target?.columns.find((item) => item.resultIndex === columnIndex);
  if (!(target?.mode === "editable" || target?.editableForUpdate) || !row || !column || column.editable === false
      || !editableJdbcType(column.jdbcType)) return false;
  if (resultEdits.isDeleted(execution.value?.editorId ?? "", execution.value?.executionId ?? "",
      result?.resultIndex ?? -1, resultRowId(rowIndex))) return false;
  return Boolean(target.updateSupported !== false || activeEditSession.value?.inserts
    .some((item) => item.rowId === resultRowId(rowIndex) && item.status === "draft"));
}

function editableJdbcType(jdbcType: number): boolean {
  return !new Set([1111, 2000, 2002, 2003, 2006, 2009])
    .has(jdbcType);
}

function tableKeydown(event: KeyboardEvent): void {
  const target = event.target as HTMLElement | null;
  if (target?.matches("input, textarea, select, [contenteditable='true']")) return;
  if (singleRecordMode.value) {
    if (event.key === "Escape") {
      event.preventDefault(); singleRecordView.value?.clearSelection(); closeDataMenu(); closeHeaderMenu(); return;
    }
    if ((event.ctrlKey || event.metaKey) && event.key.toLocaleLowerCase() === "c" && hasDataSelection.value) {
      event.preventDefault(); void copyCurrentSelection(); return;
    }
    singleRecordView.value?.handleKeydown(event);
    return;
  }
  if (moveFocusedCell(event)) return;
  if (event.key === "Escape") { clearSelection(); closeDataMenu(); return; }
  if ((event.key === "Enter" || event.key === "F2") && resultEditUnlocked.value) {
    const selected = selectedCellsInView.value[0];
    if (selected) {
      event.preventDefault();
      startEditCell(selected.sourceRow, selected.sourceColumn);
    }
    return;
  }
  // Let the native copy event supply both text and the typed grid representation.
}

function moveFocusedCell(event: KeyboardEvent): boolean {
  const movement: Record<string, CellPoint> = {
    ArrowUp: { row: -1, column: 0 }, ArrowDown: { row: 1, column: 0 },
    ArrowLeft: { row: 0, column: -1 }, ArrowRight: { row: 0, column: 1 }
  };
  const delta = movement[event.key];
  if (!delta || event.ctrlKey || event.metaKey || event.altKey
      || singleRecordMode.value || selectionMode.value !== "cells") return false;
  const active = focusedCellInView();
  if (!active || !displayRows.value.length || !visibleColumnOptions.value.length) return false;
  const targetPoint = {
    row: Math.max(0, Math.min(displayRows.value.length - 1, active.row + delta.row)),
    column: Math.max(0, Math.min(visibleColumnOptions.value.length - 1, active.column + delta.column))
  };
  event.preventDefault();
  event.stopPropagation();
  if (event.shiftKey) {
    const anchor = cellAnchor.value
      && cellAnchor.value.row >= 0 && cellAnchor.value.row < displayRows.value.length
      && cellAnchor.value.column >= 0 && cellAnchor.value.column < visibleColumnOptions.value.length
      ? cellAnchor.value : { row: active.row, column: active.column };
    cellAnchor.value = anchor;
    cellRange.value = { start: anchor, end: targetPoint };
  } else {
    cellAnchor.value = targetPoint;
    cellRange.value = { start: targetPoint, end: targetPoint };
  }
  selectedCells.value = cellsInRange(cellRange.value);
  focusCellAt(targetPoint);
  selectStatusColumn(targetPoint.column);
  void nextTick(() => scrollCellIntoView(targetPoint));
  return true;
}

function scrollCellIntoView(point: CellPoint): void {
  virtualGrid.value?.scrollCellIntoView(point.row, point.column);
}

function autoScrollSelection(event: PointerEvent): void {
  if ((!selectingCells.value && !selectingRows.value) || !tableHost.value) return;
  const bounds = tableHost.value.getBoundingClientRect();
  const edge = SCROLL_EDGE;
  const delta = { left: 0, top: 0 };
  if (event.clientY < bounds.top + edge) delta.top -= 18;
  else if (event.clientY > bounds.bottom - edge) delta.top += 18;
  if (event.clientX < bounds.left + edge) delta.left -= 18;
  else if (event.clientX > bounds.right - edge) delta.left += 18;
  if (!delta.left && !delta.top) return;
  const scroller = tableHost.value.querySelector<HTMLElement>(".result-virtual-grid__viewport");
  if (scroller) {
    scroller.scrollTop += delta.top;
    scroller.scrollLeft += delta.left;
  }
}

function currentScrollPosition(): ResultGridScrollPosition {
  return virtualGrid.value?.getScrollPosition() ?? { left: 0, top: 0 };
}

function restoreScrollPosition(position: ResultGridScrollPosition): void {
  virtualGrid.value?.setScrollPosition(position);
}

async function copyText(text: string, successMessage: string): Promise<void> {
  try {
    await writeClipboardText(text);
    notify.success(successMessage);
  } catch (error) {
    notify.toastError(error instanceof Error ? error.message : "复制失败");
  }
}

function closeResultTab(key: string | number): void {
  const tab = resultTabs.value.find((item) => item.key === String(key));
  if (tab?.execution.temporary) emit("close-result", tab.execution.executionId);
}

function buildExportCandidate(tab: ResultTabDescriptor,
                              customRows?: number[],
                              customColumns?: number[]): ExportWizardCandidate | undefined {
  const result = tab.result;
  if (!result?.columns.length) return undefined;
  const isActive = tab.key === activeTab.value?.key;
  const rowIndices = customRows
    ?? (isActive ? displayRows.value.map((row) => row.sourceIndex) : result.rows.map((_row, index) => index));
  const tabKey = `${tab.execution.executionId}:${result.resultIndex}`;
  const rememberedColumns = selectedColumns.value[tabKey]?.filter((index) => index >= 0 && index < result.columns.length);
  const columnIndices = customColumns
    ?? (isActive
      ? visibleColumnOptions.value.map((column) => column.index)
      : (rememberedColumns?.length ? rememberedColumns : result.columns.map((_col, index) => index)));
  const columnRemarks = result.columns.map((_label, index) => result.columnDetails?.[index]?.remarks ?? "");
  const columns = result.columns.map((label, index) => ({
    label,
    remarks: columnRemarks[index] ?? ""
  }));
  const rawTable = result.mutationTarget?.qualifiedName?.split(".").pop() ?? "";
  const tableName = rawTable.replace(/^[`"[]|[`"\]]$/g, "");
  return {
    key: tab.key,
    label: tab.label,
    executionId: tab.execution.executionId,
    resultIndex: result.resultIndex,
    sql: result.sql,
    rowCount: rowIndices.length,
    truncated: customRows ? false : result.truncated,
    sqlSupported: canExportSqlForResult(result, columnIndices),
    tableName,
    columns,
    rowIndices,
    columnIndices,
    columnRemarks
  };
}

function emitExportForTargets(format: ResultExportFormat, dataScope: "visible" | "full",
                              targets: ExportWizardCandidate[],
                              headerOptions?: ExportWizardConfirmPayload["headerOptions"],
                              includeSourceSql = false): void {
  const editorId = execution.value?.editorId ?? exportableResultTabs.value[0]?.execution.editorId;
  if (!editorId || !targets.length) return;
  const effectiveIncludeSql = includeSourceSql && format !== "csv";
  if (targets.length === 1) {
    const target = targets[0];
    emit("export-result", {
      format,
      scope: dataScope,
      editorId,
      executionId: target.executionId,
      resultIndex: target.resultIndex,
      title: target.label,
      ...(format === "excel" && target.sheetName ? { sheetName: target.sheetName } : {}),
      ...(dataScope === "visible" ? { rowIndices: target.rowIndices, columnIndices: target.columnIndices } : {}),
      columnRemarks: target.columnRemarks,
      ...(headerOptions ? { headerOptions } : {}),
      ...(effectiveIncludeSql ? { includeSourceSql: true } : {})
    });
    return;
  }
  emit("export-result", {
    format,
    scope: dataScope,
    editorId,
    executionId: targets[0].executionId,
    resultIndex: targets[0].resultIndex,
    targets: targets.map((target) => ({
      executionId: target.executionId,
      resultIndex: target.resultIndex,
      title: target.label,
      ...(format === "excel" && target.sheetName ? { sheetName: target.sheetName } : {}),
      ...(format === "excel" && typeof target.workbookIndex === "number" ? { workbookIndex: target.workbookIndex } : {}),
      ...(dataScope === "visible" ? { rowIndices: target.rowIndices, columnIndices: target.columnIndices } : {}),
      columnRemarks: target.columnRemarks
    })),
    ...(headerOptions ? { headerOptions } : {}),
    ...(effectiveIncludeSql ? { includeSourceSql: true } : {})
  });
}

function emitVisibleExport(format: ResultExportFormat, rows: number[], columns: number[]): void {
  const currentExecution = execution.value;
  const result = activeResult.value;
  if (serverExportBlocked.value || !currentExecution || !result?.columns.length || !columns.length) return;
  const columnRemarks = result.columns.map((_label, index) => result.columnDetails?.[index]?.remarks ?? "");
  emit("export-result", {
    format, scope: "visible", editorId: currentExecution.editorId,
    executionId: currentExecution.executionId, resultIndex: result.resultIndex,
    rowIndices: rows, columnIndices: columns, columnRemarks
  });
}

function openSelectionAdvancedExport(rows: number[], columns: number[]): void {
  const currentTab = activeTab.value;
  if (serverExportBlocked.value || !currentTab || !rows.length || !columns.length) return;
  const candidate = buildExportCandidate(currentTab, rows, columns);
  if (!candidate) return;
  exportWizardEntryMode.value = "selection";
  exportWizardCandidates.value = [candidate];
  exportWizardActiveKey.value = candidate.key;
  exportWizardVisible.value = true;
}

function openToolbarAdvancedExport(): void {
  const candidates = exportableResultTabs.value
    .map((tab) => buildExportCandidate(tab))
    .filter((item): item is ExportWizardCandidate => !!item);
  if (!candidates.length) return;
  exportWizardEntryMode.value = "toolbar";
  exportWizardCandidates.value = candidates;
  exportWizardActiveKey.value = activeTab.value?.key;
  exportWizardVisible.value = true;
}

function confirmAdvancedExport(payload: ExportWizardConfirmPayload): void {
  emitExportForTargets(payload.format, payload.dataScope, payload.targets, payload.headerOptions,
    payload.includeSourceSql);
}

function exportCommand(command: string): void {
  if (command === "advanced") {
    openToolbarAdvancedExport();
    return;
  }
  if (!["csv", "excel", "sql"].includes(command)) return;
  const targets = exportableResultTabs.value
    .map((tab) => buildExportCandidate(tab))
    .filter((item): item is ExportWizardCandidate => !!item);
  if (!targets.length) return;
  const format = command as ResultExportFormat;
  if (format === "sql" && !targets.some((item) => item.sqlSupported)) return;
  if (targets.some((item) => item.truncated)) {
    pendingExportFormat.value = format;
    exportPromptVisible.value = true;
    return;
  }
  emitExportForTargets(format, "visible", targets);
}

function exportPromptDecision(scope: "visible" | "full"): void {
  const format = pendingExportFormat.value;
  pendingExportFormat.value = undefined;
  exportPromptVisible.value = false;
  const targets = exportableResultTabs.value
    .map((tab) => buildExportCandidate(tab))
    .filter((item): item is ExportWizardCandidate => !!item);
  if (!format || !targets.length) return;
  if (format === "sql" && !targets.some((item) => item.sqlSupported)) return;
  emitExportForTargets(format, scope, targets);
}

defineExpose({
  restoreLayout,
  toggleSingleRecordView,
  toggleRecordComparison,
  copyCurrentSelection,
});

onBeforeUnmount(() => {
  arrowFeedback?.cancel();
  resetArrowClicks();
  pasteAnchorObserver?.disconnect();
  window.removeEventListener("resize", updatePasteAnchor);
  finishColumnResize(); finishCellSelection(); finishRowSelection(); finishColumnSelection(); endColumnDrag(); closeHeaderMenu(); closeDataMenu();
  window.removeEventListener("pointerup", finishCellSelection);
  window.removeEventListener("pointerup", finishRowSelection);
});
</script>

<style scoped>
.result-panel { position: relative; display: flex; flex-direction: column; background: var(--db-content); }
.result-export-control { position: relative; display: inline-flex; align-items: center; }
.result-export-dropdown-menu :deep(.result-export-advanced-item) {
  color: var(--db-accent);
  font-weight: 500;
}
.result-export-popconfirm-anchor { position: absolute; right: 0; top: 50%; width: 1px; height: 1px; }
.result-loading {
  display: flex;
  min-height: 0;
  flex: 1;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  overflow: hidden;
  color: var(--db-muted);
  font-size: 12px;
}
.result-loading__image {
  width: 160px;
  max-width: 45%;
  max-height: calc(100% - 32px);
  object-fit: contain;
}
.sql-timeline-success-announcement {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}
.result-header {
  min-height: 38px;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 7px 0 10px;
  border-bottom: 1px solid var(--db-border-soft);
  background: var(--db-panel-soft);
}
.result-tabs { min-width: 100px; max-width: 38%; }
.result-meta { display: inline-flex; align-items: center; gap: 7px; color: var(--db-muted); font-size: 11px; font-variant-numeric: tabular-nums; white-space: nowrap; }
.result-actions { margin-left: auto; display: inline-flex; align-items: center; gap: 2px; }
.result-actions .el-select { width: 210px; }
.result-actions :deep(.el-button) { width: 28px; min-height: 28px; padding: 0; }
.result-actions :deep(.result-edit-mode) { width: auto; padding: 0 9px; font-size: 11px; }
.result-actions :deep(.el-dropdown) { display: inline-flex; }
.record-compare-control { display: inline-flex; align-items: center; gap: 0; }
.result-actions :deep(.record-compare-button) { border-radius: 8px 0 0 8px; }
.result-actions :deep(.record-compare-options) { width: 22px; border-radius: 0 8px 8px 0; }
.result-actions :deep(.record-compare-options .el-icon) { margin: 0; font-size: 10px; }
:global(.record-compare-menu .el-dropdown-menu__item .el-icon) { width: 14px; margin-right: 6px; }
.result-action-divider { width: 1px; height: 18px; margin: 0 4px; background: var(--db-border-soft); }
.result-change-summary { display: flex; gap: 18px; margin-bottom: 12px; color: var(--db-muted); font-size: 12px; }
.result-change-preview-error { margin-top: 12px; }
.column-option {
  width: 100%;
  min-width: 0;
  display: flex;
  align-items: baseline;
  gap: 10px;
  overflow: hidden;
}
.column-option span {
  min-width: 0;
  max-width: 55%;
  flex: 0 0 auto;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.column-option span:only-child { max-width: 100%; }
.column-option small {
  min-width: 0;
  flex: 1 1 0;
  overflow: hidden;
  color: var(--db-muted);
  font-size: 10px;
  text-align: right;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.result-content { display: flex; flex: 1; min-width: 0; min-height: 0; overflow: hidden; }
.table-host {
  position: relative;
  overflow: hidden;
  flex: 1;
  min-width: 0;
  min-height: 0;
  outline: none;
  font-family: var(--db-result-font-family);
  font-size: var(--db-result-font-size);
  font-weight: var(--db-result-cell-font-weight);
  font-style: var(--db-result-cell-font-style);
  font-variant-numeric: tabular-nums;
  background: var(--db-result-bg);
}
.table-host:focus-visible { box-shadow: inset 0 0 0 1px var(--db-accent); }
.record-view { width: 100%; height: 100%; min-height: 0; }
.record-view--grid { --record-view-offset: calc(-1 * var(--distance-base)); }
.record-view--detail { --record-view-offset: var(--distance-base); }
.record-view-enter-active, .record-view-leave-active {
  transition: opacity var(--duration-fast) var(--ease-smooth-out),
              transform var(--duration-fast) var(--ease-smooth-out);
}
.record-view-leave-active { position: absolute; inset: 0; pointer-events: none; }
.record-view-enter-from, .record-view-leave-to {
  opacity: 0;
  transform: translateX(var(--record-view-offset));
}
@media (prefers-reduced-motion: reduce) {
  .record-view-enter-active, .record-view-leave-active { transition: none !important; }
  .record-view-enter-from, .record-view-leave-to { transform: none; }
}
.result-empty { flex: 1; }
.result-empty :deep(.el-empty__image) { width: auto; height: auto; }
.result-empty :deep(.el-empty__image .el-icon) {
  width: 44px; height: 44px; border-radius: 13px; background: var(--db-control-bg);
  color: var(--db-text-secondary); font-size: 22px; box-shadow: inset 0 0 0 1px var(--db-border-soft);
}
:deep(.result-tabs .el-tabs__content) { display: none; }
:deep(.result-tabs .el-tabs__header) { height: 37px; }
:deep(.result-tabs .el-tabs__nav-wrap::after) { display: none; }
:deep(.result-tabs .el-tabs__item) { height: 37px; padding: 0 10px; font-size: 12px; }


@media (max-width: 1080px) {
  .result-meta { display: none; }
  .result-tabs { max-width: 45%; }
}
</style>

<style>
.result-column-header {
  position: relative; display: flex; width: 100%; height: 100%; align-items: center; gap: 5px;
  padding: 0 10px; outline: none; user-select: none; cursor: grab;
  color: var(--db-result-header-color);
  font-family: var(--db-result-font-family);
  font-size: var(--db-result-font-size);
  font-weight: var(--db-result-header-font-weight);
  font-style: var(--db-result-header-font-style);
  background: var(--db-result-header-bg);
}
.result-column-labels {
  display: flex; min-width: 24px; flex: 1; flex-direction: column; justify-content: center;
  overflow: hidden; line-height: 15px;
}
.result-column-header:active { cursor: grabbing; }
.result-column-header.selected { background: var(--db-result-selection-bg); color: var(--db-result-selection-border); }
.result-column-header:focus-visible { box-shadow: inset 0 0 0 1.5px var(--db-accent); }
.result-column-header.drop-before::before, .result-column-header.drop-after::after {
  position: absolute; z-index: 2; top: 2px; bottom: 2px; width: 2px; border-radius: 2px;
  background: var(--db-accent); content: "";
}
.result-column-header.drop-before::before { left: 0; }
.result-column-header.drop-after::after { right: 0; }
.result-column-title, .result-column-remarks { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.result-column-title { font-size: var(--db-result-font-size); font-weight: var(--db-result-header-font-weight); font-style: var(--db-result-header-font-style); }
.result-column-remarks { color: var(--db-muted); font-size: 10px; font-weight: 400; }
.column-selection-count {
  flex: none; padding: 1px 5px; border-radius: 8px; background: var(--db-accent-fill); color: #fff; font-size: 10.5px; font-variant-numeric: tabular-nums;
}
.column-resize-handle {
  position: absolute; z-index: 3; top: 3px; right: -3px; bottom: 3px; width: 7px; cursor: col-resize;
}
.column-resize-handle::after {
  position: absolute; top: 4px; right: 3px; bottom: 4px; width: 1px; background: var(--db-border-soft); content: "";
}
.column-drag-preview {
  position: fixed; top: -1000px; left: -1000px; padding: 5px 9px; border: 1px solid var(--db-border-soft);
  border-radius: 8px; background: var(--db-content); color: var(--db-text); font: 12px/1.2 sans-serif;
  box-shadow: 0 6px 18px rgba(0,0,0,.16);
}
</style>
