import { describe, expect, it } from "vitest";
import { projectedRows, RESULT_ROW_CHUNK_SIZE, ResultRowsSnapshot, viewFor } from "./resultRows";

describe("ResultRowsSnapshot", () => {
  it("projects only accessed rows and bounds the cache even after a full export", () => {
    const source = Array.from({ length: 120000 }, (_, i) => [String(i)]);
    let reads = 0;
    const view = projectedRows(source, (cells, sourceIndex) => { reads++; return { cells, sourceIndex }; });
    expect(Array.isArray(view)).toBe(true);
    expect(view.length).toBe(120000);
    expect(reads).toBe(0);
    const first = view[0];
    expect(view[0]).toBe(first);
    expect(view[119999].cells).toBe(source[119999]);
    expect(view[120000]).toBeUndefined();
    expect(reads).toBe(2);
    expect(view.slice(2, 5).map(row => row.sourceIndex)).toEqual([2, 3, 4]);
    expect(reads).toBe(5);
    expect(view.map(row => row.sourceIndex).at(-1)).toBe(119999);
    const afterExport = reads;
    expect(view[0]).toEqual(first);
    expect(reads).toBe(afterExport + 1);
    expect(() => { view[0] = first; }).toThrow();
    expect(JSON.stringify(projectedRows(["a", "b"], (value, index) => `${index}:${value}`)))
      .toBe('["0:a","1:b"]');
  });

  it("shares immutable chunks across append snapshots while preserving array access", () => {
    const initial = viewFor(ResultRowsSnapshot.from(Array.from({ length: RESULT_ROW_CHUNK_SIZE + 2 }, (_, i) => i)));
    const next = viewFor(ResultRowsSnapshot.from(initial).append([RESULT_ROW_CHUNK_SIZE + 2, RESULT_ROW_CHUNK_SIZE + 3]));
    expect(initial.length).toBe(RESULT_ROW_CHUNK_SIZE + 2);
    expect(next.length).toBe(RESULT_ROW_CHUNK_SIZE + 4);
    expect(next[0]).toBe(0);
    expect(next[next.length - 1]).toBe(RESULT_ROW_CHUNK_SIZE + 3);
    expect([...initial].at(-1)).toBe(RESULT_ROW_CHUNK_SIZE + 1);
    expect(next.map((value) => value).slice(-2)).toEqual([RESULT_ROW_CHUNK_SIZE + 2, RESULT_ROW_CHUNK_SIZE + 3]);
  });

  it("updates only the requested values and leaves the old view unchanged", () => {
    const oldRows = viewFor(ResultRowsSnapshot.from([["a"], ["b"]]));
    const updated = viewFor(ResultRowsSnapshot.from(oldRows).update(new Map([[1, ["changed"]]])));
    expect(oldRows[1]).toEqual(["b"]);
    expect(updated[1]).toEqual(["changed"]);
    expect(JSON.stringify(updated)).toBe('[["a"],["changed"]]');
  });
});
