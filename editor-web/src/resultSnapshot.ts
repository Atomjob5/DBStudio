import type { ColumnOption } from "./columnFilter";
import type { ViewRow } from "./resultGrid";
import { cellSelectionKey } from "./resultGrid";

export interface ResultSnapshotColumn {
  label: string;
  typeName: string;
  remarks: string;
}

export interface ResultSnapshotSource {
  columns: ResultSnapshotColumn[];
  rows: Array<Array<string | null>>;
  title: string;
  selectedCellCount: number;
}

export interface ResultSnapshotOptions {
  theme: "light" | "dark";
  windowControls: boolean;
  transpose: boolean;
  fieldNames: boolean;
  rowNumbers: boolean;
  wrapCells: boolean;
  compact: boolean;
  columnTypes: boolean;
  columnDetails: boolean;
  title: string;
}

export function defaultSnapshotOptions(theme: "light" | "dark", title: string): ResultSnapshotOptions {
  return { theme, title, windowControls: true, fieldNames: true, rowNumbers: true,
    transpose: false, wrapCells: false, compact: false, columnTypes: false, columnDetails: false };
}

/** Use all result columns when inferring the title, including hidden columns. */
export function snapshotTableTitle(columns: ColumnOption[]): string {
  const tables = new Map<string, string>();
  for (const column of columns) {
    if (!column.table) continue;
    const parts = [column.catalog, column.schema, column.table];
    tables.set(JSON.stringify(parts), parts.filter(Boolean).join("."));
  }
  return tables.size === 1 ? [...tables.values()][0] : "";
}

/** Copy display-ordered data; sparse holes are empty strings, never database NULLs. */
export function createResultSnapshot(columns: ColumnOption[], rows: ViewRow[], title: string,
                                     selectedKeys?: ReadonlySet<string>): ResultSnapshotSource {
  let selectedCellCount = 0;
  const snapshotRows = rows.map(row => columns.map(column => {
    if (selectedKeys && !selectedKeys.has(cellSelectionKey(row.sourceIndex, column.index))) return "";
    selectedCellCount++;
    return row.cells[column.index] ?? null;
  }));
  return {
    title,
    columns: columns.map(({ label, typeName, remarks }) => ({ label, typeName, remarks })),
    rows: snapshotRows,
    selectedCellCount
  };
}

export function snapshotExportSize(width: number, height: number, pixelRatio = 1): {
  width: number; height: number; scale: number;
} {
  if (!Number.isFinite(width) || !Number.isFinite(height) || width <= 0 || height <= 0) {
    throw new Error("截图尺寸无效，请重新打开预览");
  }
  width = Math.ceil(width); height = Math.ceil(height);
  const targetScale = Math.min(2, Math.max(1, Number.isFinite(pixelRatio) ? pixelRatio : 1));
  return { width, height, scale: Math.min(targetScale, 16_384 / width, 16_384 / height,
    Math.sqrt(64 * 1024 * 1024 / (width * height))) };
}

/** The export root includes padding around the complete table, independent of its scroll viewport. */
export async function resultSnapshotPng(element: HTMLElement): Promise<Blob> {
  await document.fonts.ready;
  const domtoimage = (await import("dom-to-image-more")).default;
  const bounds = element.getBoundingClientRect();
  const size = snapshotExportSize(Math.max(element.scrollWidth, element.offsetWidth, bounds.width),
    Math.max(element.scrollHeight, element.offsetHeight, bounds.height), window.devicePixelRatio);
  const blob = await domtoimage.toBlob(element, {
    ...size,
    style: { width: `${size.width}px`, height: `${size.height}px` },
    onclone: (clone: Node) => {
      if (clone instanceof HTMLElement) {
        clone.style.height = "auto";
        clone.style.minHeight = `${size.height}px`;
      }
    }
  });
  if (!blob?.size) throw new Error("图片生成失败，请重试");
  return blob;
}

/** Start clipboard.write synchronously in the click event, before rasterization awaits. */
export async function copySnapshotPng(render: () => Promise<Blob>): Promise<void> {
  if (typeof ClipboardItem === "undefined" || !navigator.clipboard?.write) {
    throw new Error("当前环境不支持复制图片，请使用“保存 PNG”");
  }
  const png = render();
  // A browser can reject write() before it consumes the promised image.
  void png.catch(() => undefined);
  try {
    await navigator.clipboard.write([new ClipboardItem({ "image/png": png })]);
  } catch {
    throw new Error("复制图片失败或权限被拒绝，请重试或使用“保存 PNG”");
  }
}

export function snapshotFileName(title: string, timestamp = Date.now()): string {
  const base = title.replace(/[\\/:*?"<>|\u0000-\u001f]/g, "-").trim().replace(/[. ]+$/, "").slice(0, 120);
  return `${base || "grid-snapshot"}-${timestamp}.png`;
}

export function downloadSnapshotPng(blob: Blob, title: string): void {
  const url = URL.createObjectURL(blob);
  const anchor = document.createElement("a");
  anchor.href = url;
  anchor.download = snapshotFileName(title);
  document.body.append(anchor);
  try { anchor.click(); }
  finally {
    anchor.remove();
    window.setTimeout(() => URL.revokeObjectURL(url), 1000);
  }
}
