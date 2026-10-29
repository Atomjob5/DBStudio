import { describe, expect, it } from "vitest";
import { ResultViewIndex } from "./resultViewIndex";
import type { ViewRow } from "./resultGrid";

function measuredRows(sources: number[]) {
  let reads = 0;
  const rows = new Proxy(sources.map(sourceIndex => ({ sourceIndex, cells: [] })), {
    get(target, key, receiver) {
      if (typeof key === "string" && /^\d+$/.test(key)) reads++;
      return Reflect.get(target, key, receiver);
    }
  }) as ViewRow[];
  return { rows, reads: () => reads };
}

describe("display row positions", () => {
  it("maps the natural order without reading rows, including after append and order changes", () => {
    const first = measuredRows(Array.from({ length: 120000 }, (_, i) => i));
    const index = new ResultViewIndex(first.rows, true);
    expect(index.position(119999)).toBe(119999);
    expect(index.position(-1)).toBeUndefined();
    expect(index.position(120000)).toBeUndefined();
    expect(index.position(0.5)).toBeUndefined();
    expect(first.reads()).toBe(0);
    const next = measuredRows(Array.from({ length: 120100 }, (_, i) => i));
    index.update(next.rows, true, true);
    expect(index.position(120099)).toBe(120099);
    expect(next.reads()).toBe(0);
    index.update([{ sourceIndex: 7, cells: [] }, { sourceIndex: 2, cells: [] }], false);
    expect(index.position(2)).toBe(1);
    index.update(first.rows, false, true);
    expect(index.position(2)).toBe(2);
    expect(first.reads()).toBe(0);
  });

  it("does not scan unselected results, then indexes once and reads only appended rows", () => {
    const first = measuredRows(Array.from({ length: 120000 }, (_, i) => i));
    const index = new ResultViewIndex(first.rows);
    const next = measuredRows(Array.from({ length: 120100 }, (_, i) => i));
    index.update(next.rows, true);
    expect(first.reads()).toBe(0);
    expect(next.reads()).toBe(0);
    expect(index.position(119999)).toBe(119999);
    expect(next.reads()).toBe(120100);
    index.position(0); index.position(50);
    expect(next.reads()).toBe(120100);
    const appended = measuredRows(Array.from({ length: 120200 }, (_, i) => i));
    index.update(appended.rows, true);
    expect(appended.reads()).toBe(100);
    expect(index.position(120199)).toBe(120199);
    expect(index.position(50)).toBe(50);
    expect(appended.reads()).toBe(100);
  });

  it("invalidates filtered, sorted and structurally changed orders, without retaining removed positions", () => {
    const index = new ResultViewIndex([{ sourceIndex: 7, cells: [] }, { sourceIndex: 2, cells: [] }]);
    expect(index.position(2)).toBe(1);
    const sorted = measuredRows([2, 7, 9]);
    index.update(sorted.rows, false);
    expect(sorted.reads()).toBe(0);
    expect(index.position(2)).toBe(0);
    expect(sorted.reads()).toBe(3);
    index.update([{ sourceIndex: 7, cells: [] }], false);
    expect(index.position(2)).toBeUndefined();
    expect(index.position(7)).toBe(0);
    index.update([], true);
    expect(index.position(7)).toBeUndefined();
  });
});
