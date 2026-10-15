import { beforeEach, describe, expect, it } from "vitest";
import { createPinia, setActivePinia } from "pinia";
import { useQueryStore } from "./query";
import { resultScrollKey, type ResultViewIdentity } from "../resultVirtualGrid";

beforeEach(() => setActivePinia(createPinia()));

function addResult(editorId: string, executionId: string, resultIndex = 0): ResultViewIdentity {
  useQueryStore().addResult(editorId, { resultIndex, sql: "select 1", type: "QUERY", columns: ["id"],
    rows: [["1"]], updateCount: -1, truncated: false, durationMs: 1, complete: true }, executionId);
  return { editorId, executionId, resultIndex };
}

describe("result view state", () => {
  it("isolates editors, executions and result indexes and keeps appended results", () => {
    const queries = useQueryStore();
    queries.start("a", "same");
    const first = addResult("a", "same");
    const second = addResult("a", "same", 1);
    queries.start("b", "same");
    const other = addResult("b", "same");
    [first, second, other].forEach((identity, index) => queries.rememberResultScrollPosition(
      { left: 100.5 * index, top: 288 + index }, identity));
    queries.activeResultKeys.a = "same:1";
    expect(queries.activeResultKeys.b).toBe("same");
    queries.start("a", "appended", "append");
    expect(queries.activeResultKeys.a).toBe("appended");
    expect(queries.resultScrollPositions[resultScrollKey(second)]).toEqual({ left: 100.5, top: 289 });
    expect(Object.keys(queries.resultScrollPositions)).toHaveLength(3);
  });

  it("cleans replacement, close, editor close and workspace clear without accepting late saves", () => {
    const queries = useQueryStore();
    queries.start("a", "old");
    const old = addResult("a", "old");
    queries.rememberResultScrollPosition({ left: 100, top: 288 }, old);
    queries.start("a", "new");
    expect(queries.resultScrollPositions).toEqual({});
    queries.rememberResultScrollPosition({ left: 100, top: 288 }, old);
    expect(queries.resultScrollPositions).toEqual({});
    const current = addResult("a", "new");
    queries.rememberResultScrollPosition({ left: 200, top: 500 }, current);
    queries.start("a", "temporary", "append");
    const temporary = addResult("a", "temporary");
    queries.rememberResultScrollPosition({ left: 300, top: 600 }, temporary);
    queries.removeExecution("a", "temporary");
    queries.rememberResultScrollPosition({ left: 300, top: 600 }, temporary);
    expect(Object.keys(queries.resultScrollPositions)).toEqual([resultScrollKey(current)]);
    queries.clearEditor("a");
    queries.rememberResultScrollPosition({ left: 200, top: 500 }, current);
    expect(queries.resultScrollPositions).toEqual({});
    expect(queries.activeResultKeys).toEqual({});
    queries.start("b", "last");
    queries.rememberResultScrollPosition({ left: 1, top: 2 }, addResult("b", "last"));
    queries.clear();
    expect(queries.activeResultKeys).toEqual({});
    expect(queries.resultScrollPositions).toEqual({});
  });
});
