import { describe, expect, it } from "vitest";
import { buildResultTabs, findActiveResultTab, summarizeNonQueryResults } from "./resultTabs";
import type { QueryExecutionState, QueryResult } from "./types";

function makeResult(resultIndex: number, overrides: Partial<QueryResult> = {}): QueryResult {
  return {
    resultIndex,
    sql: `insert into t values (${resultIndex})`,
    type: "INSERT",
    columns: [],
    rows: [],
    updateCount: 1,
    truncated: false,
    durationMs: 2,
    complete: true,
    ...overrides
  };
}

function makeExecution(results: QueryResult[], overrides: Partial<QueryExecutionState> = {}): QueryExecutionState {
  return {
    executionId: "exec-1",
    editorId: "editor-1",
    results,
    busy: false,
    cancelled: false,
    failed: false,
    durationMs: 10,
    ...overrides
  };
}

describe("resultTabs grouping", () => {
  it("keeps a single non-query or error result as an individual tab", () => {
    const dmlTabs = buildResultTabs([makeExecution([makeResult(0)])]);
    expect(dmlTabs).toHaveLength(1);
    expect(dmlTabs[0]).toMatchObject({ key: "exec-1", kind: "result", label: "结果 1" });

    const errorTabs = buildResultTabs([makeExecution([makeResult(0, { errorMessage: "ORA-00942", updateCount: -1 })])]);
    expect(errorTabs).toHaveLength(1);
    expect(errorTabs[0]).toMatchObject({ key: "exec-1", kind: "result", label: "错误 1", error: true });
  });

  it("collapses multiple non-query statements into one execution summary tab", () => {
    const results = Array.from({ length: 1500 }, (_, i) =>
      makeResult(i, i === 5 || i === 1200 ? { errorMessage: "constraint violated", updateCount: -1 } : {}));
    const tabs = buildResultTabs([makeExecution(results)]);

    expect(tabs).toHaveLength(1);
    expect(tabs[0]).toMatchObject({
      key: "exec-1",
      kind: "summary",
      label: "执行摘要",
      error: true
    });
    expect(tabs[0].summaryResults).toHaveLength(1500);

    const stats = summarizeNonQueryResults(tabs[0].summaryResults!);
    expect(stats).toEqual({
      total: 1500,
      succeeded: 1498,
      failed: 2,
      running: 0,
      affectedRows: 1498,
      durationMs: 3000
    });
  });

  it("preserves individual query result tabs alongside one summary tab for mixed scripts", () => {
    const results = [
      makeResult(0, { sql: "select 1", type: "QUERY", columns: ["id"], rows: [["1"]], updateCount: -1 }),
      makeResult(1, { sql: "insert into t values (1)" }),
      makeResult(2, { sql: "insert into t values (2)" }),
      makeResult(3, { sql: "select 2", type: "QUERY", columns: ["id"], rows: [["2"]], updateCount: -1 }),
      makeResult(4, { sql: "update t set x = 1" })
    ];
    const tabs = buildResultTabs([makeExecution(results)]);

    expect(tabs.map((tab) => ({ key: tab.key, kind: tab.kind, label: tab.label }))).toEqual([
      { key: "exec-1", kind: "result", label: "结果 1" },
      { key: "exec-1:summary", kind: "summary", label: "执行摘要" },
      { key: "exec-1:3", kind: "result", label: "结果 3" }
    ]);
    expect(tabs[1].summaryResults?.map((item) => item.resultIndex)).toEqual([1, 2, 4]);

    // Selecting an individual key that was collapsed into the summary resolves to the summary tab
    expect(findActiveResultTab(tabs, "exec-1:1", true)?.key).toBe("exec-1:summary");
    expect(findActiveResultTab(tabs, "exec-1:3", true)?.key).toBe("exec-1:3");
  });

  it("keeps all query result tabs separate when every statement returns columns", () => {
    const results = Array.from({ length: 50 }, (_, i) =>
      makeResult(i, { sql: `select ${i}`, type: "QUERY", columns: ["v"], rows: [[String(i)]], updateCount: -1 }));
    const tabs = buildResultTabs([makeExecution(results)]);

    expect(tabs).toHaveLength(50);
    expect(tabs.every((tab) => tab.kind === "result")).toBe(true);
    expect(tabs[0].label).toBe("结果 1");
    expect(tabs[49].label).toBe("结果 50");
  });
});
