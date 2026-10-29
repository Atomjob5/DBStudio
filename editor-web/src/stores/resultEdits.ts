import { defineStore } from "pinia";
import { ref } from "vue";

export type ResultMutationValue =
  | { kind: "text"; value: string }
  | { kind: "null" }
  | { kind: "default" }
  | { kind: "largeValueToken"; value: string };

export interface ResultCellEdit {
  rowId?: string;
  rowIndex: number;
  columnIndex: number;
  originalValue: string | null;
  confirmedValue: string | null;
  draftValue: string | null;
  draftMutation?: ResultMutationValue;
  appliedMutation?: boolean;
  error?: string;
  sequence?: number;
}

export interface ResultInsertEdit {
  operationId: string;
  rowId: string;
  rowIndex: number;
  values: Array<{ columnIndex: number; value: ResultMutationValue }>;
  origin: "blank" | "clone";
  pasteCreated?: boolean;
  status: "draft" | "applied";
  sequence: number;
}

export interface ResultDeleteEdit {
  operationId: string;
  rowId: string;
  rowIndex: number;
  row: Array<string | null>;
  status: "draft" | "applied";
  sequence: number;
}

export interface ResultEditOperation {
  operationId: string;
  kind: "update" | "insert" | "delete";
  rowId?: string;
  rowIndex: number;
  values: Array<{ columnIndex: number; value: ResultMutationValue }>;
  sequence: number;
}

export interface ResultEditSession {
  editorId: string;
  executionId: string;
  resultIndex: number;
  unlocked: boolean;
  cells: ResultCellEdit[];
  inserts: ResultInsertEdit[];
  deletes: ResultDeleteEdit[];
  nextSequence: number;
}

export const MAX_EDIT_HISTORY = 50;
export const MAX_EDIT_HISTORY_BYTES = 20 * 1024 * 1024;
type EditState = Pick<ResultEditSession, "cells" | "inserts" | "deletes">;
interface HistoryEntry {
  before: EditState; after: EditState;
  values: Array<{ rowId?: string; rowIndex: number; columnIndex: number; value: string | null }>;
  deletedRow?: Array<string | null>;
  bytes: number;
}
export interface TokenCleanup {
  editorId: string; executionId: string; resultIndex: number; columnIndex: number; token: string;
}
export interface BatchCellChange {
  rowId?: string; rowIndex: number; columnIndex: number; currentValue: string | null; value: string | null;
  mutation?: ResultMutationValue;
}
type EditLookup = {
  cells: Map<string, ResultCellEdit>;
  inserts: Map<string, ResultInsertEdit>;
  values: Map<string, Map<number, ResultInsertEdit["values"][number]>>;
};
export type UndoResult =
  | { kind: "batch"; cells: HistoryEntry["values"]; removedInserts: string[];
      restoredInserts: Array<{ rowId: string; rowIndex: number; row: Array<string | null> }> }

  | { kind: "cell"; rowIndex: number; columnIndex: number; value: string | null; largeValueToken?: string }
  | { kind: "insert"; rowId: string; largeValues: Array<{ columnIndex: number; token: string }> }
  | { kind: "delete"; rowId: string }
  | undefined;

export interface DiscardedResultDrafts {
  cells: Array<{ executionId: string; resultIndex: number; rowIndex: number;
    columnIndex: number; value: string | null }>;
  inserts: Array<{ executionId: string; resultIndex: number; rowId: string }>;
  largeValues: Array<{ executionId: string; resultIndex: number; columnIndex: number; token: string }>;
}

export const useResultEditStore = defineStore("result-edits", () => {
  const sessions = ref<Record<string, ResultEditSession>>({});
  const histories = ref<Record<string, HistoryEntry[]>>({});
  const cleanupQueue = ref<TokenCleanup[]>([]);
  const historyTruncated = ref(0);
  const clone = <T>(value: T): T => JSON.parse(JSON.stringify(value));
  // A slice of packed cell text can retain its entire row. Persistent edits must
  // own their short values; large fields use the original, unpacked representation.
  const retainText = (value: string | null): string | null => value === null || value.length > 4096
    ? value : clone(value);
  const retainMutation = (value: ResultMutationValue): ResultMutationValue => value.kind === "text"
    ? { kind: "text", value: retainText(value.value)! } : { ...value };
  const cellKey = (value: ResultCellEdit) => `${value.rowId ?? `row:${value.rowIndex}`}:${value.columnIndex}`;
  function state(current: ResultEditSession): EditState {
    return clone({ cells: current.cells, inserts: current.inserts, deletes: current.deletes });
  }
  function tokens(current: ResultEditSession): Map<string, TokenCleanup> {
    const result = new Map<string, TokenCleanup>();
    const collect = (snapshot: EditState) => {
      for (const cell of snapshot.cells) if (cell.draftMutation?.kind === "largeValueToken") {
        const token = cell.draftMutation.value;
        result.set(token, { editorId: current.editorId, executionId: current.executionId,
          resultIndex: current.resultIndex, columnIndex: cell.columnIndex, token });
      }
      for (const insert of snapshot.inserts) for (const cell of insert.values)
        if (cell.value.kind === "largeValueToken") result.set(cell.value.value, {
          editorId: current.editorId, executionId: current.executionId, resultIndex: current.resultIndex,
          columnIndex: cell.columnIndex, token: cell.value.value });
    };
    collect(current);
    for (const entry of histories.value[key(current.editorId, current.executionId, current.resultIndex)] ?? []) {
      collect(entry.before); collect(entry.after);
    }
    return result;
  }
  function collectReleased(current: ResultEditSession, previous: Map<string, TokenCleanup>): void {
    const retained = tokens(current);
    cleanupQueue.value.push(...[...previous].filter(([token]) => !retained.has(token)).map(([, item]) => item));
  }
  function drainCleanup(): TokenCleanup[] { return cleanupQueue.value.splice(0); }
  function clearHistory(current: ResultEditSession): void {
    delete histories.value[key(current.editorId, current.executionId, current.resultIndex)];
  }
  function canUndo(editorId: string, executionId: string, resultIndex: number): boolean {
    return Boolean(histories.value[key(editorId, executionId, resultIndex)]?.length);
  }
  function record(current: ResultEditSession, before: EditState, values: HistoryEntry["values"] = [],
                  deletedRow?: Array<string | null>): void {
    const after = state(current);
    const changed = <T>(a: T[], b: T[], identity: (item: T) => string) => {
      const old = new Map(a.map((item) => [identity(item), JSON.stringify(item)]));
      const next = new Map(b.map((item) => [identity(item), JSON.stringify(item)]));
      return new Set([...old.keys(), ...next.keys()].filter((id) => old.get(id) !== next.get(id)));
    };
    const cells = changed(before.cells, after.cells, cellKey);
    const inserts = changed(before.inserts, after.inserts, (item) => item.rowId);
    const deletes = changed(before.deletes, after.deletes, (item) => item.rowId);
    if (!cells.size && !inserts.size && !deletes.size) return;
    const reduce = (value: EditState): EditState => ({ cells: value.cells.filter((item) => cells.has(cellKey(item))),
      inserts: value.inserts.filter((item) => inserts.has(item.rowId)), deletes: value.deletes.filter((item) => deletes.has(item.rowId)) });
    const entry: HistoryEntry = { before: reduce(before), after: reduce(after),
      values: values.map(item => ({ ...item, value: retainText(item.value) })), deletedRow, bytes: 0 };
    entry.bytes = new TextEncoder().encode(JSON.stringify(entry)).length;
    const id = key(current.editorId, current.executionId, current.resultIndex);
    const history = histories.value[id] ?? (histories.value[id] = []);
    history.push(entry);
    let bytes = history.reduce((sum, item) => sum + item.bytes, 0);
    let trimmed = false;
    while (history.length > MAX_EDIT_HISTORY || bytes > MAX_EDIT_HISTORY_BYTES) {
      bytes -= history.shift()!.bytes; trimmed = true;
    }
    if (trimmed) historyTruncated.value++;
  }


  function key(editorId: string, executionId: string, resultIndex: number): string {
    return `${editorId}:${executionId}:${resultIndex}`;
  }

  function session(editorId: string, executionId: string, resultIndex: number,
                   create = false): ResultEditSession | undefined {
    const id = key(editorId, executionId, resultIndex);
    if (!sessions.value[id] && create) {
      sessions.value = { ...sessions.value, [id]: {
        editorId, executionId, resultIndex, unlocked: false, cells: [], inserts: [], deletes: [], nextSequence: 1
      } };
    }
    return sessions.value[id];
  }

  function setUnlocked(editorId: string, executionId: string, resultIndex: number, unlocked: boolean): void {
    const current = session(editorId, executionId, resultIndex, true);
    if (current) {
      const previous = tokens(current);
      current.unlocked = unlocked;
      if (!unlocked) clearHistory(current);
      collectReleased(current, previous);
    }
  }

  function stageCore(editorId: string, executionId: string, resultIndex: number, rowIndex: number,
                 columnIndex: number, currentValue: string | null, value: string | null,
                 rowId?: string,
                 lookup?: EditLookup): void {
    const current = session(editorId, executionId, resultIndex, true);
    if (!current) return;
    const inserted = rowId ? lookup ? lookup.inserts.get(rowId)
      : current.inserts.find((item) => item.rowId === rowId && item.status === "draft") : undefined;
    if (inserted) {
      const next: ResultMutationValue = value === null ? { kind: "null" } : { kind: "text", value: retainText(value)! };
      const existing = lookup ? lookup.values.get(inserted.rowId)?.get(columnIndex)
        : inserted.values.find(item => item.columnIndex === columnIndex);
      if (existing) existing.value = next;
      else {
        const item = { columnIndex, value: next }; inserted.values.push(item);
        lookup?.values.get(inserted.rowId)?.set(columnIndex, item);
      }
      inserted.sequence = current.nextSequence++;
      return;
    }
    const identity = `${rowId ?? `row:${rowIndex}`}:${columnIndex}`;
    let cell = lookup ? lookup.cells.get(identity) : current.cells.find((item) => (rowId ? item.rowId === rowId : item.rowIndex === rowIndex)
      && item.columnIndex === columnIndex);
    if (!cell) {
      const original = retainText(currentValue);
      cell = { rowId, rowIndex, columnIndex, originalValue: original,
        confirmedValue: original, draftValue: retainText(value), sequence: current.nextSequence++ };
      current.cells.push(cell);
      lookup?.cells.set(identity, cell);
    } else {
      cell.draftValue = retainText(value);
      cell.draftMutation = undefined;
      cell.error = undefined;
      cell.sequence = current.nextSequence++;
    }
    if (!lookup && cell.draftValue === cell.confirmedValue && cell.confirmedValue === cell.originalValue) {
      current.cells = current.cells.filter((item) => item !== cell);
    }
  }

  function stageMutationCore(editorId: string, executionId: string, resultIndex: number, rowIndex: number,
                         columnIndex: number, currentValue: string | null, value: ResultMutationValue,
                         rowId?: string, lookup?: EditLookup): void {
    const current = session(editorId, executionId, resultIndex, true);
    if (!current) return;
    const inserted = rowId ? lookup ? lookup.inserts.get(rowId) : current.inserts.find(item => item.rowId === rowId && item.status === "draft") : undefined;
    if (inserted) {
      const existing = lookup ? lookup.values.get(inserted.rowId)?.get(columnIndex) : inserted.values.find(item => item.columnIndex === columnIndex);
      if (existing) existing.value = retainMutation(value);
      else {
        const item = { columnIndex, value: retainMutation(value) }; inserted.values.push(item);
        lookup?.values.get(inserted.rowId)?.set(columnIndex, item);
      }
      inserted.sequence = current.nextSequence++;
      return;
    }
    const identity = `${rowId ?? `row:${rowIndex}`}:${columnIndex}`;
    let cell = lookup ? lookup.cells.get(identity) : current.cells.find(item => (rowId ? item.rowId === rowId : item.rowIndex === rowIndex)
      && item.columnIndex === columnIndex);
    if (!cell) {
      const original = retainText(currentValue);
      cell = { rowId, rowIndex, columnIndex, originalValue: original,
        confirmedValue: original, draftValue: original, sequence: current.nextSequence++ };
      current.cells.push(cell);
      lookup?.cells.set(identity, cell);
    }
    cell.draftMutation = retainMutation(value);
    cell.error = undefined;
    cell.sequence = current.nextSequence++;
  }

  function addInsertCore(editorId: string, executionId: string, resultIndex: number, rowId: string,
                     rowIndex: number, editableColumnIndices: number[],
                     options: { origin?: "blank" | "clone";
                       values?: Array<{ columnIndex: number; value: ResultMutationValue }> } = {}):
    ResultInsertEdit | undefined {
    const current = session(editorId, executionId, resultIndex, true);
    if (!current) return undefined;
    const inserted: ResultInsertEdit = {
      operationId: crypto.randomUUID(), rowId, rowIndex, origin: options.origin ?? "blank",
      status: "draft", sequence: current.nextSequence++,
      values: (options.values ?? editableColumnIndices.map((columnIndex) => ({
        columnIndex, value: { kind: "default" } as ResultMutationValue
      }))).map((item) => ({ columnIndex: item.columnIndex, value: retainMutation(item.value) }))
    };
    current.inserts.push(inserted);
    return inserted;
  }

  function markDeleteCore(editorId: string, executionId: string, resultIndex: number, rowId: string,
                      rowIndex: number, row: Array<string | null>): "deleted" | "cancelled-insert" {
    const current = session(editorId, executionId, resultIndex, true);
    if (!current) return "deleted";
    const inserted = current.inserts.find((item) => item.rowId === rowId && item.status === "draft");
    if (inserted) {
      current.inserts = current.inserts.filter((item) => item !== inserted);
      current.cells = current.cells.filter((item) => item.rowId !== rowId);
      return "cancelled-insert";
    }
    const existing = current.deletes.find((item) => item.rowId === rowId);
    if (!existing) current.deletes.push({ operationId: crypto.randomUUID(), rowId, rowIndex,
      row: [...row], status: "draft", sequence: current.nextSequence++ });
    return "deleted";
  }

  function isDeleted(editorId: string, executionId: string, resultIndex: number, rowId?: string): boolean {
    return Boolean(rowId && session(editorId, executionId, resultIndex)?.deletes
      .some((item) => item.rowId === rowId));
  }

  function cellState(editorId: string, executionId: string, resultIndex: number,
                     rowIndex: number, columnIndex: number): "pending" | "posted" | "error" | undefined {
    const cell = session(editorId, executionId, resultIndex)?.cells.find(
      (item) => item.rowIndex === rowIndex && item.columnIndex === columnIndex);
    if (!cell) return undefined;
    if (cell.error) return "error";
    return cell.draftMutation || cell.draftValue !== cell.confirmedValue ? "pending"
      : cell.appliedMutation || cell.confirmedValue !== cell.originalValue ? "posted" : undefined;
  }

  function operations(current: ResultEditSession, pendingOnly = true): ResultEditOperation[] {
    const result: ResultEditOperation[] = [];
    const deleted = new Set(current.deletes.map((item) => item.rowId));
    const grouped = new Map<string, ResultCellEdit[]>();
    for (const cell of current.cells) {
      if ((!cell.draftMutation && cell.draftValue === cell.confirmedValue)
          || cell.rowId && deleted.has(cell.rowId)) continue;
      const identity = cell.rowId || `row:${cell.rowIndex}`;
      grouped.set(identity, [...(grouped.get(identity) ?? []), cell]);
    }
    for (const [identity, cells] of grouped) result.push({
      operationId: `update:${identity}`, kind: "update", rowId: cells[0].rowId,
      rowIndex: cells[0].rowIndex, sequence: Math.min(...cells.map((item) => item.sequence ?? 0)),
      values: cells.map((cell) => ({ columnIndex: cell.columnIndex,
        value: cell.draftMutation ?? (cell.draftValue === null
          ? { kind: "null" } : { kind: "text", value: cell.draftValue }) }))
    });
    for (const insert of current.inserts) if (!pendingOnly || insert.status === "draft") result.push({
      operationId: insert.operationId, kind: "insert", rowId: insert.rowId, rowIndex: insert.rowIndex,
      sequence: insert.sequence, values: insert.values.map((item) => ({ ...item }))
    });
    for (const deletion of current.deletes) if (!pendingOnly || deletion.status === "draft") result.push({
      operationId: deletion.operationId, kind: "delete", rowId: deletion.rowId,
      rowIndex: deletion.rowIndex, sequence: deletion.sequence, values: []
    });
    return result.sort((left, right) => left.sequence - right.sequence);
  }

  function pending(editorId?: string): ResultCellEdit[] {
    return Object.values(sessions.value).filter((item) => !editorId || item.editorId === editorId)
      .flatMap((item) => item.cells.filter((cell) => Boolean(cell.draftMutation)
        || cell.draftValue !== cell.confirmedValue));
  }
  function pendingOperationCount(editorId?: string): number {
    return Object.values(sessions.value).filter((item) => !editorId || item.editorId === editorId)
      .reduce((count, item) => count + operations(item).length, 0);
  }
  function appliedOperationCount(editorId?: string): number {
    return Object.values(sessions.value).filter((item) => !editorId || item.editorId === editorId)
      .reduce((count, item) => count + item.inserts.filter((value) => value.status === "applied").length
        + item.deletes.filter((value) => value.status === "applied").length
        + new Set(item.cells.filter((cell) => cell.appliedMutation || cell.confirmedValue !== cell.originalValue)
          .map((cell) => cell.rowId || cell.rowIndex)).size, 0);
  }
  function hasPending(editorId: string): boolean { return pendingOperationCount(editorId) > 0; }
  function hasChanges(editorId: string): boolean {
    return Object.values(sessions.value).some((item) => item.editorId === editorId && (
      item.inserts.length > 0 || item.deletes.length > 0 || item.cells.some(
        (cell) => Boolean(cell.draftMutation || cell.appliedMutation)
          || cell.draftValue !== cell.originalValue || cell.confirmedValue !== cell.originalValue)));
  }

  function markPosted(editorId: string, executionId: string, resultIndex: number,
                      operationIds?: string[]): void {
    const current = session(editorId, executionId, resultIndex);
    if (!current) return;
    const previous = tokens(current);
    clearHistory(current);
    const applied = new Set(operationIds ?? operations(current).map((item) => item.operationId));
    for (const cell of current.cells) if (applied.has(`update:${cell.rowId || `row:${cell.rowIndex}`}`)) {
      cell.confirmedValue = cell.draftValue;
      cell.appliedMutation = Boolean(cell.draftMutation) || cell.appliedMutation;
      cell.draftMutation = undefined;
      cell.error = undefined;
    }
    for (const insert of current.inserts) if (applied.has(insert.operationId)) insert.status = "applied";
    for (const deletion of current.deletes) if (applied.has(deletion.operationId)) deletion.status = "applied";
    collectReleased(current, previous);
  }

  function setOperationError(editorId: string, executionId: string, resultIndex: number,
                             operationId: string, columnIndex: number | undefined, message: string): void {
    const current = session(editorId, executionId, resultIndex);
    if (!current || !operationId.startsWith("update:")) return;
    const identity = operationId.slice("update:".length);
    for (const cell of current.cells) if ((cell.rowId || `row:${cell.rowIndex}`) === identity
      && (columnIndex === undefined || cell.columnIndex === columnIndex)) cell.error = message;
  }

  function stage(editorId: string, executionId: string, resultIndex: number, rowIndex: number,
                 columnIndex: number, currentValue: string | null, value: string | null, rowId?: string): void {
    stageBatch(editorId, executionId, resultIndex, [{ rowIndex, columnIndex, currentValue, value, rowId }]);
  }
  function wouldStage(editorId: string, executionId: string, resultIndex: number, cell: BatchCellChange, lookup?: EditLookup): boolean {
    const current = session(editorId, executionId, resultIndex);
    const insert = lookup ? lookup.inserts.get(cell.rowId ?? "")
      : current?.inserts.find(item => item.rowId === cell.rowId && item.status === "draft");
    const draft = lookup ? lookup.cells.get(`${cell.rowId ?? `row:${cell.rowIndex}`}:${cell.columnIndex}`)
      : current?.cells.find(item => (cell.rowId ? item.rowId === cell.rowId : item.rowIndex === cell.rowIndex)
        && item.columnIndex === cell.columnIndex);
    const mutation = (insert ? (lookup ? lookup.values.get(insert.rowId)?.get(cell.columnIndex) : insert.values.find(item => item.columnIndex === cell.columnIndex))?.value ?? { kind: "default" } : undefined)
      ?? draft?.draftMutation;
    if (cell.mutation) return mutation ? JSON.stringify(mutation) !== JSON.stringify(cell.mutation)
      : cell.mutation.kind !== "null" || cell.currentValue !== null;
    if (mutation) return JSON.stringify(mutation) !== JSON.stringify(cell.value === null
      ? { kind: "null" } : { kind: "text", value: cell.value });
    return cell.currentValue !== cell.value;
  }
  function stageBatch(editorId: string, executionId: string, resultIndex: number, cells: BatchCellChange[],
                      inserts: Array<{ rowId: string; rowIndex: number }> = []): void {
    const current = session(editorId, executionId, resultIndex, true)!;
    const previous = tokens(current); const before = state(current);
    for (const seed of inserts) {
      // Omitted insert fields are DEFAULT in SQL; avoid materializing every column of a wide table.
      const insert = addInsertCore(editorId, executionId, resultIndex, seed.rowId, seed.rowIndex, []);
      if (insert) insert.pasteCreated = true;
    }
    const draftInserts = current.inserts.filter(item => item.status === "draft");
    const lookup: EditLookup = { cells: new Map(current.cells.map(cell => [cellKey(cell), cell])),
      inserts: new Map(draftInserts.map(item => [item.rowId, item])),
      values: new Map(draftInserts.map(item => [item.rowId, new Map(item.values.map(value => [value.columnIndex, value]))])) };
    const changed = cells.filter(cell => wouldStage(editorId, executionId, resultIndex, cell, lookup));
    if (!changed.length && !inserts.length) return;
    for (const cell of changed) {
      if (cell.mutation) {
        stageMutationCore(editorId, executionId, resultIndex, cell.rowIndex,
          cell.columnIndex, cell.currentValue, cell.mutation, cell.rowId, lookup);
        const draft = lookup.cells.get(`${cell.rowId ?? `row:${cell.rowIndex}`}:${cell.columnIndex}`);
        if (draft) draft.draftValue = cell.value;
      } else stageCore(editorId, executionId, resultIndex, cell.rowIndex,
        cell.columnIndex, cell.currentValue, cell.value, cell.rowId, lookup);
    }
    current.cells = current.cells.filter(cell => cell.draftMutation || cell.appliedMutation
      || cell.draftValue !== cell.confirmedValue || cell.confirmedValue !== cell.originalValue);
    const newIds = new Set(inserts.map(insert => insert.rowId));
    record(current, before, changed.filter(cell => !cell.rowId || !newIds.has(cell.rowId)).map(cell => ({
      rowId: cell.rowId, rowIndex: cell.rowIndex, columnIndex: cell.columnIndex, value: cell.currentValue })));
    collectReleased(current, previous);
  }
  function stageMutation(editorId: string, executionId: string, resultIndex: number, rowIndex: number,
                         columnIndex: number, currentValue: string | null, value: ResultMutationValue, rowId?: string): void {
    const current = session(editorId, executionId, resultIndex, true)!;
    const insert = current.inserts.find(item => item.rowId === rowId && item.status === "draft");
    const existing = insert?.values.find(item => item.columnIndex === columnIndex)?.value
      ?? current.cells.find(item => (rowId ? item.rowId === rowId : item.rowIndex === rowIndex)
        && item.columnIndex === columnIndex)?.draftMutation;
    if (JSON.stringify(existing) === JSON.stringify(value)) return;
    const previous = tokens(current); const before = state(current);
    stageMutationCore(editorId, executionId, resultIndex, rowIndex, columnIndex, currentValue, value, rowId);
    record(current, before, [{ rowId, rowIndex, columnIndex, value: currentValue }]);
    collectReleased(current, previous);
  }
  function addInsert(...args: Parameters<typeof addInsertCore>): ResultInsertEdit | undefined {
    const current = session(args[0], args[1], args[2], true)!;
    const previous = tokens(current); const before = state(current);
    const result = addInsertCore(...args); record(current, before); collectReleased(current, previous);
    return result;
  }
  function markDelete(...args: Parameters<typeof markDeleteCore>): "deleted" | "cancelled-insert" {
    const current = session(args[0], args[1], args[2], true)!;
    const previous = tokens(current); const before = state(current);
    const result = markDeleteCore(...args); record(current, before, [], args[5]); collectReleased(current, previous);
    return result;
  }
  function undo(editorId: string, executionId: string, resultIndex: number): UndoResult {
    const current = session(editorId, executionId, resultIndex);
    if (!current) return undefined;
    const previous = tokens(current);
    const entry = histories.value[key(editorId, executionId, resultIndex)]?.pop();
    if (!entry) return undefined;
    const removedInserts = entry.after.inserts.filter((item) => !entry.before.inserts.some((old) => old.rowId === item.rowId));
    const restoredInserts = entry.before.inserts.filter((item) => !entry.after.inserts.some((next) => next.rowId === item.rowId));
    const restore = <T>(values: T[], before: T[], after: T[], identity: (item: T) => string): T[] => {
      const ids = new Set([...before, ...after].map(identity));
      return [...values.filter((item) => !ids.has(identity(item))), ...clone(before)];
    };
    current.cells = restore(current.cells, entry.before.cells, entry.after.cells, cellKey);
    current.inserts = restore(current.inserts, entry.before.inserts, entry.after.inserts, (item) => item.rowId);
    current.deletes = restore(current.deletes, entry.before.deletes, entry.after.deletes, (item) => item.rowId);
    collectReleased(current, previous);
    if (!entry.values.length && removedInserts.length === 1 && !restoredInserts.length) {
      const insert = removedInserts[0];
      return { kind: "insert", rowId: insert.rowId, largeValues: [] };
    }
    if (!entry.values.length && !removedInserts.length && !restoredInserts.length && entry.after.deletes.length === 1)
      return { kind: "delete", rowId: entry.after.deletes[0].rowId };
    return { kind: "batch", cells: entry.values, removedInserts: removedInserts.map((item) => item.rowId),
      restoredInserts: restoredInserts.map((item) => ({ rowId: item.rowId, rowIndex: item.rowIndex,
        row: entry.deletedRow ?? [] })) };
  }

  function discardPending(editorId: string): DiscardedResultDrafts {
    const discarded: DiscardedResultDrafts = { cells: [], inserts: [], largeValues: [] };
    for (const current of Object.values(sessions.value)) {
      if (current.editorId !== editorId) continue;
      const previous = tokens(current);
      clearHistory(current);
      for (const cell of current.cells) {
        if (!cell.draftMutation && cell.draftValue === cell.confirmedValue) continue;
        discarded.cells.push({ executionId: current.executionId, resultIndex: current.resultIndex,
          rowIndex: cell.rowIndex, columnIndex: cell.columnIndex, value: cell.confirmedValue });
        if (cell.draftMutation?.kind === "largeValueToken") discarded.largeValues.push({
          executionId: current.executionId, resultIndex: current.resultIndex,
          columnIndex: cell.columnIndex, token: cell.draftMutation.value
        });
        cell.draftMutation = undefined;
        cell.draftValue = cell.confirmedValue;
        cell.error = undefined;
      }
      current.cells = current.cells.filter((cell) => cell.appliedMutation
        || cell.confirmedValue !== cell.originalValue);
      for (const insert of current.inserts.filter((item) => item.status === "draft")) {
        discarded.inserts.push({ executionId: current.executionId,
          resultIndex: current.resultIndex, rowId: insert.rowId });
        for (const value of insert.values) if (value.value.kind === "largeValueToken") {
          discarded.largeValues.push({ executionId: current.executionId,
            resultIndex: current.resultIndex, columnIndex: value.columnIndex, token: value.value.value });
        }
      }
      current.inserts = current.inserts.filter((item) => item.status === "applied");
      current.deletes = current.deletes.filter((item) => item.status === "applied");
      collectReleased(current, previous);
    }
    return discarded;
  }

  function restoreWithExecution(editorId: string, mode: "confirmed" | "original"):
    Array<{ executionId: string; resultIndex: number; rowIndex: number; columnIndex: number; value: string | null }> {
    const restored: Array<{ executionId: string; resultIndex: number; rowIndex: number; columnIndex: number; value: string | null }> = [];
    for (const current of Object.values(sessions.value)) {
      if (current.editorId !== editorId) continue;
      for (const cell of current.cells) restored.push({ executionId: current.executionId, resultIndex: current.resultIndex,
        rowIndex: cell.rowIndex, columnIndex: cell.columnIndex,
        value: mode === "confirmed" ? cell.confirmedValue : cell.originalValue });
    }
    return restored;
  }
  function restore(editorId: string, mode: "confirmed" | "original"):
    Array<{ resultIndex: number; rowIndex: number; columnIndex: number; value: string | null }> {
    return restoreWithExecution(editorId, mode).map(({ executionId: _executionId, ...cell }) => cell);
  }

  function finishEditor(editorId: string): void {
    for (const current of Object.values(sessions.value)) if (current.editorId === editorId) {
      const previous = tokens(current); clearHistory(current);
      cleanupQueue.value.push(...previous.values());
    }
    sessions.value = Object.fromEntries(Object.entries(sessions.value)
      .filter(([, current]) => current.editorId !== editorId));
  }
  function finishExecution(editorId: string, executionId: string): void {
    for (const current of Object.values(sessions.value)) if (current.editorId === editorId && current.executionId === executionId) {
      const previous = tokens(current); clearHistory(current); cleanupQueue.value.push(...previous.values());
    }
    sessions.value = Object.fromEntries(Object.entries(sessions.value)
      .filter(([, current]) => current.editorId !== editorId || current.executionId !== executionId));
  }
  function clear(): void {
    for (const current of Object.values(sessions.value)) cleanupQueue.value.push(...tokens(current).values());
    sessions.value = {}; histories.value = {};
  }

  return { sessions, histories, cleanupQueue, historyTruncated, drainCleanup, canUndo, wouldStage, stageBatch, session, setUnlocked, stage, stageMutation, addInsert, markDelete, isDeleted, cellState,
    operations, pending, pendingOperationCount, appliedOperationCount, hasPending, hasChanges,
    markPosted, setOperationError, undo, discardPending, restore, restoreWithExecution, finishEditor, finishExecution, clear };
});
