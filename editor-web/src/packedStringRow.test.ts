import { describe, expect, it } from "vitest";
import { compactStringRow, isPackedStringRow } from "./packedStringRow";
import { ResultRowsSnapshot, viewFor } from "./resultRows";
import { reactive } from "vue";

describe("compact immutable result cells", () => {
  it("preserves nulls, empty strings, Unicode, array methods and JSON", () => {
    for (const value of ["ab", "中文", "🚀"]) {
      const source: Array<string | null> = Array(50).fill(value.repeat(32));
      source[0] = null; source[1] = ""; source[2] = null;
      source[3] = "line\nquote\"\0"; source[49] = "tail";
      const expected = [...source];
      const packed = compactStringRow(source)!;
      expect(isPackedStringRow(packed)).toBe(true);
      expect(Array.isArray(packed)).toBe(true);
      source[4] = "changed input";
      expect([...packed]).toEqual(expected);
      expect(packed.map((cell, i) => [i, cell])).toEqual(expected.map((cell, i) => [i, cell]));
      expect(packed.slice(1, 4)).toEqual(expected.slice(1, 4));
      expect(JSON.stringify(packed)).toBe(JSON.stringify(expected));
      expect(Object.keys(packed)).toEqual(expected.map((_, i) => String(i)));
      expect(packed[-1]).toBeUndefined(); expect(packed[50]).toBeUndefined();
      expect(compactStringRow(packed)).toBe(packed);
      const observed = reactive({ row: packed });
      expect(isPackedStringRow(observed.row)).toBe(true);
      expect([...observed.row]).toEqual(expected);
      expect(() => { packed[4] = "bad"; }).toThrow();
      expect(() => packed.push("bad")).toThrow();
    }
  });

  it("leaves small, non-text, sparse and large-value rows to the normal snapshot path", () => {
    expect(compactStringRow(["1", "value"])).toBeUndefined();
    expect(compactStringRow(Array(50).fill(12))).toBeUndefined();
    expect(compactStringRow(Array(50).fill(null))).toBeUndefined();
    expect(compactStringRow(Array(50).fill("x".repeat(5000)))).toBeUndefined();
  });

  it("shares immutable packed rows across append and edits only the changed row", () => {
    const cells = Array(50).fill("x".repeat(64)) as string[];
    const original = ResultRowsSnapshot.from([cells, cells]);
    const oldView = viewFor(original);
    expect(isPackedStringRow(oldView[0])).toBe(true);
    const edited = [...oldView[0]]; edited[3] = "edited";
    const updated = viewFor(original.update(new Map([[0, edited]])).append([cells]));
    expect(updated[0][3]).toBe("edited");
    expect(oldView[0][3]).toBe(cells[3]);
    expect(updated[1]).toBe(oldView[1]);
    expect(JSON.parse(JSON.stringify(updated))).toEqual([edited, cells, cells]);
  });
});
