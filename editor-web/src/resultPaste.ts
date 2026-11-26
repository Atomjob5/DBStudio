import type { QueryMutationColumn } from "./types";
import { mutationPhysicalKey } from "./resultGrid";

export const MAX_PASTE_BYTES = 5 * 1024 * 1024;
export const MAX_PASTE_CELLS = 10_000;
export type PasteValue = string | null;
export interface GridClipboard {
  version: 1;
  rows: PasteValue[][];
  headers?: string[];
  rectangular: boolean;
}
export interface PasteCell {
  rowIndex: number; rowId: string; columnIndex: number;
  value: PasteValue; previous: PasteValue; displayRow: number; displayColumn: number;
  label: string; typeName?: string; clob?: boolean; inserted?: boolean;
}
export interface PasteContext {
  rows: Array<{ sourceIndex: number; rowId: string; cells: PasteValue[] }>;
  columns: Array<{ index: number; label: string; typeName?: string }>;
  selected: Array<{ row: number; column: number }>;
  editable: (row: number, column: number) => boolean;
  metadata: QueryMutationColumn[];
  emptyStringIsNull?: boolean;
  insertSupported?: boolean;
  sourceRowCount?: number;
  columnCount?: number;
  maxLobBytes?: number;
}
export function checkClipboardSize(text: string, html = ""): void {
  if (new TextEncoder().encode(text).length + new TextEncoder().encode(html).length > MAX_PASTE_BYTES)
    throw new Error("剪贴板超过 5 MiB，请缩小粘贴范围");
}

/** Delimited records, with strict field quoting. Never normalizes field whitespace. */
export function parsePasteText(text: string, delimiter: string | null): string[][] {
  if (delimiter !== null && (!delimiter || /[\r\n"]/.test(delimiter))) throw new Error("请输入不包含换行或双引号的分隔符");
  checkClipboardSize(text);
  const rows: string[][] = []; let row: string[] = []; let field = "";
  let quoted = false; let closed = false; let ended = false;
  let fields = 0;
  const pushField = () => {
    if (++fields > MAX_PASTE_CELLS) throw new Error("最多粘贴 10,000 个单元格，请缩小范围");
    row.push(field); field = ""; closed = false;
  };
  for (let i = 0; i < text.length;) {
    const c = text[i]; ended = false;
    if (quoted) {
      if (c === '"') {
        if (text[i + 1] === '"') { field += '"'; i += 2; }
        else { quoted = false; closed = true; i++; }
      } else { field += c; i++; }
      continue;
    }
    if (delimiter !== null && text.startsWith(delimiter, i)) { pushField(); i += delimiter.length; continue; }
    if (c === "\r" || c === "\n") {
      pushField(); rows.push(row); row = [];
      if (rows.length > MAX_PASTE_CELLS) throw new Error("最多粘贴 10,000 个单元格，请缩小范围");
      i += c === "\r" && text[i + 1] === "\n" ? 2 : 1; ended = true; continue;
    }
    if (closed) throw new Error("包裹引号后只能是分隔符或换行");
    if (c === '"' && field === "") { quoted = true; i++; }
    else { field += c; i++; }
  }
  if (quoted) throw new Error("存在未闭合的双引号");
  if (!ended || !rows.length) { pushField(); rows.push(row); }
  validateMatrix(rows);
  return rows;
}
export function hasTabDelimiter(text: string): boolean {
  let quoted = false; let start = true;
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (quoted && c === '"' && text[i + 1] === '"') { i++; continue; }
    if (c === '"' && (quoted || start)) { quoted = !quoted; start = false; continue; }
    if (!quoted && c === "\t") return true;
    if (!quoted) start = c === "\r" || c === "\n";
  }
  return false;
}
export function validateMatrix(rows: PasteValue[][]): void {
  const width = rows[0]?.length ?? 0;
  if (!rows.length || !width) throw new Error("没有可粘贴的数据");
  if (rows.length * width > MAX_PASTE_CELLS) throw new Error("最多粘贴 10,000 个单元格，请缩小范围");
  if (rows.some((row) => row.length !== width)) throw new Error("各行字段数不一致，请检查分隔符");
}
export interface PasteNewRow { rowIndex: number; rowId: string; cells: PasteValue[] }
export interface PastePlan { cells: PasteCell[]; inserts: PasteNewRow[] }
export function planPaste(matrix: PasteValue[][], context: PasteContext): PastePlan {
  validateMatrix(matrix);
  if (!context.selected.length) throw new Error("请选择目标单元格");
  const firstRow = Math.min(...context.selected.map(cell => cell.row));
  const firstColumn = Math.min(...context.selected.map(cell => cell.column));
  const scalar = matrix.length === 1 && matrix[0].length === 1;
  const points = scalar ? context.selected.map(cell => ({ ...cell, value: matrix[0][0] }))
    : matrix.flatMap((row, r) => row.map((value, c) => ({ row: firstRow + r, column: firstColumn + c, value })));
  if (points.length > MAX_PASTE_CELLS) throw new Error("最多粘贴 10,000 个单元格，请缩小范围");
  const needed = Math.max(0, Math.max(...points.map(point => point.row)) + 1 - context.rows.length);
  if (needed && !context.insertSupported) throw new Error("当前结果不支持新增行，无法补足粘贴范围");
  const sourceCount = context.sourceRowCount ?? context.rows.length;
  const columnCount = context.columnCount ?? Math.max(...context.columns.map(column => column.index)) + 1;
  const inserts: PasteNewRow[] = Array.from({ length: needed }, (_, i) => ({
    rowIndex: sourceCount + i, rowId: `draft:${crypto.randomUUID()}`, cells: Array(columnCount).fill(null)
  }));
  const metadata = new Map(context.metadata.map(column => [column.resultIndex, column]));
  const firstByPhysical = new Map<string, number>();
  const canonicalByIndex = new Map<number, number>();
  for (const column of [...context.metadata].sort((left, right) => left.resultIndex - right.resultIndex)) {
    const physical = mutationPhysicalKey(column);
    if (!physical) continue;
    if (!firstByPhysical.has(physical)) firstByPhysical.set(physical, column.resultIndex);
    canonicalByIndex.set(column.resultIndex, firstByPhysical.get(physical)!);
  }
  const seenByRowAndCanonical = new Map<string, PasteCell>();
  const cells: PasteCell[] = [];
  for (const point of points) {
    const existing = context.rows[point.row];
    const inserted = inserts[point.row - context.rows.length];
    const row = existing ?? (inserted && { sourceIndex: inserted.rowIndex, rowId: inserted.rowId, cells: inserted.cells });
    const column = context.columns[point.column];
    const at = `第 ${point.row + 1} 行、第 ${point.column + 1} 列`;
    if (!row || !column) throw new Error(`${at}超出当前展示列范围，请缩小范围`);
    const meta = metadata.get(column.index);
    if (!meta || meta.editable === false || meta.generated
        || (!inserted && !context.editable(row.sourceIndex, column.index))
        || ["raw", "blob", "complex"].includes(meta.typeFamily ?? ""))
      throw new Error(`${at}（${column.label}）不可批量编辑`);
    const value = point.value === "" && context.emptyStringIsNull ? null : point.value;
    if (value !== null && meta.enumValues?.length && !meta.enumValues.includes(value))
      throw new Error(`${at}（${column.label}）不在允许的枚举值中`);
    const clob = meta.typeFamily === "clob";
    if (clob && value !== null && new TextEncoder().encode(value).length > (context.maxLobBytes ?? MAX_PASTE_BYTES))
      throw new Error(`${at}（${column.label}）超过可编辑大字段上限`);
    const canonicalIndex = canonicalByIndex.get(column.index) ?? column.index;
    const dedupKey = `${row.rowId}:${canonicalIndex}`;
    const duplicate = seenByRowAndCanonical.get(dedupKey);
    if (duplicate) {
      if (duplicate.value !== value) throw new Error(`${at}（${column.label}）与同一物理字段的其他粘贴值冲突`);
      continue;
    }
    const cell: PasteCell = { rowIndex: row.sourceIndex, rowId: row.rowId, columnIndex: canonicalIndex,
      value, previous: row.cells[canonicalIndex] ?? null, displayRow: point.row, displayColumn: point.column,
      label: column.label, typeName: column.typeName, clob, inserted: !!inserted };
    seenByRowAndCanonical.set(dedupKey, cell);
    cells.push(cell);
  }
  return { cells, inserts };
}
export function pasteValueLabel(value: PasteValue): string {
  return value === null ? "⟨NULL⟩" : value === "" ? "⟨空字符串⟩" : /^\s+$/.test(value) ? `⟨空白 ${value.length} 字符⟩` : value;
}
const escapeHtml = (value: string) => value.replace(/&/g, "&amp;").replace(/</g, "&lt;")
  .replace(/>/g, "&gt;").replace(/"/g, "&quot;");
export function gridClipboardHtml(data: GridClipboard): string {
  const header = data.headers ? `<thead><tr>${data.headers.map(value => `<th>${escapeHtml(value)}</th>`).join("")}</tr></thead>` : "";
  return `<table data-dbstudio-grid="${escapeHtml(JSON.stringify(data))}">${header}<tbody>${data.rows.map((row) =>
    `<tr>${row.map((value) => `<td>${escapeHtml(value ?? "NULL")}</td>`).join("")}</tr>`).join("")}</tbody></table>`;
}
export function readGridClipboard(html: string): GridClipboard | undefined {
  if (!html) return undefined;
  checkClipboardSize("", html);
  const template = document.createElement("template");
  template.innerHTML = html; // Inert: never attach clipboard HTML to the document.
  const raw = template.content.querySelector("table[data-dbstudio-grid]")
    ?.getAttribute("data-dbstudio-grid");
  if (!raw) return undefined;
  let data: GridClipboard;
  try { data = JSON.parse(raw); } catch { throw new Error("应用剪贴板数据损坏，请重新复制"); }
  if (data?.version !== 1 || typeof data.rectangular !== "boolean" || !Array.isArray(data.rows)
      || data.rows.some((row) => !Array.isArray(row) || row.some((value) => value !== null && typeof value !== "string"))
      || data.headers !== undefined && (!Array.isArray(data.headers) || data.headers.some((header) => typeof header !== "string")))
    throw new Error("应用剪贴板格式不受支持，请重新复制");
  if (!data.rectangular) throw new Error("请重新复制连续矩形区域");
  validateMatrix(data.rows);
  if (data.headers && data.headers.length !== data.rows[0].length) throw new Error("剪贴板列名数量不匹配");
  return data;
}
