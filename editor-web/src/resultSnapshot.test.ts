import { afterEach, describe, expect, it, vi } from "vitest";
import { resultColumnOptions } from "./columnFilter";
import { visibleRows } from "./resultGrid";
import { copySnapshotPng, createResultSnapshot, defaultSnapshotOptions, resultSnapshotPng,
  snapshotExportSize, snapshotFileName, snapshotTableTitle } from "./resultSnapshot";

const toBlob = vi.hoisted(() => vi.fn());
vi.mock("dom-to-image-more", () => ({ default: { toBlob } }));
afterEach(() => { vi.unstubAllGlobals(); vi.restoreAllMocks(); });

describe("result snapshots", () => {
  const columns = resultColumnOptions(["id", "name", "hidden"], ["id", "name", "hidden"].map(label => ({
    label, name: label, catalog: "demo", schema: "", table: "sample", typeName: "VARCHAR", remarks: `${label} 备注`
  })));

  it("copies filtered, sorted, reordered visible fields and freezes the snapshot", () => {
    const sourceRows = [["2", "中文", "secret"], ["3", "other", "hidden"], ["1", "last", "hidden"]];
    const rows = visibleRows(sourceRows, columns, { columnIndex: 0, direction: "desc" }, [
      { columnIndex: 0, operator: "lt", value: "3" }
    ]);
    const snapshot = createResultSnapshot([columns[1], columns[0]], rows, snapshotTableTitle(columns));
    expect(snapshot).toEqual({ title: "demo.sample", columns: [
      { label: "name", typeName: "VARCHAR", remarks: "name 备注" },
      { label: "id", typeName: "VARCHAR", remarks: "id 备注" }
    ], rows: [["中文", "2"], ["last", "1"]], selectedCellCount: 4 });
    sourceRows[0][1] = "changed";
    const priorRemark = columns[1].remarks;
    columns[1].remarks = "changed";
    expect(snapshot.rows[0][0]).toBe("中文");
    expect(snapshot.columns[0].remarks).toBe(priorRemark);
    columns[1].remarks = priorRemark;
  });

  it("leaves sparse holes empty, preserves real NULL and special text, and includes offscreen rows", () => {
    const rows = Array.from({ length: 100 }, (_, sourceIndex) => ({ sourceIndex, cells: [String(sourceIndex), null] }));
    rows[99].cells[0] = '<img src=x onerror="alert(1)">\n中文';
    const snapshot = createResultSnapshot(columns.slice(0, 2), rows, "", new Set(["0:1", "99:0"]));
    expect(snapshot.rows[0]).toEqual(["", null]);
    expect(snapshot.rows[50]).toEqual(["", ""]);
    expect(snapshot.rows[99]).toEqual(['<img src=x onerror="alert(1)">\n中文', ""]);
    expect(snapshot.selectedCellCount).toBe(2);
  });

  it("does not invent titles for unknown or multiple tables", () => {
    expect(snapshotTableTitle(resultColumnOptions(["value"]))).toBe("");
    expect(snapshotTableTitle([columns[0], { ...columns[1], table: "other" }])).toBe("");
    expect(snapshotTableTitle([{ ...columns[0], catalog: "", schema: "APP" }])).toBe("APP.sample");
    expect(defaultSnapshotOptions("dark", "")).toMatchObject({ theme: "dark", transpose: false, compact: false,
      fieldNames: true, rowNumbers: true, windowControls: true, columnTypes: false, columnDetails: false });
  });

  it("bounds both canvas edges and total pixels without cropping", () => {
    expect(snapshotExportSize(100.2, 200.1, 3)).toEqual({ width: 101, height: 201, scale: 2 });
    for (const [width, height] of [[100_000, 500], [500, 100_000], [10_000, 10_000]]) {
      const size = snapshotExportSize(width, height, 2);
      expect(size.width).toBe(width); expect(size.height).toBe(height);
      expect(width * size.scale).toBeLessThanOrEqual(16_384);
      expect(height * size.scale).toBeLessThanOrEqual(16_384);
      expect(width * height * size.scale ** 2).toBeLessThanOrEqual(64 * 1024 * 1024 + 1);
    }
    expect(() => snapshotExportSize(0, 2)).toThrow("截图尺寸无效");
    expect(() => snapshotExportSize(NaN, 2)).toThrow();
    expect(snapshotFileName('a/b:c*?"<>|', 123)).toBe("a-b-c-------123.png");
    expect(snapshotFileName("  ", 123)).toBe("grid-snapshot-123.png");
  });

  it("captures the full scroll dimensions after fonts load", async () => {
    const element = document.createElement("div");
    Object.defineProperties(element, { scrollWidth: { value: 1800 }, scrollHeight: { value: 2400 } });
    Object.defineProperty(document, "fonts", { configurable: true, value: { ready: Promise.resolve() } });
    toBlob.mockResolvedValue(new Blob(["png"], { type: "image/png" }));
    expect((await resultSnapshotPng(element)).type).toBe("image/png");
    expect(toBlob).toHaveBeenCalledWith(element, expect.objectContaining({ width: 1800, height: 2400 }));
  });

  it("starts clipboard.write immediately and supplies promised PNG bytes", async () => {
    let supplied: Record<string, Promise<Blob>> | undefined;
    vi.stubGlobal("ClipboardItem", class { constructor(data: Record<string, Promise<Blob>>) { supplied = data; } });
    const write = vi.fn().mockResolvedValue(undefined);
    vi.stubGlobal("navigator", { clipboard: { write } });
    let finish!: (value: Blob) => void;
    const pending = new Promise<Blob>(resolve => { finish = resolve; });
    const copying = copySnapshotPng(() => pending);
    expect(write).toHaveBeenCalledOnce();
    expect(supplied?.["image/png"]).toBe(pending);
    finish(new Blob(["png"], { type: "image/png" }));
    await copying;
    write.mockRejectedValue(new Error("denied"));
    await expect(copySnapshotPng(() => pending)).rejects.toThrow("保存 PNG");
  });

  it("handles unsupported clipboard environments without generating an image", async () => {
    vi.stubGlobal("ClipboardItem", undefined);
    const render = vi.fn();
    await expect(copySnapshotPng(render)).rejects.toThrow("保存 PNG");
    expect(render).not.toHaveBeenCalled();
  });
});
