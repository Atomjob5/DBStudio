import { defineStore } from "pinia";
import { ref, shallowRef } from "vue";
import type { QueryExecutionState, QueryResult } from "../types";
import { ResultRowsSnapshot, rowsView, snapshotFor, viewFor } from "../resultRows";
import { siblingColumnIndices } from "../resultGrid";
import { resultScrollKey, type ResultGridScrollPosition, type ResultViewIdentity } from "../resultVirtualGrid";
import type { QueryBatchOperation } from "../resultEventBatcher";

const EMPTY_ROWS_VIEW = viewFor(ResultRowsSnapshot.empty<Array<string | null>>());
const EMPTY_ROW_IDS_VIEW = viewFor(ResultRowsSnapshot.empty<string>());

export const useQueryStore = defineStore("query", () => {
  // Result rows are immutable array-compatible views. Vue observes only the
  // batch-level result replacement while each append shares complete chunks.
  const executions = shallowRef<Record<string, QueryExecutionState>>({});
  const retained = shallowRef<Record<string, QueryExecutionState[]>>({});
  const columnJumpQueries = ref<Record<string, string>>({});
  const activeResultKeys = ref<Record<string, string | number>>({});
  // Read on activation; scrolling must not re-render the entire result panel.
  const resultScrollPositions = shallowRef<Record<string, ResultGridScrollPosition>>({});

  function rememberResultScrollPosition(position: ResultGridScrollPosition, identity?: ResultViewIdentity): void {
    // An outgoing grid may finish unmounting after its execution was removed.
    if (!identity || !execution(identity.editorId, identity.executionId)?.results
      .some(result => result.resultIndex === identity.resultIndex)) return;
    const key = resultScrollKey(identity);
    const previous = resultScrollPositions.value[key];
    if (previous?.left === position.left && previous.top === position.top) return;
    resultScrollPositions.value[key] = { ...position };
  }

  function clearResultViewState(editorId: string, executionId: string): void {
    for (const key of Object.keys(resultScrollPositions.value)) {
      const [owner, execution] = JSON.parse(key) as [string, string, number];
      if (owner === editorId && execution === executionId) delete resultScrollPositions.value[key];
    }
    const selected = activeResultKeys.value[editorId];
    if (selected === executionId || String(selected).startsWith(`${executionId}:`)) {
      delete activeResultKeys.value[editorId];
    }
  }
  function clearColumnJumpQueries(executionId: string): void {
    for (const key of Object.keys(columnJumpQueries.value)) {
      if (key.startsWith(`${executionId}:`)) delete columnJumpQueries.value[key];
    }
  }

  function executionList(editorId: string): QueryExecutionState[] {
    const current = executions.value[editorId];
    return [...(retained.value[editorId] ?? []), ...(current ? [current] : [])];
  }

  function execution(editorId: string, executionId?: string): QueryExecutionState | undefined {
    const current = executions.value[editorId];
    if (!executionId || current?.executionId === executionId) return current;
    return (retained.value[editorId] ?? []).find((item) => item.executionId === executionId);
  }

  function start(editorId: string, executionId: string, presentation: "replace" | "append" = "replace",
                 displayType: "data" | "execution-plan" = "data", statementCount?: number): void {
    if (executions.value[editorId]?.executionId === executionId) {
      if (statementCount !== undefined && executions.value[editorId].statementCount !== statementCount) {
        replaceExecution(editorId, { ...executions.value[editorId], statementCount });
      }
      return;
    }
    const previous = executionList(editorId);
    if (presentation === "replace") previous.forEach(item => {
      clearColumnJumpQueries(item.executionId);
      clearResultViewState(editorId, item.executionId);
    });
    retained.value = { ...retained.value, [editorId]: presentation === "append" ? previous : [] };
    executions.value = { ...executions.value, [editorId]: {
      executionId, editorId, results: [], statementCount, busy: true, cancelled: false, failed: false, durationMs: 0,
      temporary: presentation === "append", displayType
    } };
    activeResultKeys.value[editorId] = executionId;
  }

  function addResult(editorId: string, result: QueryResult, executionId?: string): void {
    const execution = executionFor(editorId, executionId);
    if (!execution) {
      if (import.meta.env.DEV) console.warn(`Ignoring late query result for ${editorId}`);
      return;
    }
    const results = execution.results.slice();
    results.push(normalizeResult(result));
    replaceExecution(editorId, { ...execution, results });
  }

  function appendRows(editorId: string, resultIndex: number, rows: Array<Array<string | null>>,
                      executionIdOrRowIds?: string | string[], rowIds: string[] = []): void {
    const executionId = typeof executionIdOrRowIds === "string" ? executionIdOrRowIds : undefined;
    const resolvedRowIds = Array.isArray(executionIdOrRowIds) ? executionIdOrRowIds : rowIds;
    const execution = executionFor(editorId, executionId);
    const position = execution ? execution.results.findIndex((item) => item.resultIndex === resultIndex) : -1;
    if (!execution || position < 0) { warnLate(editorId, resultIndex); return; }
    const results = execution.results.slice();
    results[position] = appendRowsToResult(results[position], rows, resolvedRowIds);
    replaceExecution(editorId, { ...execution, results });
  }

  function completeResult(editorId: string, resultIndex: number, values: Partial<QueryResult>, executionId?: string): void {
    const execution = executionFor(editorId, executionId);
    const position = execution ? execution.results.findIndex((item) => item.resultIndex === resultIndex) : -1;
    if (!execution || position < 0) { warnLate(editorId, resultIndex); return; }
    const results = execution.results.slice();
    results[position] = normalizeResult({ ...results[position], ...values, complete: true });
    replaceExecution(editorId, { ...execution, results });
  }

  /** Applies a coalesced frame of result metadata, rows, completions, and remarks in one store update. */
  function applyExecutionBatch(editorId: string, executionId: string | undefined,
                               operations: QueryBatchOperation[]): void {
    if (!operations.length) return;
    const execution = executionFor(editorId, executionId);
    if (!execution) return;
    const results = execution.results.slice();
    const positions = new Map<number, number>();
    for (let index = 0; index < results.length; index++) {
      positions.set(results[index].resultIndex, index);
    }
    let changed = false;
    for (const operation of operations) {
      if (operation.kind === "meta") {
        const normalized = normalizeResult(operation.result);
        const existing = positions.get(normalized.resultIndex);
        if (existing === undefined) {
          positions.set(normalized.resultIndex, results.length);
          results.push(normalized);
        } else {
          results[existing] = normalized;
        }
        changed = true;
      } else if (operation.kind === "rows") {
        const position = positions.get(operation.resultIndex);
        if (position === undefined) { warnLate(editorId, operation.resultIndex); continue; }
        results[position] = appendRowsToResult(results[position], operation.rows, operation.rowIds ?? []);
        changed = true;
      } else if (operation.kind === "complete") {
        const position = positions.get(operation.resultIndex);
        if (position === undefined) { warnLate(editorId, operation.resultIndex); continue; }
        results[position] = normalizeResult({ ...results[position], ...operation.values, complete: true });
        changed = true;
      } else if (operation.kind === "remarks") {
        const position = positions.get(operation.resultIndex);
        if (position === undefined || !operation.remarks.length) continue;
        const updated = withColumnRemarks(results[position], operation.remarks);
        if (updated !== results[position]) {
          results[position] = updated;
          changed = true;
        }
      }
    }
    if (changed) replaceExecution(editorId, { ...execution, results });
  }

  function updateCells(editorId: string, resultIndex: number,
                       cells: Array<{ rowIndex: number; columnIndex: number; value: string | null }>,
                       executionId?: string): void {
    applyLocalPaste(editorId, resultIndex, cells, [], executionId);
  }

  /** Publishes existing-cell edits and all appended draft rows as one result snapshot. */
  function applyLocalPaste(editorId: string, resultIndex: number,
                          cells: Array<{ rowIndex: number; columnIndex: number; value: string | null }>,
                          inserts: Array<{ rowId: string; cells: Array<string | null> }>, executionId?: string): void {
    const execution = executionFor(editorId, executionId);
    const result = execution?.results.find(item => item.resultIndex === resultIndex);
    if (!execution || !result || (!cells.length && !inserts.length)) return;
    const appended = inserts.map(insert => [...insert.cells]);
    const updates = new Map<number, Array<string | null>>();
    for (const cell of cells) {
      const source = cell.rowIndex < result.rows.length ? result.rows[cell.rowIndex] : appended[cell.rowIndex - result.rows.length];
      if (!source || cell.columnIndex < 0 || cell.columnIndex >= source.length) continue;
      const row = updates.get(cell.rowIndex) ?? [...source];
      for (const index of siblingColumnIndices(result.mutationTarget, cell.columnIndex)) {
        if (index >= 0 && index < row.length) row[index] = cell.value;
      }
      updates.set(cell.rowIndex, row);
    }
    const rows = snapshotFor(result.rows).append(appended).update(updates);
    const ids = inserts.length ? snapshotFor(result.rowIds ?? result.rows.map(() => crypto.randomUUID()))
      .append(inserts.map(insert => insert.rowId)) : undefined;
    const updated = { ...result, rows: viewFor(rows), ...(ids ? { rowIds: viewFor(ids) } : {}) };
    replaceExecution(editorId, { ...execution, results: execution.results.map(item => item === result ? updated : item) });
  }

  function undoLocalPaste(editorId: string, resultIndex: number,
                          undo: { cells: Array<{ rowId?: string; rowIndex: number; columnIndex: number; value: string | null }>;
                            removedInserts: string[]; restoredInserts: Array<{ rowId: string; rowIndex: number; row: Array<string | null> }> },
                          executionId?: string): void {
    const execution = executionFor(editorId, executionId);
    const result = execution?.results.find(item => item.resultIndex === resultIndex);
    if (!execution || !result) return;
    let rows = result.rows; let ids = result.rowIds ?? [];
    if (undo.removedInserts.length || undo.restoredInserts.length) {
      const removed = new Set(undo.removedInserts);
      rows = []; const nextIds: string[] = [];
      for (let i = 0; i < result.rows.length; i++) if (!removed.has(ids[i])) {
        rows.push(result.rows[i]); nextIds.push(ids[i]);
      }
      for (const insert of [...undo.restoredInserts].sort((a, b) => a.rowIndex - b.rowIndex)) {
        const index = Math.max(0, Math.min(insert.rowIndex, rows.length));
        rows.splice(index, 0, insert.row); nextIds.splice(index, 0, insert.rowId);
      }
      ids = nextIds;
    }
    const positions = new Map(ids.map((id, index) => [id, index]));
    const updates = new Map<number, Array<string | null>>();
    for (const cell of undo.cells) {
      const index = cell.rowId ? positions.get(cell.rowId) : cell.rowIndex;
      if (index === undefined || !rows[index]) continue;
      const row = updates.get(index) ?? [...rows[index]];
      for (const targetColumn of siblingColumnIndices(result.mutationTarget, cell.columnIndex)) {
        if (targetColumn >= 0 && targetColumn < row.length) row[targetColumn] = cell.value;
      }
      updates.set(index, row);
    }
    const updated = { ...result, rows: viewFor(snapshotFor(rows).update(updates)), rowIds: ids };
    replaceExecution(editorId, { ...execution, results: execution.results.map(item => item === result ? updated : item) });
  }

  function appendDraftRow(editorId: string, resultIndex: number, rowId: string,
                          row: Array<string | null>, executionId?: string): void {
    const execution = executionFor(editorId, executionId);
    const result = execution?.results.find((item) => item.resultIndex === resultIndex);
    if (!execution || !result) return;
    const currentIds = result.rowIds ? snapshotFor(result.rowIds) : ResultRowsSnapshot.from(
      Array.from({ length: result.rows.length }, () => crypto.randomUUID()));
    const updated = { ...result, rows: viewFor(snapshotFor(result.rows).append([row])),
      rowIds: viewFor(currentIds.append([rowId])) };
    replaceExecution(editorId, { ...execution,
      results: execution.results.map((item) => item === result ? updated : item) });
  }

  function restoreDraftRow(editorId: string, resultIndex: number, rowId: string, rowIndex: number,
                           row: Array<string | null>, executionId?: string): void {
    const execution = executionFor(editorId, executionId);
    const result = execution?.results.find(item => item.resultIndex === resultIndex);
    if (!execution || !result || result.rowIds?.includes(rowId)) return;
    const rows = [...result.rows]; const ids = [...(result.rowIds ?? result.rows.map(() => crypto.randomUUID()))];
    const index = Math.max(0, Math.min(rowIndex, rows.length));
    rows.splice(index, 0, row); ids.splice(index, 0, rowId);
    replaceExecution(editorId, { ...execution, results: execution.results.map(item => item === result
      ? { ...result, rows, rowIds: ids } : item) });
  }

  function removeRowById(editorId: string, resultIndex: number, rowId: string, executionId?: string): void {
    const execution = executionFor(editorId, executionId);
    const result = execution?.results.find((item) => item.resultIndex === resultIndex);
    if (!execution || !result) return;
    const index = (result.rowIds ?? []).indexOf(rowId);
    if (index < 0) return;
    const updated = { ...result, rows: viewFor(snapshotFor(result.rows).remove(index)),
      rowIds: viewFor(snapshotFor(result.rowIds ?? []).remove(index)) };
    replaceExecution(editorId, { ...execution,
      results: execution.results.map((item) => item === result ? updated : item) });
  }

  function applyResultPatches(editorId: string, resultIndex: number,
                              patches: Array<{ kind: "update" | "insert" | "delete"; rowId: string;
                                rowIndex: number; row: Array<string | null>; clientRowId?: string }>,
                              executionId?: string): void {
    const execution = executionFor(editorId, executionId);
    const result = execution?.results.find((item) => item.resultIndex === resultIndex);
    if (!execution || !result) return;
    const rows = result.rows.map((row) => [...row]);
    const rowIds = [...(result.rowIds ?? result.rows.map(() => crypto.randomUUID()))];
    for (const patch of patches) {
      if (patch.kind === "delete") {
        const index = rowIds.indexOf(patch.rowId) >= 0 ? rowIds.indexOf(patch.rowId)
          : patch.clientRowId ? rowIds.indexOf(patch.clientRowId) : -1;
        if (index >= 0) { rows.splice(index, 1); rowIds.splice(index, 1); }
      } else if (patch.kind === "update") {
        const index = rowIds.indexOf(patch.rowId);
        if (index >= 0) rows[index] = [...patch.row];
      } else {
        const draftIndex = patch.clientRowId ? rowIds.indexOf(patch.clientRowId) : -1;
        if (draftIndex >= 0) { rows[draftIndex] = [...patch.row]; rowIds[draftIndex] = patch.rowId; }
        else { rows.push([...patch.row]); rowIds.push(patch.rowId); }
      }
    }
    const updated = { ...result, rows: rowsView(rows), rowIds: rowsView(rowIds) };
    replaceExecution(editorId, { ...execution,
      results: execution.results.map((item) => item === result ? updated : item) });
  }

  function replaceResultSnapshot(editorId: string, resultIndex: number,
                                 rows: Array<Array<string | null>>, rowIds: string[], executionId?: string): void {
    const execution = executionFor(editorId, executionId);
    const result = execution?.results.find((item) => item.resultIndex === resultIndex);
    if (!execution || !result) return;
    const updated = { ...result, rows: rowsView(rows), rowIds: rowsView(rowIds) };
    replaceExecution(editorId, { ...execution,
      results: execution.results.map((item) => item === result ? updated : item) });
  }

  function applyColumnRemarks(editorId: string, executionId: string, resultIndex: number,
                              remarks: Array<{ index: number; remarks: string }>): void {
    const execution = executionFor(editorId, executionId);
    const position = execution && execution.executionId === executionId
      ? execution.results.findIndex((item) => item.resultIndex === resultIndex) : -1;
    if (!execution || position < 0 || !remarks.length) return;
    const updated = withColumnRemarks(execution.results[position], remarks);
    if (updated === execution.results[position]) return;
    const results = execution.results.slice();
    results[position] = updated;
    replaceExecution(editorId, { ...execution, results });
  }

  function complete(editorId: string, values: Partial<QueryExecutionState>, executionId?: string): void {
    const execution = executionFor(editorId, executionId);
    if (!execution) { if (import.meta.env.DEV) console.warn(`Ignoring late query completion for ${editorId}`); return; }
    replaceExecution(editorId, { ...execution, ...values, busy: false });
  }

  function executionFor(editorId: string, executionId?: string): QueryExecutionState | undefined {
    return execution(editorId, executionId);
  }

  function replaceExecution(editorId: string, execution: QueryExecutionState): void {
    if (executions.value[editorId]?.executionId === execution.executionId) {
      executions.value = { ...executions.value, [editorId]: execution };
      return;
    }
    const current = retained.value[editorId] ?? [];
    if (!current.some((item) => item.executionId === execution.executionId)) return;
    retained.value = { ...retained.value, [editorId]: current.map((item) =>
      item.executionId === execution.executionId ? execution : item) };
  }

  function clearEditor(editorId: string): void {
    executionList(editorId).forEach(item => {
      clearColumnJumpQueries(item.executionId);
      clearResultViewState(editorId, item.executionId);
    });
    delete activeResultKeys.value[editorId];
    const { [editorId]: _removed, ...remaining } = executions.value;
    executions.value = remaining;
    const { [editorId]: _retained, ...remainingRetained } = retained.value;
    retained.value = remainingRetained;
  }

  function markHistorical(editorId: string, executionId?: string): void {
    const execution = executionFor(editorId, executionId);
    if (!execution) return;
    replaceExecution(editorId, { ...execution, busy: false, historical: true,
      results: execution.results.map((result) => ({ ...result, complete: true })) });
  }

  function warnLate(editorId: string, resultIndex: number): void {
    if (import.meta.env.DEV) console.warn(`Ignoring late query rows for ${editorId}/${resultIndex}`);
  }

  function appendRowsToResult(result: QueryResult, rows: Array<Array<string | null>>,
                              resolvedRowIds: string[]): QueryResult {
    const ids = resolvedRowIds.length === rows.length ? resolvedRowIds
      : rows.map(() => crypto.randomUUID());
    const currentRows = snapshotFor(result.rows);
    const currentIds = result.rowIds ? snapshotFor(result.rowIds) : ResultRowsSnapshot.from(
      Array.from({ length: result.rows.length }, () => crypto.randomUUID()));
    return { ...result, rows: viewFor(currentRows.append(rows)), rowIds: viewFor(currentIds.append(ids)) };
  }

  function withColumnRemarks(result: QueryResult,
                             remarks: Array<{ index: number; remarks: string }>): QueryResult {
    if (!result.columnDetails || !remarks.length) return result;
    const byIndex = new Map(remarks.map((item) => [item.index, item.remarks]));
    let changed = false;
    const columnDetails = result.columnDetails.map((column, index) => {
      const next = byIndex.get(index);
      if (column.remarks || !next) return column;
      changed = true;
      return { ...column, remarks: next };
    });
    return changed ? { ...result, columnDetails } : result;
  }

  function normalizeResult(result: QueryResult): QueryResult {
    const rows = Array.isArray(result.rows)
      ? (result.rows.length ? viewFor(snapshotFor(result.rows)) : EMPTY_ROWS_VIEW)
      : EMPTY_ROWS_VIEW;
    const rowIds = rows.length === 0
      ? EMPTY_ROW_IDS_VIEW
      : result.rowIds && result.rowIds.length === rows.length
        ? viewFor(snapshotFor(result.rowIds))
        : rowsView(Array.from({ length: rows.length }, () => crypto.randomUUID()));
    return { ...result, rows, rowIds };
  }

  function removeExecution(editorId: string, executionId: string): void {
    clearColumnJumpQueries(executionId);
    clearResultViewState(editorId, executionId);
    const current = executions.value[editorId];
    if (current?.executionId === executionId) {
      const previous = retained.value[editorId] ?? [];
      const next = previous[previous.length - 1];
      const remaining = previous.slice(0, -1);
      const { [editorId]: _removed, ...other } = executions.value;
      executions.value = next ? { ...other, [editorId]: next } : other;
      retained.value = { ...retained.value, [editorId]: remaining };
      return;
    }
    retained.value = { ...retained.value, [editorId]: (retained.value[editorId] ?? [])
      .filter((item) => item.executionId !== executionId) };
  }

  function clear(): void {
    executions.value = {}; retained.value = {}; columnJumpQueries.value = {};
    activeResultKeys.value = {}; resultScrollPositions.value = {};
  }
  return { executions, columnJumpQueries, activeResultKeys, resultScrollPositions, rememberResultScrollPosition,
    start, addResult, appendRows, completeResult, applyExecutionBatch, updateCells, applyLocalPaste, undoLocalPaste, appendDraftRow, restoreDraftRow,
    removeRowById, applyResultPatches, replaceResultSnapshot, applyColumnRemarks,
    complete, markHistorical, clearEditor, clear, execution, executionList, removeExecution };
});
