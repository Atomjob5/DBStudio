import { describe, expect, it } from "vitest";
import { checkClipboardSize, gridClipboardHtml, hasTabDelimiter, MAX_PASTE_BYTES, parsePasteText, planPaste,
  readGridClipboard, type PasteContext } from "./resultPaste";
import { copyGrid } from "./resultGrid";
const context = (selected = [{ row: 0, column: 0 }]): PasteContext => ({
  rows: [{ sourceIndex: 8, rowId: "r8", cells: ["001", null, "hidden"] },
    { sourceIndex: 2, rowId: "r2", cells: ["002", "old", "hidden"] }],
  columns: [{ index: 1, label: "name" }, { index: 0, label: "id" }], selected,
  editable: () => true, metadata: [0, 1].map(resultIndex => ({ resultIndex, name: String(resultIndex),
    quotedName: String(resultIndex), jdbcType: 12, typeFamily: "text", nullable: true }))
});
describe("grid paste parsing and clipboard", () => {
  it("preserves exact strings, quoted delimiters, escaped quotes and quoted newlines", () => {
    expect(parsePasteText('001\t"a\tb"\t"say ""hi"""\r\n9007199254740993\t"a\nb"\t 中文 \r\n', "\t"))
      .toEqual([["001", "a\tb", 'say "hi"'], ["9007199254740993", "a\nb", " 中文 "]]);
  });
  it("supports literal multi-character delimiters and retains empty fields", () => {
    expect(parsePasteText('a||"b||c"||||\n', "||")).toEqual([["a", "b||c", "", ""]]);
    expect(parsePasteText("a\n\n", "\t")).toEqual([["a"], [""]]);
    expect(parsePasteText("", "\t")).toEqual([[""]]);
  });
  it.each(['"unclosed', '"closed"x', 'a\tb\nc'])("rejects malformed input %s", text => {
    expect(() => parsePasteText(text, "\t")).toThrow();
  });
  it("detects only unquoted tabs", () => {
    expect(hasTabDelimiter('"a\tb"')).toBe(false);
    expect(hasTabDelimiter('"a\tb"\tc')).toBe(true);
    expect(hasTabDelimiter('a,b')).toBe(false);
  });
  it("bounds clipboard bytes and matrix cells", () => {
    expect(() => checkClipboardSize("汉".repeat(MAX_PASTE_BYTES / 3 + 1))).toThrow("5 MiB");
    expect(() => parsePasteText("a\t".repeat(10_000), "\t")).toThrow("10,000");
  });
  it("roundtrips NULL, literal NULL, newlines, markup and trailing empty records without executing HTML", () => {
    const data = { version: 1 as const, rectangular: true, headers: ["name", "value"],
      rows: [[null, "NULL"], ['<img src=x onerror="alert(1)">', "a\n\tb"], ["", ""]] };
    expect(readGridClipboard(gridClipboardHtml(data))).toEqual(data);
    expect(gridClipboardHtml(data)).toContain("<thead><tr><th>name</th><th>value</th></tr></thead>");
    expect(readGridClipboard("<table><tr><td>external</td></tr></table>")).toBeUndefined();
    expect(() => readGridClipboard('<table data-dbstudio-grid="{}"></table>')).toThrow();
  });
  it("escapes delimited copies to make external text roundtrips safe", () => {
    const values = ['a,b', 'a"b', 'a\nb', '001'];
    const copied = copyGrid(values.map((_, index) => ({ label: String(index), index })), [{ sourceIndex: 0, cells: values }], false, "comma", true);
    expect(parsePasteText(copied, ",")).toEqual([values]);
  });
});
describe("paste target planning", () => {
  it("maps displayed sorted rows and reordered visible columns to stable identities", () => {
    expect(planPaste([["new", "009"], ["next", "010"]], context()).cells.map(cell =>
      [cell.rowId, cell.rowIndex, cell.columnIndex, cell.value])).toEqual([
      ["r8", 8, 1, "new"], ["r8", 8, 0, "009"], ["r2", 2, 1, "next"], ["r2", 2, 0, "010"]]);
  });
  it("fills sparse cells with a scalar and expands matrices from the bounding top-left", () => {
    const ctx = context([{ row: 0, column: 0 }, { row: 1, column: 1 }]);
    expect(planPaste([["same"]], ctx).cells).toHaveLength(2);
    expect(planPaste([["a", "b"], ["c", "d"]], ctx).cells).toHaveLength(4);
    expect(planPaste([["a"] , ["b"]], context([{ row: 0, column: 0 }, { row: 0, column: 1 }])).cells)
      .toMatchObject([{ displayRow: 0, displayColumn: 0 }, { displayRow: 1, displayColumn: 0 }]);
  });
  it("plans only missing displayed rows as new drafts without fetching unloaded results", () => {
    const ctx = context([{ row: 1, column: 0 }]); ctx.insertSupported = true; ctx.sourceRowCount = 9; ctx.columnCount = 3;
    const plan = planPaste([["a"], ["b"], ["c"]], ctx);
    expect(plan.inserts).toHaveLength(2);
    expect(plan.inserts.map(row => row.rowIndex)).toEqual([9, 10]);
    expect(plan.inserts[0].cells).toEqual([null, null, null]);
    expect(plan.cells.map(cell => [cell.rowIndex, cell.inserted])).toEqual([[2, false], [9, true], [10, true]]);
    expect(ctx.rows).toHaveLength(2);
    ctx.insertSupported = false; expect(() => planPaste([["a"], ["b"]], ctx)).toThrow("不支持新增行");
  });
  it("rejects column overflow, generated fields and binary fields atomically", () => {
    expect(() => planPaste([["a", "b", "c"]], context())).toThrow("超出");
    const ctx = context(); ctx.editable = (_, column) => column !== 0;
    expect(() => planPaste([["a", "b"]], ctx)).toThrow("不可批量编辑");
    ctx.editable = () => true; ctx.metadata[1].typeFamily = "blob";
    expect(() => planPaste([["a"]], ctx)).toThrow("不可批量编辑");
  });
  it("allows incomplete not-null values in local drafts while retaining enum checks", () => {
    const ctx = context(); ctx.emptyStringIsNull = true; ctx.metadata[1].nullable = false;
    expect(planPaste([[""]], ctx).cells[0].value).toBeNull();
    expect(planPaste([[null]], ctx).cells[0].value).toBeNull();
    ctx.metadata[1].enumValues = ["yes"];
    expect(() => planPaste([["no"]], ctx)).toThrow("枚举");
  });
  it("accepts complete multiline CLOB text and enforces the configured byte limit", () => {
    const ctx = context(); ctx.metadata[1].typeFamily = "clob"; ctx.maxLobBytes = 100;
    expect(planPaste([["中文\nfull text"]], ctx).cells[0]).toMatchObject({ clob: true, value: "中文\nfull text" });
    ctx.maxLobBytes = 4; expect(() => planPaste([["中文"]], ctx)).toThrow("大字段上限");
  });
});
