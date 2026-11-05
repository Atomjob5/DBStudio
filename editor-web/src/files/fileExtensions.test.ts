import { describe, expect, it } from "vitest";
import { FILE_EXTENSION_OPTIONS, normalizeExtensions } from "./fileExtensions";
describe("file type selector values", () => {
  it("normalizes and deduplicates presets and custom extensions", () => {
    expect(normalizeExtensions(["SQL", ".sql", "*.PKB", ".mytype", ".tar.gz"])).toEqual([".sql", ".pkb", ".mytype", ".tar.gz"]);
    expect(normalizeExtensions([])).toEqual([]); expect(normalizeExtensions(["*", "*.*"])).toEqual([]);
    expect(normalizeExtensions(["sql, .pck; *.TRG"])).toEqual([".sql", ".pck", ".trg"]);
  });
  it("rejects paths and includes common SQL and text presets", () => {
    expect(() => normalizeExtensions(["../sql"])).toThrow();
    expect(FILE_EXTENSION_OPTIONS.map(option => option.value)).toEqual(expect.arrayContaining([".sql", ".pks", ".pkb", ".json", ".csv"]));
  });
});
