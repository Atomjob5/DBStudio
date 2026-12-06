import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  DEFAULT_ADVANCED_EXPORT_PREFS,
  DEFAULT_EXPORT_HEADER_OPTIONS,
  cleanCommentText,
  formatExportComment,
  formatExportHeaderCell,
  formatExportOutputChip,
  loadAdvancedExportPrefs,
  parseSheetNamesInput,
  pickLongestCommentColumn,
  pickPreviewColumns,
  saveAdvancedExportPrefs,
  validateExcelSheetNames
} from "./resultExport";

describe("resultExport helpers", () => {
  beforeEach(() => {
    const store = new Map<string, string>();
    vi.stubGlobal("localStorage", {
      getItem: (key: string) => store.get(key) ?? null,
      setItem: (key: string, value: string) => { store.set(key, value); },
      removeItem: (key: string) => { store.delete(key); },
      clear: () => { store.clear(); }
    });
    Object.defineProperty(window, "localStorage", {
      value: globalThis.localStorage,
      configurable: true
    });
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("cleans newlines and formats long comments under smart, truncate and full policies", () => {
    expect(cleanCommentText(" 状态 \r\n\t (A-草稿) ")).toBe("状态 (A-草稿)");

    expect(formatExportComment("状态 (A-草稿, C-已确认)", "smart", 20)).toEqual({
      displayText: "状态",
      originalClean: "状态 (A-草稿, C-已确认)",
      shortened: true
    });

    expect(formatExportComment("订单异常风控拦截及人工复核处理规则详细说明超长测试文本", "smart", 12)).toEqual({
      displayText: "订单异常风控拦截及人工复…",
      originalClean: "订单异常风控拦截及人工复核处理规则详细说明超长测试文本",
      shortened: true
    });

    expect(formatExportComment("状态 (A-草稿, C-已确认)", "truncate", 9)).toEqual({
      displayText: "状态 (A-草稿,…",
      originalClean: "状态 (A-草稿, C-已确认)",
      shortened: true
    });

    expect(formatExportComment("状态 (A-草稿,\nC-已确认)", "full", 6)).toEqual({
      displayText: "状态 (A-草稿, C-已确认)",
      originalClean: "状态 (A-草稿, C-已确认)",
      shortened: false
    });
  });

  it("builds header cells for all four modes and falls back when remarks are absent", () => {
    expect(formatExportHeaderCell("ID", "", { ...DEFAULT_EXPORT_HEADER_OPTIONS, mode: "comment" })).toEqual({
      row1: "ID",
      row2: null,
      excelNote: null
    });

    expect(formatExportHeaderCell("STATUS", "状态 (A-草稿)", {
      ...DEFAULT_EXPORT_HEADER_OPTIONS,
      mode: "name_comment",
      longCommentPolicy: "smart",
      attachExcelNote: true
    })).toEqual({
      row1: "STATUS (状态)",
      row2: null,
      excelNote: "状态 (A-草稿)"
    });

    expect(formatExportHeaderCell("STATUS", "状态 (A-草稿)", {
      ...DEFAULT_EXPORT_HEADER_OPTIONS,
      mode: "two_rows",
      longCommentPolicy: "smart",
      attachExcelNote: false
    })).toEqual({
      row1: "STATUS",
      row2: "状态",
      excelNote: null
    });
  });

  it("picks representative preview columns, longest comment column, and output chip labels", () => {
    const columns = [
      { label: "ID", remarks: "" },
      { label: "BIZ_CODE", remarks: "业务编码" },
      { label: "STATUS", remarks: "状态 (A-草稿, C-已确认, E-已生效)" }
    ];
    expect(pickPreviewColumns(columns, 3).map((c) => c.label)).toEqual(["ID", "BIZ_CODE", "STATUS"]);
    expect(pickLongestCommentColumn(columns).label).toBe("STATUS");
    expect(pickLongestCommentColumn([{ label: "ITEM_ID", remarks: "" }]).label).toBe("STATUS");
    expect(formatExportOutputChip("excel", 3, 2)).toBe("results.xlsx · 3 Sheet");
    expect(formatExportOutputChip("csv", 3, 2)).toBe("results.zip · 3 CSV");
    expect(formatExportOutputChip("sql", 3, 2)).toBe("results.sql · 2 表");
    expect(formatExportOutputChip("csv", 1, 1)).toBe("result.csv");
  });

  it("persists and restores advanced export header and source SQL preferences", () => {
    expect(loadAdvancedExportPrefs()).toEqual(DEFAULT_ADVANCED_EXPORT_PREFS);
    const updated = {
      mode: "two_rows" as const,
      longCommentPolicy: "truncate" as const,
      maxCommentLength: 32,
      attachExcelNote: false,
      includeSourceSql: true
    };
    saveAdvancedExportPrefs(updated);
    expect(loadAdvancedExportPrefs()).toEqual(updated);
  });

  it("parses batch sheet name lists from numbered lines, SQL comments, and inline delimiters", () => {
    expect(parseSheetNamesInput("1. 订单主表\n2、订单明细\n-- 3) 汇总统计", 3)).toEqual([
      "订单主表",
      "订单明细",
      "汇总统计"
    ]);
    expect(parseSheetNamesInput("订单主表、订单明细，汇总统计", 3)).toEqual([
      "订单主表",
      "订单明细",
      "汇总统计"
    ]);
    expect(parseSheetNamesInput("  -- 单Sheet名称  ", 1)).toEqual(["单Sheet名称"]);
  });

  it("validates Excel sheet names for invalid chars, quotes, length, duplicates, and SQL collision", () => {
    expect(validateExcelSheetNames([
      { key: "a", defaultLabel: "结果 1", customName: "订单/明细" },
      { key: "b", defaultLabel: "结果 2", customName: "'引号开头" },
      { key: "c", defaultLabel: "结果 3", customName: "a".repeat(32) }
    ], false)).toEqual({
      a: "不能包含 \\ / * ? : [ ]",
      b: "不能以单引号开头或结尾",
      c: "不能超过 31 个字符"
    });

    expect(validateExcelSheetNames([
      { key: "a", defaultLabel: "结果 1", customName: "Orders" },
      { key: "b", defaultLabel: "结果 2", customName: "orders" },
      { key: "c", defaultLabel: "结果 3", customName: "sql" }
    ], true)).toEqual({
      a: "与其他 Sheet 重名",
      b: "与其他 Sheet 重名",
      c: "与原始 SQL 页签重名"
    });

    // Identical sheet names are allowed across different split workbooks
    expect(validateExcelSheetNames([
      { key: "a", defaultLabel: "结果 1", customName: "Orders", workbookIndex: 0 },
      { key: "b", defaultLabel: "结果 2", customName: "orders", workbookIndex: 1 },
      { key: "c", defaultLabel: "结果 3", customName: "Orders", workbookIndex: 1 }
    ], false)).toEqual({
      b: "与其他 Sheet 重名",
      c: "与其他 Sheet 重名"
    });
  });
});
